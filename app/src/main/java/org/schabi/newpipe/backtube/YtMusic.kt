package org.schabi.newpipe.backtube

import android.content.Context
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.ytaccount.YtAccount

/**
 * 귤튜브: 유튜브 뮤직 '둘러보기(홈)'·'새 릴리스'·'차트' 읽기 (music.youtube.com 웹과 같은 공개 요청, 로그인 없음).
 * 지역은 사용자가 고른 값 → 연결된 YouTube 채널 국가 → 기기(통신망) 나라 순으로 보낸다 — 우회하지 않음. 유튜브 뮤직이 무료가 아닌 지역(예: 대한민국)은
 * 서버가 'Premium 전용'을 돌려주므로 그대로 안내한다. 새로고침 버튼으로 (예: VPN 접속 시) 다시 시도할 수 있다.
 */
object YtMusic {
    const val HOME = "FEmusic_home"
    const val NEW_RELEASES = "FEmusic_new_releases_albums"
    const val CHARTS = "FEmusic_charts"

    /** 칸 모양을 정하는 종류 (유튜브 뮤직처럼: 노래=줄, 뮤비=넓은 그림, 아티스트=동그라미, 앨범·재생목록=네모) */
    enum class Kind { SONG, VIDEO, ALBUM, PLAYLIST, ARTIST, OTHER }

    data class Item(
        val title: String,
        val subtitle: String,
        val thumb: String?,
        val videoId: String?,
        val playlistId: String?,
        val browseId: String?,
        val kind: Kind = Kind.OTHER,
        /** 차트 순위 (없으면 null) */
        val rank: String? = null
    )
    data class Section(val title: String, val items: List<Item>, val strapline: String = "")
    sealed class Result {
        data class Ok(val sections: List<Section>) : Result()
        data class Unavailable(val serverMessage: String) : Result()
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    /**
     * 위치(국가). 사용자가 고른 것 → 연결된 유튜브 채널의 국가(같은 계정 기기끼리 같은 추천) →
     * 실제로 접속한 통신망/유심/언어의 나라. (채널 국가가 없는 계정을 무조건 한국으로 두지 않음)
     */
    fun country(c: Context): String = chosenRegion(c) ?: YtAccount.channelCountry(c) ?: autoRegion(c)

    /**
     * 요청에 쓸 언어 = 휴대폰 언어 (한국어 폰에서 나라를 일본으로 골라도 '관련 항목'·칸 제목이 일본어로 섞이지 않게,
     * 일본어 폰이면 그대로 일본어). 휴대폰 언어를 모를 때만 고른 나라의 말.
     */
    fun lang(c: Context): String {
        val dev = c.resources.configuration.locales[0]
        when (dev.language) {
            "" -> {}
            "zh" -> return if (dev.country in listOf("TW", "HK", "MO") || dev.script == "Hant") "zh-TW" else "zh-CN"
            "en" -> return if (dev.country in listOf("GB", "IE")) "en-GB" else "en"
            else -> return dev.language
        }
        val cc = country(c)
        return when (cc) {
            "KR" -> "ko"

            "JP" -> "ja"

            "TW" -> "zh-TW"

            "HK" -> "zh-HK"

            "CN" -> "zh-CN"

            "US", "CA", "AU", "NZ", "SG", "PH", "IN", "NG", "KE", "ZA" -> "en"

            "GB", "IE" -> "en-GB"

            else -> Locale.getAvailableLocales().firstOrNull { it.country == cc && it.language.isNotEmpty() }
                ?.language ?: "en"
        }
    }

    fun chosenRegion(c: Context): String? = c.getSharedPreferences("ytm", Context.MODE_PRIVATE).getString("region", null)

    fun setRegion(c: Context, code: String?) {
        c.getSharedPreferences("ytm", Context.MODE_PRIVATE).edit().putString("region", code).apply()
        DriveMusicSync.markDirty(c)
    }

