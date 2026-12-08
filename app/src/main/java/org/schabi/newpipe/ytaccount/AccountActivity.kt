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
    private lateinit var quickBtn: TextView
    private lateinit var accountRows: LinearLayout
    private var busy = false
    private var ytmRow: View? = null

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
        head.setOnClickListener { if (YtAccount.isLoggedIn(c)) YtAccount.openMyChannel(c) }

        // 로그인 버튼 (그린 알약 모양)
        loginBtn = BtUi.text(c, "구글 계정으로 로그인", 18f, bold = true).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, dp(28).toFloat())
            minHeight = dp(56)
        }
        BtUi.clickable(loginBtn) { if (!busy) login() }
        root.addView(
            loginBtn,
            LinearLayout.LayoutParams(
                dp(minOf(resources.configuration.screenWidthDp - 48, 480)),
                WRAP_CONTENT
            ).apply {
                setMargins(dp(24), dp(24), dp(24), 0)
                gravity = Gravity.CENTER_HORIZONTAL
            }
        )
        // 비밀번호 없이: 휴대폰에 등록된 구글 계정으로 (브랜드 채널은 못 고름)
        quickBtn = BtUi.text(c, "휴대폰에 있는 계정으로 바로 로그인\n(비밀번호 없이 · 기본 채널만)", 14f, alpha = 0.85f).apply {
            gravity = Gravity.CENTER
            setTextColor(BtUi.ACCENT)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        BtUi.clickable(quickBtn) { if (!busy) login(quick = true) }
        root.addView(
            quickBtn,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
        )

        // 로그인 후 메뉴
        accountRows = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        accountRows.addView(BtUi.section(c, "내 유튜브"))
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_person, "내 채널 보기", "내 영상·재생목록") {
                YtAccount.openMyChannel(c)
            }
        )
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_thumb_up, "좋아요 표시한 동영상", null) {
                YtListActivity.openLiked(c)
            }
        )
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_playlist_play, "내 재생목록", null) {
                YtListActivity.openPlaylists(c)
            }
        )
        driveRow = buildDriveRow().also { accountRows.addView(it) }
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_refresh, "구독 채널 다시 가져오기", "유튜브에서 새로 구독한 채널을 가져와요") {
                if (!busy) importSubs()
            }
        )
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_people, "구독 목록 정리", "다른 계정에서 들어온 구독 빼기") {
                if (!busy) org.schabi.newpipe.backtube.SubsCleanup.check(this, auto = false)
            }
        )
        accountRows.addView(BtUi.section(c, "계정"))
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_person, "다른 채널로 바꾸기", "구글 계정 하나에 채널이 여러 개일 때") {
                if (!busy) confirmSwitch()
            }
        )
        accountRows.addView(
            BtUi.navRow(c, R.drawable.ic_close, "로그아웃", "앱의 구독 목록은 그대로 남아요") {
                if (!busy) logout()
            }
        )
        root.addView(accountRows)
        // YouTube Music(Premium) 연결은 유튜브 로그인과 따로 (로그인 안 해도 보임)
        root.addView(BtUi.section(c, "유튜브 뮤직"))
        ytmRow = buildYtmRow().also { root.addView(it) }

        root.addView(
            BtUi.text(
                c,
                "· 로그인하면 그 계정의 구독 채널이 '구독' 탭에 들어와요. 다른 계정으로 바꾸면 구독 목록도 그 계정 것으로 바뀌어요.\n" +
                    "· YouTube Premium이 없어도 귤튜브 기능은 모두 똑같이 쓸 수 있어요. Premium이 있으면 위의 'Premium 계정 연결'로 유튜브 뮤직을 더 좋게 쓸 수 있어요.\n" +
                    "· 앱에서 구독·구독 취소하면 유튜브 계정에도 똑같이 반영돼요.\n" +
                    "· 유튜브 홈 추천과 시청 기록은 유튜브가 다른 앱에 주지 않아 가져올 수 없어요.\n" +
                    "· 학교·회사 계정이나 보호자가 관리하는 계정은 구글이 막을 수 있어요. 개인 Gmail 계정으로 해 보세요.",
                14f,
                alpha = 0.6f
            ).apply { setPadding(dp(24), dp(24), dp(24), 0) }
        )

        setContentView(BtUi.withTopBar(c, "유튜브 계정", ScrollView(c).apply { addView(root) }))
        refresh()
        handleWebResult(intent)
        if (savedInstanceState == null && intent?.getBooleanExtra(EXTRA_GRANT_DRIVE, false) == true) grantDrive()
    }

    /** 업데이트 뒤 Drive 권한 추가: 지금 로그인한 방식 그대로 권한만 더 받음. */
    private fun grantDrive() {
        if (!YtAccount.isLoggedIn(this)) return
        if (WebLogin.hasLogin(this)) {
            setBusy(true, "구글 로그인 화면에서 Drive 권한을 허용해 주세요…")
            WebLogin.start(this, withDrive = true)
        } else {
            loginNative(withDrive = true)
        }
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
        ytmRow?.let { old ->
            val parent = old.parent as? android.view.ViewGroup ?: return@let
            val i = parent.indexOfChild(old)
            val n = buildYtmRow()
            parent.removeViewAt(i)
            parent.addView(n, i)
            ytmRow = n
        }
        loginBtn.visibility = if (loggedIn) View.GONE else View.VISIBLE
        quickBtn.visibility = loginBtn.visibility
        accountRows.visibility = if (loggedIn) View.VISIBLE else View.GONE
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        accountRows.alpha = if (busy) 0.5f else 1f
    }

    /** YouTube Music(Premium) 연결 줄: 상태를 부제목으로 */
    private fun buildYtmRow(): View = BtUi.navRow(
        this, R.drawable.ic_music_note, "Premium 계정 연결",
        org.schabi.newpipe.backtube.YtmAuth.summary(this)
    ) { if (!busy) org.schabi.newpipe.backtube.YtmLoginActivity.open(this) }

    private fun setBusy(b: Boolean, message: String? = null) {
        busy = b
        refresh(message)
    }

    /** 로그인: 먼저 안내 카드 → 브라우저 탭에서 구글 로그인(계정·채널 고르기). */
    private fun login(quick: Boolean = false) {
        org.schabi.newpipe.backtube.BtUi.guideDialog(
            this,
            "구글 로그인 안내",
            listOf(
                if (quick) {
                    "휴대폰에 등록된 계정 중 하나를 고르세요. (채널을 고르려면 위의 큰 버튼으로 로그인)"
                } else {
                    "계정을 고르세요. 채널이 여러 개면 '채널 선택'에서 쓸 채널을 누르세요."
                },
                "'Google에서 확인하지 않은 앱'이 나오면 [고급] → 맨 아래 [귤튜브(으)로 이동]을 누르세요. 개인이 만든 앱이라 나오는 안내예요.",
                "권한 화면에서 [모두 선택]에 체크하고 아래로 내려 [계속]을 누르세요. (체크 안 하면 구독·댓글이 안 돼요)",
                "'연결 앱'을 고르라고 나오면 [귤튜브] → [한 번만]을 누르면 앱으로 돌아와요."
            ),
            "로그인하기"
        ) {
            if (quick) {
                loginNative()
            } else {
                setBusy(true, "구글 로그인 화면을 여는 중…")
                WebLogin.start(this)
            }
        }
    }

    private var driveRow: android.view.View? = null

    /** Drive 동기화 줄 (연결 상태가 바뀌면 다시 만들어 바꿔 끼움). */
    private fun buildDriveRow(): android.view.View {
        val c = this
        val driveOn = org.schabi.newpipe.backtube.DriveMusicSync.isConnected(c)
        val driveSub = if (driveOn) {
            "연결됨 · 누르면 지금 맞추기"
        } else {
            org.schabi.newpipe.backtube.DriveMusicSync.lastError(c)?.let { "연결 안 됨 · $it" }
                ?: "꺼짐 · 다른 기기와 믹스·이어 듣기·시청 기록 맞추기"
        }
        return BtUi.navRow(
            c,
            R.drawable.ic_refresh,
            if (driveOn) "Google Drive 동기화" else "Google Drive 동기화 연결",
            driveSub
        ) {
            if (busy) return@navRow
            // 먼저 바로 맞춰 봄 (권한이 이미 있으면 그걸로 끝). 권한이 없을 때만 구글 로그인 화면으로
            setBusy(true, "동기화하는 중…")
            org.schabi.newpipe.backtube.DriveMusicSync.sync(applicationContext) { restored ->
                val app = applicationContext
                val connected = org.schabi.newpipe.backtube.DriveMusicSync.isConnected(app)
                val err = org.schabi.newpipe.backtube.DriveMusicSync.lastError(app)
                if (!isDestroyed) refreshDriveRow()
                when {
                    connected && err == null -> setBusy(
                        false,
                        if (restored) "다른 기기의 음악·시청 기록을 가져왔어요." else "동기화했어요."
                    )
                    err != null -> setBusy(false, "동기화 실패: $err")
                    else -> { setBusy(false); askDriveGrant() }
                }
            }
        }
    }

    private fun askDriveGrant() {
        val c = this
        run {
            run {
                BtUi.guideDialog(
                    this,
                    "Drive 동기화 권한",
                    listOf(
                        "앱 전용 Drive 저장 공간에 음악 믹스, 추천 목록, 이어 듣기 상태를 저장합니다.",
                        "일반 Drive 파일은 읽지 않습니다. Google 로그인 화면에서 권한을 허용해 주세요.",
                        "구글 화면에서 내 구글 계정(이메일)을 고르세요. 채널을 고르는 게 아니에요.",
                        "다른 기기에서도 같은 구글 계정을 고르면 서로 맞춰져요."
                    ),
                    "연결"
                ) {
                    setBusy(true, "Drive 권한을 연결하는 중…")
                    WebLogin.start(this, withDrive = true)
                }
            }
        }
    }

    private fun refreshDriveRow() {
        val old = driveRow ?: return
        val i = accountRows.indexOfChild(old)
        if (i < 0) return
        accountRows.removeViewAt(i)
        driveRow = buildDriveRow().also { accountRows.addView(it, i) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWebResult(intent)
    }

    override fun onResume() {
        super.onResume()
        // 유튜브에서 채널을 새로 만들었으면 바로 반영
        if (!busy) YtAccount.refreshChannel(this, force = true) { if (!isDestroyed && !busy) refresh() }
        // 로그인 탭을 그냥 닫고 돌아온 경우 '여는 중' 상태 풀기
        if (busy && !finishing) {
            window.decorView.postDelayed({ if (busy && !finishing) setBusy(false, "로그인을 끝내지 않았어요.") }, 1500)
        }
    }

    private var finishing = false

    /** 브라우저에서 돌아온 결과 처리. */
    private fun handleWebResult(i: Intent?) {
        val raw = i?.getStringExtra(EXTRA_WEB_RESULT) ?: return
        i.removeExtra(EXTRA_WEB_RESULT)
        finishing = true
        val uri = android.net.Uri.parse(raw)
        val drive = WebLogin.isDriveResult(uri)
        setBusy(true, if (drive) "Drive 연결 마무리 중…" else "로그인 마무리 중…")
        Thread {
            try {
                val token = WebLogin.finish(applicationContext, uri)
                runOnUiThread {
                    finishing = false
                    if (drive) onDriveAuthorized() else onAuthorized(token)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    finishing = false
                    setBusy(false, errorText(e))
                }
            }
        }.start()
    }

    /** 빠른 로그인: 기기에 등록된 구글 계정 선택 (비밀번호 입력 없음, 브랜드 채널 선택 불가). */
    private fun loginNative(withDrive: Boolean = false) {
        setBusy(true, "로그인 중…")
        Identity.getAuthorizationClient(this)
            .authorize(if (withDrive) YtAccount.driveRequest() else YtAccount.loginRequest())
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

    /** Drive 권한만 따로 받은 뒤: 바로 한 번 맞춤 (유튜브 로그인은 그대로). */
    private fun onDriveAuthorized() {
        setBusy(true, "동기화하는 중…")
        org.schabi.newpipe.backtube.DriveMusicSync.sync(applicationContext) { restored ->
            val app = applicationContext
            val err = org.schabi.newpipe.backtube.DriveMusicSync.lastError(app)
            if (!isDestroyed) refreshDriveRow()
            setBusy(
                false,
                when {
                    err != null -> "동기화 실패: $err"
                    restored -> "Drive 를 연결하고 다른 기기의 음악·시청 기록을 가져왔어요."
                    else -> "Drive 동기화를 연결했어요."
                }
            )
        }
    }

    private fun onAuthorized(token: String) {
        setBusy(true, "계정 정보를 불러오는 중…")
        Thread {
            try {
                val api = YtApi(token)
                val (title, pic) = api.myChannel()
                YtAccount.saveLogin(applicationContext, title, pic)
                YtAccount.saveChannelId(applicationContext, api.lastChannelId)
                YtAccount.saveChannelCountry(applicationContext, api.lastChannelCountry)
                // 다른 계정으로 바뀌었으면 구독 목록도 그 계정 것으로 (계정끼리 섞이지 않게)
                val switched = AccountSubs.switchToCurrent(applicationContext)
                val added = YtAccount.importSubscriptions(applicationContext, api)
                org.schabi.newpipe.backtube.DriveMusicSync.sync(applicationContext) {
                    val app = applicationContext
                    val message = when {
                        org.schabi.newpipe.backtube.DriveMusicSync.isConnected(app) -> "Google Drive 동기화가 연결됐어요."

                        // Drive 권한을 고르지 않고 로그인했으면 조용히 (유튜브 기능은 그대로 됨)
                        !WebLogin.hasScope(app, org.schabi.newpipe.backtube.DriveMusicSync.SCOPE) -> null

                        else -> "Drive 동기화에 실패했어요: ${org.schabi.newpipe.backtube.DriveMusicSync.lastError(app) ?: "잠시 뒤 다시 시도해 주세요."}"
                    }
                    if (message != null) Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                    if (!isDestroyed) refreshDriveRow()
                }
                runOnUiThread {
                    setBusy(
                        false,
                        if (switched) "로그인했어요. 구독 목록을 이 계정 것으로 바꿨어요. (유튜브에서 ${added}개)"
                        else "로그인했어요. 구독 채널 ${added}개를 가져왔어요."
                    )
                }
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
                if (WebLogin.hasLogin(applicationContext)) {
                    WebLogin.revokeAndClear(applicationContext)
                } else {
                    // 구글 허락은 취소(revoke)하지 않음 — 다른 기기의 로그인까지 풀리기 때문. 이 기기 토큰만 지움
                    val token = YtAccount.tokenBlocking(applicationContext)
                    if (token != null) {
                        runCatching { GoogleAuthUtil.clearToken(applicationContext, token) }
                    }
                }
            } catch (_: Exception) {
                // 끊기 실패해도 다시 로그인은 시도한다
            }
            YtAccount.logout(applicationContext)
            runOnUiThread { login() }
        }.start()
    }

    private fun logout() {
        val app = applicationContext
        Thread { runCatching { WebLogin.revokeAndClear(app) } }.start()
        WebLogin.clearDrive(app)
        YtAccount.logout(this)
        Toast.makeText(this, "로그아웃했어요. 앱 구독 목록은 그대로 남아요. 다른 계정으로 로그인하면 그 계정 목록으로 바뀌어요.", Toast.LENGTH_LONG).show()
        refresh()
    }

    companion object {
        const val EXTRA_WEB_RESULT = "web_login_result"
        const val EXTRA_GRANT_DRIVE = "grant_drive"

        fun errorText(e: Throwable): String {
            val cause = if (e is java.util.concurrent.ExecutionException) e.cause ?: e else e
            if (cause is ApiException && cause.statusCode == 10) {
                return "구글 로그인 설정이 아직 안 됐어요. (코드 10)"
            }
            if (cause is YtApi.NoChannel) return cause.message.orEmpty()
            val m = cause.message.orEmpty()
            if (m.contains("HTTP 401") || m.contains("invalid authentication", true)) {
                return "로그인이 풀렸어요. 보관함 → 계정에서 다시 로그인해 주세요."
            }
            if (m.startsWith("로그인이")) return m
            if (cause is java.io.IOException && !m.startsWith("HTTP")) return "인터넷 연결을 확인해 주세요."
            return "문제가 생겼어요: " + (m.ifEmpty { cause.javaClass.simpleName })
        }

        fun open(activity: android.app.Activity) {
            activity.startActivity(Intent(activity, AccountActivity::class.java))
        }
    }
}
