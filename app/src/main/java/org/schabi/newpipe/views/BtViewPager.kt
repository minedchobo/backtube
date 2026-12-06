package org.schabi.newpipe.views

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.viewpager.widget.ViewPager

/**
 * 귤튜브: 아래 탭일 땐 손가락으로 밀어 탭이 넘어가지 않게 (유튜브·아이폰처럼 탭은 눌러서만).
 * 옆으로 넘기는 믹스·추천 줄을 밀다가 엉뚱한 탭으로 넘어가던 것을 막음.
 */
class BtViewPager @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewPager(context, attrs) {
    var swipeEnabled = true

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        swipeEnabled && super.onInterceptTouchEvent(ev)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean =
        swipeEnabled && super.onTouchEvent(ev)
}