    fun autoRegion(c: Context): String {
        val tm = c.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
        return listOf(
            runCatching { tm?.networkCountryIso }.getOrNull(),
            runCatching { tm?.simCountryIso }.getOrNull(),
            c.resources.configuration.locales[0].country,
            Locale.getDefault().country
        ).firstOrNull { !it.isNullOrBlank() }?.uppercase() ?: "KR"
    }

    fun regionName(code: String): String = Locale("", code).getDisplayCountry(Locale.KOREAN).ifEmpty { code }

    /** 유튜브 뮤직을 쓸 수 있는 주요 나라들 */
    val REGIONS = listOf(
        "KR", "JP", "US", "CA", "GB", "AU", "NZ", "TW", "HK", "SG", "MY", "TH", "VN", "PH", "ID", "IN",
        "DE", "FR", "IT", "ES", "PT", "NL", "BE", "AT", "CH", "IE", "SE", "NO", "DK", "FI", "PL", "CZ",
        "HU", "RO", "GR", "TR", "IL", "AE", "SA", "EG", "ZA", "NG", "KE", "BR", "MX", "AR", "CL", "CO", "PE", "UA"
    )

    private fun ctx(c: Context, gl: String? = null) = JSONObject().put(
        "client",
        JSONObject()
            .put("clientName", "WEB_REMIX").put("clientVersion", "1.20251124.01.00")
            .put("hl", lang(c)).put("gl", gl ?: country(c))
    )

    /**
     * YouTube Music(Premium) 계정을 연결했으면([YtmAuth]) 그 계정으로 요청 → Premium 이면 한국에서도 유튜브 뮤직 홈·차트가 그대로 열림.
     * 연결이 풀렸으면(쿠키 만료) 로그인 없이 다시 요청.
     */
    private fun post(c: Context, endpoint: String, body: JSONObject, gl: String? = null, anonymous: Boolean = false): JSONObject {
        body.put("context", ctx(c, gl))
        val auth = if (anonymous) null else YtmAuth.headers(c)
        val b = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("Accept-Language", lang(c) + "," + lang(c).substringBefore('-') + ";q=0.9")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        auth?.forEach { (k, v) -> b.header(k, v) }
        val json = http.newCall(b.build()).execute().use {
            if (auth != null && (it.code == 401 || it.code == 403)) null
            else if (!it.isSuccessful) throw IllegalStateException("유튜브 뮤직 응답 오류 (${it.code})")
            else JSONObject(it.body.string())
        }
        if (auth != null && (json == null || YtmAuth.loggedIn(json) == false)) {
            YtmAuth.expire(c)
            return post(c, endpoint, body, gl, anonymous = true)
        }
        return json!!
    }

    /** 연결한 계정으로 '유튜브 뮤직이 Premium 전용인 나라(대한민국)'의 홈이 열리는지 → Premium 여부 (모르면 null) */
    fun probePremium(c: Context): Boolean? = runCatching {
        if (YtmAuth.headers(c) == null) return null
        val json = post(c, "browse", JSONObject().put("browseId", HOME), gl = "KR")
        if (YtmAuth.loggedIn(json) != true) return null
        unavailableMessage(json) == null
    }.getOrNull()

    private fun unavailableMessage(json: JSONObject): String? {
        val m = findFirst(json, "messageRenderer") ?: return null
        val text = runs(m.optJSONObject("text"))
        return if (m.optJSONObject("icon")?.optString("iconType") == "MUSIC_UNAVAILABLE" || text.contains("Premium")) text else null
    }

    // ---------- Premium 없이: 유튜브 '음악' 채널 홈 (youtube.com — 어느 나라에서나 무료) ----------

    /** 유튜브 공식 '음악' 채널 (youtube.com/music) */
    private const val YT_MUSIC_CHANNEL = "UC-9-kyTW8ZkZNDHQJ6FgpwQ"

    @Volatile private var ytHomeCache: Pair<Long, List<Section>>? = null

