package org.schabi.newpipe.backtube

import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import us.shandian.giga.get.DownloadMission
import java.lang.ref.WeakReference

/**
 * 귤튜브: 다운로드 중이면 화면 위쪽에 작은 알림 '⬇ 제목 · 37%' → 끝나면 '✓ 제목 저장 완료'.
 * 화면을 가리지 않게 위에 작게. (진짜 알림창 알림도 그대로 있음)
 */
object BtDownloadToast {
    private val main = Handler(Looper.getMainLooper())
    private var host: WeakReference<Activity>? = null
    private var pill: TextView? = null
    private val running = LinkedHashSet<DownloadMission>()
    private var ticking = false

    @JvmStatic
    fun setHost(a: Activity) { host = WeakReference(a) }

    /** DownloadManagerService.handleMessage 에서 부름 */
    @JvmStatic
    fun onMessage(what: Int, m: DownloadMission?) {
        m ?: return
        main.post {
            when (what) {
                0 -> { if (running.add(m)) show("⬇ ${name(m)} 다운로드 시작"); startTick() }   // RUNNING
                2 -> { running.remove(m); show("✓ ${name(m)} 저장 완료", 2600) }                 // FINISHED
                3 -> { running.remove(m); show("다운로드 실패: ${name(m)}", 2600) }              // ERROR
                1, 4 -> running.remove(m)
            }
        }
    }

    private fun name(m: DownloadMission) = runCatching { m.storage.name.substringBeforeLast('.') }.getOrDefault("영상").take(28)

    private fun startTick() {
        if (ticking) return
        ticking = true
        main.postDelayed(object : Runnable {
            override fun run() {
                val m = running.firstOrNull()
                if (m == null) { ticking = false; return }
                val pct = if (m.length > 0) (m.done * 100 / m.length).toInt().coerceIn(0, 100) else -1
                show("⬇ ${name(m)}" + (if (pct >= 0) " · $pct%" else "") + (if (running.size > 1) "  (외 ${running.size - 1}개)" else ""))
                main.postDelayed(this, 700)
            }
        }, 700)
    }

    private fun show(text: String, hideAfter: Long = 0) {
        val a = host?.get() ?: return
        if (a.isFinishing) return
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        val t = pill?.takeIf { it.parent === content } ?: TextView(a).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = BtUi.rounded(0xE6202020.toInt(), BtUi.dp(a, 18).toFloat())
            setPadding(BtUi.dp(a, 16), BtUi.dp(a, 8), BtUi.dp(a, 16), BtUi.dp(a, 8))
            elevation = BtUi.dp(a, 12).toFloat()
            pill?.let { (it.parent as? ViewGroup)?.removeView(it) }
            content.addView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = BtUi.dp(a, 34); marginStart = BtUi.dp(a, 24); marginEnd = BtUi.dp(a, 24) })
            alpha = 0f; animate().alpha(1f).setDuration(150).start()
        }.also { pill = it }
        t.text = text
        t.bringToFront()
        t.removeCallbacks(hideRun)
        if (hideAfter > 0) t.postDelayed(hideRun, hideAfter)
    }

    private val hideRun = Runnable {
        val t = pill ?: return@Runnable
        t.animate().alpha(0f).setDuration(200).withEndAction { (t.parent as? ViewGroup)?.removeView(t); if (pill === t) pill = null }.start()
    }
}
