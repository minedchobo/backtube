package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브 '좋아요 표시한 곡' (스포티파이의 + 버튼처럼).
 *  - + 를 누르면 폰에 저장 (로그인했으면 유튜브 좋아요도 같이 눌림)
 *  - 앨범·목록에서 좋아요한 곡엔 ✓ 표시 (유튜브에서 좋아요한 영상도 포함)
 *  - 음악 탭의 '좋아요 표시한 곡' 에서 모아 듣기
 */
object BtLikes {
    private const val PREF = "bt_likes"
    private val main = Handler(Looper.getMainLooper())
    private var list: MutableList<YtApi.Video>? = null

    /** 유튜브에서 좋아요한 영상 id (✓ 표시용) */
    private val ytIds = HashSet<String>()
    private var syncedAt = 0L
    private var syncedFor: String? = null
    private var syncingFor: String? = null
    private var playlistOwner: String? = null
    private val listeners = ArrayList<() -> Unit>()

    private fun load(c: Context): MutableList<YtApi.Video> {
        list?.let { return it }
        val out = ArrayList<YtApi.Video>()
        runCatching {
            val arr = JSONArray(c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("songs", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out += YtApi.Video(o.getString("id"), o.optString("t"), o.optString("c").ifEmpty { null }, o.optString("th").ifEmpty { null })
            }
        }
        list = out
        return out
    }

    private fun save(c: Context) {
        val arr = JSONArray()
        load(c).forEach { arr.put(JSONObject().put("id", it.id).put("t", it.title).put("c", it.channel ?: "").put("th", it.thumbnail ?: "")) }
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("songs", arr.toString()).apply()
    }

    /** 최근에 넣은 곡이 먼저 */
    fun songs(c: Context): List<YtApi.Video> = load(c.applicationContext).toList()

    fun isLiked(c: Context, id: String?): Boolean {
        if (id == null) return false
        sync(c)
        return ytIds.contains(id) || load(c.applicationContext).any { it.id == id }
    }

    fun addListener(l: () -> Unit) {
        listeners += l
    }
    fun removeListener(l: () -> Unit) {
        listeners -= l
    }
    private fun changed() = listeners.toList().forEach { runCatching { it() } }

    /** + / ✓ 누름. 바뀐 뒤 상태(좋아요면 true)를 돌려줌 */
    fun toggle(a: Activity, v: YtApi.Video): Boolean {
        val app = a.applicationContext
        val l = load(app)
        val want = !isLiked(app, v.id)
        if (want) {
            l.removeAll { it.id == v.id }
            l.add(0, v)
        } else {
            l.removeAll { it.id == v.id }
            ytIds.remove(v.id)
        }
        save(app)
        changed()
        Toast.makeText(a, if (want) "좋아요 표시한 곡에 추가했어요" else "좋아요 표시한 곡에서 뺐어요", Toast.LENGTH_SHORT).show()
        if (YtAccount.isLoggedIn(app)) {
            Thread {
                runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("x")).rate(v.id, if (want) "like" else "none") }
                if (want) synchronized(ytIds) { ytIds.add(v.id) }
                pushToAccount(app, v.id, want)
            }.start()
        }
        return want
    }

    private fun currentVideo(): YtApi.Video? {
        val it = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull?.playQueue?.item ?: return null
        val vid = YtApi.videoIdFromUrl(it.url) ?: return null
        return YtApi.Video(vid, it.title, it.uploader, it.thumbnails.lastOrNull()?.url)
    }

    /** 알림에서: 지금 곡이 좋아요 표시한 곡인지 */
    fun isCurrentLiked(c: Context) = isLiked(c, currentVideo()?.id)

    /** 알림의 + 버튼: 지금 곡을 넣거나 뺌 */
    fun toggleCurrent(c: Context) {
        val v = currentVideo() ?: return
        val app = c.applicationContext
        val l = load(app)
        val want = !isLiked(app, v.id)
        if (want) {
            l.removeAll { it.id == v.id }
            l.add(0, v)
        } else {
            l.removeAll { it.id == v.id }
            ytIds.remove(v.id)
        }
        save(app)
        main.post { changed() }
        Toast.makeText(app, if (want) "좋아요 표시한 곡에 추가했어요" else "좋아요 표시한 곡에서 뺐어요", Toast.LENGTH_SHORT).show()
        if (YtAccount.isLoggedIn(app)) {
            Thread {
                runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("x")).rate(v.id, if (want) "like" else "none") }
                pushToAccount(app, v.id, want)
            }.start()
        }
    }

    // ---- 기기 사이 연동: 유튜브 계정의 비공개 재생목록 '좋아요 표시한 곡 (귤튜브)' 에도 저장 ----
    private const val PL_TITLE = "좋아요 표시한 곡 (귤튜브)"
    private var plId: String? = null

    @Synchronized
    private fun playlistId(api: YtApi, owner: String): String {
        if (playlistOwner != owner) {
            playlistOwner = owner
            plId = null
        }
        return plId ?: (
            api.playlists().firstOrNull { it.title == PL_TITLE }?.id
                ?: api.createPlaylist(PL_TITLE, "private")
            ).also { plId = it }
    }

    /** 백그라운드에서: 계정 재생목록에 넣거나 뺌 */
    private fun pushToAccount(app: Context, id: String, add: Boolean) {
        if (YtAccount.noChannel(app)) return // 채널 없음: 기기 목록만으로 충분
        runCatching {
            val owner = YtAccount.channelId(app) ?: YtAccount.channelTitle(app) ?: return
            val api = YtApi(YtAccount.tokenBlocking(app) ?: return)
            val pl = playlistId(api, owner)
            val item = api.playlistItemId(pl, id)
            if (add && item == null) api.addToPlaylist(pl, id)
            if (!add && item != null) api.removePlaylistItem(item)
        }
    }

    /** 유튜브 좋아요 목록을 30분에 한 번 읽어 ✓ 표시에 씀 */
    fun sync(c: Context, force: Boolean = false) {
        val app = c.applicationContext
        if (!YtAccount.isLoggedIn(app)) return
        val owner = YtAccount.channelId(app) ?: YtAccount.channelTitle(app) ?: return
        val now = System.currentTimeMillis()
        if (syncingFor == owner || (!force && owner == syncedFor && now - syncedAt < 30 * 60_000)) return
        syncingFor = owner
        syncedFor = owner
        syncedAt = now
        Thread {
            val ids = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("x")).likedVideos().map { it.id } }.getOrNull()
            if (ids != null) {
                synchronized(ytIds) {
                    ytIds.clear()
                    ytIds.addAll(ids)
                }
            }
            // 계정 재생목록과 맞추기 (다른 기기에서 넣은 곡도 보이게). 처음 한 번은 이 기기 곡을 올림
            val remote = if (YtAccount.noChannel(app)) null else runCatching {
                val api = YtApi(YtAccount.tokenBlocking(app) ?: error("x"))
                val pl = playlistId(api, owner)
                val prefs = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                var list = api.playlistVideos(pl)
                val uploadedKey = "uploaded_$owner"
                val oldOwner = prefs.getString("owner", null)
                if (!prefs.getBoolean(uploadedKey, false) && (oldOwner == null || oldOwner == owner)) {
                    val have = list.map { it.id }.toSet()
                    load(app).reversed().filter { it.id !in have }.forEach { runCatching { api.addToPlaylist(pl, it.id) } }
                    prefs.edit().putBoolean(uploadedKey, true).putString("owner", owner).apply()
                    list = api.playlistVideos(pl)
                }
                list.reversed() // 최근에 넣은 곡이 먼저
            }.getOrNull()
            main.post {
                if (syncingFor == owner) syncingFor = null
                val activeOwner = YtAccount.channelId(app) ?: YtAccount.channelTitle(app)
                if (remote != null && activeOwner == owner) {
                    val l = load(app)
                    l.clear()
                    l.addAll(remote)
                    save(app)
                    changed()
                }
            }
        }.start()
    }
}