    /**
     * 유튜브 뮤직이 Premium 전용인 나라(대한민국 등)에서 Premium 이 없을 때 둘러보기·새 릴리스·차트 대신 보여 줄 칸들.
     * 유튜브(youtube.com)의 '음악' 채널 홈: 오늘의 최고 인기곡 · 인기 차트 · 신규 및 인기 급상승 · 분위기별 재생목록…
     * 재생목록은 유튜브 재생목록이라 Premium 없이 그대로 열리고 재생된다.
     */
    fun youtubeMusicHome(c: Context): List<Section> {
        ytHomeCache?.let { (t, v) -> if (System.currentTimeMillis() - t < 30 * 60_000L && v.isNotEmpty()) return v }
        val json = ytBrowse(c, YT_MUSIC_CHANNEL)
        val out = ArrayList<Section>()
        walk(json) { key, obj ->
            if (key != "richShelfRenderer") return@walk false
            val title = runs(obj.optJSONObject("title")).ifEmpty { obj.optJSONObject("title")?.optString("simpleText").orEmpty() }
            val items = ArrayList<Item>()
            val arr = obj.optJSONArray("contents")
            for (i in 0 until (arr?.length() ?: 0)) {
                val l = arr!!.optJSONObject(i)?.optJSONObject("richItemRenderer")?.optJSONObject("content")
                    ?.optJSONObject("lockupViewModel") ?: continue
                lockupItem(l)?.let { items += it }
            }
            if (title.isNotEmpty() && items.isNotEmpty()) out += Section(title, items)
            true
        }
        ytHomeCache = System.currentTimeMillis() to out
        return out
    }

    /**
     * 유튜브(youtube.com) 재생목록의 곡들 (앞 100곡) → (제목, 곡).
     * 유튜브 뮤직 재생목록(RDCLAK…)은 NewPipe 가 '믹스'로 보고 못 열고, 한국에선 유튜브 뮤직으로도 Premium 없이 안 열려서 이걸로 연다.
     */
    fun youtubePlaylist(c: Context, playlistId: String): Pair<String, List<Item>> {
        val json = ytBrowse(c, "VL$playlistId")
        val items = ArrayList<Item>()
        walk(json.optJSONObject("contents")) { key, obj ->
            if (key != "lockupViewModel") return@walk false
            lockupItem(obj)?.takeIf { it.videoId != null }?.let { items += it.copy(kind = Kind.SONG) }
            true
        }
        val title = json.optJSONObject("microformat")?.optJSONObject("microformatDataRenderer")?.optString("title").orEmpty()
        return title to items.distinctBy { it.videoId }
    }

    private fun ytBrowse(c: Context, browseId: String): JSONObject = ytPost(c, "browse", JSONObject().put("browseId", browseId))

    /** 영상 설명란 (가사 찾기용 — 재생이 막힌 영상도 설명은 옴). 없으면 null */
    /**
     * 유튜브 뮤직 '노래 크레딧' 창 (browseId MPTC+영상 ID): 역할(실연자·작곡가·작사가·제작자·출처) → 이름들.
     * 공식 음원이 아니면 404 → null.
     */
    fun songCredits(c: Context, videoId: String): List<Pair<String, String>>? = runCatching {
        val json = post(c, "browse", JSONObject().put("browseId", "MPTC$videoId"))
        val d = json.optJSONArray("onResponseReceivedActions")?.optJSONObject(0)?.optJSONObject("openPopupAction")
            ?.optJSONObject("popup")?.optJSONObject("dismissableDialogRenderer") ?: return@runCatching null
        val secs = d.optJSONArray("sections") ?: return@runCatching null
        val out = ArrayList<Pair<String, String>>()
        for (i in 0 until secs.length()) {
            val sec = secs.optJSONObject(i) ?: continue
            val r = sec.keys().asSequence().firstOrNull()?.let { sec.optJSONObject(it) } ?: continue
            val title = runs(r.optJSONObject("title")).trim()
            val names = runs(r.optJSONObject("subtitle")).ifBlank { runs(r.optJSONObject("description")) }
                .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (title.isNotEmpty() && names.isNotEmpty()) out += title to names.joinToString(", ")
        }
        out.ifEmpty { null }
    }.getOrNull()

