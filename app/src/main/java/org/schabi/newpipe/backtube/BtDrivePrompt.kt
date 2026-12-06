package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import org.schabi.newpipe.ytaccount.AccountActivity
import org.schabi.newpipe.ytaccount.YtAccount

/**
 * 귤튜브 1.5.5: 업데이트 전에 로그인한 사용자는 Drive(앱 전용 저장 공간) 권한이 없음 →
 * 앱을 열면 '권한 추가가 필요해요' 창을 띄우고, 허용한 뒤에 쓰게 함 (기기 간 음악·시청 기록 맞추기).
 */
object BtDrivePrompt {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var checking = false
    private var dialog: android.app.Dialog? = null

    fun check(a: Activity) {
        val app = a.applicationContext
        if (!YtAccount.isLoggedIn(app) || checking || dialog?.isShowing == true) return
        val prefs = app.getSharedPreferences(PREFS, 0)
        if (prefs.getBoolean(grantedKey(app), false)) {
            // 권한은 있는데 아직 한 번도 못 맞췄으면(예: 서버 쪽 설정이 늦게 켜짐) 다시 시도
            if (DriveMusicSync.isConnected(app)) DriveMusicSync.syncIfConnected(app) else DriveMusicSync.sync(app)
            return
        }
        checking = true
        Thread {
            // 인터넷이 안 되는 등 확인을 못 하면 묻지 않음 (권한이 '없음'이 확실할 때만)
            val granted = runCatching { YtAccount.driveTokenBlocking(app) != null }.getOrDefault(true)
            main.post {
                checking = false
                if (granted) {
                    app.getSharedPreferences(PREFS, 0).edit().putBoolean(grantedKey(app), true).apply()
                    // 허용한 직후·처음: 바로 한 번 맞춤 (그 뒤로는 바뀔 때마다 자동)
                    if (!DriveMusicSync.isConnected(app)) DriveMusicSync.sync(app)
                    return@post
                }
                // 한 번만 묻는다 (구글이 어떤 계정엔 Drive 를 막아 허용이 안 되는데, 예전엔 닫을 수 없는 창이 계속 떠서 앱을 못 썼음)
                if (prefs.getBoolean(askedKey(app), false)) return@post
                if (!a.isFinishing && !a.isDestroyed && YtAccount.isLoggedIn(app)) {
                    prefs.edit().putBoolean(askedKey(app), true).apply()
                    show(a)
                }
            }
        }.start()
    }

    private fun askedKey(c: android.content.Context) = "asked_" + grantedKey(c)

    private fun grantedKey(c: android.content.Context) =
        "granted_" + (YtAccount.channelId(c) ?: YtAccount.channelTitle(c) ?: "x")

    /** 권한을 다시 확인하게 (로그아웃·채널 바꾸기 뒤). */
    fun reset(c: android.content.Context) {
        c.getSharedPreferences(PREFS, 0).edit().clear().apply()
    }

    private fun show(a: Activity) {
        val c = a
        val dp = { v: Int -> BtUi.dp(c, v) }
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(26), dp(24), dp(18))
            background = BtUi.rounded(BtSheet.bg(a), dp(28).toFloat())
        }
        card.addView(BtUi.text(c, "기기끼리 이어 듣기 켤까요?", 21f, bold = true).apply { gravity = Gravity.CENTER })
        card.addView(
            BtUi.text(
                c,
                "이제 휴대폰·태블릿 어디서 열어도 듣던 음악과 본 영상이 똑같이 이어져요. " +
                    "구글 화면이 나오면 아래 순서대로 누르기만 하면 돼요.",
                15f
            ).apply { setPadding(0, dp(12), 0, dp(4)) }
        )
        // 휴대폰이 익숙하지 않은 사람도 따라 하게: 실제로 보이는 단추 이름 그대로, 큰 번호
        listOf(
            "내 구글 계정을 눌러요. (유튜브에 쓰는 계정)",
            "'확인하지 않은 앱'이라고 나오면 [고급] → 맨 아래 [귤튜브(으)로 이동]을 눌러요. 직접 만든 앱이라 나오는 안내라 괜찮아요.",
            "화면을 아래로 내려 [계속]을 눌러요.",
            "'연결 앱'을 고르라고 나오면 [귤튜브] → [한 번만]을 눌러요."
        ).forEachIndexed { i, step ->
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(12), 0, 0)
            }
            row.addView(
                BtUi.text(c, "${i + 1}", 15f, bold = true).apply {
                    setTextColor(android.graphics.Color.BLACK); gravity = Gravity.CENTER
                    background = BtUi.rounded(BtUi.ACCENT, dp(14).toFloat())
                },
                LinearLayout.LayoutParams(dp(28), dp(28))
            )
            row.addView(
                BtUi.text(c, step, 16f),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
            )
            card.addView(row)
        }
        card.addView(
            BtUi.text(c, "일반 Drive 파일은 보거나 바꾸지 않아요. 구글이 '서비스를 사용할 수 없음'이라고 하면 이 계정은 Drive 동기화를 쓸 수 없는 거예요. 창을 닫으면 돼요. 유튜브 기능은 그대로 써요. 나중에 보관함 → 계정에서 켤 수도 있어요.", 13f, alpha = 0.6f).apply { setPadding(0, dp(14), 0, 0) }
        )
        val d = android.app.Dialog(a)
        card.addView(
            BtUi.text(c, "켜기", 18f, bold = true).apply {
                gravity = Gravity.CENTER
                setTextColor(android.graphics.Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
                minHeight = dp(56)
                setOnClickListener {
                    d.dismiss()
                    a.startActivity(Intent(a, AccountActivity::class.java).putExtra(AccountActivity.EXTRA_GRANT_DRIVE, true))
                }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) }
        )
        card.addView(
            BtUi.text(c, "나중에", 16f).apply {
                gravity = Gravity.CENTER
                minHeight = dp(48)
                alpha = 0.75f
                setOnClickListener { d.dismiss() }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
        )
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(card)
        // 동기화는 선택: 바깥 누르기·뒤로 가기로도 닫힘 (예전엔 못 닫아서 Drive 가 막힌 계정은 앱을 못 썼음)
        d.setCancelable(true)
        d.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setLayout(minOf(a.resources.displayMetrics.widthPixels - dp(32), dp(480)), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog = d
        d.show()
    }

    private const val PREFS = "bt_drive_prompt"
}
