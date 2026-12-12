package org.schabi.newpipe.backtube

import android.content.Context
import android.graphics.Outline
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import androidx.appcompat.widget.AppCompatImageView

/**
 * 귤튜브: 모서리가 둥근 썸네일 (음악 화면처럼 앱 전체를 둥글게).
 * 크기에 맞춰 둥글기를 정함 — 작은 목록 썸네일은 덜, 큰 카드는 더 (높이의 약 9%, 8~16dp).
 */
class BtRoundImageView @JvmOverloads constructor(c: Context, attrs: AttributeSet? = null, def: Int = 0) :
    AppCompatImageView(c, attrs, def) {
    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) {
                val d = v.resources.displayMetrics.density
                val r = (v.height * 0.09f).coerceIn(8 * d, 16 * d)
                o.setRoundRect(0, 0, v.width, v.height, r)
            }
        }
        clipToOutline = true
    }
}