    fun videoDescription(c: Context, videoId: String): String? = runCatching {
        ytPost(c, "player", JSONObject().put("videoId", videoId)).optJSONObject("videoDetails")?.optString("shortDescription")
    }.getOrNull()?.ifBlank { null }

    data class VideoHit(val id: String, val title: String, val channel: String)

    /** 유튜브(youtube.com) 동영상 검색 앞부분 — 가사 찾기용 */
    fun searchVideos(c: Context, query: String): List<VideoHit> {
        val json = ytPost(c, "search", JSONObject().put("query", query).put("params", "EgIQAQ=="))
        val out = ArrayList<VideoHit>()
        walk(json) { key, v ->
            if (key != "videoRenderer") return@walk false
            val id = v.optString("videoId")
            if (id.isNotEmpty()) out += VideoHit(id, runs(v.optJSONObject("title")), runs(v.optJSONObject("ownerText")))
            true
        }
        return out
    }

    private fun ytPost(c: Context, endpoint: String, body: JSONObject): JSONObject {
        body.put(
            "context",
            JSONObject().put(
                "client",
                JSONObject().put("clientName", "WEB").put("clientVersion", "2.20251124.01.00").put("hl", lang(c)).put("gl", country(c))
            )
        )
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .header("Origin", "https://www.youtube.com")
            .header("Accept-Language", lang(c) + "," + lang(c).substringBefore('-') + ";q=0.9")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(req).execute().use {
            if (!it.isSuccessful) throw IllegalStateException("유튜브 응답 오류 (${it.code})")
            JSONObject(it.body.string())
        }
    }

    private fun lockupItem(l: JSONObject): Item? {
        val id = l.optString("contentId").ifEmpty { return null }
        val meta = l.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
        val title = meta?.optJSONObject("title")?.optString("content").orEmpty().ifEmpty { return null }
        var thumb: String? = null
        var badge: String? = null
        walk(l.optJSONObject("contentImage")) { key, obj ->
            if (thumb == null && key == "image") {
                val src = obj.optJSONArray("sources")
                if (src != null && src.length() > 0) thumb = src.optJSONObject(src.length() - 1)?.optString("url")?.ifEmpty { null }
            }
            if (badge == null && key == "thumbnailBadgeViewModel") badge = obj.optString("text").ifEmpty { null }
            false
        }
        val firstPart = meta?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
            ?.optJSONObject(0)?.optJSONArray("metadataParts")?.optJSONObject(0)?.optJSONObject("text")?.optString("content")
        return when (l.optString("contentType")) {
            "LOCKUP_CONTENT_TYPE_VIDEO" -> Item(title, firstPart.orEmpty(), thumb, id, null, null, Kind.VIDEO)
            "LOCKUP_CONTENT_TYPE_PLAYLIST", "LOCKUP_CONTENT_TYPE_STATION", "LOCKUP_CONTENT_TYPE_ALBUM" ->
                Item(title, listOfNotNull(badge, firstPart).joinToString(" · "), thumb, null, id, null, Kind.PLAYLIST)
            else -> null
        }
    }

    /** 새 릴리스·차트 화면에 맞는 칸만 (못 고르면 전부) */
    private fun fallbackFor(browseId: String, all: List<Section>): List<Section> {
        val re = when (browseId) {
            NEW_RELEASES -> Regex("(?i)신규|새|최신|급상승|new|latest|rising|新")
            CHARTS -> Regex("(?i)차트|인기|순위|top|chart|hit|ランキング|チャート|排行")
            else -> return all
        }
        return all.filter { re.containsMatchIn(it.title) }.ifEmpty { all }
    }

