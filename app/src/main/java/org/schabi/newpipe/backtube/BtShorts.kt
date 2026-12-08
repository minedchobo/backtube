package org.schabi.newpipe.backtube

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 귤튜브: 쇼츠인지 확실히 알아내기 (믹스에서 빼려고).
 * 제목에 #shorts 가 없고 1분이 넘는 쇼츠도 많아 길이·제목만으론 못 거름 →
 * youtube.com/shorts/<id> 를 물어보면 쇼츠는 그대로(200), 일반 영상은 /watch 로 돌려보냄(303).
 * 한 번 알아낸 건 기기에 저장 (다시 묻지 않음).
 */
object BtShorts {
    private const val PREFS = "bt_shorts_check"
    private val mem = ConcurrentHashMap<String, Boolean>()
    private val pool = BtThreads.pool(8, "shorts-check", BtThreads.BACKGROUND)
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 이미 알아낸 것만 (화면 그릴 때처럼 기다릴 수 없을 때) — 모르면 false */
    fun knownShort(c: Context, id: String): Boolean {
        mem[id]?.let { return it }
        val p = prefs(c)
        if (!p.contains(id)) return false
        return p.getBoolean(id, false).also { mem[id] = it }
    }

    /** 백그라운드에서. 쇼츠인 것의 id 모음 (물어보지 못한 건 쇼츠가 아닌 걸로) */
    fun shortIds(c: Context, ids: Collection<String>): Set<String> {
        val p = prefs(c)
        val out = HashSet<String>()
        val ask = ArrayList<String>()
        for (id in ids.distinct()) {
            val known = mem[id] ?: if (p.contains(id)) p.getBoolean(id, false).also { mem[id] = it } else null
            when (known) {
                true -> out += id
                false -> {}
                null -> ask += id
            }
        }
        if (ask.isEmpty()) return out
        val futures = ask.map { id -> id to pool.submit(Callable { check(id) }) }
        val ed = p.edit()
        for ((id, f) in futures) {
            val r = runCatching { f.get(8, TimeUnit.SECONDS) }.getOrNull() ?: continue
            mem[id] = r
            ed.putBoolean(id, r)
            if (r) out += id
        }
        // 너무 많이 쌓이지 않게 (곡 수천 개면 정리)
        if (p.all.size > 5000) ed.clear()
        ed.apply()
        return out
    }

    /** true = 쇼츠, false = 일반 영상, null = 모름 (인터넷 끊김 등) */
    private fun check(id: String): Boolean? = runCatching {
        val req = Request.Builder().url("https://www.youtube.com/shorts/$id").head()
            .header("User-Agent", "Mozilla/5.0").build()
        http.newCall(req).execute().use { r ->
            when {
                r.code == 200 -> true
                r.code in 300..399 && r.header("Location").orEmpty().contains("/watch") -> false
                else -> null
            }
        }
    }.getOrNull()
}
