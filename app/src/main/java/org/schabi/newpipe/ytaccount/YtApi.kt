package org.schabi.newpipe.ytaccount

import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

/** YouTube Data API v3 (로그인 토큰 사용). 모든 함수는 백그라운드 스레드에서 호출. */
class YtApi(private var token: String) {

    data class Sub(val channelId: String, val title: String, val description: String?, val thumbnail: String?)
    data class Playlist(val id: String, val title: String, val count: Int, val thumbnail: String?, val privacy: String = "", val description: String = "")
    data class Video(val id: String, val title: String, val channel: String?, val thumbnail: String?) {
        val url get() = "https://www.youtube.com/watch?v=$id"

        fun toStreamInfoItem(): StreamInfoItem {
            val item = StreamInfoItem(YtAccount.youtubeServiceId, url, title, StreamType.VIDEO_STREAM)
            item.uploaderName = channel
            if (thumbnail != null) {
                item.thumbnails = listOf(
                    Image(thumbnail, Image.HEIGHT_UNKNOWN, Image.WIDTH_UNKNOWN, Image.ResolutionLevel.UNKNOWN)
                )
            }
            return item
        }
    }

    private fun call(method: String, path: String, body: String? = null): JSONObject {
        return try {
            callOnce(method, path, body)
        } catch (e: Unauthorized) {
            // 토큰이 무효(다른 기기에서 로그아웃·채널 바꾸기, 만료 직전 등) → 한 번 새로 받아 다시 시도
            val fresh = runCatching { YtAccount.refreshTokenBlocking() }.getOrNull()
            if (fresh == null || fresh == token) {
                throw IOException("로그인이 풀렸어요. 보관함 → 계정에서 다시 로그인해 주세요.")
            }
            token = fresh
            callOnce(method, path, body)
        }
    }

    private class Unauthorized(msg: String) : IOException(msg)

    /** 로그인한 구글 계정에 유튜브 채널이 없음 (브랜드 계정 채널 대신 개인 계정을 고른 경우 등) */
    class NoChannel(msg: String = NO_CHANNEL_MSG) : IOException(msg)

    /** 채널이 없으면 [fallback] (재생목록·좋아요는 이 기기에 저장 — [DeviceLists]) */
    private inline fun <T> orDevice(fallback: () -> T, block: () -> T): T = try {
        block()
    } catch (e: NoChannel) {
        fallback()
    }

    /** 기기 목록에 넣을 영상 정보 (공개 정보라 채널 없이도 됨) */
    private fun videoMeta(videoId: String): Video? = runCatching {
        val it = call("GET", "videos?part=snippet&id=" + enc(videoId)).optJSONArray("items")?.optJSONObject(0) ?: return null
        val s = it.getJSONObject("snippet")
        Video(videoId, s.optString("title"), s.optString("channelTitle").ifEmpty { null }, thumb(s))
    }.getOrNull()

