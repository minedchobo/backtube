package org.schabi.newpipe.backtube

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

/**
 * 귤튜브 가사.
 *  1) LRCLIB(lrclib.net, 무료 공개 가사 모음) — 시간이 붙은 가사면 지금 부르는 줄을 따라감
 *  2) 유튜브 뮤직이 가진 가사 (시간 없음)
 *  3) 영상 설명란에 적힌 가사 — 지금 영상, 없으면 같은 곡 영상(공식 채널 먼저). 새 곡·인디 곡은 1)·2)에 없고 여기만 있는 경우가 많음
 * 뮤직비디오 제목은 「곡명」, (Official MV) 같은 걸 떼어 내고 찾음.
 */
object BtLyrics {
    /** 글자마다 붙은 시각(<00:01.539>)은 지움 — 화면에 그대로 보였음 */
    class Line(val ms: Long, text: String) {
        val text: String = stripWordTimes(text).ifBlank { if (text.isBlank()) text else "♪" }
    }

    private val wordTime = Regex("""\s*<\d+:\d+(?:[.:]\d+)?>\s*""")
    private val leadTime = Regex("""^\s*\[(\d+):(\d+)(?:[.:](\d+))?]""")
    private val leadTimes = Regex("""^(?:\s*\[\d+:\d+(?:[.:]\d+)?])+""")
    private fun stripLead(l: String) = stripWordTimes(l.replace(leadTimes, ""))

    /** "恋に<00:07.910>なって" → "恋になって" (앞뒤에 띄어쓰기가 있었으면 하나만 남김) */
    fun stripWordTimes(t: String): String =
        t.replace(wordTime) { m -> if (m.value.first().isWhitespace() || m.value.last().isWhitespace()) " " else "" }.trim()

    /**
     * loose = 다른 녹음(커버·길이가 다른 판)에서 온 시간 → 이 영상 소리에 맞춰 보기 전엔 못 믿음.
     * fitted = 이 영상 소리(자막)에 맞춰 봄. name = 찾은 곡 '가수 - 곡' (확인용)
     */
    class Lyrics(
        val lines: List<Line>,
        val synced: Boolean,
        val source: String,
        val loose: Boolean = false,
        val fitted: Boolean = false,
        val name: String? = null
    )

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Lyrics>()
    private val misses = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** 자막에 맞춰 보기 전에 먼저 보여 준 가사 (같은 곡을 미리 받는 중에 화면이 열리면 이것부터) */
    private val quick = java.util.concurrent.ConcurrentHashMap<String, Lyrics>()
    private val inflight = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.FutureTask<Lyrics?>>()

    /** '다시 찾기' — 못 찾았다고 기억해 둔 것 지움 */
    fun forget(videoId: String) { misses.remove(videoId); cache.remove(videoId); quick.remove(videoId); BtOffline.dropLyrics(videoId) }

    /** 이미 찾아 둔 가사 (폰에 저장된 것 포함) — 바로 */
    fun cached(videoId: String): Lyrics? = cache[videoId]

    /**
     * 백그라운드에서. 못 찾으면 null.
     * [early]: 확실해 보이는 가사(곡 길이·가수·곡 이름이 다 맞는 시간 붙은 가사)를 찾자마자 먼저 알려 줌 —
     * 영상 자막으로 맞는 곡인지·시간 맞추기(수 초)가 끝나기 전에 가사를 띄우려고. 최종 결과는 돌려주는 값.
     */
    fun get(
        c: Context, videoId: String, title: String, artist: String?, durationSec: Long, realTitle: String? = null,
        early: ((Lyrics) -> Unit)? = null
    ): Lyrics? {
        cache[videoId]?.let { return it }
        // 같은 곡을 이미 찾는 중이면 (다음 곡 미리 받기 등) 그걸 기다림
        val mine = java.util.concurrent.FutureTask { get0(c, videoId, title, artist, durationSec, realTitle, early) }
        val f = inflight.putIfAbsent(videoId, mine) ?: mine
        if (f === mine) {
            try { mine.run() } finally { inflight.remove(videoId, mine) }
        } else {
            quick[videoId]?.let { early?.invoke(it) }
        }
        return runCatching { f.get(90, TimeUnit.SECONDS) }.getOrNull()
    }