    /** 백그라운드 스레드에서 호출. */
    fun browse(c: Context, browseId: String): Result {
        val body = JSONObject().put("browseId", browseId)
        // 차트는 유튜브 뮤직 자체에 '나라 고르기'가 있음 → 고른 나라의 차트를 그대로 요청
        if (browseId == CHARTS) body.put("formData", JSONObject().put("selectedValues", JSONArray().put(country(c))))
        val json = post(c, "browse", body)
        // 'Premium 전용' (대한민국 등): Premium 없이도 똑같이 쓰게 유튜브 '음악' 채널의 인기곡·차트·재생목록으로 채움
        unavailableMessage(json)?.let { text ->
            if (browseId == HOME || browseId == NEW_RELEASES || browseId == CHARTS) {
                val alt = runCatching { fallbackFor(browseId, youtubeMusicHome(c)) }.getOrDefault(emptyList())
                if (alt.isNotEmpty()) return Result.Ok(alt)
            }
            return Result.Unavailable(text)
        }
        return Result.Ok(sections(json, skipTracks = false))
    }

    private fun sections(json: JSONObject, skipTracks: Boolean): List<Section> {
        val sections = ArrayList<Section>()
        walk(json) { key, obj ->
            when (key) {
                "musicCarouselShelfRenderer", "musicImmersiveCarouselShelfRenderer" -> {
                    val hd = obj.optJSONObject("header")
                    val h = hd?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                        ?: hd?.optJSONObject("musicImmersiveHeaderRenderer")
                    val items = items(obj.optJSONArray("contents"))
                    if (items.isNotEmpty()) {
                        sections += Section(
                            runs(h?.optJSONObject("title")),
                            items,
                            runs(h?.optJSONObject("strapline"))
                        )
                    }
                    true
                }

                "gridRenderer" -> {
                    val h = obj.optJSONObject("header")?.optJSONObject("gridHeaderRenderer")
                    val items = items(obj.optJSONArray("items"))
                    if (items.isNotEmpty()) sections += Section(runs(h?.optJSONObject("title")).ifEmpty { "새 릴리스" }, items)
                    true
                }

                "musicShelfRenderer" -> {
                    if (!skipTracks) {
                        val items = items(obj.optJSONArray("contents"))
                        if (items.isNotEmpty()) sections += Section(runs(obj.optJSONObject("title")), items)
                    }
                    true
                }

                "musicPlaylistShelfRenderer" -> true

                else -> false
            }
        }
        return sections
    }

    // ---------- 검색 · 아티스트 · 앨범/재생목록 (한국에서도 됨) ----------

    /** 검색 결과 종류 고르기 (유튜브 뮤직 검색 칩과 같은 값) */
    const val FILTER_VIDEOS = "EgWKAQIQAWoOEAUQCRAEEBUQChAOEBA%3D"
    const val FILTER_SONGS = "EgWKAQIIAWoOEAUQCRAEEBUQChAOEBA%3D"
    const val FILTER_ARTISTS = "EgWKAQIgAWoOEAUQCRAEEBUQChAOEBA%3D"
    const val FILTER_ALBUMS = "EgWKAQIYAWoOEAUQCRAEEBUQChAOEBA%3D"
    const val FILTER_PLAYLISTS = "EgeKAQQoAEABag4QBRAJEAQQFRAKEA4QEA%3D%3D"

