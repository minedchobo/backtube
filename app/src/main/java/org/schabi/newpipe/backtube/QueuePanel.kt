package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.R
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.image.CoilHelper

/**
 * 재생목록으로 틀었을 때 (유튜브처럼):
 *  - 영상 화면 아래쪽에 [다음: 곡 이름 ^] 막대
 *  - 누르면 영상 바로 아래부터 목록 창: 반복(전체 → 한 곡 → 끔)·섞기 버튼, 지금 곡 표시, 누르면 그 곡으로
 *  - 세로: 창 위쪽(손잡이·제목)을 끌어 높이 조절 — 화면 맨 위까지 펼치기, 아래로 많이 내리면 닫힘
 *  - 가로(태블릿): 오른쪽 추천 영상 칸을 재생목록이 꽉 채우고, 옆으로 밀면 추천 영상 ↔ 재생목록 (페이지 넘기듯)
 *  - 세로에서 고른 비율은 기억함
 */
class QueuePanel(
    private val a: Activity,
    private val root: FrameLayout,
    /** 목록 창이 시작할 높이 (영상 아래) */
    private val topOf: () -> Int,
    /** 막대를 올려 둘 아래 여백 (아래 탭 줄 높이) */
    private val bottomOf: () -> Int,
    private val playerOf: () -> Player?,
    /** 가로(태블릿)에서 목록을 세울 오른쪽 칸 (추천 영상 칸). 없으면 null */
    private val sideOf: () -> View? = { null },
) {
    private fun dp(v: Int) = BtUi.dp(a, v)
    private val dark = BtSheet.isDark(a)
    private val bg = if (dark) 0xFF1F1F1F.toInt() else 0xFFF2F2F2.toInt()
    private var bar: LinearLayout? = null
    private var barNext: TextView? = null
    private var barSub: TextView? = null
    private var panel: LinearLayout? = null
    private var panelTitle: TextView? = null
    private var panelSub: TextView? = null
    private var repeatBtn: ImageView? = null
    private var shuffleBtn: ImageView? = null
    private var list: RecyclerView? = null
    private var fullscreen = false
    private var queue: PlayQueue? = null
    /** 지금 열린 창이 가로 칸 모드인지 */
    private var panelSide = false
    /** 손가락으로 높이 조절 중 (그동안 저장된 비율로 되돌리지 않음) */
    private var resizing = false
    /** 가로 칸에서 사용자가 닫은 큐 (그 큐에선 다시 자동으로 안 펼침) */
    private var sideClosedFor: PlayQueue? = null
    private val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(a)
    private val layoutWatch = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> root.post { applyLayout() } }
    init {
        root.addOnLayoutChangeListener(layoutWatch)
        currentRef = java.lang.ref.WeakReference(this)
    }

    /** 가로 칸 위치 (root 기준 왼쪽, 위, 너비, 높이). 세로면 null */
    private fun sideRect(): IntArray? {
        val s = sideOf() ?: return null
        if (s.visibility == View.GONE || s.width <= 0 || s.height <= 0) return null
        val r = IntArray(2); val v = IntArray(2)
        root.getLocationInWindow(r); s.getLocationInWindow(v)
        return intArrayOf(v[0] - r[0], v[1] - r[1], s.width, s.height)
    }

    /** 세로 창 높이 비율 = 화면 높이 대비 (기본: 영상 아래부터 끝까지) */
    private fun ratio(): Float {
        // 3단계: 막대(닫힘) · 영상 바로 아래 · 화면 꽉. 기억하는 건 '꽉'인지 아닌지만
        val saved = prefs.getFloat(RATIO_KEY, -1f)
        if (saved >= 0.95f) return 1f
        val h = root.height
        return if (h > 0) ((h - topOf()).toFloat() / h).coerceIn(MIN_PORT, 1f) else 0.6f
    }

    /** 창·막대 크기와 위치를 지금 화면에 맞춤 (회전·크기 바뀜 때도) */
    private fun applyLayout() {
        val side = sideRect()
        val q = queue
        // 가로(태블릿)면 오른쪽 칸에 재생목록을 바로 펼쳐 둠 (밀어서 닫으면 그 재생목록에선 막대로)
        if (panel == null && side != null && q != null && q.size() > 1 && !fullscreen && sheetOpen && sideClosedFor !== q) {
            openPanel(animate = false); return
        }
        val p = panel
        if (p != null && !resizing) {
            if ((side != null) != panelSide) {
                // 돌렸음: 세로 → 가로면 오른쪽 칸으로 다시 열고, 가로 → 세로면 닫고 막대만
                val wasSide = panelSide
                closePanel()
                if (wasSide) refresh() else openPanel(animate = false)
                return
            }
            val lp = p.layoutParams as? FrameLayout.LayoutParams ?: return
            val want = panelParams(side)
            if (lp.width != want.width || lp.height != want.height || lp.leftMargin != want.leftMargin ||
                lp.topMargin != want.topMargin || lp.gravity != want.gravity) p.layoutParams = want
        }
        (bar?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            // 가로 칸: 아래 탭 줄은 왼쪽에만 있으니 칸 바닥에 바로 붙임
            val bottom = if (side != null) maxOf(0, root.height - (side[1] + side[3])) else bottomOf()
            val w = side?.get(2) ?: MATCH_PARENT
            val l = side?.get(0) ?: 0
            if (lp.bottomMargin != bottom || lp.width != w || lp.leftMargin != l) {
                lp.bottomMargin = bottom; lp.width = w; lp.leftMargin = l
                lp.gravity = Gravity.BOTTOM or Gravity.START
                bar?.layoutParams = lp
            }
        }
    }

    private fun panelParams(side: IntArray?): FrameLayout.LayoutParams = if (side != null) {
        FrameLayout.LayoutParams(side[2], side[3], Gravity.TOP or Gravity.START).apply {
            leftMargin = side[0]; topMargin = side[1]
        }
    } else {
        FrameLayout.LayoutParams(MATCH_PARENT, (root.height * ratio()).toInt().coerceAtLeast(dp(160)), Gravity.BOTTOM)
    }

    /** 세로: 끌어서 높이 바꾸기. dy = 손가락이 움직인 만큼(아래가 +) */
    private fun dragBy(dy: Float) {
        val p = panel ?: return
        if (panelSide) return
        val lp = p.layoutParams as? FrameLayout.LayoutParams ?: return
        // 아래로 내리면 닫히도록 최소보다 조금 더 내려갈 수 있음
        lp.height = (lp.height - dy).toInt().coerceIn(dp(120), root.height)
        p.layoutParams = lp
    }

    /**
     * 손을 떼면 단계로 착 붙음: 막대(닫힘) · 영상 바로 아래 · 화면 꽉.
     * 예전엔 '가장 가까운 단계'라 꽤 내려도 절반을 못 넘으면 다시 올라갔음(저항이 셈) →
     * 끌던 방향으로 72dp(또는 다음 단계까지 1/4)만 가도, 또는 살짝 튕기기만 해도 그쪽으로.
     * @param h0 끌기 시작할 때 높이, vy 손 뗄 때 속도(아래로 +, px/초)
     */
    private fun dragEnd(h0: Int, vy: Float) {
        val p = panel ?: return
        if (panelSide) return
        val total = root.height.takeIf { it > 0 } ?: return
        val h = p.layoutParams.height
        val half = (total - topOf()).coerceIn(dp(160), total)
        val stops = listOf(0, half, total)
        val fling = dp(350).toFloat()
        val target = when {
            vy > fling -> stops.filter { it < h - dp(8) }.maxOrNull() ?: 0
            vy < -fling -> stops.filter { it > h + dp(8) }.minOrNull() ?: total
            else -> {
                val below = stops.filter { it <= h }.maxOrNull() ?: 0
                val above = stops.filter { it >= h }.minOrNull() ?: total
                if (above == below) above else {
                    // 끌던 방향으로 손가락 한 마디(72dp)쯤, 또는 다음 단계까지 1/4 만 가도 넘어감
                    val need = minOf((above - below) / 4, dp(72))
                    if (h < h0) (if (above - h >= need) below else above) else (if (h - below >= need) above else below)
                }
            }
        }
        val anim = android.animation.ValueAnimator.ofInt(h, maxOf(target, 1)).setDuration(180)
        anim.addUpdateListener {
            if (panel !== p) return@addUpdateListener
            val lp = p.layoutParams; lp.height = it.animatedValue as Int; p.layoutParams = lp
        }
        anim.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (panel !== p) return
                when (target) {
                    0 -> { closePanel(); refresh() }
                    total -> { prefs.edit().putFloat(RATIO_KEY, 1f).apply(); applyLayout() }
                    else -> { prefs.edit().remove(RATIO_KEY).apply(); applyLayout() }
                }
            }
        })
        resizing = true
        anim.start()
        p.postDelayed({ resizing = false }, 200)
    }

    // ---- 가로 칸: 옆으로 밀어 재생목록 ↔ 추천 영상 ----
    private val slop = ViewConfiguration.get(a).scaledTouchSlop
    private var swTracking = false
    private var swActive = false
    /** 옆으로 밀었지만 넘길 방향이 아님 → 아래 영상이 눌리지 않게 이 손가락은 삼킴 */
    private var swSwallow = false
    private var swDownX = 0f
    private var swDownY = 0f
    private var swStartX = 0f
    private var swStartTx = 0f
    /** 휙 튕기기(속도)로도 넘기게 — 화면 기준 좌표로 잰다 */
    private var swVt: android.view.VelocityTracker? = null

    private fun swTrack(e: MotionEvent) {
        val ev = MotionEvent.obtain(e)
        ev.setLocation(e.rawX, e.rawY)
        swVt?.addMovement(ev)
        ev.recycle()
    }

    private fun setSlide(p: View, tx: Float) {
        p.translationX = tx
        // 왼쪽 영상 위로 넘어가는 부분은 안 그림
        p.clipBounds = android.graphics.Rect((-tx).toInt().coerceAtLeast(0), 0, p.width.coerceAtLeast(1), p.height.coerceAtLeast(1))
    }

    /** 아래 목록이 누름 상태로 남거나 눌리지 않게 취소를 보냄 */
    private fun cancelChildren(e: MotionEvent) {
        val c = MotionEvent.obtain(e); c.action = MotionEvent.ACTION_CANCEL
        a.window.superDispatchTouchEvent(c); c.recycle()
    }

    /** 액티비티 터치를 먼저 봄. 옆으로 미는 중이면 true (아래 뷰엔 안 보냄) */
    private fun onTouch(e: MotionEvent): Boolean {
        val q = queue
        if (fullscreen || q == null || q.size() <= 1) { swTracking = false; swActive = false; return false }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swActive = false; swSwallow = false
                val s = sideRect()
                val r = IntArray(2); root.getLocationOnScreen(r)
                val x = e.rawX - r[0]; val y = e.rawY - r[1]
                swTracking = s != null && x >= s[0] && x < s[0] + s[2] && y >= s[1] && y < s[1] + s[3]
                swDownX = e.rawX; swDownY = e.rawY
                swVt?.recycle(); swVt = android.view.VelocityTracker.obtain(); swTrack(e)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                swTrack(e)
                if (swSwallow) return true
                if (!swTracking) return false
                val dx = e.rawX - swDownX; val dy = e.rawY - swDownY
                if (!swActive) {
                    if (kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx)) { swTracking = false; return false }
                    if (kotlin.math.abs(dx) < slop || kotlin.math.abs(dx) < kotlin.math.abs(dy)) return false
                    val s = sideRect() ?: run { swTracking = false; return false }
                    if (!((panel != null && dx < 0) || (panel == null && dx > 0))) {
                        // 반대 방향으로 밂: 넘길 건 없지만 영상이 눌리면 안 됨
                        swSwallow = true; cancelChildren(e); return true
                    }
                    if (panel != null && dx < 0) {
                        swStartTx = 0f                         // 재생목록 → 왼쪽으로 밀어 추천 영상
                    } else if (panel == null && dx > 0) {
                        openPanel(animate = false)             // 추천 영상 → 오른쪽으로 밀어 재생목록
                        val p = panel ?: run { swTracking = false; return false }
                        swStartTx = -s[2].toFloat()
                        setSlide(p, swStartTx)
                    } else { swTracking = false; return false }
                    swActive = true; swStartX = e.rawX
                    cancelChildren(e)
                }
                val p = panel ?: return true
                setSlide(p, (swStartTx + e.rawX - swStartX).coerceIn(-p.width.toFloat(), 0f))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swTrack(e)
                swVt?.computeCurrentVelocity(1000)
                val vx = if (e.actionMasked == MotionEvent.ACTION_UP) swVt?.xVelocity ?: 0f else 0f
                swVt?.recycle(); swVt = null
                if (swSwallow) { swSwallow = false; swTracking = false; return true }
                val was = swActive
                swTracking = false; swActive = false
                if (!was) return false
                val p = panel ?: return true
                val w = p.width.toFloat()
                // 예전엔 1/4 넘게 밀어야 넘어가서 뻑뻑했음 → 12% 만 밀거나, 그 방향으로 휙 튕기면 넘김
                val moved = p.translationX - swStartTx
                val fling = dp(450).toFloat()
                val toList = if (swStartTx == 0f) !(moved < -w * 0.12f || (vx < -fling && moved < 0))
                    else (moved > w * 0.12f || (vx > fling && moved > 0))
                val target = if (toList) 0f else -w
                val anim = android.animation.ValueAnimator.ofFloat(p.translationX, target).setDuration(200)
                anim.interpolator = android.view.animation.DecelerateInterpolator()
                anim.addUpdateListener { setSlide(p, it.animatedValue as Float) }
                anim.addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (toList) { p.translationX = 0f; p.clipBounds = null; sideClosedFor = null }
                        else if (panel === p) { sideClosedFor = queue; closePanel(); refresh() }
                    }
                })
                anim.start()
                return true
            }
        }
        return swActive
    }

    /** 위아래로 끌면 [dragBy] 로 보내는 영역 (안의 버튼 누르기는 그대로 됨) */
    private inner class DragZone : LinearLayout(a) {
        private var downY = 0f
        private var lastY = 0f
        private var dragging = false
        private var startH = 0
        private var vt: android.view.VelocityTracker? = null

        private fun track(e: MotionEvent) {
            val c = MotionEvent.obtain(e); c.setLocation(e.rawX, e.rawY); vt?.addMovement(c); c.recycle()
        }

        private fun beginDrag() {
            startH = panel?.layoutParams?.height ?: 0
            vt?.recycle(); vt = android.view.VelocityTracker.obtain()
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY; lastY = e.rawY; dragging = false
                    // 영상 화면(아래 창) 이 먼저 끌어가지 않게
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> if (!dragging && kotlin.math.abs(e.rawY - downY) > slop) {
                    dragging = true; lastY = e.rawY; beginDrag(); track(e)
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            return dragging
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY; lastY = e.rawY; dragging = false
                    // 영상 화면(아래 창) 이 먼저 끌어가지 않게
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && kotlin.math.abs(e.rawY - downY) > slop) {
                        dragging = true; lastY = e.rawY; beginDrag()
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) { track(e); resizing = true; dragBy(e.rawY - lastY); lastY = e.rawY }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val was = dragging
                    dragging = false; resizing = false
                    var vy = 0f
                    if (e.actionMasked == MotionEvent.ACTION_UP) { track(e); vt?.computeCurrentVelocity(1000); vy = vt?.yVelocity ?: 0f }
                    vt?.recycle(); vt = null
                    if (was) dragEnd(startH, vy)
                }
            }
            return true
        }
    }

    private fun handleBar(): View = View(a).apply { background = BtUi.rounded(0x77808080, dp(3).toFloat()) }

    private fun titleOf(q: PlayQueue?): String =
        if (q is org.schabi.newpipe.player.playqueue.MusicPlayQueue) MusicResume.load(a)?.title?.ifEmpty { null } ?: "재생목록" else "재생목록"

    private fun subText(q: PlayQueue) =
        "${q.index + 1}/${q.size()}" + if (panelSide) "  ·  ← 밀면 추천 영상" else ""

    /** 아래 플레이어가 크게 펼쳐져 있는지 (접혀 있으면 막대·창 숨김) */
    private var sheetOpen = true

    fun setSheetOpen(open: Boolean) {
        if (sheetOpen == open) return
        sheetOpen = open
        refresh()
    }

    fun setFullscreen(f: Boolean) {
        fullscreen = f
        refresh()
    }

    /** 큐가 바뀌거나 곡이 넘어갈 때마다 부름. */
    fun update(q: PlayQueue?) {
        queue = q
        refresh()
    }

    private fun refresh() {
        val q = queue
        val show = q != null && q.size() > 1 && !fullscreen && sheetOpen
        if (!show) {
            bar?.visibility = View.GONE
            closePanel()
            return
        }
        ensureBar()
        val idx = q!!.index
        val loop = playerOf()?.repeatMode == com.google.android.exoplayer2.Player.REPEAT_MODE_ALL
        val next = q.getItem(idx + 1) ?: if (loop) q.getItem(0) else null
        barNext?.text = if (next != null) "다음: ${BtTitles.shown(next.url, next.title)}" else "마지막 영상이에요"
        if (next != null) BtTitles.want(next.url, next.title) { barNext?.text = "다음: ${BtTitles.shown(next.url, next.title)}" }
        barSub?.text = "${titleOf(queue)} · ${idx + 1}/${q.size()}" + if (sideRect() != null) "  ·  → 밀면 재생목록" else ""
        bar?.visibility = if (panel == null) View.VISIBLE else View.GONE
        panel?.let {
            panelSub?.text = subText(q)
            paintModes()
            list?.adapter?.notifyDataSetChanged()
        }
        applyLayout()
    }

    private fun ensureBar() {
        if (bar != null) return
        val b = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 아래 탭 줄에 딱 붙게 (위쪽만 둥글게)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(bg)
                val r = dp(14).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            elevation = dp(6).toFloat()
            setPadding(dp(16), dp(10), dp(12), dp(10))
        }
        b.addView(BtUi.icon(a, R.drawable.ic_playlist_play, 26, BtUi.ACCENT))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        barNext = BtUi.text(a, "", 15f, bold = true, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END }
        barSub = BtUi.text(a, "", 13f, alpha = 0.65f, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END }
        col.addView(barNext); col.addView(barSub)
        b.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        b.addView(BtUi.icon(a, R.drawable.ic_bt_expand_less, 28))
        BtUi.clickable(b) { openPanel() }
        // 막대를 위로 쓸어 올려도 열림 (닫힘 → 영상 아래 단계)
        var downY = 0f
        b.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; false }
                MotionEvent.ACTION_MOVE -> if (downY - e.rawY > slop * 2 && panel == null) {
                    b.isPressed = false
                    openPanel(); true
                } else false
                else -> false
            }
        }
        root.addView(b, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(0, 0, 0, bottomOf())
        })
        bar = b
    }

    private fun openPanel(animate: Boolean = true) {
        if (panel != null) return
        val q = queue ?: return
        val side = sideRect()
        panelSide = side != null
        val p = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (dark) 0xFF141414.toInt() else 0xFFFFFFFF.toInt())
            isClickable = true
            elevation = dp(8).toFloat()
        }
        // 위쪽 = 끌어서 높이 조절 (세로). 가로 칸은 아래 손잡이로
        val top: LinearLayout = if (panelSide) LinearLayout(a) else DragZone()
        top.orientation = LinearLayout.VERTICAL
        if (!panelSide) {
            top.addView(handleBar(), LinearLayout.LayoutParams(dp(44), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10); bottomMargin = dp(2)
            })
        }
        val head = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), 0)
        }
        val titles = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        panelTitle = BtUi.text(a, titleOf(queue), 19f, bold = true, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END }
        panelSub = BtUi.text(a, subText(q), 13f, alpha = 0.65f)
        titles.addView(panelTitle); titles.addView(panelSub)
        head.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        // 재생목록 통째로 새 재생목록에 저장
        val save = FrameLayout(a).apply { setPadding(dp(10), dp(10), dp(10), dp(10)); addView(BtUi.icon(a, R.drawable.ic_playlist_add, 26)) }
        BtUi.clickable(save) { BtSaveQueue.show(a, queue, titleOf(queue)) }
        head.addView(save)
        val close = FrameLayout(a).apply { setPadding(dp(10), dp(10), dp(10), dp(10)); addView(BtUi.icon(a, R.drawable.ic_close, 26)) }
        BtUi.clickable(close) { if (panelSide) sideClosedFor = queue; closePanel(); refresh() }
        head.addView(close)
        top.addView(head)
        // 반복 · 섞기 (왼쪽 위, 유튜브처럼)
        val modes = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(6))
        }
        repeatBtn = ImageView(a).apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
        shuffleBtn = ImageView(a).apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
        BtUi.clickable(repeatBtn!!) {
            val pl = playerOf() ?: return@clickable
            // 유튜브처럼: 끔 → 재생목록 전체 반복 → 한 개 반복 → 끔
            val want = when (pl.repeatMode) {
                com.google.android.exoplayer2.Player.REPEAT_MODE_OFF -> com.google.android.exoplayer2.Player.REPEAT_MODE_ALL
                com.google.android.exoplayer2.Player.REPEAT_MODE_ALL -> com.google.android.exoplayer2.Player.REPEAT_MODE_ONE
                else -> com.google.android.exoplayer2.Player.REPEAT_MODE_OFF
            }
            repeat(3) { if (pl.repeatMode != want) pl.cycleNextRepeatMode() }
            android.widget.Toast.makeText(a, when (pl.repeatMode) {
                com.google.android.exoplayer2.Player.REPEAT_MODE_ALL -> "재생목록 전체 반복"
                com.google.android.exoplayer2.Player.REPEAT_MODE_ONE -> "지금 영상 한 개 반복"
                else -> "반복 끔"
            }, android.widget.Toast.LENGTH_SHORT).show()
            paintModes()
        }
        BtUi.clickable(shuffleBtn!!) {
            val pl = playerOf() ?: return@clickable
            pl.toggleShuffleModeEnabled()
            root.postDelayed({ paintModes(); list?.adapter?.notifyDataSetChanged() }, 150)
        }
        modes.addView(repeatBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        modes.addView(shuffleBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        top.addView(modes)
        p.addView(top)
        p.addView(View(a).apply { setBackgroundColor(0x22808080) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
        val rv = RecyclerView(a).apply {
            layoutManager = LinearLayoutManager(a)
            adapter = Adapter()
        }
        BtMusicPrefetch.watch(rv) { i -> queue?.getItem(i)?.url?.let { org.schabi.newpipe.ytaccount.YtApi.videoIdFromUrl(it) } }
        p.addView(rv, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        list = rv
        root.addView(p, panelParams(side))
        panel = p
        bar?.visibility = View.GONE
        paintModes()
        rv.scrollToPosition(maxOf(0, q.index - 1))
        if (animate) {
            if (panelSide) p.alpha = 0f else { p.translationY = dp(400).toFloat(); p.alpha = 0f }
            p.animate().translationY(0f).alpha(1f).setDuration(200).start()
        }
        openRef = java.lang.ref.WeakReference(this)
    }

    fun closePanel(): Boolean {
        val p = panel ?: return false
        panel = null; list = null
        root.removeView(p)
        if (openRef?.get() === this) openRef = null
        return true
    }

    private fun paintModes() {
        val pl = playerOf()
        val rep = pl?.repeatMode ?: com.google.android.exoplayer2.Player.REPEAT_MODE_OFF
        repeatBtn?.apply {
            setImageResource(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_ONE) R.drawable.ic_bt_repeat_one else R.drawable.ic_repeat)
            imageTintList = ColorStateList.valueOf(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_OFF) BtUi.textColor(a) else BtUi.ACCENT)
            alpha = if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_OFF) 0.6f else 1f
        }
        val sh = queue?.isShuffled == true
        shuffleBtn?.apply {
            setImageResource(R.drawable.ic_shuffle)
            imageTintList = ColorStateList.valueOf(if (sh) BtUi.ACCENT else BtUi.textColor(a))
            alpha = if (sh) 1f else 0.6f
        }
    }

    private class VH(val v: LinearLayout, val thumb: ImageView, val title: TextView, val sub: TextView, val dur: TextView) : RecyclerView.ViewHolder(v)

    private inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = queue?.size() ?: 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            val box = FrameLayout(a).apply { background = BtUi.rounded(0x33808080, dp(8).toFloat()); clipToOutline = true }
            val th = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            box.addView(th, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            val dur = BtUi.text(a, "", 11f, bold = true).apply {
                setTextColor(android.graphics.Color.WHITE)
                background = BtUi.rounded(0xCC000000.toInt(), dp(4).toFloat())
                setPadding(dp(4), dp(1), dp(4), dp(1))
            }
            box.addView(dur, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(4), dp(4)) })
            row.addView(box, LinearLayout.LayoutParams(dp(150), dp(84)))
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
            val t = BtUi.text(a, "", 15f, lines = 2).apply { ellipsize = TextUtils.TruncateAt.END }
            val s = BtUi.text(a, "", 13f, alpha = 0.65f, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0) }
            col.addView(t); col.addView(s)
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            return VH(row, th, t, s, dur)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val q = queue ?: return
            val it = q.getItem(position) ?: return
            BtTitles.bind(h.title, it.url, it.title) // 영어 음원 제목도 내 언어로
            h.sub.text = BtTitles.channelName(it.url, it.uploader)
            h.dur.text = if (it.duration > 0) Localization.getDurationString(it.duration) else ""
            h.dur.visibility = if (it.duration > 0) View.VISIBLE else View.GONE
            CoilHelper.loadThumbnail(h.thumb, it.thumbnails)
            val cur = position == q.index
            h.v.setBackgroundColor(if (cur) (if (dark) 0xFF2A2A2A.toInt() else 0xFFEDEDED.toInt()) else 0)
            h.title.setTextColor(if (cur) BtUi.ACCENT else BtUi.textColor(a))
            h.v.setOnClickListener { BtAudio.fadeThen { q.setIndex(position) } }
        }
    }

    companion object {
        private var openRef: java.lang.ref.WeakReference<QueuePanel>? = null
        private const val MIN_PORT = 0.25f
        private const val RATIO_KEY = "bt_queue_ratio_port"
        private var currentRef: java.lang.ref.WeakReference<QueuePanel>? = null

        /** MainActivity.dispatchTouchEvent 에서 먼저 부름. true 면 그 터치는 여기서 씀 */
        @JvmStatic
        fun dispatchTouch(e: MotionEvent): Boolean = try {
            currentRef?.get()?.onTouch(e) ?: false
        } catch (t: Throwable) { false }

        /** 뒤로 가기: 열린 목록 창 닫기. */
        @JvmStatic
        fun closeOpen(): Boolean = openRef?.get()?.let {
            if (it.panelSide) it.sideClosedFor = it.queue
            val r = it.closePanel(); it.refresh(); r
        } ?: false
    }
}
