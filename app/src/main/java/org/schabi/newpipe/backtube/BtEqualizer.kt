package org.schabi.newpipe.backtube

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** 지금 재생 중인 곡 표시 (막대 3개가 오르내림, 멈추면 낮게 멈춤) — 유튜브 뮤직·스포티파이처럼 */
class BtEqualizer(c: Context) : View(c) {
    var playing = true
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val r = RectF()

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val bw = w / 5f
        val t = System.currentTimeMillis() / 1000.0
        for (i in 0 until 3) {
            val f = if (playing) (0.35 + 0.65 * kotlin.math.abs(kotlin.math.sin(t * (2.6 + i * 0.9) + i * 1.3))).toFloat() else 0.3f
            val x = bw * (i * 2)
            r.set(x, h * (1f - f), x + bw, h)
            cv.drawRoundRect(r, bw / 3, bw / 3, paint)
        }
        if (playing) postInvalidateOnAnimation()
    }
}
