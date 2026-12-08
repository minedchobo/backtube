package org.schabi.newpipe.backtube

import android.content.Context
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/**
 * 귤튜브: YouTube Music 계정 연결 (Premium 이 있으면 더 좋게 쓰기 위한 것 — 없어도 기능 차이는 없음).
 *
 * 유튜브 계정 로그인(OAuth)은 유튜브 데이터 API 전용이라 유튜브 뮤직 내부 요청에는 안 받아 준다 (2026-12-08 확인: 400 INVALID_ARGUMENT).
 * 그래서 유튜브 뮤직 웹에 한 번 로그인([YtmLoginActivity])해서 받은 쿠키로 요청한다.
 * Premium 이면 한국처럼 유튜브 뮤직이 Premium 전용인 곳에서도 진짜 유튜브 뮤직 홈·새 릴리스·차트·맞춤 추천이 열린다.
 * Premium 이 없어도 [YtMusic] 이 유튜브 '음악' 채널로 같은 칸들을 채워서 똑같이 쓸 수 있다.
 *
 * 쿠키는 구글 계정 로그인 정보라 백업·Drive 동기화되지 않는 noBackupFilesDir 에만 둔다.
 */
object YtmAuth {
    private const val ORIGIN = "https://music.youtube.com"

    private data class State(val cookie: String, val premium: Boolean?, val expired: Boolean)

    @Volatile private var cached: State? = null
    @Volatile private var loaded = false

    private fun file(c: Context) = File(c.applicationContext.noBackupFilesDir, "ytm_auth.json")

    private fun state(c: Context): State? {
        if (!loaded) {
            cached = runCatching {
                val o = JSONObject(file(c).readText())
                State(
                    o.getString("cookie"),
                    if (o.isNull("premium")) null else o.optBoolean("premium"),
                    o.optBoolean("expired")
                )
            }.getOrNull()
            loaded = true
        }
        return cached
    }

    private fun write(c: Context, s: State?) {
        cached = s
        loaded = true
        val f = file(c)
        if (s == null) {
            f.delete()
            return
        }
        f.writeText(
            JSONObject().put("cookie", s.cookie).put("premium", s.premium ?: JSONObject.NULL).put("expired", s.expired).toString()
        )
    }

    /** 연결됨 (쿠키가 살아 있음) */
    fun isConnected(c: Context) = state(c)?.let { !it.expired } == true

    /** 연결은 했는데 풀림 (다시 로그인 필요) */
    fun isExpired(c: Context) = state(c)?.expired == true

    /** true = Premium, false = Premium 아님, null = 모름 */
    fun premium(c: Context): Boolean? = state(c)?.takeIf { !it.expired }?.premium

    fun save(c: Context, cookie: String) = write(c, State(cookie, null, false))

    fun setPremium(c: Context, p: Boolean?) {
        state(c)?.let { write(c, it.copy(premium = p)) }
    }

    fun expire(c: Context) {
        state(c)?.takeIf { !it.expired }?.let { write(c, it.copy(expired = true)) }
    }

    fun disconnect(c: Context) {
        write(c, null)
        runCatching { android.webkit.CookieManager.getInstance().removeAllCookies(null) }
    }

    /** 계정 화면 줄의 부제목 */
    fun summary(c: Context): String = when {
        isExpired(c) -> "연결이 풀렸어요 · 눌러서 다시 연결"
        !isConnected(c) -> "선택 · 없어도 기능은 똑같아요"
        premium(c) == true -> "연결됨 · Premium (유튜브 뮤직 그대로)"
        premium(c) == false -> "연결됨 · Premium 없음 (기능은 그대로)"
        else -> "연결됨"
    }

    private fun cookieValue(cookie: String, name: String): String? = cookie.split(';')
        .map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.ifEmpty { null }

    fun hasLoginCookie(cookie: String?) = cookie != null &&
        (cookieValue(cookie, "SAPISID") ?: cookieValue(cookie, "__Secure-3PAPISID")) != null

    /** 유튜브 뮤직 웹과 같은 로그인 헤더 (연결 안 됐으면 null) */
    fun headers(c: Context): Map<String, String>? {
        val s = state(c)?.takeIf { !it.expired } ?: return null
        val sapisid = cookieValue(s.cookie, "SAPISID") ?: cookieValue(s.cookie, "__Secure-3PAPISID") ?: return null
        val ts = System.currentTimeMillis() / 1000
        val hash = MessageDigest.getInstance("SHA-1").digest("$ts $sapisid $ORIGIN".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return mapOf(
            "Cookie" to s.cookie,
            "Authorization" to "SAPISIDHASH ${ts}_$hash",
            "X-Origin" to ORIGIN,
            "X-Goog-AuthUser" to "0"
        )
    }

    /** 응답이 로그인 상태로 왔는지 (responseContext 의 logged_in). 모르면 null */
    fun loggedIn(json: JSONObject): Boolean? {
        val stp = json.optJSONObject("responseContext")?.optJSONArray("serviceTrackingParams") ?: return null
        for (i in 0 until stp.length()) {
            val ps = stp.optJSONObject(i)?.optJSONArray("params") ?: continue
            for (k in 0 until ps.length()) {
                val p = ps.optJSONObject(k) ?: continue
                if (p.optString("key") == "logged_in") return p.optString("value") == "1"
            }
        }
        return null
    }
}
