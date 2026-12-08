package org.schabi.newpipe.backtube

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 귤튜브 가사 시간 맞추기.
 * 영상의 자막(유튜브가 소리를 듣고 만든 자동 자막 = 낱말마다 시각이 있음)에 가사 글자를 차례대로 맞춰 봐서
 *  - 시간 붙은 가사가 이 영상과 어긋나 있으면(뮤비 앞에 연기 장면이 있는 등) 이 영상에 맞게 옮기고
 *  - 시간이 없는 가사에도 줄마다 시각을 붙이고
 *  - 엉뚱한 곡의 가사인지 가려냄 (맞는 글자가 거의 없음)
 * 영상 주인이 올린 같은 언어 자막(공식 가사 자막)이 있으면 그걸 가사로 씀 — 이 영상에 딱 맞는 공식 가사.
 */
object BtLyricsSync {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()

    class Track(val lang: String, val asr: Boolean, val url: String)

    /** 자막에서 뽑은 글자 하나하나와 그 시각 */
    class Speech(val lang: String, val chars: CharArray, val times: LongArray)

    class Captions(val tracks: List<Track>) {
        var speech: Speech? = null
    }

    // ---------- 자막 가져오기 ----------

    fun captions(c: Context, videoId: String): Captions? = runCatching {
        val tracks = tracks(c, videoId) ?: return null
        val cap = Captions(tracks)
        tracks.firstOrNull { it.asr }?.let { t ->
            val cues = cues(t.url, words = true)
            if (cues.isNotEmpty()) cap.speech = speech(t.lang, cues)
        }
        cap
    }.getOrNull()

