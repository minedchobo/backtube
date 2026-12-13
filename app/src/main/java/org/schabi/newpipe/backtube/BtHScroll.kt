package org.schabi.newpipe.backtube

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import kotlin.math.abs

/**
 * 귤튜브: 세로로 넘기는 화면 안의 가로 줄 (믹스·최근 들은 음악 등).
 * 그냥 HorizontalScrollView 는 손가락이 조금만 비스듬해도 바깥 세로 스크롤이 먼저 가져가서
 * 옆으로 넘기려다 화면이 위아래로 움직이는 일이 잦았음 (태블릿에서 특히).
 * → 누르는 순간 바깥이 가로채지 못하게 막아 두고, 움직인 방향이 정해지면
 *   가로 쪽(세로의 0.6배만 넘어도)이면 계속 붙잡고, 확실히 세로면 바깥에 넘겨 줌.
 */
class BtHScroll(c: Context) : HorizontalScrollView(c) {
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var decided = false

    init { isHorizontalScrollBarEnabled = false }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; decided = false
                // 옆으로 넘길 게 없으면 처음부터 바깥에 맡김
                val canScroll = canScrollHorizontally(1) || canScrollHorizontally(-1)
                parent?.requestDisallowInterceptTouchEvent(canScroll)
                if (!canScroll) decided = true
            }
            MotionEvent.ACTION_MOVE -> if (!decided) {
                val dx = abs(e.x - downX)
                val dy = abs(e.y - downY)
                if (dx > slop || dy > slop) {
                    decided = true
                    val horizontal = dx >= dy * 0.6f
                    parent?.requestDisallowInterceptTouchEvent(horizontal)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(e)
    }
}
