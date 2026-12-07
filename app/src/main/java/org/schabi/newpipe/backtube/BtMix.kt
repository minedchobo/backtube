package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.ytaccount.YtApi
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 귤튜브 '믹스' (한 곡에서 시작하는 끝없는 비슷한 노래 모음).
 *  1) 유튜브 뮤직이 무료로 열리는 곳(일본 등) → 유튜브 뮤직 공식 믹스 그대로
 *     안 열리면 → 유튜브(일반)가 무료로 주는 '믹스' 재생목록(RD…) 그대로
 *  2) 막힌 곳(한국) → 유튜브 믹스를 흉내 내서 만듦:
 *     - 유튜브 뮤직 '관련 항목'의 노래·영상
 *     - 그 곡의 유튜브 '관련 영상' (노래 길이 1분 30초~10분만)
 *     - 같은 가수의 다른 노래
 *     - 한 다리 건너 (위 곡들의 관련 영상) → 너무 한 가수로만 쏠리지 않게
 *     같은 곡의 다른 버전(라이브·가사 영상 등)은 하나만 남기고, 섞어서 최대 50곡.
 */
object BtMix {
    private val pool = Executors.newFixedThreadPool(6)

    /** 믹스를 만들어 바로 재생 (음악 재생 화면이 뜸) */
    @JvmStatic
    @JvmOverloads
    fun start(a: Activity, seedId: String, title: String, artist: String?, thumb: String?, startMs: Long = 0) {
        Toast.makeText(a, "'${BtLyrics.cleanTitle(title).take(20)}' 믹스 만드는 중…", Toast.LENGTH_SHORT).show()
        val app = a.applicationContext
        Thread {
            val list = runCatching { build(app, seedId, title, artist, thumb) }.getOrDefault(emptyList())

            Handler(Looper.getMainLooper()).post {
                if (a.isFinishing) return@post
                if (list.size < 2) {
                    // 노래가 아닌 영상(강의·토크 등)은 믹스가 안 만들어짐 → 그 영상만 소리로 이어서 (예전엔 실패만 알림)
                    Toast.makeText(a, "비슷한 곡을 찾지 못해 이 영상만 음악으로 들려줄게요", Toast.LENGTH_SHORT).show()
                    MusicResume.play(a, MusicResume.SINGLE_PREFIX + seedId, BtLyrics.cleanTitle(title).take(24), thumb,
                        listOf(YtApi.Video(seedId, title, artist, thumb)), start = 0, startMs = startMs)
                    return@post
                }
                MusicResume.play(a, "mix:$seedId", "${BtLyrics.cleanTitle(title).take(24)} 믹스", thumb ?: list.first().thumbnail,
                    list, start = 0, shuffle = false, startMs = startMs)
            }
        }.start()
    }

    /** 백그라운드에서. 첫 곡 = 시작 곡. 쇼츠는 넣지 않음 (시작 곡은 그대로) */
    fun build(c: Context, seedId: String, title: String, artist: String?, thumb: String?): List<YtApi.Video> {
        val l = buildRaw(c, seedId, title, artist, thumb)
        val s = runCatching { BtShorts.shortIds(c, l.drop(1).map { it.id }) }.getOrDefault(emptySet())
        return if (s.isEmpty()) l else l.filterIndexed { i, v -> i == 0 || v.id !in s }
    }