    /** 검색: 최상위 결과 + 종류별(아티스트·노래/동영상·앨범·재생목록) 묶음 */
    fun search(c: Context, query: String, filter: String? = null): List<Section> {
        val body = JSONObject().put("query", query)
        if (filter != null) body.put("params", java.net.URLDecoder.decode(filter, "UTF-8"))
        val json = post(c, "search", body)
        val top = ArrayList<Item>()
        findFirst(json, "musicCardShelfRenderer")?.let { card ->
            val nav = card.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")
            val vid = nav?.optJSONObject("watchEndpoint")?.optString("videoId")?.ifEmpty { null }
            top += Item(
                runs(card.optJSONObject("title")),
                runs(card.optJSONObject("subtitle")),
                thumb(card.optJSONObject("thumbnail")),
                vid,
                null,
                nav?.optJSONObject("browseEndpoint")?.optString("browseId")?.ifEmpty { null },
                if (vid != null) Kind.SONG else kindOf(pageType(nav))
            )
            // 카드 아래 곁들인 곡들
            top += items(card.optJSONArray("contents"))
        }
        // 나머지 결과는 한 줄씩 흩어져 있음 → 모아서 종류별로
        val all = ArrayList<Item>()
        walk(json) { key, obj ->
            when (key) {
                "musicCardShelfRenderer" -> true

                "musicResponsiveListItemRenderer" -> {
                    all += items(JSONArray().put(JSONObject().put(key, obj)))
                    true
                }

                else -> false
            }
        }
        // 팟캐스트 '에피소드'는 음악 검색에서 뺌
        val episode = Regex("^(에피소드|エピソード|Episode|Episodio|Épisode)")
        all.removeAll { episode.containsMatchIn(it.subtitle) }
        if (filter != null) return listOf(Section("", all))
        val out = ArrayList<Section>()
        if (top.isNotEmpty()) out += Section("최상위 결과", top)
        val groups = listOf(
            "아티스트" to listOf(Kind.ARTIST),
            "노래·동영상" to listOf(Kind.SONG, Kind.VIDEO),
            "앨범" to listOf(Kind.ALBUM),
            "재생목록" to listOf(Kind.PLAYLIST)
        )
        for ((t, kinds) in groups) {
            val g = all.filter { it.kind in kinds }
            if (g.isNotEmpty()) out += Section(t, g)
        }
        return out
    }

    data class Header(
        val title: String,
        val subtitle: String,
        val second: String,
        val thumb: String?,
        val subscribers: String?,
        val channelId: String?,
        /** 재생 버튼 · 라디오(믹스) 버튼이 트는 재생목록 */
        val playPlaylistId: String?,
        val radioPlaylistId: String?,
        val isArtist: Boolean
    )

    data class Page(val header: Header, val tracks: List<Item>, val sections: List<Section>)

    /** 아티스트(UC…) · 앨범(MPREb…) · 재생목록(VL…) 화면 */
    fun page(c: Context, browseId: String): Page {
        val json = post(c, "browse", JSONObject().put("browseId", browseId))
        val imm = findFirst(json, "musicImmersiveHeaderRenderer") ?: findFirst(json, "musicVisualHeaderRenderer")
        val resp = findFirst(json, "musicResponsiveHeaderRenderer") ?: findFirst(json, "musicDetailHeaderRenderer")
        val h = imm ?: resp ?: JSONObject()
        fun pl(o: JSONObject?): String? = o?.let {
            (findFirst(it, "watchPlaylistEndpoint") ?: findFirst(it, "watchEndpoint"))?.optString("playlistId")?.ifEmpty { null }
        }
        val sub = h.optJSONObject("subscriptionButton")?.optJSONObject("subscribeButtonRenderer")
        val header = Header(
            title = runs(h.optJSONObject("title")),
            subtitle = runs(h.optJSONObject("subtitle")).ifEmpty { runs(h.optJSONObject("monthlyListenerCount")) },
            second = runs(h.optJSONObject("secondSubtitle")).ifEmpty { runs(h.optJSONObject("description")) }.take(200),
            thumb = thumb(h.optJSONObject("thumbnail")) ?: findFirst(h, "musicThumbnailRenderer")?.let { thumb(JSONObject().put("musicThumbnailRenderer", it)) },
            subscribers = sub?.let { runs(it.optJSONObject("subscriberCountText")) }?.ifEmpty { null },
            channelId = sub?.optString("channelId")?.ifEmpty { null },
            playPlaylistId = pl(h.optJSONObject("playButton")) ?: pl(h.optJSONArray("buttons")?.let { JSONObject().put("b", it) })
                ?: browseId.removePrefix("VL").takeIf { browseId.startsWith("VL") },
            radioPlaylistId = pl(h.optJSONObject("startRadioButton")),
            isArtist = imm != null
        )
        // 곡 목록: 재생목록은 musicPlaylistShelfRenderer, 앨범은 musicShelfRenderer
        var tracks = (findFirst(json, "musicPlaylistShelfRenderer") ?: if (imm == null) findFirst(json, "musicShelfRenderer") else null)
            ?.let { items(it.optJSONArray("contents")) }.orEmpty()
            .filter { it.videoId != null }
            .map { if (it.thumb == null) it.copy(thumb = header.thumb, kind = Kind.SONG) else it.copy(kind = Kind.SONG) }
        return Page(header, tracks, sections(json, skipTracks = imm == null))
    }

