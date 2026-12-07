package org.schabi.newpipe.ytaccount

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * 귤튜브: 구글 웹 로그인 (브라우저 탭).
 * 안드로이드 기본 로그인은 '구글 계정'만 고를 수 있어 브랜드 계정 채널(@MinedChobo_sub_ 같은)을 못 쓴다.
 * 웹 로그인은 계정을 고른 뒤 '채널 선택' 화면이 나와 원하는 채널로 로그인된다.
 *
 * OAuth 클라이언트 = 구글 클라우드 backtube-516610 의 'iOS' 형식 클라이언트(번들 ID com.mabu.backtube).
 * iOS 형식이라 앱으로 돌아오는 주소(com.googleusercontent.apps.…:/oauth2redirect)를 쓸 수 있고 비밀키가 없다(PKCE).
 */
object WebLogin {
    const val CLIENT_ID = "936756786326-8i9v70aknqhc4o4ail65q9am31tpiuk0.apps.googleusercontent.com"
    const val SCHEME = "com.googleusercontent.apps.936756786326-8i9v70aknqhc4o4ail65q9am31tpiuk0"
    const val REDIRECT = "$SCHEME:/oauth2redirect"
    private const val SCOPE = "https://www.googleapis.com/auth/youtube https://www.googleapis.com/auth/youtube.force-ssl"

    /** Drive(앱 전용 저장 공간) 권한 — 'Drive 동기화'를 켤 때만 따로 묻는다.
     *  (1.5.5~1.6.0 은 로그인 때 같이 물었는데, 구글이 일부 계정에 '서비스를 사용할 수 없음'을 띄워
     *   로그인 자체가 안 됐음) */
    private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    private const val PREFS = "yt_web_login"

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasLogin(c: Context) = prefs(c).getString("refresh", null) != null

    /** 로그인 때 사용자가 실제로 허락한 권한(구글 동의 화면에서 항목별로 끌 수 있음). */
    fun hasScope(c: Context, scope: String) = prefs(c).getString("scope", null)?.split(' ')?.contains(scope) == true

    /**
     * Drive 권한은 유튜브 로그인과 따로 받아 따로 저장한다.
     * 유튜브+Drive 를 한 번에 물으면 구글이 '채널 선택'을 띄우는데, 브랜드 계정 채널에는 Drive 가 없어서
     * 그걸 고르면 '서비스를 사용할 수 없음'(info/servicerestricted)으로 막혔다 (2026-12-07 확인).
     * Drive 만 물으면 채널 선택 없이 본인 구글 계정으로 받는다.
     */
    private const val DRIVE_PREFS = "yt_web_login_drive"

    private fun dprefs(c: Context) = c.getSharedPreferences(DRIVE_PREFS, Context.MODE_PRIVATE)

    fun hasDriveLogin(c: Context) = dprefs(c).getString("refresh", null) != null

    /** 돌아온 주소가 Drive 권한 받기의 결과인지 */
    fun isDriveResult(uri: Uri) = uri.getQueryParameter("state")?.startsWith("d") == true

    /** Drive 전용 토큰 (없거나 무효면 null). (백그라운드 스레드) */
    fun driveAccessTokenBlocking(c: Context): String? {
        val p = dprefs(c)
        val refresh = p.getString("refresh", null) ?: return null
        val cached = p.getString("access", null)
        if (cached != null && System.currentTimeMillis() < p.getLong("expiry", 0)) return cached
        val json = try {
            post(
                FormBody.Builder()
                    .add("client_id", CLIENT_ID)
                    .add("refresh_token", refresh)
                    .add("grant_type", "refresh_token")
                    .build()
            )
        } catch (e: Expired) {
            p.edit().clear().apply()
            return null
        }
        save(json, refresh, p)
        return json.getString("access_token")
    }

    fun invalidateDriveAccess(c: Context) {
        dprefs(c).edit().remove("access").putLong("expiry", 0).apply()
    }

    fun clearDrive(c: Context) = dprefs(c).edit().clear().apply()

