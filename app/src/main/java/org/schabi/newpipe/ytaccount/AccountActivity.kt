package org.schabi.newpipe.ytaccount

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import org.schabi.newpipe.R
import org.schabi.newpipe.backtube.BtUi
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.util.image.CoilHelper

/** 귤튜브: 유튜브 계정 화면 (로그인 / 채널 바꾸기 / 구독 가져오기 / 좋아요 / 재생목록). */
class AccountActivity : AppCompatActivity() {

    private lateinit var avatar: ImageView
    private lateinit var name: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var loginBtn: TextView
    private lateinit var accountRows: LinearLayout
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
        val c = this
        fun dp(v: Int) = BtUi.dp(c, v)

        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(24), 0, dp(24))
        }

        // 프로필: 동그란 사진 + 채널 이름 + 상태
        val head = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        avatar = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(48).toFloat())
            clipToOutline = true
        }
        head.addView(avatar, LinearLayout.LayoutParams(dp(96), dp(96)))
        name = BtUi.text(c, "", 22f, bold = true, lines = 1).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        head.addView(name)
        status = BtUi.text(c, "", 15f, alpha = 0.7f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(6), dp(24), 0)
        }
        head.addView(status)
        progress = ProgressBar(c).apply { visibility = View.GONE }
        head.addView(progress, LinearLayout.LayoutParams(dp(36), dp(36)).apply { topMargin = dp(10) })
        root.addView(head)

        // 로그인 버튼 (그린 알약 모양)
        loginBtn = BtUi.text(c, "구글 계정으로 로그인", 18f, bold = true).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, dp(28).toFloat())
            minHeight = dp(56)
        }
        BtUi.clickable(loginBtn) { if (!busy) login() }
        root.addView(loginBtn, LinearLayout.LayoutParams(
            dp(minOf(resources.configuration.screenWidthDp - 48, 480)), WRAP_CONTENT
        ).apply {
            setMargins(dp(24), dp(24), dp(24), 0)
            gravity = Gravity.CENTER_HORIZONTAL
        })

        // 로그인 후 메뉴
        accountRows = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        accountRows.addView(BtUi.section(c, "내 유튜브"))
        accountRows.addView(BtUi.navRow(c, R.drawable.ic_thumb_up, "좋아요 표시한 동영상", null) {
            YtListActivity.openLiked(c)
        })
        accountRows.addView(BtUi.navRow(c, R.drawable.ic_playlist_play, "내 재생목록", null) {
            YtListActivity.openPlaylists(c)
        })
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_refresh, "구독 채널 다시 가져오기", "유튜브에서 새로 구독한 채널을 가져와요") {
                if (!busy) importSubs()
            }
        )
        accountRows.addView(BtUi.section(c, "계정"))
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_person, "다른 채널로 바꾸기", "구글 계정 하나에 채널이 여러 개일 때") {
                if (!busy) confirmSwitch()
            }
        )
        accountRows.addView(BtUi.navRow(c, R.drawable.ic_close, "로그아웃", "앱의 구독 목록은 그대로 남아요") {
            if (!busy) logout()
        })
        root.addView(accountRows)

        root.addView(
            BtUi.text(
                c,
                "· 로그인하면 유튜브 구독 채널이 '구독' 탭에 들어와요.\n" +
                    "· 앱에서 구독·구독 취소하면 유튜브 계정에도 똑같이 반영돼요.\n" +
                    "· 유튜브 홈 추천과 시청 기록은 유튜브가 다른 앱에 주지 않아 가져올 수 없어요.",
                14f, alpha = 0.6f
            ).apply { setPadding(dp(24), dp(24), dp(24), 0) }
        )

        setContentView(BtUi.withTopBar(c, "유튜브 계정", ScrollView(c).apply { addView(root) }))
        refresh()
    }

    private fun refresh(message: String? = null) {
        val loggedIn = YtAccount.isLoggedIn(this)
        name.text = if (loggedIn) YtAccount.channelTitle(this) else "로그인 안 됨"
        if (loggedIn) {
            CoilHelper.loadAvatar(avatar, YtAccount.channelAvatar(this))
        } else {
            avatar.setImageResource(R.drawable.placeholder_person)
        }
        status.text = message ?: if (loggedIn) {
            "유튜브 계정과 연결됐어요"
        } else {
            "로그인하면 내 구독·좋아요·재생목록을 볼 수 있어요"
        }
        loginBtn.visibility = if (loggedIn) View.GONE else View.VISIBLE
        accountRows.visibility = if (loggedIn) View.VISIBLE else View.GONE
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        accountRows.alpha = if (busy) 0.5f else 1f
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
                    if (token != null) onAuthorized(token) else setBusy(false, "로그인에 실패했어요.")
                }
            }
            .addOnFailureListener { e -> setBusy(false, errorText(e)) }
    }

    private fun onAuthorized(token: String) {
        setBusy(true, "계정 정보를 불러오는 중…")
        Thread {
            try {
                val api = YtApi(token)
                val (title, pic) = api.myChannel()
                YtAccount.saveLogin(applicationContext, title, pic)
                val added = YtAccount.importSubscriptions(applicationContext, api)
                runOnUiThread { setBusy(false, "로그인했어요. 구독 채널 ${added}개를 가져왔어요.") }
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

    private fun confirmSwitch() {
        AlertDialog.Builder(this)
            .setTitle("다른 채널로 바꾸기")
            .setMessage(
                "지금 연결을 끊고 다시 로그인해요.\n\n" +
                    "구글 화면에서 계정을 고른 뒤 '채널 선택'이 나오면 원하는 채널을 누르세요."
            )
            .setPositiveButton("바꾸기") { _, _ -> switchChannel() }
            .setNegativeButton("취소", null)
            .show()
    }

    /** 구글에 준 허락을 지우고(revoke) 다시 로그인 → 계정·채널 선택 화면이 다시 나온다. */
    private fun switchChannel() {
        setBusy(true, "연결을 끊는 중…")
        Thread {
            try {
                val token = YtAccount.tokenBlocking(applicationContext)
                if (token != null) {
                    runCatching { YtApi.revoke(token) }
                    runCatching { GoogleAuthUtil.clearToken(applicationContext, token) }
                }
            } catch (_: Exception) {
                // 끊기 실패해도 다시 로그인은 시도한다
            }
            YtAccount.logout(applicationContext)
            runOnUiThread { login() }
        }.start()
    }

    private fun logout() {
        YtAccount.logout(this)
        Toast.makeText(this, "로그아웃했어요. 앱 구독 목록은 그대로 남아요.", Toast.LENGTH_LONG).show()
        refresh()
    }

    companion object {
        fun errorText(e: Throwable): String {
            val cause = if (e is java.util.concurrent.ExecutionException) e.cause ?: e else e
            if (cause is ApiException && cause.statusCode == 10) {
                return "구글 로그인 설정이 아직 안 됐어요. (코드 10)"
            }
            return "문제가 생겼어요: " + (cause.message ?: cause.javaClass.simpleName)
        }

        fun open(activity: android.app.Activity) {
            activity.startActivity(Intent(activity, AccountActivity::class.java))
        }
    }
}