    // ---------- 재생 화면: 관련 항목 · 가사 (유튜브 뮤직 '다음' 화면의 탭) ----------

    private fun watchTabs(c: Context, videoId: String): Pair<String?, String?> {
        val json = post(c, "next", JSONObject().put("videoId", videoId).put("isAudioOnly", true))
        val ids = Regex("\"browseId\":\"(MP(LY|TR)[\\w-]+)\"").findAll(json.toString()).map { it.groupValues[1] }.toList()
        return ids.firstOrNull { it.startsWith("MPLY") } to ids.firstOrNull { it.startsWith("MPTR") }
    }

    /** 유튜브 뮤직 공식 믹스(자동 재생목록). 막힌 곳(한국 등)에선 거의 비어서 옴 */
    fun automix(c: Context, videoId: String): List<Item> {
        val json = post(c, "next", JSONObject().put("videoId", videoId).put("playlistId", "RDAMVM$videoId").put("isAudioOnly", true))
        val out = ArrayList<Item>()
        walk(json) { key, o ->
            if (key == "playlistPanelVideoRenderer") {
                val id = o.optString("videoId").ifEmpty { null }
                if (id != null) {
                    out += Item(
                        runs(o.optJSONObject("title")),
                        runs(o.optJSONObject("shortBylineText")).ifEmpty { runs(o.optJSONObject("longBylineText")) },
                        o.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { t -> t.optJSONObject(t.length() - 1)?.optString("url") },
                        id,
                        null,
                        null,
                        Kind.SONG
                    )
                }
                true
            } else {
                false
            }
        }
        return out.distinctBy { it.videoId }
    }

    /** 관련 항목 (비슷한 노래·아티스트·재생목록) */
    fun related(c: Context, videoId: String): List<Section> {
        val id = watchTabs(c, videoId).second ?: return emptyList()
        return sections(post(c, "browse", JSONObject().put("browseId", id)), skipTracks = false)
    }

    /** 유튜브 뮤직이 가진 가사 (없으면 null) */
    fun lyrics(c: Context, videoId: String): String? {
        val id = watchTabs(c, videoId).first ?: return null
        val json = post(c, "browse", JSONObject().put("browseId", id))
        val d = findFirst(json, "musicDescriptionShelfRenderer") ?: return null
        return runs(d.optJSONObject("description")).ifBlank { null }
    }

