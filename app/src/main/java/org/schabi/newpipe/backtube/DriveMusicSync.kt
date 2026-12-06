package org.schabi.newpipe.backtube

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.ytaccount.YtAccount

/** Account-scoped music state stored in Drive's private appDataFolder. */
object DriveMusicSync {
    const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    private const val TAG = "DriveMusicSync"
    private const val FILE_PREFIX = "backtube_music_v1_"
    private const val PROFILE_PREFS = "bt_music_recommendations"
    private const val LOCAL_PREFS = "bt_drive_music_sync"
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private var pending: Runnable? = null

    data class RecommendationCache(
        val updatedAt: Long,
        val sections: List<YtMusic.Section>,
        val seeds: List<org.schabi.newpipe.ytaccount.YtApi.Video>
    )

    private fun accountKey(c: Context): String = YtAccount.channelId(c) ?: YtAccount.channelTitle(c) ?: "unknown-channel"

    private fun keySuffix(c: Context) = MessageDigest.getInstance("SHA-256")
        .digest(accountKey(c).toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    private fun fileName(c: Context) = FILE_PREFIX + keySuffix(c) + ".json"
    private fun syncPrefs(c: Context) = c.getSharedPreferences(LOCAL_PREFS, Context.MODE_PRIVATE)
    private fun stateKey(c: Context, suffix: String) = "${keySuffix(c)}_$suffix"

    fun isConnected(c: Context): Boolean = syncPrefs(c).getBoolean(stateKey(c, "connected"), false)
    fun lastError(c: Context): String? = syncPrefs(c).getString(stateKey(c, "last_error"), null)
        // 시험 빌드가 '권한 없음'을 오류로 저장해 둔 것은 무시 (이제는 '꺼짐'으로 보임)
        ?.takeUnless { it.startsWith("Drive 권한이 없어요. 보관함") || it.startsWith("Google Drive 권한이 필요해요") }

    /** Cache exact recommendation cards locally so they can be restored on another device. */
    fun saveRecommendations(c: Context, key: String, sections: List<YtMusic.Section>, seeds: List<org.schabi.newpipe.ytaccount.YtApi.Video>) {
        val prefs = c.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
        val all = runCatching { JSONObject(prefs.getString("data", "{}") ?: "{}") }.getOrDefault(JSONObject())
        all.put(
            key,
            JSONObject()
                .put("updatedAt", System.currentTimeMillis())
                .put("sections", encodeSections(sections))
                .put("seeds", encodeVideos(seeds))
        )
        prefs.edit().putString("data", all.toString()).apply()
        markDirty(c)
    }

    fun recommendationCache(c: Context, key: String): RecommendationCache? = runCatching {
        val entry = JSONObject(
            c.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
                .getString("data", "{}") ?: "{}"
        ).optJSONObject(key) ?: return null
        RecommendationCache(
            entry.optLong("updatedAt"),
            decodeSections(entry.optJSONArray("sections")),
            decodeVideos(entry.optJSONArray("seeds"))
        )
    }.getOrNull()

    /** Mark local app data changed and upload a debounced snapshot. */
    fun markDirty(context: Context) {
        val app = context.applicationContext
        if (!YtAccount.isLoggedIn(app)) return
        syncPrefs(app).edit()
            .putBoolean(stateKey(app, "dirty"), true)
            .putLong(stateKey(app, "modified"), System.currentTimeMillis())
            .apply()
        // Drive 권한을 허락하지 않은 계정은 올리지 않음 (권한 확인만 몇 분에 한 번)
        if (System.currentTimeMillis() - noGrantAt < NO_GRANT_RETRY_MS) return
        pending?.let(main::removeCallbacks)
        pending = Runnable { sync(app) }
        main.postDelayed(pending!!, 2500)
    }

    @Volatile private var noGrantAt = 0L
    private const val NO_GRANT_RETRY_MS = 5 * 60_000L

    @Volatile private var lastSyncAt = 0L

    /** 화면에 돌아올 때 부르는 가벼운 동기화: 연결된 계정만, 30초에 한 번. */
    fun syncIfConnected(context: Context, onComplete: ((restored: Boolean) -> Unit)? = null) {
        val app = context.applicationContext
        if (!YtAccount.isLoggedIn(app) || !isConnected(app)) return
        if (System.currentTimeMillis() - lastSyncAt < 30_000) return
        sync(app, onComplete)
    }

    /** Pull newer data or push local edits. Completion is true when a cloud snapshot was restored. */
    fun sync(context: Context, onComplete: ((restored: Boolean) -> Unit)? = null) {
        val app = context.applicationContext
        if (!YtAccount.isLoggedIn(app)) {
            onComplete?.invoke(false)
            return
        }
        if (!running.compareAndSet(false, true)) {
            onComplete?.let { main.postDelayed({ sync(app, it) }, 1200) }
            return
        }
        io.execute {
            var restored = false
            lastSyncAt = System.currentTimeMillis()
            try {
                val token = YtAccount.driveTokenBlocking(app)
                if (token == null) {
                    noGrantAt = System.currentTimeMillis()
                    // 권한을 안 준 건 오류가 아니라 '꺼짐' (계정 화면에서 연결 안내)
                    syncPrefs(app).edit().putBoolean(stateKey(app, "connected"), false)
                        .remove(stateKey(app, "last_error"))
                        .apply()
                    return@execute
                }
                noGrantAt = 0L
                val remote = readRemote(token, fileName(app))
                val prefs = syncPrefs(app)
                val modifiedKey = stateKey(app, "modified")
                val dirtyKey = stateKey(app, "dirty")
                val localModified = prefs.getLong(modifiedKey, 0L)
                val dirty = prefs.getBoolean(dirtyKey, false)
                val remoteNewer = remote != null &&
                    (if (dirty) remote.optLong("updatedAt") > localModified else remote.optLong("updatedAt") >= localModified)
                if (remote != null && remoteNewer) {
                    // Don't overwrite a local edit made while the Drive request was in flight.
                    if (prefs.getLong(modifiedKey, 0L) == localModified && prefs.getBoolean(dirtyKey, false) == dirty) {
                        applySnapshot(app, remote)
                        prefs.edit().putLong(modifiedKey, remote.optLong("updatedAt"))
                            .putBoolean(dirtyKey, false).apply()
                        restored = true
                    }
                } else if (remote == null || dirty || localModified > remote.optLong("updatedAt")) {
                    val stamp = maxOf(System.currentTimeMillis(), (remote?.optLong("updatedAt") ?: 0L) + 1L)
                    val snapshot = createSnapshot(app, stamp)
                    writeRemote(token, fileName(app), remote?.optString("_fileId"), snapshot)
                    if (prefs.getLong(modifiedKey, 0L) <= stamp) {
                        prefs.edit().putLong(modifiedKey, stamp).putBoolean(dirtyKey, false).apply()
                    }
                }
                prefs.edit().putBoolean(stateKey(app, "connected"), true)
                    .remove(stateKey(app, "last_error")).apply()
            } catch (e: Exception) {
                Log.w(TAG, "Drive sync failed", e)
                syncPrefs(app).edit().putString(stateKey(app, "last_error"), friendlyError(e)).apply()
            } finally {
                running.set(false)
                onComplete?.let { callback -> main.post { callback(restored) } }
            }
        }
    }

    private fun friendlyError(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("has not been used", true) || m.contains("is disabled", true) ->
                "앱의 Google Drive API가 꺼져 있어요(개발자 설정 문제)."

            m.contains("Drive API 403", true) && m.contains("scope", true) ->
                "Drive 권한이 없어요. 계정 화면에서 Google Drive 동기화를 다시 연결해 주세요."

            m.contains("Drive API 403", true) ->
                "이 계정(채널)은 Google Drive를 쓸 수 없어요. 브랜드 채널이면 기본 계정 채널로 연결해 보세요."

            e is java.io.IOException -> "인터넷 연결을 확인해 주세요."

            else -> m.ifEmpty { "Drive 동기화 실패" }
        }
    }

