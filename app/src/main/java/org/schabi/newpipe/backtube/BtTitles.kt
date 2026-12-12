package org.schabi.newpipe.backtube

import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListInfo
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브: 영상 제목을 원래(내 언어) 제목으로.
 *  - 목록에서 본 제목을 기억해 두었다가 영상 화면에서도 같은 제목으로
 *  - 추출기는 숫자·날짜를 읽으려고 유튜브에 늘 영어로 물어봐서, 채널 주인이 영어 번역 제목을 달아 둔 영상은
 *    채널·검색 목록에 영어 제목이 떴음 → 같은 목록을 내 언어로 한 번 더 받아 제목만 바꿔 끼움
 */
object BtTitles {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun put(url: String, title: String) { YtApi.videoIdFromUrl(url)?.let { map[it] = title } }

    @JvmStatic
    fun display(url: String?, fallback: String?): String? = YtApi.videoIdFromUrl(url)?.let { map[it] } ?: fallback

    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    private val tabParams = mapOf(
        "videos" to "EgZ2aWRlb3PyBgQKAjoA",
        "shorts" to "EgZzaG9ydHPyBgUKA5oBAA==",
        "livestreams" to "EgdzdHJlYW1z8gYECgJ6AA=="
    )

    private fun lang(): String = Locale.getDefault().language.ifEmpty { "ko" }

    /** 내 언어가 영어면 할 일 없음 */
    private fun needed() = lang() != "en"

    private fun post(ep: String, body: JSONObject): JSONObject? {
        body.put(
            "context",
            JSONObject().put(
                "client",
                JSONObject().put("clientName", "WEB").put("clientVersion", "2.20261210.10.00")
                    .put("hl", lang()).put("gl", Locale.getDefault().country.ifEmpty { "KR" })
            )
        )
        val req = Request.Builder().url("https://www.youtube.com/youtubei/v1/$ep?prettyPrint=false")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return runCatching {
            http.newCall(req).execute().use { if (it.isSuccessful) JSONObject(it.body.string()) else null }
        }.getOrNull()
    }

