package org.schabi.newpipe.backtube

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.schabi.newpipe.util.ThemeHelper

/**
 * 귤튜브: YouTube Music 계정 연결 화면 (구글 로그인 웹페이지).
 * 로그인이 끝나 music.youtube.com 으로 돌아오면 쿠키를 받아 [YtmAuth] 에 저장하고 Premium 인지 확인한다.
 */
class YtmLoginActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        title = "YouTube Music 연결"
        if (YtmAuth.isConnected(this) && intent?.getBooleanExtra(EXTRA_RELOGIN, false) != true) {
            showConnected()
            return
        }
        val box = FrameLayout(this)
        web = WebView(this)
        val progress = ProgressBar(this)
        box.addView(web)
        box.addView(progress, FrameLayout.LayoutParams(BtUi.dp(this, 40), BtUi.dp(this, 40), android.view.Gravity.CENTER))
        setContentView(BtUi.withTopBar(this, "YouTube Music 연결", box))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // 앱 안 브라우저 표시(wv)를 빼야 구글이 로그인을 막지 않음
        web.settings.userAgentString = web.settings.userAgentString.replace("; wv", "")
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
                if (url.startsWith("https://music.youtube.com")) finishLogin()
            }
        }
        // 이전 로그인 흔적을 지우고 새로 (다른 계정도 고를 수 있게)
        CookieManager.getInstance().removeAllCookies {
            web.loadUrl(
                "https://accounts.google.com/ServiceLogin?service=youtube&passive=true" +
                    "&continue=https%3A%2F%2Fmusic.youtube.com%2F"
            )
        }
    }

    private fun finishLogin() {
        if (done) return
        val cookie = CookieManager.getInstance().getCookie("https://music.youtube.com")
        if (!YtmAuth.hasLoginCookie(cookie)) return // 아직 로그인 전 (로그인 안 하고 둘러보기 화면)
        done = true
        CookieManager.getInstance().flush()
        YtmAuth.save(this, cookie!!)
        Toast.makeText(this, "연결했어요. Premium인지 확인하는 중…", Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Thread {
            val p = YtMusic.probePremium(app)
            YtmAuth.setPremium(app, p)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                Toast.makeText(
                    app,
                    when (p) {
                        true -> "Premium 계정이에요. 유튜브 뮤직 홈·차트를 그대로 쓸 수 있어요."
                        false -> "연결했어요. Premium이 없는 계정이지만 기능은 그대로 다 돼요."
                        null -> "연결했어요."
                    },
                    Toast.LENGTH_LONG
                ).show()
                setResult(Activity.RESULT_OK)
                finish()
            }
        }.start()
    }

    /** 이미 연결됨: 상태 + 다시 연결 / 연결 끊기 */
    private fun showConnected() {
        AlertDialog.Builder(this)
            .setTitle("YouTube Music 연결")
            .setMessage(YtmAuth.summary(this))
            .setPositiveButton("다른 계정으로 다시 연결") { _, _ ->
                startActivity(Intent(this, YtmLoginActivity::class.java).putExtra(EXTRA_RELOGIN, true))
                finish()
            }
            .setNegativeButton("연결 끊기") { _, _ ->
                YtmAuth.disconnect(this)
                Toast.makeText(this, "연결을 끊었어요.", Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNeutralButton("닫기") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::web.isInitialized && web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    companion object {
        private const val EXTRA_RELOGIN = "relogin"

        @JvmStatic
        fun open(a: Activity) = a.startActivity(Intent(a, YtmLoginActivity::class.java))
    }
}