    private fun tracks(c: Context, videoId: String): List<Track>? {
        val hl = Locale.getDefault().language.ifEmpty { "ko" }
        val gl = Locale.getDefault().country.ifEmpty { "KR" }
        val clients = listOf(
            Triple(
                JSONObject().put("clientName", "ANDROID").put("clientVersion", "20.10.38").put("androidSdkVersion", 34),
                "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip", "3"
            ),
            Triple(
                JSONObject().put("clientName", "IOS").put("clientVersion", "20.10.4").put("deviceModel", "iPhone16,2"),
                "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3 like Mac OS X)", "5"
            )
        )
        for ((client, ua, id) in clients) {
            client.put("hl", hl).put("gl", gl)
            val body = JSONObject().put("videoId", videoId).put("context", JSONObject().put("client", client))
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", ua).header("X-Youtube-Client-Name", id)
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val json = runCatching { http.newCall(req).execute().use { if (it.isSuccessful) JSONObject(it.body.string()) else null } }.getOrNull()
                ?: continue
            if (json.optJSONObject("playabilityStatus")?.optString("status") != "OK") continue
            val arr = json.optJSONObject("captions")?.optJSONObject("playerCaptionsTracklistRenderer")?.optJSONArray("captionTracks")
                ?: return emptyList()
            val out = ArrayList<Track>()
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val url = t.optString("baseUrl").ifEmpty { continue }
                out += Track(t.optString("languageCode"), t.optString("kind") == "asr", url)
            }
            return out
        }
        return null
    }

    class Cue(val ms: Long, val text: String)

    private val pRx = Regex("""<p\s+t="(\d+)"[^>]*>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
    private val sRx = Regex("""<s(?:\s+t="(\d+)")?[^>]*>(.*?)</s>""", RegexOption.DOT_MATCHES_ALL)
    private val tagRx = Regex("<[^>]+>")
    private val entRx = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos);")

    private fun unescape(s: String) = entRx.replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
            else -> runCatching {
                String(Character.toChars(if (e.startsWith("#x")) e.substring(2).toInt(16) else e.substring(1).toInt()))
            }.getOrDefault("")
        }
    }

    /** 자막(srv3) → (시각, 글). words = 낱말마다 따로 (자동 자막) */
    private fun cues(url: String, words: Boolean): List<Cue> {
        val u = url.replace(Regex("&fmt=[^&]*"), "") + "&fmt=srv3"
        val xml = http.newCall(Request.Builder().url(u).header("User-Agent", "Mozilla/5.0").build()).execute()
            .use { if (it.isSuccessful) it.body.string() else "" }
        val out = ArrayList<Cue>()
        for (p in pRx.findAll(xml)) {
            val t = p.groupValues[1].toLong()
            val body = p.groupValues[2]
            val segs = sRx.findAll(body).toList()
            if (words && segs.isNotEmpty()) {
                for (s in segs) {
                    val tx = unescape(tagRx.replace(s.groupValues[2], ""))
                    if (tx.isNotBlank()) out += Cue(t + (s.groupValues[1].toLongOrNull() ?: 0L), tx)
                }
            } else {
                val tx = unescape(tagRx.replace(body.replace(Regex("<br\\s*/?>"), "\n"), "")).trim()
                if (tx.isNotBlank()) out += Cue(t, tx)
            }
        }
        return out
    }

    // ---------- 글자 맞추기 ----------

    private fun normChar(ch: Char): Char {
        var c = ch
        if (c.code in 0xFF01..0xFF5E) c = (c.code - 0xFEE0).toChar()  // 전각 → 반각
        c = c.lowercaseChar()
        if (c.code in 0x30A1..0x30F6) c = (c.code - 0x60).toChar()   // 가타카나 → 히라가나
        return c
    }

    private fun keep(c: Char) = Character.isLetterOrDigit(c)

    private val bracketRx = Regex("""\[[^\]]*]|［[^］]*］""")
    /** 자막 속 제작진 줄 ('Vocal : ikura', 'Director: …', '作詞：…') */
    private val creditRx = Regex("""(?i)^\s*(?:vocal|music|words|lyrics?|composer?|arrange\w*|illust\w*|director|movie|animation|mix|mastering|guitar|bass|drums?|piano|produc\w*|作詞|作曲|編曲|歌|映像|監督|イラスト|작사|작곡|편곡|노래|감독)[^:：]{0,20}[:：]""")
    /** 괄호로 싼 로마자 줄 '(Sugite yuku toki no naka)' — 일본어·한국어 곡의 발음 표기 */
    private val romajiRx = Regex("""^[(（][\p{IsLatin}\s'’,.!?~\-/]+[)）]$""")

    internal fun speech(lang: String, cues: List<Cue>): Speech? {
        val cs = StringBuilder()
        val ts = ArrayList<Long>()
        for ((i, w) in cues.withIndex()) {
            val text = Normalizer.normalize(bracketRx.replace(w.text, ""), Normalizer.Form.NFKC)
            val chars = text.filter { keep(it) }
            if (chars.isEmpty()) continue
            val next = cues.getOrNull(i + 1)?.ms ?: (w.ms + 400)
            val span = (next - w.ms).coerceIn(80, 1500)
            for ((k, ch) in chars.withIndex()) {
                cs.append(normChar(ch)); ts += w.ms + span * k / chars.length
            }
        }
        if (cs.length < 40) return null
        return Speech(lang, cs.toString().toCharArray(), ts.toLongArray())
    }

    class Fit(val ratio: Float, val lineMs: LongArray, val confident: BooleanArray)

    /**
     * 가사 줄들을 자막 글자에 차례대로 맞춤 (앞뒤로 남는 자막은 공짜, 반복되는 후렴도 차례대로).
     * ratio = 가사 글자 중 자막과 맞은 비율. 맞은 줄(confident)은 그 줄이 시작한 시각.
     */
    fun fit(lines: List<String>, sp: Speech): Fit? {
        val lc = StringBuilder()
        val lineOf = ArrayList<Int>()
        val posIn = ArrayList<Int>()
        val tot = IntArray(lines.size)
        for ((li, l) in lines.withIndex()) {
            for (ch in Normalizer.normalize(l, Normalizer.Form.NFKC)) if (keep(ch)) {
                lc.append(normChar(ch)); lineOf += li; posIn += tot[li]; tot[li]++
            }
        }
        val n = lc.length
        val m = sp.chars.size
        if (n < 10 || m < 40 || n.toLong() * m > 9_000_000L) return null
        val w = m + 1
        val tb = ByteArray((n + 1) * w)
        var prev = IntArray(w)
        var cur = IntArray(w)
        for (i in 1..n) {
            cur[0] = prev[0] - 1; tb[i * w] = 2
            val li = lc[i - 1]
            for (j in 1..m) {
                val d = prev[j - 1] + if (li == sp.chars[j - 1]) 3 else -2
                val u = prev[j] - 1
                val l = cur[j - 1] - 1
                if (d >= u && d >= l) { cur[j] = d; tb[i * w + j] = 0 }
                else if (u >= l) { cur[j] = u; tb[i * w + j] = 2 }
                else { cur[j] = l; tb[i * w + j] = 1 }
            }
            val t = prev; prev = cur; cur = t
        }
        var j = 0
        for (x in 1..m) if (prev[x] > prev[j]) j = x
        var i = n
        val first = LongArray(lines.size) { -1 }
        val cnt = IntArray(lines.size)
        var matched = 0
        while (i > 0 && j > 0) {
            when (tb[i * w + j].toInt()) {
                0 -> {
                    if (lc[i - 1] == sp.chars[j - 1]) {
                        val li = lineOf[i - 1]
                        cnt[li]++; matched++
                        // 거꾸로 가므로 마지막에 남는 게 그 줄에서 가장 앞에 맞은 글자
                        first[li] = (sp.times[j - 1] - posIn[i - 1] * 120L).coerceAtLeast(0)
                    }
                    i--; j--
                }
                2 -> i--
                else -> j--
            }
        }
        val conf = BooleanArray(lines.size) { tot[it] > 0 && first[it] >= 0 && cnt[it] >= maxOf(2, (tot[it] * 0.3f).toInt()) }
        return Fit(matched.toFloat() / n, first, conf)
    }

    /** 자막을 믿을 만한지 (가사 글자와 같은 말로 알아들었는지) */
    fun usable(sp: Speech, lyrics: String): Boolean {
        val kana = lyrics.count { it.code in 0x3040..0x30FF }
        val hangul = lyrics.count { it.code in 0xAC00..0xD7A3 }
        val letters = lyrics.count { it.isLetter() }.coerceAtLeast(1)
        val l = sp.lang.substringBefore('-')
        return when {
            kana * 10 >= letters -> l == "ja"
            hangul * 5 >= letters -> l == "ko"
            else -> l != "ja" && l != "ko" && l != "zh"
        }
    }

    /**
     * 가사를 이 영상에 맞춤. 맞지 않으면 그대로.
     * 시간 붙은 가사 → 가까운 맞은 줄들의 어긋난 정도(가운데 값)만큼 옮김. 시간 없는 가사 → 줄마다 시각을 붙임.
     */
    fun retime(l: BtLyrics.Lyrics, sp: Speech): BtLyrics.Lyrics? {
        val texts = l.lines.map { it.text }
        val f = fit(texts, sp) ?: return null
        val confIdx = texts.indices.filter { f.confident[it] }
        val nonBlank = texts.count { it.isNotBlank() && it != "♪" }.coerceAtLeast(1)
        if (f.ratio < 0.25f || confIdx.size < maxOf(3, (nonBlank * 0.3f).toInt())) return null
        val ms = LongArray(texts.size)
        if (l.synced) {
            for (i in texts.indices) {
                val near = confIdx.sortedBy { kotlin.math.abs(it - i) }.take(5)
                val d = near.map { f.lineMs[it] - l.lines[it].ms }.sorted()
                ms[i] = (l.lines[i].ms + d[d.size / 2]).coerceAtLeast(0)
            }
        } else {
            for (i in texts.indices) {
                if (f.confident[i]) { ms[i] = f.lineMs[i]; continue }
                val p = confIdx.lastOrNull { it < i }
                val q = confIdx.firstOrNull { it > i }
                ms[i] = when {
                    p != null && q != null -> f.lineMs[p] + (f.lineMs[q] - f.lineMs[p]) * (i - p) / (q - p)
                    p != null -> f.lineMs[p] + 3000L * (i - p)
                    q != null -> (f.lineMs[q] - 3000L * (q - i)).coerceAtLeast(0)
                    else -> 0
                }
            }
            // 빈 줄은 다음 줄과 같은 시각 (빈 줄이 '지금 줄'로 밝아지지 않게)
            for (i in texts.indices.reversed()) if (texts[i].isBlank() && i + 1 < texts.size) ms[i] = ms[i + 1]
        }
        for (i in 1 until ms.size) if (ms[i] < ms[i - 1]) ms[i] = ms[i - 1]
        // 이미 잘 맞던 시간 붙은 가사는 그대로 (자동 자막 시각의 작은 흔들림을 옮기지 않게)
        if (l.synced && texts.indices.all { kotlin.math.abs(ms[it] - l.lines[it].ms) < 800 }) return null
        val lines = l.lines.mapIndexed { i, line -> BtLyrics.Line(ms[i], line.text) }
        return BtLyrics.Lyrics(lines, true, l.source)
    }

    /** 이 가사가 엉뚱한 곡 것인지 (자막을 믿을 만한데 맞는 글자가 거의 없음) */
    fun wrong(text: String, sp: Speech?): Boolean {
        if (sp == null || sp.chars.size < 150 || !usable(sp, text)) return false
        val f = fit(text.lines(), sp) ?: return false
        return f.ratio < 0.1f
    }

    /** 맞는 정도 (0~1, 못 재면 null) */
    fun score(text: String, sp: Speech?): Float? {
        if (sp == null || !usable(sp, text)) return null
        return fit(text.lines(), sp)?.ratio
    }

    /** 글자로 짐작한 말 (ja/ko, 라틴 글자면 "latin", 모르면 null) */
    fun langOf(text: String): String? {
        val kana = text.count { it.code in 0x3040..0x30FF }
        val hangul = text.count { it.code in 0xAC00..0xD7A3 }
        val latin = text.count { it in 'a'..'z' || it in 'A'..'Z' }
        return when {
            kana > 0 && kana * 20 >= text.length -> "ja"
            hangul > 0 && hangul * 10 >= text.length -> "ko"
            latin * 2 >= text.length -> "latin"
            else -> null
        }
    }

    private fun langFits(trackLang: String, lang: String) = trackLang.substringBefore('-').let { l ->
        if (lang == "latin") l != "ja" && l != "ko" && !l.startsWith("zh") else l == lang
    }

    /**
     * 영상 주인이 올린 자막 중 곡과 같은 말 = 공식 가사 자막 (이 영상에 시간이 딱 맞음).
     * 다른 데서 찾은 가사(ref)가 있으면 그것과 글이 맞아야(번역 자막이 아니어야) 씀.
     * 없으면 제목에 가나·한글이 있어 곡의 말이 분명할 때만.
     */
    fun officialCaptions(cap: Captions, ref: BtLyrics.Lyrics?, meta: String): BtLyrics.Lyrics? {
        val lang = if (ref != null) langOf(ref.lines.joinToString("") { it.text }) else langOf(meta)?.takeIf { it != "latin" }
        lang ?: return null
        for (t in cap.tracks.filter { !it.asr && langFits(it.lang, lang) }.take(3)) {
            val cues = runCatching { cues(t.url, words = false) }.getOrNull() ?: continue
            val lines = cues.flatMap { cue ->
                Normalizer.normalize(cue.text, Normalizer.Form.NFKC).split('\n')
                    .map { it.trim().trim('♪', '♫', '♬', ' ') }
                    .filter { l -> l.isNotBlank() && !bracketRx.matches(l) && !creditRx.containsMatchIn(l) && !(lang != "latin" && romajiRx.matches(l)) }
                    .map { BtLyrics.Line(cue.ms, it) }
            }
            if (lines.size < 6) continue
            val text = lines.joinToString("\n") { it.text }
            if (!BtLyrics.scriptOk(meta, text)) continue
            if (ref != null) {
                // 자막 글을 '말소리'로 삼아 찾은 가사와 맞춰 봄 — 같은 가사여야 함 (번역 자막이 아님)
                val sp = speech(t.lang, lines.map { Cue(it.ms, it.text) }) ?: continue
                val f = fit(ref.lines.map { it.text }, sp) ?: continue
                if (f.ratio < 0.5f) continue
                // 글은 찾은 가사(깔끔한 줄 나눔), 시간은 이 영상 자막에서 (팬 자막엔 로마자·제작진 줄이 섞여 있기도 함)
                return retime(ref, sp) ?: ref
            }
            return BtLyrics.Lyrics(lines, true, "유튜브 자막")
        }
        return null
    }
}