    private val vidRx = Regex(""""videoId":"([\w-]{11})"""")

    /** 응답 안의 모든 영상 → (영상 id, 제목) */
    private fun collect(o: Any?, out: MutableMap<String, String>) {
        when (o) {
            is JSONObject -> {
                o.optJSONObject("lockupViewModel")?.let { l ->
                    val id = l.optString("contentId")
                    val t = l.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                        ?.optJSONObject("title")?.optString("content")
                    if (id.length == 11 && !t.isNullOrBlank()) out[id] = t
                }
                for (k in listOf("videoRenderer", "gridVideoRenderer", "compactVideoRenderer", "playlistVideoRenderer")) {
                    o.optJSONObject(k)?.let { v ->
                        val id = v.optString("videoId")
                        val title = v.optJSONObject("title")
                        val t = title?.optString("simpleText")?.takeIf { it.isNotBlank() }
                            ?: title?.optJSONArray("runs")?.let { r ->
                                (0 until r.length()).joinToString("") { r.optJSONObject(it)?.optString("text").orEmpty() }
                            }
                        if (id.length == 11 && !t.isNullOrBlank()) out[id] = t
                    }
                }
                o.optJSONObject("shortsLockupViewModel")?.let { s ->
                    val id = vidRx.find(s.toString())?.groupValues?.get(1)
                    val t = s.optJSONObject("overlayMetadata")?.optJSONObject("primaryText")?.optString("content")
                    if (id != null && !t.isNullOrBlank()) out[id] = t
                }
                o.keys().forEach { collect(o.opt(it), out) }
            }
            is JSONArray -> for (i in 0 until o.length()) collect(o.opt(i), out)
        }
    }

    /** 제목을 바꾼 새 목록 (바뀐 게 없으면 null) */
    private fun apply(items: List<InfoItem>, titles: Map<String, String>): List<InfoItem>? {
        if (titles.isEmpty()) return null
        var changed = 0
        val out = items.map { o ->
            if (o !is StreamInfoItem || o.javaClass != StreamInfoItem::class.java) return@map o
            val id = YtApi.videoIdFromUrl(o.url) ?: return@map o
            val t = titles[id]
            if (t == null || t == o.name) return@map o
            map[id] = t
            changed++
            renamed(o, t)
        }
        android.util.Log.d("BtTitles", "renamed $changed / ${items.size}")
        return if (changed > 0) out else null
    }

    /** 제목만 바꾼 사본 (제목 칸은 바꿀 수 없게 돼 있음) */
    private fun renamed(o: StreamInfoItem, name: String) = StreamInfoItem(o.serviceId, o.url, name, o.streamType).also {
        it.thumbnails = o.thumbnails
        it.uploaderName = o.uploaderName
        it.uploaderUrl = o.uploaderUrl
        it.uploaderAvatars = o.uploaderAvatars
        it.isUploaderVerified = o.isUploaderVerified
        it.viewCount = o.viewCount
        it.duration = o.duration
        it.shortDescription = o.shortDescription
        it.textualUploadDate = o.textualUploadDate
        it.uploadDate = o.uploadDate
        it.isShortFormContent = o.isShortFormContent
        it.contentAvailability = o.contentAvailability
    }

    /** 영상의 '이어지는 영상' 원래 제목들 (영상 id → 제목). 홈 '기본' 목록용 — 못 받으면 빈 표 */
    fun relatedTitles(url: String): Map<String, String> = runCatching {
        if (!needed()) return emptyMap()
        val id = YtApi.videoIdFromUrl(url) ?: return emptyMap()
        val r = post("next", JSONObject().put("videoId", id)) ?: return emptyMap()
        HashMap<String, String>().also { collect(find(r, "secondaryResults") ?: r, it) }
    }.getOrDefault(emptyMap())

    /** 재생목록 영상들 원래 제목 (홈 '음악' 차트용) */
    fun playlistTitles(listId: String): Map<String, String> = runCatching {
        if (!needed()) return emptyMap()
        val r = post("browse", JSONObject().put("browseId", "VL$listId")) ?: return emptyMap()
        HashMap<String, String>().also { collect(r, it) }
    }.getOrDefault(emptyMap())

    /** 제목 표대로 바꾼 목록 (바뀐 게 없으면 그대로) */
    fun rename(items: List<InfoItem>, titles: Map<String, String>): List<InfoItem> = apply(items, titles) ?: items

    /** 채널 탭(동영상·쇼츠·실시간) 첫 화면 */
    @JvmStatic
    fun fixChannelTab(url: String?, filters: List<String>?, info: ListInfo<InfoItem>) {
        runCatching { fixChannelTab0(url, filters, info) }.onFailure { android.util.Log.w("BtTitles", "fixChannelTab", it) }
    }

    private fun fixChannelTab0(url: String?, filters: List<String>?, info: ListInfo<InfoItem>) {
        val items = info.relatedItems
        android.util.Log.d("BtTitles", "tab $url $filters ${items.size} ${lang()}")
        if (!needed() || items.none { it is StreamInfoItem }) return
        // 동영상 탭 주소는 '@아이디' 꼴일 때가 많음 → 목록 영상의 채널 주소에서 채널 id
        val rx = Regex("""UC[\w-]{22}""")
        val cid = (sequenceOf(url) + items.asSequence().filterIsInstance<StreamInfoItem>().map { it.uploaderUrl })
            .mapNotNull { rx.find(it ?: "")?.value }.firstOrNull() ?: return
        val params = tabParams[filters?.firstOrNull() ?: "videos"] ?: return
        val r = post("browse", JSONObject().put("browseId", cid).put("params", params)) ?: return
        val m = HashMap<String, String>()
        collect(r, m)
        android.util.Log.d("BtTitles", "tab titles ${m.size}")
        apply(items, m)?.let { info.relatedItems = it }
    }

    /** 검색 결과 첫 화면 */
    @JvmStatic
    fun fixSearch(query: String?, filters: List<String>?, info: ListInfo<InfoItem>) {
        runCatching { fixSearch0(query, filters, info) }.onFailure { android.util.Log.w("BtTitles", "fixSearch", it) }
    }

    private fun fixSearch0(query: String?, filters: List<String>?, info: ListInfo<InfoItem>) {
        val items = info.relatedItems
        if (!needed() || query.isNullOrBlank() || items.none { it is StreamInfoItem }) return
        val body = JSONObject().put("query", query)
        when (filters?.firstOrNull()) {
            null, "", "all" -> {}
            "videos" -> body.put("params", "EgIQAQ==")
            else -> return
        }
        val r = post("search", body) ?: return
        val m = HashMap<String, String>()
        collect(r, m)
        apply(items, m)?.let { info.relatedItems = it }
    }

    private fun find(o: Any?, key: String): JSONObject? {
        when (o) {
            is JSONObject -> {
                o.optJSONObject(key)?.let { return it }
                for (k in o.keys()) find(o.opt(k), key)?.let { return it }
            }
            is JSONArray -> for (i in 0 until o.length()) find(o.opt(i), key)?.let { return it }
        }
        return null
    }

    /** 라틴 글자(영어 등)만 있나 — 한글·가나·한자 등 글자가 하나라도 있으면 false */
    private fun latinOnly(s: String) = s.none { Character.isLetter(it) && it.code > 0x24F }

    /**
     * 영상 화면: 채널 이름은 한글 등인데 제목·설명이 라틴 문자뿐이면(한국 채널의 영어 번역 등)
     * 내 언어로 한 번 더 물어 제목·설명·다음 영상 제목을 원래대로.
     */
    @JvmStatic
    fun fixStream(info: StreamInfo) {
        if (!needed() || info.serviceId != 0) return
        // 채널 이름은 한글 등인데 제목이나 설명이 영어뿐 → 번역본일 가능성
        if (latinOnly(info.uploaderName.orEmpty())) return
        if (!latinOnly(info.name) && !latinOnly(info.description?.content.orEmpty().take(400))) return
        val id = YtApi.videoIdFromUrl(info.url) ?: return
        val r = post("next", JSONObject().put("videoId", id)) ?: return
        val title = find(r, "videoPrimaryInfoRenderer")?.optJSONObject("title")?.optJSONArray("runs")?.let { a ->
            (0 until a.length()).joinToString("") { a.optJSONObject(it)?.optString("text").orEmpty() }
        }
        android.util.Log.d("BtTitles", "stream $id -> $title")
        if (title.isNullOrBlank()) return
        if (title != info.name) map[id] = title
        find(r, "videoSecondaryInfoRenderer")?.optJSONObject("attributedDescription")?.optString("content")
            ?.takeIf { it.isNotBlank() && !latinOnly(it.take(400)) && latinOnly(info.description?.content.orEmpty().take(400)) }
            ?.let { info.description = Description(it, Description.Type.PLAIN_TEXT) }
        val m = HashMap<String, String>()
        collect(find(r, "secondaryResults"), m)
        apply(info.relatedItems, m)?.let { info.relatedItems = it }
    }
}
