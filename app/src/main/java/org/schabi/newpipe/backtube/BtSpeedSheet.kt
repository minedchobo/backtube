package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import org.schabi.newpipe.player.Player
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 귤튜브: 재생 속도 (유튜브 앱처럼)
 *   1.00x
 *   (−)  ───●───────  (+)      ← 0.05 씩, 0.25x ~ 3x, 끌면 바로 바뀜
 *   [1.0] [1.25] [1.5] [2.0] [3.0]
 *    일반
 */
object BtSpeedSheet {
    private const val MIN = 0.25f
    private const val MAX = 3f
    private const val STEP = 0.05f
    private val PRESETS = floatArrayOf(1f, 1.25f, 1.5f, 2f, 3f)

    private fun steps(s: Float) = ((s - MIN) / STEP).roundToInt()
    private fun speedOf(step: Int) = ((MIN + step * STEP) * 100).roundToInt() / 100f
    private fun label(s: Float) = String.format(java.util.Locale.US, "%.2fx", s)
    private fun chipText(s: Float) = if (s == s.toInt().toFloat()) String.format(java.util.Locale.US, "%.1f", s) else s.toString()

    @JvmStatic
    fun show(a: Activity, player: Player) {
        BtSheet.show(a, null) { body, _ ->
            val dp = { v: Int -> BtUi.dp(a, v) }
            val dark = BtSheet.isDark(a)
            val fg = if (dark) Color.WHITE else 0xFF0F0F0F.toInt()
            val chipBg = if (dark) 0xFF3A3A3A.toInt() else 0xFFEDEDED.toInt()
            val chipOn = if (dark) Color.WHITE else 0xFF0F0F0F.toInt()
            val chipOnFg = if (dark) Color.BLACK else Color.WHITE

            var speed = player.playbackSpeed.coerceIn(MIN, MAX)
            val big = BtUi.text(a, label(speed), 24f, bold = true).apply { gravity = Gravity.CENTER; setTextColor(fg) }
            body.addView(big, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(10) })

            val bar = SeekBar(a).apply {
                max = steps(MAX)
                progress = steps(speed)
                progressTintList = ColorStateList.valueOf(fg)
                thumbTintList = ColorStateList.valueOf(fg)
                progressBackgroundTintList = ColorStateList.valueOf(0x66808080)
            }
            val chips = ArrayList<Pair<Float, TextView>>()

            fun paint() {
                big.text = label(speed)
                for ((v, t) in chips) {
                    val on = abs(v - speed) < 0.001f
                    t.background = BtUi.rounded(if (on) chipOn else chipBg, dp(22).toFloat())
                    t.setTextColor(if (on) chipOnFg else fg)
                }
            }

            fun apply(s: Float, fromBar: Boolean = false) {
                speed = s.coerceIn(MIN, MAX)
                if (!fromBar) bar.progress = steps(speed)
                player.setPlaybackParameters(speed, player.playbackPitch, player.playbackSkipSilence)
                paint()
            }

            fun round(text: String, onClick: () -> Unit) = BtUi.text(a, text, 26f).apply {
                gravity = Gravity.CENTER
                setTextColor(fg)
                background = BtUi.rounded(chipBg, dp(26).toFloat())
                BtUi.clickable(this) { onClick() }
            }

            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(16), 0)
            }
            row.addView(round("−") { apply(speedOf(steps(speed) - 1)) }, LinearLayout.LayoutParams(dp(52), dp(52)))
            row.addView(bar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
            row.addView(round("+") { apply(speedOf(steps(speed) + 1)) }, LinearLayout.LayoutParams(dp(52), dp(52)))
            body.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) apply(speedOf(p), fromBar = true)
                }
                override fun onStartTrackingTouch(s: SeekBar) {
                    s.parent?.requestDisallowInterceptTouchEvent(true) // 끄는 동안 창이 같이 끌려 내려가지 않게
                }
                override fun onStopTrackingTouch(s: SeekBar) = Unit
            })

            val chipRow = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12), dp(22), dp(12), dp(16))
            }
            for (v in PRESETS) {
                val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                val t = BtUi.text(a, chipText(v), 16f).apply {
                    gravity = Gravity.CENTER
                    BtUi.clickable(this) { apply(v) }
                }
                chips += v to t
                col.addView(t, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))
                if (v == 1f) col.addView(BtUi.text(a, "일반", 13f).apply { gravity = Gravity.CENTER; setTextColor(BtSheet.sub(a)); setPadding(0, dp(6), 0, 0) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                chipRow.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
            }
            body.addView(chipRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            paint()
        }
    }
}
