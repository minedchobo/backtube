package org.schabi.newpipe.ytaccount

import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import org.schabi.newpipe.util.ThemeHelper

/** 백튜브: 유튜브 계정 화면 (로그인 / 구독 가져오기 / 좋아요 / 재생목록). */
class AccountActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var loginBtn: Button
    private val accountButtons = ArrayList<Button>()
    private var busy = false

    private val authLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        try {
            val r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(res.data)
            val token = r.accessToken
            if (token != null) onAuthorized(token) else setBusy(false, "로그인이 취소됐어요.")
        } catch (e: ApiException) {
            setBusy(false, errorText(e))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        title = "유튜브 계정"

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "유튜브 계정"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(0, 0, 0, dp(8))
        })
        status = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, 0, 0, dp(16))
        }
        root.addView(status)

        loginBtn = button(root, "") { if (YtAccount.isLoggedIn(this)) logout() else login() }
        accountButtons += button(root, "구독 목록 가져오기") { importSubs() }
        accountButtons += button(root, "좋아요 표시한 동영상") { YtListActivity.openLiked(this) }
        accountButtons += button(root, "내 재생목록") { YtListActivity.openPlaylists(this) }

        root.addView(TextView(this).apply {
            text = "· 로그인하면 계정 구독 채널을 앱 구독 목록으로 가져옵니다.\n" +
                "· 로그인 상태에서 앱에서 구독/구독취소하면 계정에도 반영됩니다.\n" +
                "· 홈 추천과 시청 기록은 유튜브가 외부 앱에 주지 않아 연동되지 않습니다."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            alpha = 0.7f
            setPadding(0, dp(16), 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(root) })
        refresh()
    }

    private fun button(parent: LinearLayout, label: String, onClick: () -> Unit): Button {
        val b = Button(this).apply {
            text = label
            gravity = Gravity.CENTER
            setOnClickListener { if (!busy) onClick() }
        }
        parent.addView(b, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        return b
    }

    private fun refresh(message: String? = null) {
        val loggedIn = YtAccount.isLoggedIn(this)
        loginBtn.text = if (loggedIn) "로그아웃" else "구글 계정으로 로그인"
        accountButtons.forEach { it.isEnabled = loggedIn && !busy }
        loginBtn.isEnabled = !busy
        val base = if (loggedIn) "로그인됨: ${YtAccount.channelTitle(this)}" else "로그인 안 됨"
        status.text = if (message != null) "$base\n$message" else base
    }

    private fun setBusy(b: Boolean, message: String? = null) {
        busy = b
        refresh(message)
    }

    private fun login() {
        setBusy(true, "로그인 중…")
        Identity.getAuthorizationClient(this).authorize(YtAccount.request())
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) {
                    authLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } else {
                    val token = r.accessToken
                    if (token != null) onAuthorized(token) else setBusy(false, "로그인 실패")
                }
            }
            .addOnFailureListener { e -> setBusy(false, errorText(e)) }
    }

    private fun onAuthorized(token: String) {
        setBusy(true, "계정 정보를 불러오는 중…")
        Thread {
            try {
                val api = YtApi(token)
                val title = api.myChannelTitle()
                YtAccount.saveLogin(applicationContext, title)
                val added = YtAccount.importSubscriptions(applicationContext, api)
                runOnUiThread { setBusy(false, "구독 채널 ${added}개를 가져왔어요.") }
            } catch (e: Exception) {
                runOnUiThread { setBusy(false, errorText(e)) }
            }
        }.start()
    }

    private fun importSubs() {
        setBusy(true, "구독 목록 가져오는 중…")
        Thread {
            try {
                val token = YtAccount.tokenBlocking(applicationContext)
                    ?: throw IllegalStateException("다시 로그인해 주세요.")
                val added = YtAccount.importSubscriptions(applicationContext, YtApi(token))
                runOnUiThread { setBusy(false, "새 구독 채널 ${added}개를 가져왔어요.") }
            } catch (e: Exception) {
                runOnUiThread { setBusy(false, errorText(e)) }
            }
        }.start()
    }

    private fun logout() {
        YtAccount.logout(this)
        Toast.makeText(this, "로그아웃했어요. 앱 구독 목록은 그대로 남아요.", Toast.LENGTH_LONG).show()
        refresh()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        fun errorText(e: Throwable): String {
            val cause = if (e is java.util.concurrent.ExecutionException) e.cause ?: e else e
            if (cause is ApiException && cause.statusCode == 10) {
                return "오류: 구글 로그인 키(OAuth 클라이언트)가 아직 등록되지 않았어요. (코드 10)"
            }
            return "오류: " + (cause.message ?: cause.javaClass.simpleName)
        }

        fun open(activity: android.app.Activity) {
            activity.startActivity(Intent(activity, AccountActivity::class.java))
        }
    }
}