    private fun buildRaw(c: Context, seedId: String, title: String, artist: String?, thumb: String?): List<YtApi.Video> {
        val seed = YtApi.Video(seedId, title, artist, thumb)
        // 1) 공식 믹스
        val official = runCatching { YtMusic.automix(c, seedId) }.getOrDefault(emptyList())
            .mapNotNull { it.videoId?.let { id -> YtApi.Video(id, it.title, it.subtitle.substringBefore(" • ").ifBlank { null }, it.thumb) } }
        if (official.size >= 10) {
            return listOf(seed) + sameSongOnce(seed, official.filter { it.id != seedId }).take(49)
        }
        // 1-2) 유튜브 뮤직이 안 되는 곳(프리미엄 아님): 유튜브가 무료로 주는 '믹스' 재생목록(RD…) 그대로
        val ytMix = runCatching { youtubeMix(seedId) }.getOrDefault(emptyList()).filter { it.id != seedId && !isMeme(it) }
            .distinctBy { it.id }.let { sameSongOnce(seed, it) }
        if (ytMix.size >= 10) {
            return listOf(seed) + ytMix.take(49)
        }
        // 2) 흉내 내기 — 네 갈래를 동시에
        val fRelated = pool.submit<List<YtApi.Video>> { ytmRelated(c, seedId) }
        val fYt = pool.submit<List<YtApi.Video>> { ytRelated(seedId) }
        val cleanArtist = BtLyrics.cleanArtist(artist)
        val fArtist = pool.submit<List<YtApi.Video>> {
            if (cleanArtist == null) emptyList() else runCatching {
                YtMusic.search(c, cleanArtist, YtMusic.FILTER_VIDEOS).firstOrNull()?.items.orEmpty()
                    .filter { it.videoId != null && it.subtitle.contains(cleanArtist, ignoreCase = true) }
                    .map { YtApi.Video(it.videoId!!, it.title, cleanArtist, it.thumb) }
            }.getOrDefault(emptyList()).shuffled()
        }
        val related = runCatching { fRelated.get(20, TimeUnit.SECONDS) }.getOrDefault(emptyList())
        val yt = runCatching { fYt.get(20, TimeUnit.SECONDS) }.getOrDefault(emptyList())
        val byArtist = runCatching { fArtist.get(20, TimeUnit.SECONDS) }.getOrDefault(emptyList())
        // 한 다리 건너: 다른 가수의 곡 2개에서 다시 관련 곡 (유튜브 뮤직 관련 항목 = 노래만)
        val hops = (related + yt).filter { BtLyrics.cleanArtist(it.channel) != cleanArtist }.distinctBy { it.id }.take(2)
        val second = hops.map { h -> pool.submit<List<YtApi.Video>> {
                ytmRelated(c, h.id).ifEmpty { ytRelated(h.id) }
            } }
            .flatMap { f -> runCatching { f.get(20, TimeUnit.SECONDS) }.getOrDefault(emptyList()) }

        // 번갈아 섞기 (관련 2 : 유튜브 2 : 같은 가수 1 : 건너 1 비율쯤)
        val lanes = listOf(ArrayDeque(related), ArrayDeque(yt), ArrayDeque(byArtist), ArrayDeque(second.shuffled()))
        val pattern = intArrayOf(0, 1, 0, 2, 1, 3)
        val out = ArrayList<YtApi.Video>()
        out += seed
        val seenIds = hashSetOf(seedId)
        val seenSongs = hashSetOf(key(seed))
        var guard = 0
        while (out.size < 50 && lanes.any { it.isNotEmpty() } && guard++ < 400) {
            for (lane in pattern) {
                val q = lanes[lane]
                while (q.isNotEmpty()) {
                    val v = q.removeFirst()
                    if (seenIds.add(v.id) && seenSongs.add(key(v))) { out += v; break }
                }
                if (out.size >= 50) break
            }
        }
        // 밈·패러디·짜깁기 거르기: 노래 목록(유튜브 뮤직 '노래')이거나, 공식 채널이거나, 제목에 그 채널(가수) 이름이 있어야 통과.
        // 걸러서 너무 적으면(15곡 미만) 금지어만 거른 것으로 채움
        val clean = out.filterIndexed { i, v -> i == 0 || (!isMeme(v) && isOfficialish(v)) }
        if (clean.size >= 15) return clean
        val extra = out.filter { v -> v !in clean && !isMeme(v) }
        return (clean + extra).take(50)
    }

    /** 유튜브 뮤직이 '노래'로 분류한 곡 (공식 음원) */
    private val trusted: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    private val memeWords = Regex("(?i)원작|패러디|parody|밈|\\bmeme|개사|짜깁기|합성|\\bai\\s?(cover|커버|노래|song)|ai커버|성대모사|리액션|reaction|웃긴|ㅋㅋ|드립|몰아보기|모음집|compilation|shorts|모방|흉내|따라 ?부른|(?<![a-z])ai(?![a-z])")

    private fun isMeme(v: YtApi.Video) = memeWords.containsMatchIn(v.title) || memeWords.containsMatchIn(v.channel.orEmpty())

    /** 공식 음원 · 공식 채널 · 가수 본인 채널로 보이는지 */
    private fun isOfficialish(v: YtApi.Video): Boolean {
        if (trusted.contains(v.id)) return true
        val ch = v.channel.orEmpty()
        if (ch.endsWith("- Topic", true) || ch.contains("vevo", true)) return true
        val name = ch.replace(Regex("(?i)\\s+and\\s+\\d+\\s+more|official|- topic|vevo|チャンネル|channel|records?|music|엔터테인먼트|entertainment"), " ")
        val t = v.title.lowercase()
        return name.split(Regex("[\\s/,·•|]+")).map { it.trim().lowercase() }.filter { it.length >= 2 }.any { t.contains(it) }
    }