    /** 브라우저 탭으로 구글 로그인 시작 (계정 고르기 → 채널 고르기 → 허용).
     *  withDrive = Drive 권한만 따로 받기 (채널 선택 없음). */
    fun start(a: Activity, withDrive: Boolean = false) {
        val verifier = randomString(64)
        val state = (if (withDrive) "d" else "y") + randomString(24)
        prefs(a).edit().putString("verifier", verifier).putString("state", state).apply()
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        )
        val url = Uri.parse("https://accounts.google.com/o/oauth2/v2/auth").buildUpon()
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", if (withDrive) DRIVE_SCOPE else SCOPE)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "select_account consent")
            .build()
        try {
            CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(a, url)
        } catch (e: Exception) {
            a.startActivity(Intent(Intent.ACTION_VIEW, url))
        }
    }

    /** 앱으로 돌아온 주소를 처리해 토큰을 받는다. 성공하면 access token. (백그라운드 스레드) */
    fun finish(c: Context, uri: Uri): String {
        uri.getQueryParameter("error")?.let { throw IllegalStateException(if (it == "access_denied") "로그인을 취소했어요." else "로그인 실패: $it") }
        val code = uri.getQueryParameter("code") ?: throw IllegalStateException("로그인 실패 (코드 없음)")
        val p = prefs(c)
        if (uri.getQueryParameter("state") != p.getString("state", null)) throw IllegalStateException("로그인 실패 (다시 시도해 주세요)")
        val json = post(
            FormBody.Builder()
                .add("client_id", CLIENT_ID)
                .add("code", code)
                .add("code_verifier", p.getString("verifier", "") ?: "")
                .add("grant_type", "authorization_code")
                .add("redirect_uri", REDIRECT)
                .build()
        )
        val refresh = json.optString("refresh_token").ifEmpty { null }
            ?: throw IllegalStateException("로그인 실패 (토큰 없음)")
        if (isDriveResult(uri)) save(json, refresh, dprefs(c)) else save(c, json, refresh)
        return json.getString("access_token")
    }

    /** 저장된 로그인으로 access token (필요하면 새로 받음). (백그라운드 스레드) */
    fun accessTokenBlocking(c: Context): String? {
        val p = prefs(c)
        val refresh = p.getString("refresh", null) ?: return null
        val cached = p.getString("access", null)
        if (cached != null && System.currentTimeMillis() < p.getLong("expiry", 0)) return cached
        val json = post(
            FormBody.Builder()
                .add("client_id", CLIENT_ID)
                .add("refresh_token", refresh)
                .add("grant_type", "refresh_token")
                .build()
        )
        save(c, json, refresh)
        return json.getString("access_token")
    }

    /**
     * 로그아웃·채널 바꾸기: 이 기기에 저장한 토큰만 지움.
     * (예전엔 구글에 준 허락 자체를 취소(revoke)해서, 같은 계정으로 로그인한 다른 기기까지
     *  토큰이 무효가 되어 'HTTP 401 Request had invalid authentication credentials' 가 났음)
     */
    fun revokeAndClear(c: Context) {
        prefs(c).edit().clear().apply()
    }

    /** 허락한 권한을 아직 모르면(옛 로그인) 토큰을 한 번 새로 받아 확인. (백그라운드 스레드) */
    fun hasScopeBlocking(c: Context, scope: String): Boolean {
        if (prefs(c).getString("scope", null) == null && hasLogin(c)) {
            invalidateAccess(c)
            runCatching { accessTokenBlocking(c) }
        }
        return hasScope(c, scope)
    }

    /** refresh token 이 무효 (다른 기기에서 허락을 취소·구글 계정 보안 변경 등) */
    class Expired : IllegalStateException("로그인이 만료됐어요. 보관함 → 계정에서 다시 로그인해 주세요.")

    /** 웹 로그인 정보만 지움 (휴대폰 계정 로그인으로 바꿀 때). */
    fun clear(c: Context) = prefs(c).edit().clear().apply()

    /** 저장한 access token 을 버림 (다음 요청 때 refresh token 으로 새로 받음). */
    fun invalidateAccess(c: Context) {
        prefs(c).edit().remove("access").putLong("expiry", 0).apply()
    }

    private fun save(c: Context, json: JSONObject, refresh: String) = save(json, refresh, prefs(c))

    private fun save(json: JSONObject, refresh: String, p: android.content.SharedPreferences) {
        val expiresIn = json.optLong("expires_in", 3600)
        val e = p.edit()
        // 토큰 응답의 scope = 실제로 허락된 권한. 갱신 응답에 없으면 예전 값 유지
        json.optString("scope").ifEmpty { null }?.let { e.putString("scope", it) }
        e
            .putString("refresh", refresh)
            .putString("access", json.getString("access_token"))
            .putLong("expiry", System.currentTimeMillis() + (expiresIn - 120) * 1000)
            .apply()
    }

    private fun post(body: FormBody): JSONObject {
        val req = Request.Builder().url("https://oauth2.googleapis.com/token").post(body).build()
        http.newCall(req).execute().use {
            val text = it.body.string()
            val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (!it.isSuccessful) {
                val err = json.optString("error")
                if (err == "invalid_grant") throw Expired()
                throw IllegalStateException("로그인 서버 오류 (${it.code} $err)")
            }
            return json
        }
    }

    private fun randomString(n: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        val r = SecureRandom()
        return (1..n).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }
}

/** 구글 로그인 후 브라우저가 돌려보내는 곳 → 계정 화면으로 결과 전달. */
class OAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data
        startActivity(
            Intent(this, AccountActivity::class.java)
                .putExtra(AccountActivity.EXTRA_WEB_RESULT, data?.toString())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