    private fun createSnapshot(c: Context, updatedAt: Long) = JSONObject()
        .put("schema", 1)
        .put("account", accountKey(c))
        .put("updatedAt", updatedAt)
        .put("musicResume", MusicResume.exportCloudState(c))
        .put("region", c.getSharedPreferences("ytm", Context.MODE_PRIVATE).getString("region", null) ?: JSONObject.NULL)
        .put("musicLists", c.getSharedPreferences("bt_music_lists", Context.MODE_PRIVATE).getString("m", null) ?: JSONObject.NULL)
        .put("recommendations", c.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE).getString("data", "{}") ?: "{}")

    private fun applySnapshot(c: Context, snapshot: JSONObject) {
        if (snapshot.optString("account") != accountKey(c)) return
        snapshot.optJSONObject("musicResume")?.let { MusicResume.importCloudState(c, it) }
        val regionPrefs = c.getSharedPreferences("ytm", Context.MODE_PRIVATE)
        if (snapshot.isNull("region")) {
            regionPrefs.edit().remove("region").apply()
        } else {
            regionPrefs.edit().putString("region", snapshot.optString("region")).apply()
        }
        val lists = c.getSharedPreferences("bt_music_lists", Context.MODE_PRIVATE)
        if (snapshot.isNull("musicLists")) {
            lists.edit().remove("m").apply()
        } else {
            lists.edit().putString("m", snapshot.optString("musicLists")).apply()
        }
        c.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE).edit()
            .putString("data", snapshot.optString("recommendations", "{}"))
            .apply()
    }

    private fun readRemote(token: String, name: String): JSONObject? {
        val url = "https://www.googleapis.com/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("spaces", "appDataFolder")
            .addQueryParameter("q", "name = '$name' and trashed = false")
            .addQueryParameter("pageSize", "1")
            .addQueryParameter("fields", "files(id,name,modifiedTime)")
            .build()
        val list = execute(Request.Builder().url(url).header("Authorization", "Bearer $token").get().build())
        val file = JSONObject(list).optJSONArray("files")?.optJSONObject(0) ?: return null
        val id = file.optString("id")
        val dataUrl = "https://www.googleapis.com/drive/v3/files/$id?alt=media".toHttpUrl()
        return JSONObject(execute(Request.Builder().url(dataUrl).header("Authorization", "Bearer $token").get().build()))
            .put("_fileId", id)
    }

    private fun writeRemote(token: String, name: String, fileId: String?, snapshot: JSONObject) {
        val metadata = JSONObject().put("name", name).put("mimeType", "application/json")
        if (fileId == null) metadata.put("parents", JSONArray().put("appDataFolder"))
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(metadata.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addPart(snapshot.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val base = if (fileId == null) {
            "https://www.googleapis.com/upload/drive/v3/files"
        } else {
            "https://www.googleapis.com/upload/drive/v3/files/$fileId"
        }
        val url = base.toHttpUrl().newBuilder().addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id,name").build()
        val builder = Request.Builder().url(url).header("Authorization", "Bearer $token")
        if (fileId == null) builder.post(body) else builder.patch(body)
        execute(builder.build())
    }

    private fun execute(request: Request): String = http.newCall(request).execute().use { response ->
        val body = response.body.string()
        if (!response.isSuccessful) {
            val message = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull()
            throw IllegalStateException("Drive API ${response.code}: ${message ?: body.take(180)}")
        }
        body
    }

    private fun encodeSections(sections: List<YtMusic.Section>) = JSONArray().apply {
        sections.forEach { section ->
            put(
                JSONObject().put("title", section.title).put("strapline", section.strapline)
                    .put(
                        "items",
                        JSONArray().apply {
                            section.items.forEach { item ->
                                put(
                                    JSONObject()
                                        .put("title", item.title).put("subtitle", item.subtitle)
                                        .put("thumb", item.thumb ?: JSONObject.NULL)
                                        .put("videoId", item.videoId ?: JSONObject.NULL)
                                        .put("playlistId", item.playlistId ?: JSONObject.NULL)
                                        .put("browseId", item.browseId ?: JSONObject.NULL)
                                        .put("kind", item.kind.name).put("rank", item.rank ?: JSONObject.NULL)
                                )
                            }
                        }
                    )
            )
        }
    }

    private fun decodeSections(arr: JSONArray?): List<YtMusic.Section> = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
        val section = arr?.optJSONObject(i) ?: return@mapNotNull null
        val items = section.optJSONArray("items")
        val parsed = (0 until (items?.length() ?: 0)).mapNotNull { j ->
            val item = items?.optJSONObject(j) ?: return@mapNotNull null
            YtMusic.Item(
                item.optString("title"),
                item.optString("subtitle"),
                item.optNullable("thumb"),
                item.optNullable("videoId"),
                item.optNullable("playlistId"),
                item.optNullable("browseId"),
                runCatching { YtMusic.Kind.valueOf(item.optString("kind")) }.getOrDefault(YtMusic.Kind.OTHER),
                item.optNullable("rank")
            )
        }
        YtMusic.Section(section.optString("title"), parsed, section.optString("strapline"))
    }

    private fun encodeVideos(videos: List<org.schabi.newpipe.ytaccount.YtApi.Video>) = JSONArray().apply {
        videos.forEach {
            put(
                JSONObject().put("id", it.id).put("title", it.title)
                    .put("channel", it.channel ?: JSONObject.NULL).put("thumbnail", it.thumbnail ?: JSONObject.NULL)
            )
        }
    }

    private fun decodeVideos(arr: JSONArray?): List<org.schabi.newpipe.ytaccount.YtApi.Video> = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
        val item = arr?.optJSONObject(i) ?: return@mapNotNull null
        val id = item.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
        org.schabi.newpipe.ytaccount.YtApi.Video(
            id,
            item.optString("title"),
            item.optNullable("channel"),
            item.optNullable("thumbnail")
        )
    }

    private fun JSONObject.optNullable(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }
}