    private fun ytmRelated(c: Context, id: String): List<YtApi.Video> =
        runCatching { YtMusic.related(c, id) }.getOrDefault(emptyList())
            .flatMap { s -> s.items }.filter { it.videoId != null && (it.kind == YtMusic.Kind.SONG || it.kind == YtMusic.Kind.VIDEO) }
            .onEach { if (it.kind == YtMusic.Kind.SONG) trusted.add(it.videoId!!) }
            .map { YtApi.Video(it.videoId!!, it.title, it.subtitle.substringBefore(" • ").substringBefore(" · ").ifBlank { null }, it.thumb) }

    private val musicWords = Regex("(?i)\\bm/?v\\b|official|music|lyric|audio|cover|feat\\.?|\\bft\\.|remix|\\blive\\b|acoustic|" +
        "\\bost\\b|\\bop\\b|\\bed\\b|song|歌ってみた|歌|曲|「|『|노래|뮤직|가사|커버|라이브|\\bmiku\\b|ボカロ|vocaloid|teto|テト|ミク")
    private val notMusic = Regex("(?i)news|뉴스|速報|breaking|recap|roblox|minecraft|마인크래프트|lego|reaction|리액션|gameplay|" +
        "tutorial|vlog|브이로그|asmr|mukbang|먹방|podcast|interview|인터뷰|trailer|예고편|highlights?|하이라이트|shorts?\\b")

    /** 유튜브 '관련 영상' 에서 노래로 보이는 것만 (뉴스·게임·만화 요약 같은 건 뺌) */
    fun looksLikeMusic(title: String, uploader: String?): Boolean {
        val u = uploader.orEmpty()
        if (notMusic.containsMatchIn(title) || notMusic.containsMatchIn(u)) return false
        if (u.endsWith("- Topic", true) || u.contains("vevo", true)) return true
        return musicWords.containsMatchIn(title) || title.contains(" - ") || title.contains(" / ") || title.contains("／")
    }

    /** 유튜브 믹스 (watch?v=X&list=RDX) — 로그인 없이도 유튜브가 만들어 주는 끝없는 목록. 두 쪽까지 받음 */
    private fun youtubeMix(id: String): List<YtApi.Video> {
        val svc = NewPipe.getService(0)
        val url = "https://www.youtube.com/watch?v=$id&list=RD$id"
        val info = org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(svc, url)
        val items = info.relatedItems.toMutableList()
        var next = info.nextPage
        var pages = 0
        while (items.size < 50 && next != null && pages < 2) {
            val more = runCatching { org.schabi.newpipe.extractor.playlist.PlaylistInfo.getMoreItems(svc, url, next) }.getOrNull() ?: break
            items += more.items
            next = more.nextPage
            pages++
        }
        return items.filterIsInstance<StreamInfoItem>().mapNotNull { s ->
            val vid = YtApi.videoIdFromUrl(s.url) ?: return@mapNotNull null
            YtApi.Video(vid, s.name, s.uploaderName, s.thumbnails.lastOrNull()?.url)
        }
    }

    /** 같은 노래 다른 버전(라이브·가사·방송)은 빼기 — 'APT.' 다음에 'APT. (Live)'가 바로 나오던 것 */
    private fun sameSongOnce(seed: YtApi.Video, list: List<YtApi.Video>): List<YtApi.Video> {
        fun k(v: YtApi.Video) = BtLyrics.cleanTitle(v.title.substringBefore(" | ")).lowercase()
            .replace(Regex("(?i)\\blive\\b|라이브|ver\\.?|version|remix|edit"), "")
            .replace(Regex("[^\\p{L}\\p{N}]"), "").take(24)
        val keys = arrayListOf(k(seed))
        return list.filter { v ->
            val key = k(v)
            val dup = keys.any { it == key || (it.length >= 3 && key.length >= 3 && (it.contains(key) || key.contains(it))) }
            if (!dup) keys += key
            !dup
        }
    }

    /** 같은 곡 다른 버전을 하나로 보기 위한 열쇠 */
    private fun key(v: YtApi.Video) = BtLyrics.cleanTitle(v.title).lowercase().replace(Regex("\\s+"), "")

    /** 유튜브 '관련 영상' 중 노래 길이인 것 (재생 주소는 안 풂 — 가벼움) */
    private fun ytRelated(id: String): List<YtApi.Video> = runCatching {
        val ex = NewPipe.getService(0).getStreamExtractor("https://www.youtube.com/watch?v=$id")
        ex.fetchPage()
        ex.relatedItems?.items.orEmpty().filterIsInstance<StreamInfoItem>()
            .filter { it.duration in 90..600 && looksLikeMusic(it.name, it.uploaderName) }
            .mapNotNull { s ->
                val vid = YtApi.videoIdFromUrl(s.url) ?: return@mapNotNull null
                YtApi.Video(vid, s.name, s.uploaderName, s.thumbnails.lastOrNull()?.url)
            }
    }.getOrDefault(emptyList())
}
