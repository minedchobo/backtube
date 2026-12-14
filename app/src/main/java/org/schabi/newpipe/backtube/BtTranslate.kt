package org.schabi.newpipe.backtube

import android.os.Handler
import android.os.Looper
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * 귤튜브: 댓글·가사 번역 (구글 웹 번역).
 * 한국어가 아닌 댓글 아래에 '번역하기' → 누르면 한국어로, 다시 누르면 원문.
 * 예전엔 폰 안 번역(ML Kit)이었는데 앱이 16MB 커지고 언어마다 모델(약 30MB)을 받아야 하고
 * 가끔 꺼져서(두 곳에서 동시에 모델을 읽으면) 웹 번역으로 바꿈 (2026-12-12) — 번역 품질도 더 좋음.
 */
object BtTranslate {
    /** 원문 → 번역 */
    private val done = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** 지금 번역문을 보여 주는 원문들 (목록이 다시 그려져도 유지) */
    private val showing = HashSet<String>()
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "bt-translate").apply { isDaemon = true } }

    /** 번역 버튼을 보여 줄 만한 글인지: 글자가 있고 한글이 거의 없음 */
    @JvmStatic
    fun needs(text: CharSequence?): Boolean {
        if (text.isNullOrBlank()) return false
        var letters = 0; var hangul = 0
        for (ch in text) {
            if (Character.isLetter(ch)) {
                letters++
                if (ch in '가'..'힣' || ch in 'ㄱ'..'ㆎ') hangul++
            }
        }
        return letters >= 3 && hangul * 5 < letters
    }

    /**
     * 버튼 연결. original = 원문, show(text) = 본문에 글 넣기.
     * 목록에서 줄이 재사용돼도 맞게 다시 그려 줌.
     */
    @JvmStatic
    fun bind(button: TextView, original: String, show: (CharSequence) -> Unit) {
        if (!needs(original)) { button.visibility = android.view.View.GONE; return }
        button.visibility = android.view.View.VISIBLE
        button.tag = original
        val cached = done[original]
        if (cached != null && original in showing) {
            show(cached); button.text = "원문 보기"
        } else {
            button.text = "번역하기"
        }
        button.setOnClickListener {
            if (original in showing) {
                showing.remove(original); show(original); button.text = "번역하기"
                return@setOnClickListener
            }
            done[original]?.let { t -> showing.add(original); show(t); button.text = "원문 보기"; return@setOnClickListener }
            button.text = "번역 중…"
            pool.execute {
                val t = retry { web(original, "auto", "ko") }?.first
                main.post {
                    if (button.tag != original) return@post
                    if (t != null) {
                        done[original] = t; showing.add(original)
                        show(t); button.text = "원문 보기"
                    } else {
                        button.text = "번역하지 못했어요 · 다시"
                    }
                }
            }
        }
    }

    /** 가사 줄 번역 결과 (원문 줄 → 번역) — 같은 곡을 다시 열어도 바로 */
    private val lineDone = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * 가사 여러 줄을 [to] 언어로. 원문이 이미 그 언어면 null. 결과는 화면 스레드에서.
     * ([onModel] 은 예전 폰 안 번역의 '모델 받는 중' 표시용 — 지금은 부르지 않음)
     */
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun translateLines(c: android.content.Context, lines: List<String>, to: String, onModel: () -> Unit, cb: (Result<List<String>?>) -> Unit) {
        val sample = lines.filter { it.isNotBlank() && it != "♪" }
        if (sample.isEmpty()) { cb(Result.success(null)); return }
        pool.execute {
            val r = runCatching {
                val out = Array(lines.size) { "" }
                val need = lines.indices.filter { i ->
                    val s = lines[i]
                    if (s.isBlank() || s == "♪" || alreadyIn(s, to)) false
                    else lineDone["$to|$s"]?.let { out[i] = it; false } ?: true
                }
                if (need.isEmpty()) {
                    if (out.all { it.isEmpty() }) null else out.toList()
                } else {
                    val got = translateChunks(need.map { lines[it] }, "auto", to)
                        ?: throw java.io.IOException("translate failed")
                    // 원문이 이미 그 말이면 (한국 노래를 한국어로) 번역 없음
                    if (got.src?.substringBefore('-') == to.substringBefore('-') && out.all { it.isEmpty() }) {
                        null
                    } else {
                        need.forEachIndexed { k, i ->
                            val s = lines[i]
                            val t0 = got.lines[k]
                            val t = if (t0.trim().equals(s.trim(), true)) "" else t0
                            out[i] = t; lineDone["$to|$s"] = t
                        }
                        out.toList()
                    }
                }
            }
            main.post { cb(r) }
        }
    }

    /** 글 하나 번역 → (번역, 알아낸 원래 말). 못 하면 null. 지금 스레드에서 기다림 */
    private fun web(text: String, from: String, to: String): Pair<String, String?>? = runCatching {
        val body = okhttp3.FormBody.Builder().add("q", text).build()
        val req = okhttp3.Request.Builder()
            .url("https://translate.googleapis.com/translate_a/single?client=gtx&dt=t&sl=$from&tl=$to")
            .post(body).build()
        val arr = webHttp.newCall(req).execute().use { if (it.isSuccessful) org.json.JSONArray(it.body.string()) else null }
            ?: return null
        val segs = arr.getJSONArray(0)
        val sb = StringBuilder()
        for (i in 0 until segs.length()) segs.optJSONArray(i)?.optString(0)?.takeIf { it != "null" }?.let { sb.append(it) }
        sb.toString() to arr.optString(2).takeIf { it.isNotBlank() && it != "null" }
    }.onFailure { android.util.Log.w("BtTranslate", "web", it) }.getOrNull()

    private val webHttp by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    class Lines(val lines: List<String>, val src: String?)

    /**
     * 가사 줄을 [from] → [to] 로 한 번에 (지금 스레드에서 기다림 — 화면 스레드에서 부르지 말 것). 못 하면 null.
     * 줄이 많으면 3000자씩 나눠 보냄. 줄 수가 어긋나면 그 묶음만 한 줄씩 다시.
     */
    fun translateLinesBlocking(lines: List<String>, from: String, to: String): List<String>? {
        val idx = lines.indices.filter { lines[it].isNotBlank() && lines[it] != "♪" }
        if (idx.isEmpty()) return null
        val got = translateChunks(idx.map { lines[it] }, from, to) ?: return null
        val out = Array(lines.size) { "" }
        idx.forEachIndexed { k, i -> out[i] = got.lines[k] }
        return out.toList()
    }

    private fun translateChunks(lines: List<String>, from: String, to: String): Lines? {
        val out = ArrayList<String>(lines.size)
        var src: String? = null
        var i = 0
        while (i < lines.size) {
            var j = i
            var len = 0
            while (j < lines.size && j - i < 100 && (j == i || len + lines[j].length < 3000)) { len += lines[j].length + 1; j++ }
            val chunk = lines.subList(i, j).map { it.replace('\n', ' ') }
            // 1) 줄마다 따로 보내는 방식 (돌아오는 줄 수가 늘 같음) — 잠깐 막히면 조금 쉬었다 다시
            val many = retry { webMany(chunk, from, to) }
            if (many != null) {
                if (src == null) src = many.src
                out.addAll(many.lines)
            } else {
                // 2) 예전 방식: 줄바꿈으로 이어 한 글로
                val r = retry { web(chunk.joinToString("\n"), from, to) } ?: return null
                if (src == null) src = r.second
                val parts = r.first.split('\n')
                if (parts.size != chunk.size) return null
                out.addAll(parts)
            }
            i = j
        }
        return Lines(out, src)
    }

    /**
     * 여러 줄을 한 번에 (q 를 줄마다 따로) → 줄마다 번역이 따로 돌아와 줄 수가 어긋나지 않음.
     * 예전엔 줄바꿈으로 이어 보냈다가 줄 수가 어긋나면 한 줄씩 수십 번 다시 보내 → 구글이 막아서
     * '번역하지 못했어요. 인터넷을 확인해 주세요' 가 인터넷이 멀쩡할 때도 떴음.
     */
    private fun webMany(lines: List<String>, from: String, to: String): Lines? = runCatching {
        val fb = okhttp3.FormBody.Builder()
        lines.forEach { fb.add("q", it) }
        val req = okhttp3.Request.Builder()
            .url("https://translate.googleapis.com/translate_a/t?client=gtx&sl=$from&tl=$to")
            .post(fb.build()).build()
        val arr = webHttp.newCall(req).execute().use { if (it.isSuccessful) org.json.JSONArray(it.body.string()) else null }
            ?: return null
        if (arr.length() != lines.size) return null
        var src: String? = null
        val out = (0 until arr.length()).map { k ->
            when (val e = arr.get(k)) {
                is org.json.JSONArray -> {
                    if (src == null) src = e.optString(1).takeIf { it.isNotBlank() && it != "null" }
                    e.optString(0)
                }
                else -> e.toString()
            }
        }
        Lines(out, src)
    }.onFailure { android.util.Log.w("BtTranslate", "webMany", it) }.getOrNull()

    /** 잠깐 막히거나 느릴 때 (쉬었다가) 두 번 더 */
    private fun <T> retry(f: () -> T?): T? {
        for (wait in longArrayOf(0, 800, 2000)) {
            if (wait > 0) Thread.sleep(wait)
            f()?.let { return it }
        }
        return null
    }

    /** 예전 폰 안 번역(ML Kit)이 받아 둔 모델 파일 지우기 (한 번만, 언어마다 약 30MB) */
    @JvmStatic
    fun cleanupOldModels(c: android.content.Context) {
        val p = c.getSharedPreferences("bt_translate", android.content.Context.MODE_PRIVATE)
        if (p.getBoolean("mlkit_cleaned", false)) return
        Thread({
            runCatching {
                listOfNotNull(c.noBackupFilesDir, c.filesDir, c.cacheDir, c.filesDir.parentFile?.let { java.io.File(it, "databases") })
                    .flatMap { d -> d.listFiles()?.toList().orEmpty() }
                    .filter { it.name.contains("mlkit", true) || it.name.startsWith("com.google.mlkit") }
                    .forEach { it.deleteRecursively() }
            }
            p.edit().putBoolean("mlkit_cleaned", true).apply()
        }, "bt-tr-clean").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** 이미 그 언어(로 읽히는) 줄은 번역하지 않는다 — 한국 노래 속 영어 줄을 영어로 '번역'하면 이상해진다. */
    @JvmStatic
    fun alreadyIn(s: String, to: String): Boolean {
        var latin = 0; var hangul = 0; var kana = 0; var han = 0; var other = 0
        for (ch in s) {
            if (!Character.isLetter(ch)) continue
            when (Character.UnicodeScript.of(ch.code)) {
                Character.UnicodeScript.LATIN -> latin++
                Character.UnicodeScript.HANGUL -> hangul++
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                Character.UnicodeScript.HAN -> han++
                else -> other++
            }
        }
        return when (to) {
            "en" -> latin > 0 && hangul + kana + han + other == 0
            "ko" -> hangul > 0 && kana + han + other == 0
            "ja" -> kana > 0
            else -> false
        }
    }
}
