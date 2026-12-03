package org.schabi.newpipe.ytaccount

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** YouTube Data API v3 (로그인 토큰 사용). 모든 함수는 백그라운드 스레드에서 호출. */
class YtApi(private val token: String) {

    data class Sub(val channelId: String, val title: String, val description: String?, val thumbnail: String?)
    data class Playlist(val id: String, val title: String, val count: Int, val thumbnail: String?)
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
        val b = Request.Builder()
            .url("$BASE/$path")
            .header("Authorization", "Bearer $token")
        when (method) {
            "POST" -> b.post((body ?: "{}").toRequestBody("application/json".toMediaType()))
            "DELETE" -> b.delete()
            else -> b.get()
        }
        http.newCall(b.build()).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                val msg = runCatching {
                    JSONObject(text).getJSONObject("error").getString("message")
                }.getOrDefault(text.take(200))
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

    fun myChannel(): Pair<String, String?> {
        val items = call("GET", "channels?part=snippet&mine=true").optJSONArray("items")
        val s = items?.optJSONObject(0)?.getJSONObject("snippet")
        val title = s?.optString("title")?.ifEmpty { null } ?: "(채널 없음)"
        lastChannelId = items?.optJSONObject(0)?.optString("id")?.ifEmpty { null }
        return title to s?.let { thumb(it) }
    }

    fun subscriptions(): List<Sub> {
        val out = ArrayList<Sub>()
        paged("subscriptions?part=snippet&mine=true&order=alphabetical", 5000) { it ->
            val s = it.getJSONObject("snippet")
            val id = s.optJSONObject("resourceId")?.optString("channelId").orEmpty()
            if (id.isNotEmpty()) {
                out += Sub(id, s.optString("title"), s.optString("description"), thumb(s))
            }
        }
        return out
    }

    fun playlists(): List<Playlist> {
        val out = ArrayList<Playlist>()
        paged("playlists?part=snippet,contentDetails&mine=true", 1000) {
            val s = it.getJSONObject("snippet")
            val count = it.optJSONObject("contentDetails")?.optInt("itemCount") ?: 0
            out += Playlist(it.getString("id"), s.optString("title"), count, thumb(s))
        }
        return out
    }

    fun playlistVideos(playlistId: String): List<Video> {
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

    fun likedVideos(): List<Video> {
        val out = ArrayList<Video>()
        paged("videos?part=snippet&myRating=like", 1000) {
            val s = it.getJSONObject("snippet")
            out += Video(it.getString("id"), s.optString("title"), s.optString("channelTitle"), thumb(s))
        }
        return out
    }

    fun subscribe(channelId: String) {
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
            ) throw e
        }
    }

    /** 영상에 새 댓글. */
    fun postComment(videoId: String, text: String) {
        val body = JSONObject().put(
            "snippet", JSONObject().put("videoId", videoId).put(
                "topLevelComment", JSONObject().put("snippet", JSONObject().put("textOriginal", text))
            )
        )
        call("POST", "commentThreads?part=snippet", body.toString())
    }

    /** 댓글에 답글. */
    fun reply(parentId: String, text: String) {
        val body = JSONObject().put("snippet", JSONObject().put("parentId", parentId).put("textOriginal", text))
        call("POST", "comments?part=snippet", body.toString())
    }

    /** 이 영상에 내가 누른 것: "like" / "dislike" / "none". */
    fun getRating(videoId: String): String =
        call("GET", "videos/getRating?id=" + enc(videoId)).optJSONArray("items")
            ?.optJSONObject(0)?.optString("rating") ?: "none"

    /** 좋아요 누르기(like) / 취소(none). */
    fun rate(videoId: String, rating: String) {
        call("POST", "videos/rate?id=" + enc(videoId) + "&rating=" + enc(rating), "")
    }

    fun unsubscribe(channelId: String) {
        val items = call("GET", "subscriptions?part=id&mine=true&forChannelId=" + enc(channelId))
            .optJSONArray("items") ?: return
        for (i in 0 until items.length()) {
            call("DELETE", "subscriptions?id=" + enc(items.getJSONObject(i).getString("id")))
        }
    }

    companion object {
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

        fun channelIdFromUrl(url: String?): String? =
            url?.let { CHANNEL_ID.find(it)?.groupValues?.get(1) }

        /** watch?v=ID · shorts/ID · youtu.be/ID 에서 영상 ID. */
        fun videoIdFromUrl(url: String?): String? =
            url?.let { Regex("(?:v=|/shorts/|youtu\\.be/)([\\w-]{11})").find(it)?.groupValues?.get(1) }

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