    private fun items(arr: JSONArray?): List<Item> {
        if (arr == null) return emptyList()
        val out = ArrayList<Item>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            o.optJSONObject("musicTwoRowItemRenderer")?.let { r ->
                val nav = r.optJSONObject("navigationEndpoint")
                val vidId = nav?.optJSONObject("watchEndpoint")?.optString("videoId")?.ifEmpty { null }
                val kind = when {
                    r.optString("aspectRatio").contains("16_9") -> Kind.VIDEO
                    vidId != null -> Kind.VIDEO
                    else -> kindOf(pageType(nav))
                }
                out += Item(
                    runs(r.optJSONObject("title")),
                    runs(r.optJSONObject("subtitle")),
                    thumb(r.optJSONObject("thumbnailRenderer")),
                    nav?.optJSONObject("watchEndpoint")?.optString("videoId")?.ifEmpty { null },
                    overlayPlaylist(r.optJSONObject("thumbnailOverlay"))
                        ?: nav?.optJSONObject("watchEndpoint")?.optString("playlistId")?.ifEmpty { null },
                    nav?.optJSONObject("browseEndpoint")?.optString("browseId")?.ifEmpty { null },
                    kind
                )
            }
            o.optJSONObject("musicResponsiveListItemRenderer")?.let { r ->
                val cols = r.optJSONArray("flexColumns")
                fun col(n: Int) = runs(
                    cols?.optJSONObject(n)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
                )
                val nav = r.optJSONObject("navigationEndpoint")
                val vid = r.optJSONObject("playlistItemData")?.optString("videoId")?.ifEmpty { null }
                    ?: findFirst(cols ?: JSONArray(), "watchEndpoint")?.optString("videoId")?.ifEmpty { null }
                val rank = runs(
                    r.optJSONObject("customIndexColumn")?.optJSONObject("musicCustomIndexColumnRenderer")
                        ?.optJSONObject("text")
                ).ifEmpty { null }
                out += Item(
                    col(0),
                    (1 until (cols?.length() ?: 1)).map { col(it) }.filter { it.isNotBlank() }.joinToString(" · "),
                    thumb(r.optJSONObject("thumbnail")),
                    vid,
                    overlayPlaylist(r.optJSONObject("overlay")),
                    nav?.optJSONObject("browseEndpoint")?.optString("browseId")?.ifEmpty { null },
                    if (vid != null) Kind.SONG else kindOf(pageType(nav)),
                    rank
                )
            }
        }
        return out.filter { it.title.isNotBlank() }
    }

    private fun pageType(nav: JSONObject?): String = nav?.optJSONObject("browseEndpoint")?.optJSONObject("browseEndpointContextSupportedConfigs")
        ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()

    private fun kindOf(pageType: String) = when {
        pageType.endsWith("ARTIST") -> Kind.ARTIST
        pageType.endsWith("ALBUM") -> Kind.ALBUM
        pageType.contains("PLAYLIST") -> Kind.PLAYLIST
        else -> Kind.OTHER
    }

    private fun overlayPlaylist(o: JSONObject?): String? {
        val pe = o?.optJSONObject("musicItemThumbnailOverlayRenderer")?.optJSONObject("content")
            ?.optJSONObject("musicPlayButtonRenderer")?.optJSONObject("playNavigationEndpoint") ?: return null
        return (pe.optJSONObject("watchPlaylistEndpoint") ?: pe.optJSONObject("watchEndpoint"))
            ?.optString("playlistId")?.ifEmpty { null }
    }

    private fun thumb(o: JSONObject?): String? {
        val arr = o?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: return null
        if (arr.length() == 0) return null
        return arr.optJSONObject(arr.length() - 1)?.optString("url")?.ifEmpty { null }
    }

    private fun runs(o: JSONObject?): String {
        val r = o?.optJSONArray("runs") ?: return o?.optString("simpleText").orEmpty()
        return (0 until r.length()).joinToString("") { r.optJSONObject(it)?.optString("text").orEmpty() }
    }

    /** 키 이름으로 처음 나오는 객체. */
    private fun findFirst(node: Any?, key: String): JSONObject? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject(key)?.let { return it }
                for (k in node.keys()) findFirst(node.opt(k), key)?.let { return it }
            }

            is JSONArray -> for (i in 0 until node.length()) findFirst(node.opt(i), key)?.let { return it }
        }
        return null
    }

    /** 트리를 돌며 visit(key, obj) 가 true 면 그 아래는 더 보지 않음. */
    private fun walk(node: Any?, visit: (String, JSONObject) -> Boolean) {
        when (node) {
            is JSONObject -> for (k in node.keys()) {
                val v = node.opt(k)
                if (v is JSONObject && visit(k, v)) continue
                walk(v, visit)
            }

            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
        }
    }
}