    private fun callOnce(method: String, path: String, body: String? = null): JSONObject {
        val b = Request.Builder()
            .url("$BASE/$path")
            .header("Authorization", "Bearer $token")
        when (method) {
            "POST" -> b.post((body ?: "{}").toRequestBody("application/json".toMediaType()))
            "DELETE" -> b.delete()
            "PUT" -> b.put((body ?: "{}").toRequestBody("application/json".toMediaType()))
            else -> b.get()
        }
        http.newCall(b.build()).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                val err = runCatching { JSONObject(text).getJSONObject("error") }.getOrNull()
                val msg = err?.optString("message")?.ifEmpty { null } ?: text.take(200)
                val reason = err?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
                // 채널 없는 계정: 401 youtubeSignupRequired 로도 옴 → 로그인 풀림으로 보지 않게 401 보다 먼저
                if (reason in NO_CHANNEL_REASONS || (res.code == 404 && msg.contains("channel not found", true))) throw NoChannel()
                if (res.code == 401) throw Unauthorized("HTTP 401: $msg")
                throw IOException("HTTP ${res.code}: $msg")
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    /** pageToken 을 따라가며 items 를 모은다. */
    private fun paged(path: String, limit: Int, each: (JSONObject) -> Unit) {
        var pageToken: String? = null
        var n = 0
        do {
            val sep = if (path.contains('?')) '&' else '?'
            val p = path + sep + "maxResults=50" + (pageToken?.let { "&pageToken=" + enc(it) } ?: "")
            val json = call("GET", p)
            val items = json.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    each(items.getJSONObject(i))
                    if (++n >= limit) return
                }
            }
            pageToken = json.optString("nextPageToken").ifEmpty { null }
        } while (pageToken != null)
    }

    /** 로그인한 채널의 (이름, 프로필 사진). */

    /** myChannel() 이 마지막으로 본 내 채널 ID */
    var lastChannelId: String? = null
    var lastChannelCountry: String? = null

    fun myChannel(): Pair<String, String?> {
        val items = call("GET", "channels?part=snippet&mine=true").optJSONArray("items")
        val s = items?.optJSONObject(0)?.getJSONObject("snippet")
        val title = s?.optString("title")?.ifEmpty { null } ?: NO_CHANNEL_TITLE
        lastChannelId = items?.optJSONObject(0)?.optString("id")?.ifEmpty { null }
        lastChannelCountry = s?.optString("country")?.ifEmpty { null }
        return title to s?.let { thumb(it) }
    }

    fun subscriptions(): List<Sub> = orDevice({ emptyList() }) {
        val out = ArrayList<Sub>()
        paged("subscriptions?part=snippet&mine=true&order=alphabetical", 5000) { it ->
            val s = it.getJSONObject("snippet")
            val id = s.optJSONObject("resourceId")?.optString("channelId").orEmpty()
            if (id.isNotEmpty()) {
                out += Sub(id, s.optString("title"), s.optString("description"), thumb(s))
            }
        }
        out
    }

    /** 유튜브 재생목록 + 이 기기 재생목록 (채널 없는 계정은 기기 것만) */
    fun playlists(): List<Playlist> {
        val out = ArrayList<Playlist>(DeviceLists.playlists())
        orDevice({ Unit }) {
            paged("playlists?part=snippet,contentDetails,status&mine=true", 1000) {
                val s = it.getJSONObject("snippet")
                val count = it.optJSONObject("contentDetails")?.optInt("itemCount") ?: 0
                val privacy = it.optJSONObject("status")?.optString("privacyStatus").orEmpty()
                out += Playlist(it.getString("id"), s.optString("title"), count, thumb(s), privacy, s.optString("description"))
            }
        }
        return out
    }

    /** 이 재생목록에 이 영상이 들어 있으면 그 항목 ID (빼기용), 없으면 null. */
    fun playlistItemId(playlistId: String, videoId: String): String? {
        if (DeviceLists.isDevice(playlistId)) return DeviceLists.itemId(playlistId, videoId)
        return call("GET", "playlistItems?part=id&maxResults=1&playlistId=" + enc(playlistId) + "&videoId=" + enc(videoId))
            .optJSONArray("items")?.optJSONObject(0)?.optString("id")?.ifEmpty { null }
    }

    fun addToPlaylist(playlistId: String, videoId: String) {
        if (DeviceLists.isDevice(playlistId)) {
            DeviceLists.add(playlistId, videoMeta(videoId) ?: Video(videoId, "", null, null))
            return
        }
        val body = JSONObject().put("snippet", JSONObject().put("playlistId", playlistId).put("resourceId", JSONObject().put("kind", "youtube#video").put("videoId", videoId)))
        call("POST", "playlistItems?part=snippet", body.toString())
    }

    fun removePlaylistItem(itemId: String) {
        if (DeviceLists.isDevice(itemId)) {
            DeviceLists.removeItem(itemId)
            return
        }
        call("DELETE", "playlistItems?id=" + enc(itemId))
    }

    /** 새 재생목록 → ID. privacy = public / unlisted / private. 채널이 없으면 이 기기에 만듦 */
    fun createPlaylist(title: String, privacy: String, description: String = ""): String = orDevice({ DeviceLists.create(title, privacy, description) }) {
        val body = JSONObject()
            .put("snippet", JSONObject().put("title", title).put("description", description))
            .put("status", JSONObject().put("privacyStatus", privacy))
        call("POST", "playlists?part=snippet,status", body.toString()).getString("id")
    }

    fun updatePlaylist(id: String, title: String, description: String, privacy: String) {
        if (DeviceLists.isDevice(id)) {
            DeviceLists.update(id, title, description, privacy)
            return
        }
        val body = JSONObject().put("id", id)
            .put("snippet", JSONObject().put("title", title).put("description", description))
            .put("status", JSONObject().put("privacyStatus", privacy))
        call("PUT", "playlists?part=snippet,status", body.toString())
    }

    fun deletePlaylist(id: String) {
        if (DeviceLists.isDevice(id)) {
            DeviceLists.delete(id)
            return
        }
        call("DELETE", "playlists?id=" + enc(id))
    }

    /** 채널 자세한 정보 (정보 탭용). */
    data class ChannelAbout(
        val handle: String?,
        val description: String?,
        val subscribers: Long,
        val hiddenSubs: Boolean,
        val videos: Long,
        val views: Long,
        val joined: String?,
        val country: String?
    )

    /** 채널 이름·사진을 한 번에 (50개씩). id → (이름, 사진) */
    fun channelNames(ids: List<String>): Map<String, Pair<String, String?>> {
        val out = HashMap<String, Pair<String, String?>>()
        ids.distinct().chunked(50).forEach { part ->
            val items = call("GET", "channels?part=snippet&maxResults=50&id=" + enc(part.joinToString(","))).optJSONArray("items") ?: return@forEach
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                val s = it.optJSONObject("snippet") ?: continue
                val name = s.optString("title")
                if (name.isNotBlank()) out[it.optString("id")] = name to thumb(s)
            }
        }
        return out
    }

    fun channelAbout(channelId: String): ChannelAbout? {
        val it = call("GET", "channels?part=snippet,statistics&id=" + enc(channelId))
            .optJSONArray("items")?.optJSONObject(0) ?: return null
        val s = it.optJSONObject("snippet")
        val st = it.optJSONObject("statistics")
        return ChannelAbout(
            s?.optString("customUrl")?.ifEmpty { null },
            s?.optString("description")?.ifEmpty { null },
            st?.optString("subscriberCount")?.toLongOrNull() ?: -1,
            st?.optBoolean("hiddenSubscriberCount") ?: false,
            st?.optString("videoCount")?.toLongOrNull() ?: -1,
            st?.optString("viewCount")?.toLongOrNull() ?: -1,
            s?.optString("publishedAt")?.take(10)?.ifEmpty { null },
            s?.optString("country")?.ifEmpty { null }
        )
    }

    fun playlistVideos(playlistId: String): List<Video> {
        if (DeviceLists.isDevice(playlistId)) return DeviceLists.videos(playlistId)
        val out = ArrayList<Video>()
        paged("playlistItems?part=snippet&playlistId=" + enc(playlistId), 1000) {
            val s = it.getJSONObject("snippet")
            val vid = s.optJSONObject("resourceId")?.optString("videoId").orEmpty()
            val t = thumb(s)
            // 삭제·비공개 영상은 썸네일이 없다
            if (vid.isNotEmpty() && t != null) {
                out += Video(vid, s.optString("title"), s.optString("videoOwnerChannelTitle").ifEmpty { null }, t)
            }
        }
        return out
    }

    /** 재생목록 앞 n개만 (빠름) */
    fun playlistFirst(playlistId: String, n: Int): List<Video> {
        if (DeviceLists.isDevice(playlistId)) return DeviceLists.videos(playlistId, n)
        val out = ArrayList<Video>()
        paged("playlistItems?part=snippet&playlistId=" + enc(playlistId), n) {
            val s = it.getJSONObject("snippet")
            val vid = s.optJSONObject("resourceId")?.optString("videoId").orEmpty()
            val t = thumb(s)
            if (vid.isNotEmpty() && t != null) out += Video(vid, s.optString("title"), s.optString("videoOwnerChannelTitle").ifEmpty { null }, t)
        }
        return out
    }

    /** 이 중 유튜브가 '음악'(카테고리 10)으로 분류한 영상 id */
    /**
     * 음악 분류(10)인 영상. songsOnly = 노래 한 곡 길이만 (믹스 시작 곡용):
     * 쇼츠(75초 미만)·모음 영상(20분 이상)은 뺌 — 음악 분류 쇼츠가 '믹스'로 떴음.
     */
    fun musicVideoIds(ids: List<String>, songsOnly: Boolean = false): Set<String> {
        val out = HashSet<String>()
        val part = if (songsOnly) "snippet,contentDetails" else "snippet"
        val fields = if (songsOnly) "items(id,snippet/categoryId,snippet/title,contentDetails/duration,contentDetails/regionRestriction)" else "items(id,snippet/categoryId)"
        // 이 나라에서 못 듣는 곡(지역 제한)은 믹스 시작 곡이 되면 안 됨 ('Zoo 믹스'가 떴는데 그 곡은 재생이 안 됐음)
        val region = java.util.Locale.getDefault().country.uppercase().ifEmpty { null }
        ids.distinct().chunked(50).forEach { chunk ->
            val json = call("GET", "videos?part=$part&fields=$fields&id=" + enc(chunk.joinToString(",")))
            val items = json.optJSONArray("items") ?: return@forEach
            for (i in 0 until items.length()) {
                val o = items.getJSONObject(i)
                if (o.optJSONObject("snippet")?.optString("categoryId") != "10") continue
                if (songsOnly) {
                    val sec = isoSeconds(o.optJSONObject("contentDetails")?.optString("duration"))
                    if (sec in 0 until 75 || sec >= 20 * 60) continue
                    if (o.optJSONObject("snippet")?.optString("title")?.contains("#shorts", true) == true) continue
                    val rr = o.optJSONObject("contentDetails")?.optJSONObject("regionRestriction")
                    if (region != null && rr != null) {
                        val blocked = rr.optJSONArray("blocked")
                        val allowed = rr.optJSONArray("allowed")
                        if (blocked != null && (0 until blocked.length()).any { blocked.optString(it) == region }) continue
                        if (allowed != null && (0 until allowed.length()).none { allowed.optString(it) == region }) continue
                    }
                }
                out += o.getString("id")
            }
        }
        return out
    }

    /** "PT3M21S" → 201 (모르면 -1) */
    private fun isoSeconds(d: String?): Int {
        val m = Regex("""^P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$""").find(d ?: return -1) ?: return -1
        val (dd, h, mi, se) = m.destructured
        return (dd.toIntOrNull() ?: 0) * 86400 + (h.toIntOrNull() ?: 0) * 3600 + (mi.toIntOrNull() ?: 0) * 60 + (se.toIntOrNull() ?: 0)
    }

    /** 좋아요 표시한 영상 (이 기기에 저장한 것 + 유튜브) */
    fun likedVideos(limit: Int = 1000): List<Video> {
        val out = ArrayList<Video>(DeviceLists.liked(limit))
        orDevice({ Unit }) {
            paged("videos?part=snippet&myRating=like", limit) {
                val s = it.getJSONObject("snippet")
                out += Video(it.getString("id"), s.optString("title"), s.optString("channelTitle"), thumb(s))
            }
        }
        return out.distinctBy { it.id }.take(limit)
    }

    /** 채널이 없으면 유튜브 쪽은 건너뜀 (귤튜브 구독 목록에는 그대로 들어감) */
    fun subscribe(channelId: String) = orDevice({ Unit }) {
        val body = JSONObject().put(
            "snippet",
            JSONObject().put(
                "resourceId",
                JSONObject().put("kind", "youtube#channel").put("channelId", channelId)
            )
        )
        try {
            call("POST", "subscriptions?part=snippet", body.toString())
        } catch (e: IOException) {
            // 이미 구독 중이면 무시
            if (e.message?.contains("subscriptionDuplicate", true) != true &&
                e.message?.contains("already", true) != true
            ) {
                throw e
            }
        }
        Unit
    }

    /** 영상에 새 댓글. */
    fun postComment(videoId: String, text: String): String {
        val body = JSONObject().put(
            "snippet",
            JSONObject().put("videoId", videoId).put(
                "topLevelComment",
                JSONObject().put("snippet", JSONObject().put("textOriginal", text))
            )
        )
        val r = noChannelComment { call("POST", "commentThreads?part=snippet", body.toString()) }
        return r.optJSONObject("snippet")?.optJSONObject("topLevelComment")?.optString("id")?.ifEmpty { null } ?: r.optString("id")
    }

    /** 댓글에 답글. → 새 답글 ID */
    fun reply(parentId: String, text: String): String {
        val body = JSONObject().put("snippet", JSONObject().put("parentId", parentId).put("textOriginal", text))
        return noChannelComment { call("POST", "comments?part=snippet", body.toString()) }.optString("id")
    }

    private inline fun <T> noChannelComment(block: () -> T): T = try {
        block()
    } catch (e: NoChannel) {
        throw NoChannel(NO_CHANNEL_COMMENT_MSG)
    }

    /** 내 댓글 고치기 */
    fun updateComment(id: String, text: String) {
        val body = JSONObject().put("id", id).put("snippet", JSONObject().put("textOriginal", text))
        call("PUT", "comments?part=snippet", body.toString())
    }

    /** 내 댓글 지우기 */
    fun deleteComment(id: String) {
        call("DELETE", "comments?id=" + enc(id))
    }

    /** 이 영상에 내가 누른 것: "like" / "dislike" / "none". */
    fun getRating(videoId: String): String {
        if (DeviceLists.isLiked(videoId)) return "like"
        return orDevice({ "none" }) {
            call("GET", "videos/getRating?id=" + enc(videoId)).optJSONArray("items")
                ?.optJSONObject(0)?.optString("rating") ?: "none"
        }
    }

    /** 좋아요 누르기(like) / 취소(none). */
    /** 좋아요 누르기(like) / 취소(none). 채널이 없으면 이 기기에 저장 */
    fun rate(videoId: String, rating: String) {
        if (rating != "like" && DeviceLists.isLiked(videoId)) DeviceLists.setLiked(videoId, false) { null }
        orDevice({ if (rating == "like") DeviceLists.setLiked(videoId, true) { videoMeta(videoId) } }) {
            call("POST", "videos/rate?id=" + enc(videoId) + "&rating=" + enc(rating), "")
            Unit
        }
    }

    fun unsubscribe(channelId: String) = orDevice({ Unit }) {
        val items = call("GET", "subscriptions?part=id&mine=true&forChannelId=" + enc(channelId))
            .optJSONArray("items")
        if (items != null) {
            for (i in 0 until items.length()) {
                call("DELETE", "subscriptions?id=" + enc(items.getJSONObject(i).getString("id")))
            }
        }
    }

    companion object {
        const val NO_CHANNEL_MSG = "이 구글 계정에는 유튜브 채널이 없어요. 재생목록·좋아요는 이 기기에 저장돼요."
        const val NO_CHANNEL_COMMENT_MSG = "댓글은 유튜브 채널이 있는 계정만 쓸 수 있어요. 유튜브 앱에서 채널을 만들면 쓸 수 있어요."
        /** myChannel() 이 채널이 없을 때 주는 이름 */
        const val NO_CHANNEL_TITLE = "(채널 없음)"
        private val NO_CHANNEL_REASONS = setOf("youtubeSignupRequired", "channelNotFound", "subscriberNotFound")

        private const val BASE = "https://www.googleapis.com/youtube/v3"
        private val http = OkHttpClient.Builder()
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        private val CHANNEL_ID = Regex("/channel/(UC[\\w-]{10,})")

        fun channelUrl(id: String) = "https://www.youtube.com/channel/$id"

        /** 토큰의 허락을 구글에서 지운다 → 다음 로그인 때 계정·채널 선택 화면이 다시 나온다. */
        fun revoke(token: String) {
            val req = Request.Builder()
                .url("https://oauth2.googleapis.com/revoke")
                .post(okhttp3.FormBody.Builder().add("token", token).build())
                .build()
            http.newCall(req).execute().close()
        }

        fun channelIdFromUrl(url: String?): String? = url?.let { CHANNEL_ID.find(it)?.groupValues?.get(1) }

        /** watch?v=ID · shorts/ID · youtu.be/ID 에서 영상 ID. */
        fun videoIdFromUrl(url: String?): String? = url?.let { Regex("(?:v=|/shorts/|youtu\\.be/)([\\w-]{11})").find(it)?.groupValues?.get(1) }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        private fun thumb(snippet: JSONObject): String? {
            val t = snippet.optJSONObject("thumbnails") ?: return null
            for (k in listOf("medium", "high", "default")) {
                t.optJSONObject(k)?.optString("url")?.ifEmpty { null }?.let { return it }
            }
            return null
        }
    }
}
