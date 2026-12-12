package org.schabi.newpipe.backtube

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.schabi.newpipe.BuildConfig
import org.schabi.newpipe.R
import org.schabi.newpipe.util.ThemeHelper

/**
 * 귤튜브 정보 (예전엔 NewPipe 정보 화면이 떴음): 앱 이름·지금 버전 · 업데이트 확인 · 이번 버전에서 바뀐 점 · 문제 알리기 · 라이선스.
 */
class BtAboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        fun dp(v: Int) = BtUi.dp(this, v)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(24), 0, dp(32)) }

        // 머리: 귤튜브 그림 · 이름 · 버전
        val icon = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            background = BtUi.rounded(0, dp(24).toFloat()); clipToOutline = true
        }
        col.addView(icon, LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(BtUi.text(this, "귤튜브", 26f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0) },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val ver = BtUi.text(this, "버전 ${BuildConfig.VERSION_NAME}", 16f, alpha = 0.75f).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) }
        col.addView(ver, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val latest = BtUi.text(this, "", 13f, alpha = 0.55f).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, dp(18)) }
        col.addView(latest, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        col.addView(BtUi.navRow(this, R.drawable.ic_refresh, "업데이트 확인", "새 버전이 있으면 바로 받아요") {
            UpdateChecker.checkNow(this) { name -> paintLatest(latest, name) }
        })
        col.addView(BtUi.navRow(this, R.drawable.ic_description, "이번 버전에서 바뀐 점", "${BuildConfig.VERSION_NAME} 새 기능·고친 점") { showNotes() })
        col.addView(BtUi.navRow(this, R.drawable.ic_history, "지난 버전 기록", "GitHub 릴리스") {
            open("https://github.com/minedchobo/backtube/releases")
        })
        col.addView(BtUi.navRow(this, R.drawable.ic_bug_report, "문제 알리기", "GitHub 이슈") {
            open("https://github.com/minedchobo/backtube/issues")
        })
        col.addView(BtUi.navRow(this, R.drawable.ic_info_outline, "오픈소스 라이선스", "귤튜브가 쓰는 라이브러리") {
            runCatching { org.schabi.newpipe.util.NavigationHelper.openLicenses(this) }
        })
        col.addView(BtUi.text(this, "귤튜브는 자유 소프트웨어 NewPipe(GPLv3)를 바탕으로 만들었어요.", 12f, alpha = 0.45f).apply {
            gravity = Gravity.CENTER; setPadding(dp(24), dp(24), dp(24), 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val scroll = ScrollView(this).apply { addView(col) }
        setContentView(BtUi.withTopBar(this, "귤튜브 정보", scroll))
        // 서버의 최신 버전도 조용히 (최신인지 한눈에)
        Thread {
            val n = runCatching { UpdateChecker.latestStatus() }.getOrNull()
            runOnUiThread { if (!isFinishing) paintLatest(latest, n) }
        }.start()
    }

    private fun paintLatest(v: TextView, status: String?) {
        val fresh = status?.startsWith("새 버전") == true
        v.text = when {
            status == null -> ""
            fresh -> "$status — '업데이트 확인'을 눌러 주세요"
            else -> status
        }
        v.setTextColor(if (fresh) BtUi.ACCENT else BtUi.textColor(this))
        v.alpha = if (fresh) 1f else 0.55f
    }

    private fun showNotes() {
        BtSheet.show(this, "${BuildConfig.VERSION_NAME}에서 바뀐 점") { body, _ ->
            val t = BtUi.text(this, "불러오는 중…", 15f).apply { setPadding(BtUi.dp(this@BtAboutActivity, 20), 0, BtUi.dp(this@BtAboutActivity, 20), BtUi.dp(this@BtAboutActivity, 20)); setLineSpacing(0f, 1.3f) }
            body.addView(t)
            Thread {
                val n = runCatching { UpdateChecker.notesOf(BuildConfig.VERSION_NAME) }.getOrNull()
                runOnUiThread { t.text = n ?: "불러오지 못했어요. 인터넷 연결을 확인해 주세요." }
            }.start()
        }
    }

    private fun open(url: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

    companion object {
        @JvmStatic
        fun open(c: android.content.Context) =
            c.startActivity(Intent(c, BtAboutActivity::class.java).addFlags(if (c is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
