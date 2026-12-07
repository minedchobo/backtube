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
 * 뮤직비디오 제목은 「곡명」, (Official MV) 같은 걸 떼어 내고 찾음.
 */
object BtLyrics {
    /** 글자마다 붙은 시각(<00:01.539>)은 지움 — 화면에 그대로 보였음 */
    class Line(val ms: Long, text: String) {
        val text: String = stripWordTimes(text).ifBlank { if (text.isBlank()) text else "♪" }
    }

    private val wordTime = Regex("""\s*<\d+:\d+(?:[.:]\d+)?>\s*""")
    private val leadTime = Regex("""^\s*\[(\d+):(\d+)(?:[.:](\d+))?]""")

    /** "恋に<00:07.910>なって" → "恋になって" (앞뒤에 띄어쓰기가 있었으면 하나만 남김) */
    fun stripWordTimes(t: String): String =
        t.replace(wordTime) { m -> if (m.value.first().isWhitespace() || m.value.last().isWhitespace()) " " else "" }.trim()
    class Lyrics(val lines: List<Line>, val synced: Boolean, val source: String)

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
    private val cache = HashMap<String, Lyrics?>()

    /** 백그라운드에서. 못 찾으면 null */
    fun get(c: Context, videoId: String, title: String, artist: String?, durationSec: Long): Lyrics? {
        if (cache.containsKey(videoId)) return cache[videoId]
        val r = runCatching { lrclib(title, artist, durationSec) }.getOrNull()
            ?: runCatching { YtMusic.lyrics(c, videoId) }.getOrNull()?.let { plain ->
                Lyrics(plain.lines().map { Line(-1, it) }, false, "YouTube Music")
            }
        cache[videoId] = r
        return r
    }

    private val coverRx = Regex("(?i)cover|歌ってみた|커버|covered by|弾き語り")

    /** 커버 영상이면 (원곡명, 원곡 가수) — 예: 'あぶく(ヨルシカ)／ダズビー COVER', '千鳥 (Chidori ; Yorushika) ／DAZBEE' */
    fun coverParts(t: String): Pair<String, String?>? {
        if (!coverRx.containsMatchIn(t)) return null
        val m = Regex("^\\s*(?:【[^】]*】\\s*)?([^(（\\[/／|]+?)\\s*[(（]([^)）]+)[)）]").find(t) ?: return null
        val song = m.groupValues[1].trim()
        val inner = m.groupValues[2].trim()
        val artist = inner.split(';', '；').last().trim().takeIf { it.isNotEmpty() && !coverRx.containsMatchIn(it) }
        return if (song.isNotEmpty()) song to artist else null
    }

    /** 영상 제목 → 곡명 */
    fun cleanTitle(t: String): String {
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

    /** 음악 화면에 보일 곡 이름 (스포티파이처럼 '가수 - '·'(Official Video)' 뺌). 이상하면 원래 제목 */
    fun displayTitle(t: String?): String {
        if (t.isNullOrBlank()) return t.orEmpty()
        // 'Golden | KPop Demon Hunters' 처럼 | 뒤는 대개 프로그램·채널 이름
        val head = t.substringBefore(" | ").ifBlank { t }
        var s = cleanTitle(head).trim { it.isWhitespace() || it == '-' || it == '_' || it == '|' || it == '·' }
            .replace(Regex("\\s+(['’\"”])"), "$1")
        // '뛰어' / “Golden” 처럼 따옴표로만 싸여 있으면 벗김
        val q = "'‘’\"“”"
        if (s.length >= 3 && s.first() in q && s.last() in q) s = s.substring(1, s.length - 1).trim()
        return if (s.length < 2) t else s
    }

    fun cleanArtist(a: String?): String? = a
        ?.replace(Regex("(?i)\\s*-\\s*topic|official|vevo|チャンネル|channel|\\s+and\\s+.*$"), "")
        ?.trim()?.ifEmpty { null }

    private fun lrclib(rawTitle: String, rawArtist: String?, durationSec: Long): Lyrics? {
        // 커버면 원곡 이름·원곡 가수로 찾고, 길이 차이는 크게 따지지 않음
        val cover = coverParts(rawTitle)
        if (cover != null) {
            lrclibQuery(cover.first, cover.second, durationSec, strictLength = false)?.let { return it }
            return lrclibQuery(cover.first, null, durationSec, strictLength = false)
        }
        return lrclibQuery(cleanTitle(rawTitle), cleanArtist(rawArtist), durationSec, strictLength = true)
            ?: lrclibQuery(cleanTitle(rawTitle), null, durationSec, strictLength = true)
    }

    private fun lrclibQuery(title: String, artist: String?, durationSec: Long, strictLength: Boolean): Lyrics? {
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", listOfNotNull(title, artist).joinToString(" ")).build()
        val req = Request.Builder().url(url).header("User-Agent", "GyulTube (github.com/minedchobo/backtube)").build()
        val arr = http.newCall(req).execute().use { if (!it.isSuccessful) return null; JSONArray(it.body.string()) }
        if (arr.length() == 0) return null
        // 길이가 비슷하고(±6초) 시간 붙은 가사가 있는 것 먼저
        var best: org.json.JSONObject? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("instrumental")) continue
            val d = o.optDouble("duration", 0.0)
            var score = 0
            if (durationSec > 0 && d > 0) score += if (kotlin.math.abs(d - durationSec) <= 6) 50
                else if (!strictLength && kotlin.math.abs(d - durationSec) <= 40) 10 else if (strictLength) -30 else -5
            if (o.optString("syncedLyrics").isNotBlank()) score += 20
            if (o.optString("plainLyrics").isNotBlank()) score += 5
            if (o.optString("trackName").contains(title, ignoreCase = true)) score += 10
            if (score > bestScore) { bestScore = score; best = o }
        }
        val o = best ?: return null
        if (bestScore < 0) return null
        val synced = o.optString("syncedLyrics")
        if (synced.isNotBlank()) {
            // 한 줄 앞에 시각이 여러 개([00:01.00][00:20.00]가사)면 그 시각마다 같은 가사 한 줄씩
            val lines = synced.lines().flatMap { raw ->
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
            if (lines.isNotEmpty()) return Lyrics(lines, true, "LRCLIB")
        }
        val plain = o.optString("plainLyrics")
        if (plain.isNotBlank()) return Lyrics(plain.lines().map { Line(-1, it) }, false, "LRCLIB")
        return null
    }
}
