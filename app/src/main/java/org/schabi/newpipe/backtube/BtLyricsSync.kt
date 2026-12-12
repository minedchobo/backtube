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
    /** exact = 자막 조각 맨 앞 글자 (시각이 정확함. 조각 안 뒤 글자들은 시각을 고르게 펴서 짐작한 것) */
    class Speech(val lang: String, val chars: CharArray, val times: LongArray, val exact: BooleanArray = BooleanArray(chars.size) { true })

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
        val ex = ArrayList<Boolean>()
        // 말소리가 있는 조각만 ('[音楽]' 같은 건 빼고)
        val said = cues.mapNotNull { w ->
            val chars = Normalizer.normalize(bracketRx.replace(w.text, ""), Normalizer.Form.NFKC).filter { keep(it) }
            if (chars.isEmpty()) null else w.ms to chars
        }
        for ((i, x) in said.withIndex()) {
            val (at, chars) = x
            // 조각 하나가 한참 부른 걸 통째로 적은 것도 있음 (일본어 자동 자막: 10초 넘는 몇 줄이 한 조각) →
            // 다음 말소리 조각까지 고르게 펴되, 부르는 빠르기(한 글자 0.22초)보다 느리게는 안 폄.
            // 예전엔 바로 뒤 '[音楽]' 표시까지 1.5초 안에 몰아넣어 뒷줄들이 몇 초씩 앞당겨졌음
            val next = said.getOrNull(i + 1)?.first ?: (at + chars.length * 220L)
            val span = (next - at).coerceIn(80, maxOf(1500L, chars.length * 220L))
            for ((k, ch) in chars.withIndex()) {
                cs.append(normChar(ch))
                ts += at + span * k / chars.length
                ex += k < 2
            }
        }
        if (cs.length < 40) return null
        return Speech(lang, cs.toString().toCharArray(), ts.toLongArray(), ex.toBooleanArray())
    }

    /** run = 가사 글자 중 3글자 이상 연달아 맞은 비율 (우연히 한 글자씩 맞은 건 빼고 — 엉뚱한 곡 가려내기에 씀) */
    class Fit(
        val ratio: Float,
        val lineMs: LongArray,
        val confident: BooleanArray,
        val run: Float = 0f,
        val runChars: Int = 0,
        val n: Int = 0,
        /** 줄 시작 시각을 자막 조각 맨 앞 글자(정확한 시각)로 잡은 것, 없으면 -1 */
        val anchorMs: LongArray = LongArray(0)
    )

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
        val anchor = LongArray(lines.size) { -1 }
        val anchorPos = IntArray(lines.size) { Int.MAX_VALUE }
        val cnt = IntArray(lines.size)
        var matched = 0
        var inRuns = 0
        var streak = 0
        while (i > 0 && j > 0) {
            val step = tb[i * w + j].toInt()
            val hit = step == 0 && lc[i - 1] == sp.chars[j - 1]
            if (hit) streak++ else {
                if (streak >= 3) inRuns += streak
                streak = 0
            }
            when (step) {
                0 -> {
                    if (hit) {
                        val li = lineOf[i - 1]
                        cnt[li]++; matched++
                        // 거꾸로 가므로 마지막에 남는 게 그 줄에서 가장 앞에 맞은 글자
                        first[li] = (sp.times[j - 1] - posIn[i - 1] * 120L).coerceAtLeast(0)
                        // 줄 앞쪽(4글자 안)이 조각 맨 앞 글자와 맞은 것 중 가장 앞
                        if (sp.exact[j - 1] && posIn[i - 1] < 4 && posIn[i - 1] <= anchorPos[li]) {
                            anchorPos[li] = posIn[i - 1]
                            anchor[li] = (sp.times[j - 1] - posIn[i - 1] * 120L).coerceAtLeast(0)
                        }
                    }
                    i--; j--
                }
                2 -> i--
                else -> j--
            }
        }
        val conf = BooleanArray(lines.size) { tot[it] > 0 && first[it] >= 0 && cnt[it] >= maxOf(2, (tot[it] * 0.3f).toInt()) }
        if (streak >= 3) inRuns += streak
        return Fit(matched.toFloat() / n, first, conf, inRuns.toFloat() / n, inRuns, n, anchor)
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
     * 가사를 이 영상에 맞춤. 못 맞추면 null, 이미 맞으면 그대로(fitted).
     * 시간 붙은 가사 → 맞은 줄들의 어긋난 정도만큼 옮김(줄 사이는 이어 줌). 시간 없는 가사 → 줄마다 시각을 붙임.
     */
    fun retime(l: BtLyrics.Lyrics, sp: Speech): BtLyrics.Lyrics? {
        val texts = l.lines.map { it.text }
        val f = fit(texts, sp) ?: return null
        val confIdx = texts.indices.filter { f.confident[it] }
        val nonBlank = texts.count { it.isNotBlank() && it != "♪" }.coerceAtLeast(1)
        // 라이브·커버처럼 자동 자막이 드문드문이어도 연달아 맞은 글자가 많으면 믿음
        if ((f.ratio < 0.25f && short(f, sp) < 0.25f) || confIdx.size < maxOf(3, (nonBlank * 0.3f).toInt())) return null
        val ms = LongArray(texts.size)
        if (l.synced) {
            // 맞은 줄마다 어긋난 정도. 후렴이 반복되는 곡은 자막이 앞 후렴에 잘못 맞기도 함(-10초, -20초…) →
            // 가장 많은 줄이 모인 어긋남(±1.5초) 근처의 줄만 믿고, 그게 맞은 줄의 절반도 안 되면 자막을 못 믿음
            val sure = confIdx.filter { f.anchorMs[it] >= 0 }
            if (sure.size < 3) return null
            val all = sure.map { f.anchorMs[it] - l.lines[it].ms }
            val mode = all.maxByOrNull { c -> all.count { kotlin.math.abs(it - c) <= 1500 } } ?: return null
            val keep = sure.indices.filter { kotlin.math.abs(all[it] - mode) <= 3000 }
            if (keep.size < maxOf(3, (sure.size + 1) / 2)) return null
            val anchors = keep.map { sure[it] }
            val raw = keep.map { all[it] }
            // 앞뒤 믿는 줄과 셋의 가운데 값(한 줄 튀는 건 무시), 그 사이 줄은 원래 시각 비율대로 이어 줌
            val dk = LongArray(anchors.size) { k ->
                val w = listOfNotNull(raw.getOrNull(k - 1), raw[k], raw.getOrNull(k + 1)).sorted()
                w[w.size / 2]
            }
            for (i in texts.indices) {
                val p = anchors.indexOfLast { it <= i }
                val q = anchors.indexOfFirst { it >= i }
                val d = when {
                    p >= 0 && q >= 0 && anchors[p] != anchors[q] -> {
                        val t0 = l.lines[anchors[p]].ms
                        val t1 = l.lines[anchors[q]].ms
                        if (t1 > t0) dk[p] + (dk[q] - dk[p]) * (l.lines[i].ms - t0).coerceIn(0, t1 - t0) / (t1 - t0) else dk[p]
                    }
                    p >= 0 -> dk[p]
                    else -> dk[q]
                }
                ms[i] = (l.lines[i].ms + d).coerceAtLeast(0)
            }
        } else {
            // 맞은 줄들이 0.5초도 안 되게 몰려 있으면(반복 후렴이 한 곳에 몰려 맞음) 시각을 못 믿음
            val gaps = confIdx.zipWithNext { a, b -> f.lineMs[b] - f.lineMs[a] }
            if (gaps.isNotEmpty() && gaps.count { it < 500 } * 4 > gaps.size) return null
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
        if (l.synced && texts.indices.all { kotlin.math.abs(ms[it] - l.lines[it].ms) < 800 }) return BtLyrics.Lyrics(l.lines, true, l.source, fitted = true, name = l.name)
        val lines = l.lines.mapIndexed { i, line -> BtLyrics.Line(ms[i], line.text) }
        return BtLyrics.Lyrics(lines, true, l.source, fitted = true, name = l.name)
    }

    private fun short(f: Fit, sp: Speech) = f.runChars.toFloat() / minOf(f.n, sp.chars.size).coerceAtLeast(1)

    /**
     * 가사를 이 영상 소리(자동 자막)와 맞춰 본 결과.
     * short = 3글자 이상 연달아 맞은 글자 비율 (가사·자막 중 짧은 쪽 기준). 엉뚱한 곡은 우연히 한 글자씩만 맞아 거의 0.
     *  실제 곡 31개로 재 보니 맞는 곡 0.34~0.97, 다른 곡 0~0.14 (영어는 흔한 낱말 덕에 조금 높음).
     * cons = 시간 붙은 가사면 줄마다 어긋난 정도가 고른지 (같은 곡이면 0.8 넘음, 다른 곡이면 0.4 아래). 시간 없으면 -1.
     */
    class Match(val short: Float, val cons: Float, val asr: Int, val latin: Boolean) {
        /** 엉뚱한 곡 (자막이 넉넉한데 연달아 맞는 데가 거의 없음) */
        val wrong: Boolean
            get() = when {
                latin -> asr >= 150 && short < 0.2f && cons < 0.5f
                asr >= 150 -> short < 0.1f
                else -> asr >= 60 && short < 0.05f
            }

        /** 이 곡이 맞음 */
        val right: Boolean get() = asr >= 60 && short >= (if (latin) 0.3f else 0.25f)
    }

    fun match(lines: List<BtLyrics.Line>, sp: Speech?): Match? {
        if (sp == null) return null
        val texts = lines.map { it.text }
        if (!usable(sp, texts.joinToString("\n"))) return null
        val f = fit(texts, sp) ?: return null
        var cons = -1f
        val d = lines.indices.filter { f.confident[it] && lines[it].ms >= 0 }.map { f.lineMs[it] - lines[it].ms }.sorted()
        if (d.size >= 4) {
            val med = d[d.size / 2]
            cons = d.count { kotlin.math.abs(it - med) <= 2500 }.toFloat() / d.size
        }
        val l = sp.lang.substringBefore('-')
        return Match(short(f, sp), cons, sp.chars.size, l != "ja" && l != "ko" && !l.startsWith("zh"))
    }

    /** 이 가사가 엉뚱한 곡 것인지 */
    fun wrong(text: String, sp: Speech?): Boolean = match(text.lines().map { BtLyrics.Line(-1, it) }, sp)?.wrong == true

    // ---------- 다른 말로 부른 커버 ----------

    private fun bigrams(s: String): HashMap<Int, Int> {
        val m = HashMap<Int, Int>()
        for (i in 0 until s.length - 1) {
            val k = (s[i].code shl 16) or s[i + 1].code
            m[k] = (m[k] ?: 0) + 1
        }
        return m
    }

    /** 두 글의 글자 짝 겹침 (0~1) */
    private fun dice(a: HashMap<Int, Int>, an: Int, s: CharArray, from: Int, len: Int): Float {
        val to = minOf(s.size, from + len)
        if (to - from < 2 || an < 1) return 0f
        val b = HashMap<Int, Int>()
        for (i in from until to - 1) {
            val k = (s[i].code shl 16) or s[i + 1].code
            b[k] = (b[k] ?: 0) + 1
        }
        var inter = 0
        for ((k, v) in a) inter += minOf(v, b[k] ?: 0)
        return 2f * inter / (an + (to - from - 1))
    }

    /**
     * 다른 말로 부른 커버(일본 노래를 한국어로 부른 것 등): 원곡 가사(시간 붙음)를 이 영상 자막 말로 번역해 둔 [translated] 를
     * 원곡 시각 근처(±12초) 자막과 줄마다 견줘, 잘 맞는 줄(글자 짝 절반 이상)을 기준점으로 삼아 원곡 시간을 이 영상에 맞게 옮김.
     * 실제 한국어 커버에서 잘 맞는 줄은 대개 ±1.5초 안 → 기준점들이 서로 고르지 않으면(다른 편곡·엉뚱한 곡) 못 믿으므로 null.
     */
    fun crossFit(l: BtLyrics.Lyrics, translated: List<String>, sp: Speech): BtLyrics.Lyrics? {
        if (!l.synced || translated.size != l.lines.size) return null
        val s = sp.chars
        val anchors = ArrayList<Pair<Int, Long>>() // (줄, 어긋난 ms)
        for (i in l.lines.indices) {
            val ms = l.lines[i].ms
            if (ms < 0) continue
            val k = String(Normalizer.normalize(translated[i], Normalizer.Form.NFKC).filter { keep(it) }.map { normChar(it) }.toCharArray())
            if (k.length < 4) continue
            val a = bigrams(k)
            val an = k.length - 1
            var best = 0f
            var at = -1
            for (j in s.indices) {
                if (kotlin.math.abs(sp.times[j] - ms) > 12_000) continue
                for (len in intArrayOf(k.length * 4 / 5, k.length, k.length * 13 / 10)) {
                    val d = dice(a, an, s, j, len)
                    if (d > best) { best = d; at = j }
                }
            }
            if (at >= 0 && best >= 0.5f) anchors += i to (sp.times[at] - ms)
        }
        if (anchors.size < maxOf(4, l.lines.count { it.text.isNotBlank() } / 8)) return null
        val med = anchors.map { it.second }.sorted()[anchors.size / 2]
        val kept = anchors.filter { kotlin.math.abs(it.second - med) <= 2500 }
        if (kept.size < 4 || kept.size * 10 < anchors.size * 6) return null
        // 기준점 사이 줄은 앞뒤 기준점의 어긋남을 시각에 따라 이어 줌 (튀는 값은 이웃 셋의 가운데 값으로 누름)
        val off = kept.mapIndexed { n, p ->
            val w = listOfNotNull(kept.getOrNull(n - 1)?.second, p.second, kept.getOrNull(n + 1)?.second).sorted()
            p.first to w[w.size / 2]
        }
        val ms = LongArray(l.lines.size)
        for (i in l.lines.indices) {
            val t = l.lines[i].ms
            val p = off.lastOrNull { it.first <= i }
            val q = off.firstOrNull { it.first >= i }
            val d = when {
                p != null && q != null && p.first != q.first -> {
                    val t0 = l.lines[p.first].ms
                    val t1 = l.lines[q.first].ms
                    if (t1 > t0) p.second + (q.second - p.second) * (t - t0).coerceIn(0, t1 - t0) / (t1 - t0) else p.second
                }
                p != null -> p.second
                else -> q!!.second
            }
            ms[i] = (t + d).coerceAtLeast(0)
        }
        for (i in 1 until ms.size) if (ms[i] < ms[i - 1]) ms[i] = ms[i - 1]
        android.util.Log.d("BtLyricsSync", "crossFit anchors ${anchors.size} kept ${kept.size} median $med")
        return BtLyrics.Lyrics(l.lines.mapIndexed { i, x -> BtLyrics.Line(ms[i], x.text) }, true, l.source, fitted = true, name = l.name)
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
            return BtLyrics.Lyrics(lines, true, "유튜브 자막", fitted = true)
        }
        return null
    }

    // ---------- 유튜브가 알아본 곡 ('이 동영상의 음악' 칸 = 소리로 알아본 곡) ----------

    /** (곡 이름, 가수). 커버·가사 영상·노래 모음이 아닌 한 곡짜리 영상에만 있음 */
    fun musicCard(videoId: String): Pair<String, String>? = runCatching {
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", "2.20241210.01.00")
            .put("hl", Locale.getDefault().language.ifEmpty { "ko" }).put("gl", Locale.getDefault().country.ifEmpty { "KR" })
        val body = JSONObject().put("videoId", videoId).put("context", JSONObject().put("client", client))
        val req = Request.Builder().url("https://www.youtube.com/youtubei/v1/next?prettyPrint=false")
            .header("User-Agent", "Mozilla/5.0")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val json = http.newCall(req).execute().use { if (it.isSuccessful) JSONObject(it.body.string()) else null } ?: return null
        val cards = ArrayList<Pair<String, String>>()
        fun walk(o: Any?) {
            when (o) {
                is JSONObject -> {
                    o.optJSONObject("videoAttributeViewModel")?.let { v ->
                        val t = v.optString("title").trim()
                        val a = v.optString("subtitle").trim()
                        if (t.isNotEmpty() && a.isNotEmpty()) cards += t to a
                    }
                    for (k in o.keys()) walk(o.opt(k))
                }
                is org.json.JSONArray -> for (i in 0 until o.length()) walk(o.opt(i))
            }
        }
        walk(json)
        // 여러 곡이면(메들리·모음) 어느 곡인지 모름
        val songs = cards.distinctBy { it.first.lowercase() }
        if (songs.size == 1) songs[0] else null
    }.getOrNull()
}