    /** 다음 곡 가사 미리 받기 (한 번에 하나씩, 모바일 데이터·오프라인이면 안 함) */
    private val pre = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "bt-lyrics-pre").apply { priority = Thread.MIN_PRIORITY } }
    private val preQueued = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    fun prefetch(c: Context, videoId: String, title: String, artist: String?, durationSec: Long) {
        if (cache.containsKey(videoId) || BtOffline.offline || !preQueued.add(videoId)) return
        val app = c.applicationContext
        val metered = runCatching {
            app.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true
        }.getOrDefault(true)
        if (metered) { preQueued.remove(videoId); return }
        pre.execute {
            try {
                if (!BtOffline.offline) runCatching { get(app, videoId, title, artist, durationSec) }
            } finally { preQueued.remove(videoId) }
        }
    }

    private fun get0(
        c: Context, videoId: String, title: String, artist: String?, durationSec: Long, realTitle: String?,
        early: ((Lyrics) -> Unit)?
    ): Lyrics? {
        val t0 = System.currentTimeMillis()
        // 찾아 둔 가사는 폰에 저장 → 다시 열 때 바로, 인터넷이 없어도 그대로 (오프라인 모드)
        runCatching { BtOffline.loadLyrics(videoId) }.getOrNull()?.let { cache[videoId] = it; return it }
        // 못 찾은 건 잠깐만 기억 (인터넷이 잠깐 끊겼던 때 못 찾은 게 앱을 끌 때까지 남던 것)
        misses[videoId]?.let { if (System.currentTimeMillis() - it < 90_000) return null }
        fun <T> bg(name: String, f: () -> T) = java.util.concurrent.FutureTask(f).also { Thread(it, name).start() }
        // 영상 자막(자동 자막 = 소리를 받아 적은 것)을 함께 받아 둠 — 가사가 맞는 곡인지, 이 영상의 몇 초에 부르는지 맞춰 봄
        val capF = bg("bt-lyrics-cap") { BtLyricsSync.captions(c, videoId) }
        // 유튜브가 소리로 알아본 곡 ('이 동영상의 음악' 칸) — 커버·가사 영상·한국어 제목이어도 진짜 곡 이름·가수
        val cardF = bg("bt-lyrics-card") { BtLyricsSync.musicCard(videoId) }
        // 유튜브 뮤직 가사·내 언어 곡 이름도 처음부터 같이 (차례로 물으면 그만큼 늦음)
        val ytmF = bg("bt-lyrics-ytm") { runCatching { YtMusic.lyrics(c, videoId) }.getOrNull() }
        val koF = if (BtTitles.maybeTranslated(title)) bg("bt-lyrics-ko") { runCatching { BtTitles.song(videoId) }.getOrNull() } else null
        val cap = { runCatching { capF.get(20, TimeUnit.SECONDS) }.getOrNull() }
        val sp = { cap()?.speech }
        // 일본어·한국어 노래면 같은 글자로 된 가사만 (번역 제목 'Heroine' 으로 찾아 영어 노래 가사가 붙던 것)
        val ko = runCatching { koF?.get(4, TimeUnit.SECONDS) }.getOrNull()?.takeIf { it.title != title }
        val meta = listOfNotNull(title, artist, realTitle, ko?.title, ko?.artist).joinToString(" ")
        val titles = listOfNotNull(realTitle?.takeIf { it.isNotBlank() }, title, ko?.title).distinct()
        // 먼저 보여 줄 가사: 평범한 곡(커버 아님)을 채널 이름 = 가수로 찾아 길이까지 딱 맞으면 자막을 기다리지 않고 바로
        if (early != null) {
            val fast = bg("bt-lyrics-fast") {
                val sp0 = { if (capF.isDone) runCatching { capF.get() }.getOrNull()?.speech else null }
                titles.asSequence().filter { coverParts(it) == null && !parseSong(it, artist).cover }.mapNotNull { t ->
                    runCatching { lrclibQuery(cleanTitle(t), cleanArtist(artist) ?: return@mapNotNull null, durationSec, true, meta, sp0, needTrack = true) }.getOrNull()
                }.firstOrNull()?.takeIf { l ->
                    // 가수 이름까지 맞아야 (곡 이름만 같은 다른 노래를 먼저 띄웠다 바꾸면 어색함)
                    val a = norm(cleanArtist(artist).orEmpty()); val n = norm(l.name?.substringBefore(" - ").orEmpty())
                    l.synced && !l.loose && a.length >= 2 && n.length >= 2 && (n.contains(a) || a.contains(n))
                }
            }
            Thread({
                val q = runCatching { fast.get(15, TimeUnit.SECONDS) }.getOrNull() ?: return@Thread
                if (!cache.containsKey(videoId)) {
                    quick[videoId] = q
                    android.util.Log.d("BtLyrics", "early $videoId ${System.currentTimeMillis() - t0}ms ${q.name}")
                    early(q)
                }
            }, "bt-lyrics-early").start()
        }
        var r: Lyrics? = null
        val parsed = titles.map { parseSong(it, artist) }
        val main = parsed.firstOrNull { it.cover } ?: parsed.first()
        val coverish = parsed.any { it.cover } || titles.any { coverParts(it) != null }
        // 유튜브가 알아본 곡으로 먼저 ('ヴァンパイア (… Ver.)' 처럼 괄호 속 판 이름은 뗌)
        val card = runCatching { cardF.get(10, TimeUnit.SECONDS) }.getOrNull()
        card?.let { (song, singer) ->
            val sg = song.replace(bracketRx, " ").replace(Regex("\\s+"), " ").trim().ifEmpty { song }
            val cm = "$sg $singer"
            r = runCatching { lrclibQuery(sg, singer, durationSec, !coverish, cm, sp, needTrack = true, cover = coverish) }.getOrNull()
                ?: runCatching { lrclibQuery(sg, null, durationSec, !coverish, cm, sp, cover = coverish) }.getOrNull()
        }
        // 보통 곡: 예전 방식 (채널 이름 = 가수)
        if (r == null) for ((k, t) in titles.withIndex()) {
            if (parsed[k].cover) continue
            r = runCatching { lrclib(t, artist, durationSec, meta, sp, card) }.getOrNull()
            if (r != null) break
        }
        // 제목에서 푼 곡 이름 후보들 (커버·AI 커버·가사 영상 → 원곡 이름·원곡 가수, 커버면 길이 차이 크게 안 따짐)
        // 채널 이름·채널 머리표('【앙코르】')는 곡 이름이 아님 (그 이름의 다른 곡 가사가 붙던 것)
        val up = norm(artist.orEmpty())
        val songs = main.songs.filter { sg -> norm(sg).let { n -> n.length < 2 || up.length < 2 || !up.contains(n) } }
        if (r == null) for (sg in songs.take(5)) {
            val a = main.artist
            // 가수 이름만으로 찾으면 그 가수의 아무 곡이나 붙음 ('YOASOBI - 밤을 달리다' 커버에 '群青' 가사)
            if (a != null && norm(a) == norm(sg)) continue
            if (a != null) r =runCatching { lrclibQuery(sg, a, durationSec, !main.cover, meta, sp, needTrack = true, cover = coverish, expect = card) }.getOrNull()
            if (r == null) r = runCatching { lrclibQuery(sg, null, durationSec, !main.cover, meta, sp, cover = coverish, expect = card) }.getOrNull()
            if (r != null) break
        }
        // 엉뚱한 곡 가사 거르기: 자막을 믿을 만한데 가사 글자가 거의 안 맞으면 버림
        fun ok(text: String) = !BtLyricsSync.wrong(text, sp())
        // 곡 정보는 영어('why break up? / Sin Ye Young')인데 LRCLIB 엔 한글 제목('우리 왜 헤어져야 해')으로만 있을 때
        if (r == null && !coverish) {
            val singers = listOfNotNull(cleanArtist(artist), card?.second, main.artist).filter { norm(it).length >= 2 }.distinctBy { norm(it) }
            loop@ for (t in titles) for (a in singers) {
                r = runCatching { byArtistSameLyrics(cleanTitle(t), a, durationSec) }.getOrNull()
                    ?.takeIf { l -> ok(l.lines.joinToString("\n") { it.text }) }
                if (r != null) break@loop
            }
        }
        if (r == null) r = runCatching { ytmF.get(10, TimeUnit.SECONDS) }.getOrNull()
            ?.takeIf { scriptOk(meta, it) && ok(it) }
            ?.let { plain -> Lyrics(plain.lines().map { Line(-1, it) }, false, "YouTube Music") }
        if (r == null) r = runCatching { fromDescriptions(c, videoId, main, meta, sp) }.getOrNull()
            ?.takeIf { l -> ok(l.lines.joinToString("\n") { it.text }) }
        // 영상에 같은 말 가사 자막이 있으면 그 자막 시간으로 (이 영상에 딱 맞음). 찾은 가사가 없으면 자막 글을 가사로
        cap()?.let { cp -> runCatching { BtLyricsSync.officialCaptions(cp, r, meta) }.getOrNull() }?.let { r = it }
        // 아니면 찾은 가사를 이 영상의 자동 자막에 맞춤 (뮤비 앞 연기 장면으로 어긋난 시간·시간 없는 가사·커버)
        r?.let { l ->
            val s2 = sp()
            if (!l.fitted && s2 != null && BtLyricsSync.usable(s2, l.lines.joinToString("") { it.text })) {
                runCatching { BtLyricsSync.retime(l, s2) }.getOrNull()?.let { r = it }
            }
        }
        // 다른 말로 부른 커버(일본 노래를 한국어로 등): 원곡 가사(시간 붙음)를 자막 말로 번역해 자막과 견줘 시간을 맞춤
        r?.let { l ->
            val s2 = sp()
            if (l.synced && l.loose && !l.fitted && s2 != null) {
                val text = l.lines.joinToString("") { it.text }
                val from = BtLyricsSync.langOf(text)?.let { if (it == "latin") "en" else it }
                val to = s2.lang.substringBefore('-')
                if (from != null && from != to && !BtLyricsSync.usable(s2, text) &&
                    to.length in 2..3
                ) {
                    BtTranslate.translateLinesBlocking(l.lines.map { it.text }, from, to)?.let { tr ->
                        runCatching { BtLyricsSync.crossFit(l, tr, s2) }.getOrNull()?.let { r = it }
                    }
                }
            }
        }
        // 다른 녹음(커버·길이가 다른 판)의 시간인데 이 영상 소리에 못 맞춰 봤으면 시간을 뗌 — 엉뚱한 줄이 밝아지는 것보다 나음
        r?.let { l ->
            if (l.synced && l.loose && !l.fitted) {
                val plain = ArrayList<Line>()
                for (x in l.lines) {
                    val t = if (x.text == "♪") "" else x.text
                    if (t.isBlank() && (plain.isEmpty() || plain.last().text.isBlank())) continue
                    plain += Line(-1, t)
                }
                r = Lyrics(plain, false, l.source, name = l.name)
            }
        }
        quick.remove(videoId)
        android.util.Log.d("BtLyrics", "done $videoId ${System.currentTimeMillis() - t0}ms ${r?.source} ${r?.name}")
        if (r != null) { cache[videoId] = r!!; misses.remove(videoId); runCatching { BtOffline.saveLyrics(videoId, r!!) } } else misses[videoId] = System.currentTimeMillis()
        return r
    }

    private fun count(s: String, rx: Regex) = rx.findAll(s).count()
    private val kanaRx = Regex("[\\u3040-\\u30FF]")
    private val hangulRx = Regex("[\\uAC00-\\uD7A3]")
    private val hanRx = Regex("[\\u4E00-\\u9FFF]")

    /**
     * 곡 정보(제목·가수)의 글자와 가사 글자가 맞는지.
     * 제목에 가나가 있으면 가사에도 가나, 한글이면 한글·일본어·한자 중 하나, 한자만이면 한자·가나.
     * 영어 등 라틴 글자 제목은 따지지 않음 (영어 제목 한국 노래도 많음).
     */
    fun scriptOk(meta: String, lyrics: String): Boolean {
        val need = 8
        return when {
            count(meta, kanaRx) > 0 -> count(lyrics, kanaRx) >= need
            count(meta, hangulRx) > 0 -> count(lyrics, hangulRx) + count(lyrics, kanaRx) + count(lyrics, hanRx) >= need
            count(meta, hanRx) > 0 -> count(lyrics, hanRx) + count(lyrics, kanaRx) >= need
            else -> true
        }
    }

    private val coverRx = Regex("(?i)cover|歌ってみた|커버|covered by|弾き語り|불러\\s*보았|불러\\s*봤")

    /** 커버 영상이면 (원곡명, 원곡 가수) — 예: 'あぶく(ヨルシカ)／ダズビー COVER', '千鳥 (Chidori ; Yorushika) ／DAZBEE' */
    fun coverParts(t: String): Pair<String, String?>? {
        if (!coverRx.containsMatchIn(t)) return null
        val m = Regex("^\\s*(?:【[^】]*】\\s*)?([^(（\\[/／|]+?)\\s*[(（]([^)）]+)[)）]").find(t)
            // 'ヒロイン / miyamura (cover)' 처럼 원곡 가수 없이 '곡 / 부른 사람' 이면 곡만
            ?: return Regex("^\\s*(?:【[^】]*】\\s*)?([^(（\\[/／|]+?)\\s*[/／]").find(t)
                ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { it to null }
        val song = m.groupValues[1].trim()
        val inner = m.groupValues[2].trim()
        val artist = inner.split(';', '；').last().trim().takeIf { it.isNotEmpty() && !coverRx.containsMatchIn(it) }
        return if (song.isNotEmpty()) song to artist else null
    }

    /** 영상 제목 → 곡명 */
    private val underSepRx = Regex("""\s+_\s+""")

    fun cleanTitle(t0: String): String {
        val t = t0.replace(underSepRx, " - ")
        Regex("「([^」]+)」").find(t)?.let { return it.groupValues[1].trim() }
        Regex("『([^』]+)』").find(t)?.let { return it.groupValues[1].trim() }
        var s = t
        s = s.replace(Regex("[(\\[【（][^)\\]】）]*[)\\]】）]"), " ")
        s = s.replace(Regex("(?i)official|music video|lyric video|lyrics?|\\bmv\\b|\\bm/v\\b|\\bcover\\b|歌ってみた|full ver\\.?|audio"), " ")
        // "가수 - 곡" / "곡 / 가수" 꼴이면 곡 쪽만
        if (s.contains(" / ")) s = s.substringBefore(" / ")
        if (s.contains("／")) s = s.substringBefore("／")
        if (s.contains(" - ")) s = s.substringAfter(" - ")
        return s.replace(Regex("\\s+"), " ").trim().ifEmpty { t }
    }

    private val segRx = Regex("""\s+\|\s+|\s*[ㅣ│｜]\s*""")
    private val altSegRx = Regex("""[ㅣ│｜]""")
    private val koVerRx = Regex(
        """(?i)(?:한국어\s*(?:커버|버전|ver\.?|cover)|korean\s*(?:cover|ver(?:sion)?\.?))(?:\s*by[.:]?\s*\S.*$)?""" +
            """|\bkor\.?\s*ver\.?|(?:cover|커버)\s*by[.:]?\s*\S.*$|\bby\.\S.*$"""
    )

    private fun segsOf(t: String) = t.split(segRx).map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * 제목에서 곡이 적힌 칸. 'Golden | KPop Demon Hunters' 처럼 | 뒤는 대개 프로그램·채널 이름.
     * 'ㅣ'·'│' 로 나눈 커버 제목은 '가수 - 곡' 이 든 칸, 없으면 커버라고 적힌 칸 ('최애의 흑역사│아이돌 한국어 COVER')
     */
    private fun headOf(t: String): String {
        val segs = segsOf(t)
        return when {
            segs.size <= 1 -> t
            t.contains(" | ") && !t.contains(altSegRx) -> segs.first()
            else -> segs.firstOrNull { Regex("""\s[-–]\s""").containsMatchIn(it) }
                ?: segs.firstOrNull { coverRx.containsMatchIn(it) && it.replace(koVerRx, " ").replace(coverRx, " ").isNotBlank() }
                ?: segs.first()
        }
    }

    /**
     * 곡 크레딧: 유튜브 음원 설명("Provided to YouTube by …", "Composer: …", "작사 : …")에서
     * 역할 → 이름 들을 뽑음. 같은 역할은 한 줄로 합침.
     */
    fun parseCredits(desc: String): List<Pair<String, String>> {
        val names = linkedMapOf(
            "lyricist" to "작사", "작사" to "작사", "writer" to "작사·작곡", "songwriter" to "작사·작곡",
            "composer" to "작곡", "작곡" to "작곡", "arranger" to "편곡", "편곡" to "편곡",
            "producer" to "프로듀서", "프로듀서" to "프로듀서", "executive producer" to "총괄 프로듀서",
            "featured artist" to "피처링", "associated performer" to "참여 연주·보컬", "vocal" to "보컬", "background vocal" to "코러스", "chorus" to "코러스",
            "guitar" to "기타", "bass" to "베이스", "piano" to "피아노", "keyboard" to "키보드", "drums" to "드럼", "strings" to "현악",
            "mixing engineer" to "믹싱", "mixer" to "믹싱", "mix engineer" to "믹싱", "mastering engineer" to "마스터링", "recording engineer" to "녹음",
            "engineer" to "엔지니어", "studio personnel" to "스튜디오", "music publisher" to "퍼블리셔",
            "released on" to "발매일", "발매일" to "발매일",
        )
        val out = linkedMapOf<String, MutableList<String>>()
        fun add(k: String, v: String) {
            val l = out.getOrPut(k) { mutableListOf() }
            v.split(Regex("\\s*[,/&]\\s*")).map { it.trim() }.filter { it.isNotEmpty() && it !in l }.forEach { l += it }
        }
        for (raw in desc.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            Regex("^Provided to YouTube by (.+)$", RegexOption.IGNORE_CASE).find(line)?.let { add("제공", it.groupValues[1].trim()); continue }
            if (line.startsWith("℗")) { out.getOrPut("권리") { mutableListOf() }.add(line.removePrefix("℗").trim()); continue }
            val m = Regex("^([A-Za-z가-힣 ]{2,24})\\s*[:：]\\s*(.+)$").find(line) ?: continue
            val key = names[m.groupValues[1].trim().lowercase()] ?: continue
            add(key, m.groupValues[2].trim())
        }
        val order = listOf("작사", "작곡", "작사·작곡", "편곡", "피처링", "프로듀서", "총괄 프로듀서", "보컬", "코러스", "참여 연주·보컬",
            "기타", "베이스", "피아노", "키보드", "드럼", "현악", "녹음", "믹싱", "마스터링", "엔지니어", "스튜디오", "퍼블리셔", "제공", "권리", "발매일")
        return out.entries.filter { it.value.isNotEmpty() }
            .sortedBy { order.indexOf(it.key).let { i -> if (i < 0) 99 else i } }
            .map { it.key to it.value.take(8).joinToString(", ") }
    }

    /** 예전에 저장된 'OO | 부제 | 채널 믹스' 같은 믹스 이름도 곡 이름만 ('될지도 모르잖아 믹스') */
    fun cleanMixName(t: String): String =
        if (t.endsWith(" 믹스")) displayTitle(t.removeSuffix(" 믹스")) + " 믹스" else t

    /** 음악 화면에 보일 곡 이름 (스포티파이처럼 '가수 - '·'(Official Video)' 뺌). 이상하면 원래 제목 */
    fun displayTitle(t: String?): String {
        if (t.isNullOrBlank()) return t.orEmpty()
        // 'Golden | KPop Demon Hunters' 처럼 | 뒤는 대개 프로그램·채널 이름.
        // 'ㅣ'·'│' 로 나눈 커버 제목은 '가수 - 곡' 이 든 칸, 없으면 커버라고 적힌 칸 ('최애의 흑역사│아이돌 한국어 COVER')
        var s = cleanTitle(headOf(t).replace(koVerRx, " ").replace(Regex("""\s+"""), " ").trim())
            .trim { it.isWhitespace() || it == '-' || it == '_' || it == '|' || it == '·' }
            .replace(Regex("\\s+(['’\"”])"), "$1")
        // '뛰어' / “Golden” 처럼 따옴표로만 싸여 있으면 벗김
        val q = "'‘’\"“”"
        if (s.length >= 3 && s.first() in q && s.last() in q) s = s.substring(1, s.length - 1).trim()
        // "TAEYEON 태연 '11:11' MV" 처럼 '가수 '곡'' 꼴이 남았으면 따옴표 안의 곡만
        if (s.any { it in q }) {
            kpopRx.find(headOf(t).replace(koVerRx, " "))?.let { m ->
                val song = m.groupValues[2].trim()
                if (song.isNotEmpty() && !Regex("""[-–]\s*$""").containsMatchIn(m.groupValues[1])) return song
            }
        }
        return if (s.length < 2) t else s
    }

    fun cleanArtist(a: String?): String? = a
        // 'ヨルシカ / n-buna Official' 처럼 채널 이름에 여러 이름이 있으면 앞의 것만
        ?.split(" / ", "／", " | ", "｜")?.firstOrNull()
        ?.replace(Regex("(?i)\\s*-\\s*topic|official|vevo|チャンネル|channel|\\s+and\\s+.*$"), "")
        ?.trim()?.ifEmpty { null }

    private fun lrclib(
        rawTitle: String, rawArtist: String?, durationSec: Long, meta: String, sp: () -> BtLyricsSync.Speech?,
        expect: Pair<String, String>? = null
    ): Lyrics? {
        // 커버면 원곡 이름·원곡 가수로 찾고, 길이 차이는 크게 따지지 않음
        val cover = coverParts(rawTitle)
        if (cover != null) {
            if (cover.second != null) lrclibQuery(cover.first, cover.second, durationSec, false, meta, sp, cover = true, expect = expect)?.let { return it }
            return lrclibQuery(cover.first, null, durationSec, false, meta, sp, cover = true, expect = expect)
        }
        return lrclibQuery(cleanTitle(rawTitle), cleanArtist(rawArtist), durationSec, true, meta, sp, expect = expect)
            ?: lrclibQuery(cleanTitle(rawTitle), null, durationSec, true, meta, sp, expect = expect)
    }

    // ---------- 영상 설명란 가사 ----------

    /** '[Lyrics]', '📝 가사 (Lyrics)', '- 가사 -', 'Lyrics / 가사' 같은 머리줄 */
    private val markStripRx = Regex("""[\s\[\]【】()（）<>〈〉《》\-=*♪♬:：|/·~️]""")
    private val markWordRx = Regex("""(?i)^(?:lyrics?|가사|歌詞|노랫말)+$""")
    private fun isMark(l: String): Boolean {
        val src = markStripRx.replace(l, "")
        val t = StringBuilder()
        var i = 0
        while (i < src.length) {
            val cp = src.codePointAt(i)
            if (cp < 0x1F000 && cp !in 0x2600..0x27BF) t.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return markWordRx.matches(t)
    }
    private val otherRx = Regex("""(?i)^[\s\[【(<]*(?:english|translation|romani[sz]ation|romaji|해석|번역|발음|credits?|크레딧|info|정보)[\s\]】)>:：]*$""")
    private val stopRx = Regex("""(?i)https?://|www\.|^\s*#|^\s*@\w|©|℗|copyright|instagram|twitter|tiktok|facebook|구독(?:과|하고|\s*부탁|\s*해\s*주)|좋아요(?:와|\s*부탁|\s*눌러)|알림 ?설정|문의|contact|stream(?:ing)? (?:on|now|link)|listen on|follow (?:me |us )?on|^\s*[─━=_~\-–—·•*]{3,}\s*$""")
    private val creditRx = Regex("""(?i)^\s*(?:작사|작곡|편곡|노래|보컬|가수|vocal|lyrics? by|written by|composed|composer|arrang|produc|prod\.?|mix|master|music|song|artist|title|feat|released?|발매|기획|제작|영상|mv|director|illust|📀|💿)\s*[:：|by]""")
    private val parenLineRx = Regex("""^[(\[].{0,40}[)\]]$""")
    private val proseEndRx = Regex("""(?:[^.]\.|。)$""")

    /** 이모지로 시작하는 줄 (설명란에서 '🎧 다른 노래도…' 같은 머리줄) */
    private fun emojiStart(s: String): Boolean {
        if (s.isEmpty()) return false
        val cp = s.codePointAt(0)
        return cp >= 0x1F000 || cp in 0x2600..0x27BF
    }

    /** 설명란 글 → 가사 (못 찾으면 null). 웹 귤튜브 server/yt.js descLyrics 와 같은 규칙 */
    fun descriptionLyrics(desc: String, song: String): String? {
        val lines = desc.replace("\r", "").split('\n')
        fun lyricLike(s: String): Boolean {
            if (parenLineRx.matches(s)) return true
            return s.isNotEmpty() && s.length <= 70 && !stopRx.containsMatchIn(s) && !creditRx.containsMatchIn(s) && !proseEndRx.containsMatchIn(s)
        }
        fun take(from: Int): List<String> {
            val out = ArrayList<String>()
            var blanks = 0
            for (i in from until lines.size) {
                val s = lines[i].trim()
                if (s.isEmpty()) { if (out.isNotEmpty() && ++blanks >= 3) break; if (out.isNotEmpty()) out += ""; continue }
                blanks = 0
                if (otherRx.matches(s) || (isMark(s) && out.isNotEmpty())) break
                if (out.isEmpty() && creditRx.containsMatchIn(s)) continue
                if (stopRx.containsMatchIn(s) || creditRx.containsMatchIn(s) || s.length > 90 || (emojiStart(s) && out.count { it.isNotEmpty() } >= 4)) {
                    if (out.count { it.isNotEmpty() } >= 4) break
                    out.clear(); continue
                }
                out += s
            }
            while (out.isNotEmpty() && out.last().isEmpty()) out.removeAt(out.size - 1)
            return out
        }
        var best: List<String> = emptyList()
        val mark = lines.indexOfFirst { isMark(it.trim()) }
        if (mark >= 0) best = take(mark + 1)
        if (best.count { it.isNotEmpty() } < 6) {
            // 표시가 없으면: 짧은 줄이 길게 이어진 덩어리 중 곡 이름이 들어간 것
            val nt = norm(song)
            var run = ArrayList<String>()
            var blanks = 0
            fun consider() {
                val body = run.filter { it.isNotEmpty() }
                if (body.size >= 12 && body.size > best.count { it.isNotEmpty() } && (nt.length < 2 || norm(body.joinToString("")).contains(nt))) best = run.toList()
            }
            for (l in lines) {
                val s = l.trim()
                if (s.isEmpty()) {
                    if (run.isNotEmpty() && ++blanks < 2) run += "" else { consider(); run = ArrayList(); blanks = 0 }
                    continue
                }
                blanks = 0
                if (lyricLike(s)) run += s else { consider(); run = ArrayList() }
            }
            consider()
            best = best.dropLastWhile { it.isEmpty() }
        }
        val body = best.filter { it.isNotEmpty() }
        if (body.size < 6 || body.sumOf { it.length } / body.size > 45) return null
        return best.joinToString("\n")
    }

    class Parsed(val songs: List<String>, val artist: String?, val cover: Boolean)

    private val origRx = Regex("""(?i)(?:원곡|original(?:ly)?(?:\s*(?:by|song|artist))?|orig\.?|本家|原曲)\s*[:：]?\s*([^)）\]】|｜]+)""")
    private val coverWordRx = Regex("""(?i)cover|커버|歌ってみた|弾き語り|\bai\b|불러\s*봤|불러\s*보았|부름""")
    private val bracketRx = Regex("""[(\[【（][^)\]】）]*[)\]】）]""")
    private val junkRx = Regex("""(?i)official|music video|lyric video|lyrics?|\bmv\b|\bm/v\b|\bcover\b|歌ってみた|full ver\.?|audio|가사|커버|\bai\b|\blv\b""")
    private val quoteRx = Regex("""['‘’"“”]""")
    /** 닫는 따옴표 = 뒤에 글자가 안 붙은 마지막 따옴표 ('You’re' 안의 ’ 에서 끊기지 않게, 여는·닫는 모양이 달라도) */
    private val kpopRx = Regex("""^\s*(?:\[[^\]]*]\s*)?([^'‘’"“”]+?)\s*['‘"“](.+)['’"”](?=\s|$|[^\p{L}\p{N}])""")

    /**
     * 영상 제목 → 곡 이름 후보들 + (원곡) 가수. 웹 귤튜브 server/yt.js parseSong 과 같은 규칙.
     *  '임재범 - 꿈꾸던 어른이 되었나요 (원곡 머무르) | AI Cover' → [꿈꾸던 어른이 되었나요, 임재범], 머무르
     *  '[LV] 꿈꾸던 어른이 되었나요? - 머무르 (여자 버전 Cover) | Cover by GEENY' → [꿈꾸던 어른이 되었나요?, 머무르], 머무르
     *  '꿈꾸던 이적이 되었나요 (원곡: 머무르-꿈꾸던 어른이 되었나요)' → [꿈꾸던 어른이 되었나요, …], 머무르
     */
    fun parseSong(title0: String, uploader: String?): Parsed {
        // '[MV] IU(아이유) _ Blueming(블루밍)' 처럼 ' _ ' 로 가수·곡을 나눈 제목
        val title = title0.replace(underSepRx, " - ")
        var origArtist: String? = null
        var origSong: String? = null
        origRx.find(title)?.let { m ->
            val o = m.groupValues[1].trim()
            val d = Regex("""^(.+?)\s*[-–]\s*(.+)$""").find(o)
            if (d != null) { origArtist = d.groupValues[1].trim(); origSong = d.groupValues[2].replace(quoteRx, "").trim() }
            else origArtist = o.replace(Regex("""\s*(?:님|의)$"""), "").trim().ifEmpty { null }
        }
        val cover = origRx.containsMatchIn(title) || coverWordRx.containsMatchIn(title)
        val songs = ArrayList<String>()
        coverParts(title)?.let { (song, a) ->
            if (!Regex("""\s[-–]\s""").containsMatchIn(song)) songs += song
            if (a != null && origArtist == null) origArtist = a
        }
        val head = headOf(title).replace(koVerRx, " ")
        Regex("「([^」]+)」|『([^』]+)』").find(head)?.let { songs += (it.groupValues[1].ifEmpty { it.groupValues[2] }).trim() }
        var kArtist: String? = null
        kpopRx.find(head)?.let { m ->
            if (!Regex("""[-–]\s*$""").containsMatchIn(m.groupValues[1])) {
                songs += m.groupValues[2].trim()
                kArtist = m.groupValues[1].replace(Regex("""[(\[（][^)\]）]*[)\]）]"""), "").trim().ifEmpty { null }
            }
        }
        var s = head.replace(bracketRx, " ").replace(junkRx, " ").replace(quoteRx, " ").replace(Regex("\\s+"), " ").trim()
        // '네 등대가 되어줄게 : Katie Sky - Monsters' 처럼 가사 채널이 앞에 붙인 한 줄 소개는 뗌
        prefaceRx.find(s)?.let { s = it.groupValues[1].trim() }
        var parts: MutableList<String>? = null   // [곡, 가수]
        if (s.contains(" / ") || s.contains("／")) {
            val p = s.split(" / ", "／"); parts = mutableListOf(p[0].trim(), p.getOrElse(1) { "" }.trim())
        } else {
            val d = Regex("""^(.+?)\s+[-–]\s+(.+)$""").find(s) ?: Regex("""^(\S+)\s*_\s*(.+)$""").find(s)
            if (d != null) parts = mutableListOf(d.groupValues[2].trim(), d.groupValues[1].trim())
        }
        var artist: String? = null
        if (parts != null && parts[0].isNotEmpty() && parts[1].isNotEmpty()) {
            val known = listOfNotNull(origArtist, cleanArtist(uploader)).map { norm(it) }.filter { it.length >= 2 }
            fun hit(x: String) = norm(x).let { n -> known.any { n.contains(it) || it.contains(n) } }
            // 곡 자리에 아는 가수가 있거나, 커버 제목('곡 - 원곡 가수')에서 곡 자리가 훨씬 짧으면 바꿈
            if ((hit(parts[0]) && !hit(parts[1])) || (cover && !hit(parts[1]) && parts[0].length * 2 <= parts[1].length)) parts.reverse()
            songs += parts[0]; songs += parts[1]
            artist = parts[1]
        } else if (s.isNotEmpty()) songs += s
        // '…한국어 커버ㅣ夜に駆ける Korean Coverㅣ…' 처럼 다른 칸에 적힌 원어(일본어 등) 제목도 앞쪽 후보로
        val hs = headOf(title)
        for (seg in segsOf(title)) {
            if (seg == hs || !(kanaRx.containsMatchIn(seg) || hanRx.containsMatchIn(seg))) continue
            val x = seg.replace(koVerRx, " ").replace(bracketRx, " ").replace(junkRx, " ").replace(Regex("\\s+"), " ").trim()
            if (x.length >= 2) songs.add(minOf(songs.size, 1), x)
        }
        origSong?.let { songs.add(0, it) }
        Regex("""【\s*([^】]+?)\s*】""").find(title)?.groupValues?.get(1)
            ?.takeIf { !Regex("""(?i)^(?:mv|m/v|lyrics?|가사|official|lv|ai|cover|커버|playlist|1\s*시간)""").containsMatchIn(it) }
            ?.let { songs += it.trim() }
        // '체포하겠어 (You’re Under Arrest)' → 통째로·괄호 안·괄호 밖 모두 후보 (가사 모음엔 한쪽 이름만 있는 경우가 많음)
        val expanded = ArrayList<String>()
        for (x in songs) {
            expanded += x
            val pm = Regex("""^(.+?)\s*[(（]([^)）]+)[)）]\s*$""").find(x)
            if (pm != null && !Regex("""(?i)remix|ver\.?|version|inst|live|feat|prod""").containsMatchIn(pm.groupValues[2])) {
                expanded += pm.groupValues[2].trim(); expanded += pm.groupValues[1].trim()
            }
        }
        val seen = HashSet<String>()
        val uniq = expanded.map { it.trim() }.filter { val k = norm(it); k.isNotEmpty() && seen.add(k) }
        return Parsed(uniq, origArtist ?: artist ?: kArtist ?: if (cover) null else cleanArtist(uploader), cover)
    }

    private val prefaceRx = Regex("""^.+?\s*[:：]\s+(.+?\s[-–]\s.+)$""")

    /**
     * 음악 화면·위젯에 보일 가수: 제목이 '가수 - 곡' 이면 그 가수 (가사 채널이 올린 영상에 채널 이름이 가수로 뜨지 않게).
     * 커버·자동 생성(- Topic) 채널·제목에 가수가 없으면 채널 이름.
     */
    private var artistMemo: Triple<String?, String?, String?>? = null

    /**
     * 작은 플레이어·음악 기록에 쓰는 가수 이름: 재생 화면처럼 제목에서 ('TAEYEON 태연 '11:11' MV' → SMTOWN 대신 TAEYEON 태연),
     * 제목에서 못 찾으면 채널 이름(Topic·내 언어 이름 처리). 자주 불려서 마지막 것만 기억.
     */
    fun shownArtist(url: String?, title: String?, uploader: String?): String? {
        artistMemo?.let { (u, t, r) -> if (u == url && t == title) return r }
        val da = runCatching { displayArtist(title, uploader) }.getOrNull()
        val r = if (da.isNullOrBlank() || da == uploader) BtTitles.channelName(url, uploader) else da
        artistMemo = Triple(url, title, r)
        return r
    }

    fun displayArtist(title: String?, uploader: String?): String {
        val up = uploader.orEmpty().replace(Regex("""(?i)\s*-\s*topic$"""), "").trim()
        if (title.isNullOrBlank() || Regex("""(?i)-\s*topic$""").containsMatchIn(uploader.orEmpty())) return up
        val p = runCatching { parseSong(title, uploader) }.getOrNull() ?: return up
        if (p.cover) return up
        val a = p.artist?.trim()?.takeIf { it.length in 1..40 } ?: return up
        // 'W / X / Y' 처럼 곡 이름 안의 ' / ' 를 '곡 / 가수' 로 잘못 읽은 것 → 곡 이름 조각이면 채널 이름
        if (norm(a).length <= 2 && norm(displayTitle(title)).contains(norm(a))) return up
        val c = cleanArtist(uploader)
        return if (c != null && norm(c) == norm(a)) up else a
    }

    private val skipVideoRx = Regex("""(?i)1\s*시간|반복|1\s*hour|loop|playlist|모음|연주|inst|가사\s*없는""")

    private fun fromDescriptions(c: Context, videoId: String, p: Parsed, meta: String, sp: () -> BtLyricsSync.Speech? = { null }): Lyrics? {
        fun fromVideo(id: String, song: String): Lyrics? {
            val d = YtMusic.videoDescription(c, id) ?: return null
            val t = descriptionLyrics(d, song)?.takeIf { scriptOk(meta, it) } ?: return null
            // 다른 영상 설명의 가사는 이 영상 자막과 '맞아야' 씀 (안 맞는 정도로는 부족 — 같은 제목 다른 곡 가사가 붙던 것,
            // 진영&최유리 '생각을 멈추다 보면'). 자막이 넉넉한데 겹치는 데가 적으면 버림.
            if (id != videoId) {
                val m = BtLyricsSync.match(t.lines().map { Line(-1, it) }, sp())
                if (m != null && m.asr >= 60 && m.short < 0.2f) return null
            }
            return Lyrics(t.lines().map { Line(-1, it) }, false, "영상 설명")
        }
        // 1) 지금 트는 영상  2) '가수 곡' 으로 찾은 영상들 (곡 이름이 제목에 있는 것만, 가수 채널·커버 아닌 것 먼저)
        fromVideo(videoId, p.songs.firstOrNull().orEmpty())?.let { return it }
        val na = p.artist?.let { norm(it) }.orEmpty()
        val tried = hashSetOf(videoId)
        for (song in p.songs.take(2)) {
            val ns = norm(song)
            if (ns.length < 2 || (na.isNotEmpty() && ns == na)) continue
            val cands = runCatching { YtMusic.searchVideos(c, listOfNotNull(p.artist, song).joinToString(" ")) }.getOrNull().orEmpty()
                .filter { it.id !in tried && norm(it.title).contains(ns) && !skipVideoRx.containsMatchIn(it.title) }
                .sortedByDescending { (if (na.isNotEmpty() && norm(it.channel).contains(na)) 2 else 0) + (if (coverWordRx.containsMatchIn(it.title)) 0 else 1) }
                .take(4)
            for (v in cands) { tried += v.id; fromVideo(v.id, song)?.let { return it } }
        }
        return null
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[\\s\\p{Punct}「」『』（）・]"), "")

    private class Cand(val o: org.json.JSONObject, val score: Int, val script: Boolean, val nameOk: Boolean, val cardOk: Boolean) {
        var m: BtLyricsSync.Match? = null
    }

    /** 시간 붙은 가사 → 줄들. 한 줄 앞에 시각이 여러 개([00:01.00][00:20.00]가사)면 그 시각마다 같은 가사 한 줄씩 */
    private fun syncedLines(synced: String): List<Line> = synced.lines().flatMap { raw ->
        var l = raw
        val times = ArrayList<Long>()
        while (true) {
            val m = leadTime.find(l) ?: break
            val (mm, ss, frac) = m.destructured
            val f = if (frac.isEmpty()) 0 else (frac + "00").take(3).toInt()
            times += mm.toLong() * 60_000 + ss.toLong() * 1000 + f
            l = l.substring(m.range.last + 1)
        }
        val text = l.trim()
        times.map { Line(it, text.ifBlank { "♪" }) }
    }.sortedBy { it.ms }

    /**
     * JSON 글자 값. 값이 null 이면 빈 글자 — 안드로이드 optString 은 null 을 글자 "null" 로 줌.
     * (시간 없는 가사만 있는 곡은 syncedLyrics 가 null 이라 가사가 "null" 네 글자로 읽혀
     *  '한글 노래인데 가사에 한글이 없음'으로 버려졌음 — 볼빨간사춘기 '나의 사춘기에게' 등)
     */
    private fun org.json.JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k)

    /** 'JP ver.' 'English Version' '日本語ver' 처럼 다른 말로 부른 판 */
    private val langVerRx = Regex("""(?i)\b(?:jp|jpn|japanese|japan|eng|english|cn|chinese|kor|korean)\.?\s*(?:ver|version)\b|日本語\s*ver|일본어\s*(?:ver|버전)|영어\s*(?:ver|버전)""")

    private fun linesOf(o: org.json.JSONObject): List<Line> {
        val synced = o.str("syncedLyrics")
        if (synced.isNotBlank()) syncedLines(synced).takeIf { it.isNotEmpty() }?.let { return it }
        return o.str("plainLyrics").lines().map { Line(-1, it) }
    }

    private fun lrclibSearch(q: String): JSONArray? {
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder().addQueryParameter("q", q).build()
        val req = Request.Builder().url(url).header("User-Agent", "GyulTube (github.com/minedchobo/gyultube)").build()
        return http.newCall(req).execute().use { if (!it.isSuccessful) null else JSONArray(it.body.string()) }
    }

    private val lrcTimeRx = Regex("""\[[^\]]*]""")
    private val instRx = Regex("""(?i)\binst\b|instrumental|\bmr\b|karaoke|반주""")

    /** 가사 앞부분의 두 글자 묶음 (같은 노래 가사인지 견주기용) */
    private fun gist(t: String): Set<String> {
        val x = norm(t.replace(lrcTimeRx, "")).take(300)
        return if (x.length < 2) emptySet() else (0 until x.length - 1).mapTo(HashSet()) { x.substring(it, it + 2) }
    }

    private fun sameText(a: Set<String>, b: Set<String>): Boolean {
        if (a.size < 20 || b.size < 20) return false
        return a.count { it in b }.toFloat() / minOf(a.size, b.size) >= 0.6f
    }

    /**
     * 곡 이름이 LRCLIB 에 다른 말로 올라가 있을 때 (영어 'why break up?' ↔ 한글 '우리 왜 헤어져야 해'):
     * 곡 이름으로 찾은 같은 노래(리메이크 등 — 가수·길이가 달라 못 씀)의 가사를 실마리로,
     * 그 가수 곡 중 길이가 맞고 가사가 같은 것을 고름.
     */
    private fun byArtistSameLyrics(title: String, artist: String, durationSec: Long): Lyrics? {
        if (durationSec <= 0) return null
        val nt = norm(title); val na = norm(artist)
        if (nt.length < 3 || na.length < 2) return null
        val refArr = lrclibSearch(title) ?: return null
        val refs = (0 until refArr.length()).mapNotNull { refArr.optJSONObject(it) }
            .filter { o -> norm(o.optString("trackName")).contains(nt) }
            .map { o -> gist(o.str("syncedLyrics").ifBlank { o.str("plainLyrics") }) }
            .filter { it.size >= 20 }
        if (refs.isEmpty()) return null
        val arr = lrclibSearch(artist) ?: return null
        var best: org.json.JSONObject? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("instrumental") || instRx.containsMatchIn(o.optString("trackName"))) continue
            val an = norm(o.optString("artistName"))
            if (an.length < 2 || !(an.contains(na) || na.contains(an))) continue
            val d = o.optDouble("duration", 0.0)
            if (d <= 0 || kotlin.math.abs(d - durationSec) > 8) continue
            val synced = o.str("syncedLyrics")
            val text = synced.ifBlank { o.str("plainLyrics") }
            if (text.isBlank()) continue
            val g = gist(text)
            if (refs.none { sameText(it, g) }) continue
            val sc = (if (synced.isNotBlank()) 20 else 0) - kotlin.math.abs(d - durationSec).toInt()
            if (sc > bestScore) { best = o; bestScore = sc }
        }
        val o = best ?: return null
        val d = o.optDouble("duration", 0.0)
        val name = o.optString("artistName") + " - " + o.optString("trackName")
        val synced = o.str("syncedLyrics")
        if (synced.isNotBlank()) {
            val lines = syncedLines(synced)
            if (lines.isNotEmpty()) return Lyrics(lines, true, "LRCLIB", loose = kotlin.math.abs(d - durationSec) > 3, name = name)
        }
        val plain = o.str("plainLyrics")
        return if (plain.isNotBlank()) Lyrics(plain.lines().map { Line(-1, it) }, false, "LRCLIB", name = name) else null
    }

    /**
     * LRCLIB 에서 찾기. 고르는 순서:
     *  1) 이 영상 소리(자동 자막)와 맞춰 봐서 엉뚱한 곡은 뺌 (3글자 이상 연달아 맞는 데가 거의 없음)
     *  2) 소리와 맞는 게 있으면 그것들 중에서만 (길이·글자 종류가 달라도 — 한글 제목 영상의 영어 노래 등)
     *  3) 맞춰 볼 수 없으면 글자 종류가 맞고, 가수를 알면 곡 이름이나 가수 이름이 맞는 것만
     *     ('앙코르' 채널 커버마다 YOASOBI 'アンコール' 가사가 붙던 것)
     *  expect = 유튜브가 소리로 알아본 곡(이름, 가수) — 있으면 맞춰 볼 수 없을 때 이 곡이나 이 가수 것만
     */
    private fun lrclibQuery(
        title: String, artist: String?, durationSec: Long, strictLength: Boolean, meta: String,
        sp: () -> BtLyricsSync.Speech?, needTrack: Boolean = false, cover: Boolean = false,
        expect: Pair<String, String>? = null
    ): Lyrics? {
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", listOfNotNull(title, artist).joinToString(" ")).build()
        val req = Request.Builder().url(url).header("User-Agent", "GyulTube (github.com/minedchobo/gyultube)").build()
        val arr = http.newCall(req).execute().use { if (!it.isSuccessful) return null; JSONArray(it.body.string()) }
        if (arr.length() == 0) return null
        val cands = ArrayList<Cand>()
        val nt = norm(title)
        val na = artist?.let { norm(it) }.orEmpty()
        // 제목으로만 찾을 땐 같은 곡이 여러 번 올라온 것(=잘 알려진 원곡)을 먼저 (커버 가수 이름으론 안 나올 때)
        val dup = HashMap<String, Int>()
        if (artist == null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o ->
            val k = norm(o.optString("artistName"))
            dup[k] = (dup[k] ?: 0) + 1
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("instrumental")) continue
            val track = norm(o.optString("trackName"))
            val trackOk = nt.isNotEmpty() && (track.contains(nt) || (track.length >= 2 && nt.contains(track)))
            // 제목만으로 찾았으면 곡 이름이 맞아야 함 (비슷한 다른 노래 가사가 붙지 않게)
            if ((artist == null || needTrack) && nt.isNotEmpty() && !trackOk) continue
            val text = o.str("syncedLyrics").ifBlank { o.str("plainLyrics") }
            if (text.isBlank()) continue
            val an = norm(o.optString("artistName"))
            val artistOk = na.length >= 2 && an.length >= 2 && (na.contains(an) || an.contains(na))
            val d = o.optDouble("duration", 0.0)
            var score = 0
            if (durationSec > 0 && d > 0) score += if (kotlin.math.abs(d - durationSec) <= 6) 50
                else if (!strictLength && kotlin.math.abs(d - durationSec) <= 40) 10 else if (strictLength) -30 else -5
            if (o.str("syncedLyrics").isNotBlank()) score += 20
            if (o.str("plainLyrics").isNotBlank()) score += 5
            // 곡 이름에 'JP ver.' 같은 다른 말 판 표시가 있는데 이 영상 제목엔 없으면 뒤로 ('To My Youth' 에 일본어판 가사가 붙던 것)
            if (langVerRx.containsMatchIn(o.optString("trackName") + " " + o.str("albumName")) && !langVerRx.containsMatchIn(meta)) score -= 40
            if (track.contains(nt)) score += 10
            if (artistOk) score += 10
            if (artist == null) score += minOf(25, ((dup[an] ?: 1) - 1) * 5)
            fun near(a: String, b: String) = a.length >= 2 && b.length >= 2 && (a.contains(b) || b.contains(a))
            val cardOk = expect == null || near(track, norm(expect.first.replace(bracketRx, " "))) || near(an, norm(expect.second))
            cands += Cand(o, score, scriptOk(meta, text), artist == null || trackOk || artistOk, cardOk)
        }
        if (cands.isEmpty()) return null
        cands.sortByDescending { it.score }
        val s = sp()
        if (s != null) cands.take(8).forEach { c -> c.m = runCatching { BtLyricsSync.match(linesOf(c.o), s) }.getOrNull() }
        val heard = cands.any { it.m?.right == true }
        // 가수 없이 곡 이름만으로 찾은 건 길이까지 맞아야 (김시원 '열대야'(2:22)에 여자친구 '열대야'(3:36) 가사가 붙던 것)
        fun lenOk(c: Cand): Boolean {
            if (artist != null || !strictLength || cover || durationSec <= 0) return true
            val d = c.o.optDouble("duration", 0.0)
            return d <= 0 || kotlin.math.abs(d - durationSec) <= 8
        }
        val ok = cands.filter { c ->
            val m = c.m
            when {
                m?.wrong == true -> false
                heard -> m?.right == true
                else -> c.script && c.nameOk && c.cardOk && lenOk(c)
            }
        }
        // 소리와 맞으면 길이 차이로 깎인 점수는 돌려주고, 더 잘 맞을수록(시간까지 고르게 맞을수록) 먼저
        fun total(c: Cand): Int {
            val m = c.m?.takeIf { it.right } ?: return c.score
            val back = if (durationSec > 0 && kotlin.math.abs(c.o.optDouble("duration", 0.0) - durationSec) > 6) 40 else 0
            return c.score + back + (m.short * 60).toInt() + (if (m.cons >= 0) (m.cons * 30).toInt() else 0)
        }
        val pick = ok.maxByOrNull { total(it) } ?: return null
        if (total(pick) < 0) return null
        val o = pick.o
        val d = o.optDouble("duration", 0.0)
        val loose = cover || durationSec <= 0 || d <= 0 || kotlin.math.abs(d - durationSec) > 3
        val name = o.optString("artistName") + " - " + o.optString("trackName")
        val synced = o.str("syncedLyrics")
        if (synced.isNotBlank()) {
            val lines = syncedLines(synced)
            if (lines.isNotEmpty()) return Lyrics(lines, true, "LRCLIB", loose = loose, name = name)
        }
        val plain = o.str("plainLyrics")
        if (plain.isNotBlank()) return Lyrics(plain.lines().map { Line(-1, it) }, false, "LRCLIB", name = name)
        return null
    }
}
