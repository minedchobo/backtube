package org.schabi.newpipe.backtube

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.schabi.newpipe.R
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.playqueue.MusicPlayQueue
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.YtApi
import java.lang.ref.WeakReference

/**
 * 귤튜브: 음악을 들을 땐 아래 작은 플레이어를 스포티파이처럼 (일반 영상은 원래 작은 플레이어 그대로).
 *  [앨범 그림 | 곡 이름 / 가수 | ⊕ | ▶] + 아래 얇은 진행 막대.
 *  누르거나 위로 쓸면 음악 재생 화면, 아래로 쓸면 끄기.
 * 원래 작은 플레이어 자리 위에 그대로 덮어 씀 (자리·높이 같음).
 */
@SuppressLint("ViewConstructor")
class MusicMiniBar private constructor(private val a: Activity) : FrameLayout(a) {
    private fun dp(v: Int) = BtUi.dp(a, v)
    private val main = Handler(Looper.getMainLooper())
    private val card = LinearLayout(a)
    private val art = ImageView(a)
    private val title = BtUi.text(a, "", 14f, bold = true, lines = 1)
    private val artist = BtUi.text(a, "", 12f, lines = 1)
    private val plus = ImageView(a)
    private val play = ImageView(a)
    private val spin = android.widget.ProgressBar(a).apply {
        isIndeterminate = true; visibility = GONE
        indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
    }
    private val bar = View(a)
    private val barBg = View(a)
    private var shownName: String? = null
    private var shownUrl: String? = null
    private var shownDev: String? = null
    private var devShown: Boolean? = null

    /** 둘째 줄: 기기 이름이면 초록색 + 블루투스·이어폰 아이콘 */
    private fun deviceLine(d: BtOutput.Device?) {
        val on = d != null
        if (devShown == on && (!on || artist.tag == d!!.bluetooth)) return
        devShown = on
        artist.tag = d?.bluetooth
        if (d != null) {
            val green = 0xFF1ED760.toInt()
            artist.setTextColor(green)
            val ic = androidx.core.content.ContextCompat.getDrawable(a, if (d.bluetooth) R.drawable.ic_bt_bluetooth else R.drawable.ic_headset)?.mutate()
            ic?.setTint(green)
            ic?.setBounds(0, 0, dp(13), dp(13))
            artist.setCompoundDrawablesRelative(ic, null, null, null)
            artist.compoundDrawablePadding = dp(3)
        } else {
            artist.setTextColor(0xB3FFFFFF.toInt())
            artist.setCompoundDrawablesRelative(null, null, null, null)
        }
    }

    init {
        visibility = GONE
        elevation = dp(16).toFloat()
        card.orientation = LinearLayout.HORIZONTAL
        card.gravity = Gravity.CENTER_VERTICAL
        card.background = BtUi.rounded(0xFF3A3A3C.toInt(), dp(10).toFloat())
        card.setPadding(dp(8), dp(6), dp(6), dp(8))
        card.clipToOutline = true
        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.background = BtUi.rounded(0x33FFFFFF, dp(6).toFloat()); art.clipToOutline = true
        card.addView(art, LinearLayout.LayoutParams(dp(42), dp(42)))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(4), 0) }
        title.setTextColor(Color.WHITE); title.ellipsize = TextUtils.TruncateAt.END
        artist.setTextColor(0xB3FFFFFF.toInt()); artist.ellipsize = TextUtils.TruncateAt.END
        col.addView(title); col.addView(artist)
        card.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        plus.setPadding(dp(9), dp(9), dp(9), dp(9))
        card.addView(plus, LinearLayout.LayoutParams(dp(44), dp(44)))
        play.setPadding(dp(8), dp(8), dp(8), dp(8))
        play.imageTintList = ColorStateList.valueOf(Color.WHITE)
        // 받는 중이면 단추 둘레에 도는 표시 (먹통처럼 보이지 않게)
        card.addView(FrameLayout(a).apply {
            addView(spin, LayoutParams(dp(40), dp(40), Gravity.CENTER))
            addView(play, LayoutParams(dp(44), dp(44), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(card, LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(dp(8), dp(4), dp(8), dp(4)) })
        // 아래 얇은 진행 막대 (카드 안쪽 아래)
        barBg.setBackgroundColor(0x33FFFFFF)
        addView(barBg, LayoutParams(MATCH_PARENT, dp(2), Gravity.BOTTOM).apply { setMargins(dp(18), 0, dp(18), dp(6)) })
        bar.setBackgroundColor(Color.WHITE)
        bar.pivotX = 0f
        addView(bar, LayoutParams(MATCH_PARENT, dp(2), Gravity.BOTTOM).apply { setMargins(dp(18), 0, dp(18), dp(6)) })

        BtUi.clickable(play) { PlayerHolder.getInstance().playerOrNull?.playPause(); main.postDelayed({ tick() }, 150) }
        BtUi.clickable(plus) {
            val it = PlayerHolder.getInstance().playerOrNull?.playQueue?.item ?: return@clickable
            val vid = YtApi.videoIdFromUrl(it.url) ?: return@clickable
            BtLikes.toggle(a, YtApi.Video(vid, it.title, it.uploader, it.thumbnails.lastOrNull()?.url))
            paintPlus(vid)
            BtUi.haptic(plus, strong = BtLikes.isLiked(a, vid))
        }
        // 누르기·위로 쓸기 = 음악 재생 화면, 아래로 쓸기 = 끄기,
        // 옆으로 밀기 = 이전·다음 곡 (스포티파이처럼 카드가 손가락을 따라오다 넘어감)
        var downY = 0f
        var downX = 0f
        var axis = 0 // 0 = 아직 모름, 1 = 가로, 2 = 세로
        var pastSkip = false
        val slop = dp(8)
        // 넘기기가 너무 뻑뻑했음: 카드 폭의 28% → 16% 만 밀거나, 살짝 휙 튕기기만 해도 넘어감
        var vt: android.view.VelocityTracker? = null
        // 위로 끄는 중인 음악 화면 (손가락을 따라 올라옴)
        var rising: MusicNowPlaying? = null
        val flingMin = dp(450).toFloat() // 초당
        fun skipBy(dx: Float, vx: Float): Int = when {
            Math.abs(dx) > card.width * 0.16f -> if (dx < 0) +1 else -1
            Math.abs(vx) > flingMin && Math.abs(dx) > dp(16) && Math.signum(vx) == Math.signum(dx) -> if (dx < 0) +1 else -1
            else -> 0
        }
        // 카드가 손가락을 따라 움직이므로 카드 기준 좌표로는 속도가 0 → 화면 기준 좌표로 잰다
        fun track(e: MotionEvent) {
            val ev = MotionEvent.obtain(e)
            ev.setLocation(e.rawX, e.rawY)
            vt?.addMovement(ev)
            ev.recycle()
        }
        card.setOnTouchListener { _, e ->
            val dx = e.rawX - downX
            val dy = e.rawY - downY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY; downX = e.rawX; axis = 0; pastSkip = false
                    card.animate().cancel()
                    // 넘어가는 중에 또 밀면: 애니메이션을 멈추며 곡 바꾸기가 빠져 버렸음 → 바로 바꾸고 이어서
                    pendingSkip?.let { pendingSkip = null; it.run() }
                    card.translationX = 0f; card.translationY = 0f; card.alpha = 1f
                    vt?.recycle(); vt = android.view.VelocityTracker.obtain()
                    track(e)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    track(e)
                    if (axis == 0 && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                        axis = if (Math.abs(dx) > Math.abs(dy)) 1 else 2
                        card.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (axis == 1) {
                        // 손을 떼면 넘어가는 지점을 지날 때 '톡' (아이폰처럼 어디서 넘어가는지 손으로 알게)
                        val over = Math.abs(dx) > card.width * 0.16f
                        if (over != pastSkip) { pastSkip = over; if (over) BtUi.haptic(card) }
                        card.translationX = dx
                        card.alpha = 1f - (Math.abs(dx) / card.width.coerceAtLeast(1)).coerceIn(0f, 0.5f)
                    } else if (axis == 2) {
                        if (rising == null && dy < -slop) rising = MusicNowPlaying.dragStart(a)
                        val r = rising
                        if (r != null) r.dragBy(dy + slop)
                        else card.translationY = dy.coerceIn(-dp(30).toFloat(), dp(60).toFloat())
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    track(e)
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle(); vt = null
                    rising?.let { r ->
                        rising = null
                        card.translationY = 0f
                        r.dragEnd(vy)
                        return@setOnTouchListener true
                    }
                    val dir = if (axis == 1) skipBy(dx, vx) else 0
                    when {
                        dir != 0 -> skip(dir)
                        axis == 1 -> card.animate().translationX(0f).alpha(1f).setDuration(180)
                            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                        else -> {
                            card.animate().translationY(0f).setDuration(120).start()
                            when {
                                dy > dp(40) -> closePlayer()
                                dy < -dp(20) || (Math.abs(dy) < dp(10) && Math.abs(dx) < dp(10)) -> MusicNowPlaying.open(a)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    vt?.recycle(); vt = null
                    rising?.let { rising = null; it.dragEnd(0f) }
                    card.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(150).start(); true
                }
                else -> true
            }
        }
    }

    /** 카드가 빠지는 중이라 아직 안 바꾼 곡 넘기기 */
    private var pendingSkip: Runnable? = null

    /** dir = +1 다음 곡, -1 이전 곡. 카드가 밀린 쪽으로 빠지고 새 곡이 반대쪽에서 들어옴. */
    private fun skip(dir: Int) {
        val p = PlayerHolder.getInstance().playerOrNull
        val q = p?.playQueue
        val w = card.width.toFloat().coerceAtLeast(1f)
        val canMove = q != null && (if (dir > 0) q.index < q.size() - 1 else q.index > 0)
        if (!canMove) {
            // 더 갈 곳이 없으면 제자리로 (살짝 튕김)
            card.animate().translationX(0f).alpha(1f).setDuration(220)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
            return
        }
        val change = Runnable {
            // 음악은 곡을 넘기면 늘 처음부터
            BtAudio.fadeThen { q!!.offsetIndex(dir); main.postDelayed({ tick() }, 30) }
        }
        pendingSkip = change
        card.animate().translationX(-dir * w).alpha(0f).setDuration(110)
            .setInterpolator(android.view.animation.AccelerateInterpolator()).withEndAction {
                if (pendingSkip !== change) return@withEndAction
                pendingSkip = null
                change.run()
                card.translationX = dir * w * 0.35f
                card.animate().translationX(0f).alpha(1f).setDuration(220)
                    .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            }.start()
    }

    private fun closePlayer() {
        val holder = a.findViewById<View>(R.id.fragment_player_holder) ?: return
        runCatching { BottomSheetBehavior.from(holder).state = BottomSheetBehavior.STATE_HIDDEN }
        visibility = GONE
    }

    private fun paintPlus(vid: String?) {
        val on = BtLikes.isLiked(a, vid)
        plus.setImageResource(if (on) R.drawable.ic_bt_check_circle else R.drawable.ic_bt_add_circle)
        plus.imageTintList = ColorStateList.valueOf(if (on) BtUi.ACCENT else Color.WHITE)
    }

    /** 음악이고 작은 플레이어가 보일 때만, 그 자리에 */
    private fun tick() {
        val p = PlayerHolder.getInstance().playerOrNull
        val q = p?.playQueue
        val holder = a.findViewById<View>(R.id.fragment_player_holder)
        val behavior = holder?.let { runCatching { BottomSheetBehavior.from(it) }.getOrNull() }
        runCatching { dock(holder, behavior) }
        // 음악이면 아래 영상 패널은 끌리지 않게 (음악 패널이 막 뜨려는 찰나에 위로 쓸면 영상 패널이 잡혀 올라오던 것)
        val musicCollapsed = p != null && q is MusicPlayQueue && behavior != null && behavior.state == BottomSheetBehavior.STATE_COLLAPSED
        if (behavior != null && behavior.isDraggable == musicCollapsed) runCatching { behavior.isDraggable = !musicCollapsed }
        // 태블릿: 오른쪽 '지금 재생 중' 칸이 떠 있으면 아래 작은 플레이어는 겹치기만 함 → 스포티파이처럼 숨김
        // (밑의 영상 작은 패널도 안 보이게 INVISIBLE — 재생은 그대로, 칸이 사라지거나 펼치면 되돌림)
        val hideForPanel = musicCollapsed && q?.item != null && NowPlayingPanel.isSidePanelShowing()
        if (holder != null) setPanelHidden(holder, hideForPanel)
        val show = p != null && q is MusicPlayQueue && q.item != null && behavior != null &&
            behavior.state == BottomSheetBehavior.STATE_COLLAPSED && holder.visibility == View.VISIBLE &&
            !MusicNowPlaying.isOpen()
        if (!show) { if (visibility != GONE) visibility = GONE; return }
        // 자리 맞추기: 원래 작은 플레이어 위
        val parent = parent as? View ?: return
        val loc = IntArray(2); val ploc = IntArray(2)
        holder!!.getLocationInWindow(loc); parent.getLocationInWindow(ploc)
        val h = behavior!!.peekHeight.takeIf { it > 0 } ?: dp(64)
        if (layoutParams.height != h) { layoutParams = layoutParams.apply { height = h } }
        translationY = (loc[1] - ploc[1]).toFloat()
        // 바로 보이게 (서서히 나타나는 0.15초 동안 밑의 영상 패널이 비쳐 보이고 눌렸음)
        if (visibility != VISIBLE || alpha < 1f) { animate().cancel(); visibility = VISIBLE; alpha = 1f }
        val it = q!!.item!!
        // 이어폰·스피커가 연결돼 있으면 (스포티파이처럼) 둘째 줄에 초록색으로 그 기기 이름, 가수는 제목 옆으로
        val dev = BtOutput.current(a)
        val devKey = dev?.name ?: ""
        // 유튜브 뮤직에서 받아 둔 내 언어 곡 이름·가수가 있으면 그것 ('Somehow' → '몇 번의 우연')
        val ko = BtTitles.songCached(YtApi.videoIdFromUrl(it.url))?.takeIf { s -> s.title != it.title }
        val shownTitle = ko?.title ?: it.title
        val shownArtist = ko?.artist ?: BtLyrics.shownArtist(it.url, it.title, it.uploader)
        if (it.url != shownUrl) BtTitles.want(it.url, it.title, null) // 영어 제목이면 내 언어 이름 받아 오기 (오면 다음 갱신 때 바뀜)
        if (it.url != shownUrl || devKey != shownDev || shownTitle != shownName) {
            shownDev = devKey
            shownUrl = it.url
            shownName = shownTitle
            title.text = if (dev != null && !shownArtist.isNullOrBlank()) "${BtLyrics.displayTitle(shownTitle)} • $shownArtist" else BtLyrics.displayTitle(shownTitle)
            CoilHelper.loadThumbnail(art, it.thumbnails)
            paintPlus(YtApi.videoIdFromUrl(it.url))
        }
        play.setImageResource(if (BtAudio.wantsPlay(p!!)) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        val lm = BtAudio.loadingMs(p)
        spin.visibility = if (lm > 600) VISIBLE else GONE
        when {
            lm > 1500 -> { artist.text = BtAudio.loadingText(a); deviceLine(null) }
            dev != null -> { artist.text = dev.name; deviceLine(dev) }
            else -> { artist.text = shownArtist; deviceLine(null) }
        }
        val exo = p.exoPlayer
        val d = exo?.duration?.takeIf { it > 0 } ?: 0L
        bar.scaleX = if (d > 0) ((exo?.currentPosition ?: 0L).toFloat() / d).coerceIn(0f, 1f) else 0f
    }

    // ---------------- 태블릿 음악 탭: 아래 작은 플레이어가 오른쪽 '재생 중' 칸을 가리지 않게 ----------------

    /** 지금 오른쪽을 비워 둔 폭 (px, 0 = 전체 폭) */
    private var dockedRight = 0
    private var dockCbFor: BottomSheetBehavior<View>? = null

    /** 음악 탭 오른쪽 칸이 보이고 작은 플레이어가 접혀 있으면, 작은 플레이어를 칸 왼쪽에서 끊음 */
    private fun dock(holder: View?, behavior: BottomSheetBehavior<View>?) {
        if (holder == null || behavior == null) return
        if (dockCbFor !== behavior) {
            dockCbFor = behavior
            // 펼치거나 끌기 시작하면 바로 원래 폭으로 (펼친 영상 화면은 전체 폭)
            behavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
                override fun onStateChanged(v: View, st: Int) {
                    // 접히는 순간 바로 음악 패널을 덮음
                    if (st == BottomSheetBehavior.STATE_COLLAPSED) main.post { runCatching { tick() } }
                    if (st != BottomSheetBehavior.STATE_COLLAPSED && dockedRight != 0) setDock(holder, behavior, 0)
                }
                override fun onSlide(v: View, off: Float) {}
            })
        }
        val left = NowPlayingPanel.sidePanelLeft()
        val pw = (holder.parent as? View)?.width ?: 0
        val want = if (left != null && pw > 0 && behavior.state == BottomSheetBehavior.STATE_COLLAPSED &&
            holder.visibility == View.VISIBLE) (pw - left).coerceIn(0, pw / 2) else 0
        if (want != dockedRight) setDock(holder, behavior, want)
    }

    private fun setDock(holder: View, behavior: BottomSheetBehavior<View>, right: Int) {
        dockedRight = right
        (holder.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.rightMargin = right; holder.layoutParams = it }
        (layoutParams as? FrameLayout.LayoutParams)?.let { it.rightMargin = right; layoutParams = it }
        // (오른쪽 칸은 이제 메인 화면 밖(BtSidePanel)이라 메인 화면 아래 여백은 그대로 둠)
    }

    private var panelHidden = false

    private fun setPanelHidden(holder: View, hide: Boolean) {
        if (hide == panelHidden) {
            // 숨긴 동안 다른 곳에서 다시 보이게 했으면 다시 숨김
            if (hide && holder.visibility == View.VISIBLE) holder.visibility = View.INVISIBLE
            return
        }
        panelHidden = hide
        holder.visibility = if (hide) View.INVISIBLE else View.VISIBLE
        val fh = a.findViewById<ViewGroup>(R.id.fragment_holder) ?: return
        val closed = runCatching { BottomSheetBehavior.from(holder).state == BottomSheetBehavior.STATE_HIDDEN }.getOrDefault(false)
        val pb = if (hide || closed) 0 else a.resources.getDimensionPixelSize(R.dimen.mini_player_height)
        if (fh.paddingBottom != pb) fh.setPadding(fh.paddingLeft, fh.paddingTop, fh.paddingRight, pb)
    }

    private fun loop() {
        if (!a.isFinishing && !a.isDestroyed) {
            runCatching { tick() }
            // 음악이 나오는데 아직 안 보이면 자주 확인 (영상 패널이 먼저 보이는 틈을 줄임)
            val q = PlayerHolder.getInstance().playerOrNull?.playQueue
            main.postDelayed({ loop() }, if (visibility == VISIBLE) 250L else if (q is MusicPlayQueue) 100L else 400L)
        }
    }

    companion object {
        private var cur: WeakReference<MusicMiniBar>? = null

        /** 음악 화면이 열리기 시작할 때: 작은 패널을 바로 숨김 (올라오는 음악 화면 위에 잠깐 겹쳐 보여 깜빡였음) */
        @JvmStatic
        fun hideForOpen() {
            val v = cur?.get() ?: return
            // 끄는 중인 손가락 이벤트는 계속 받아야 하므로 GONE 대신 투명하게 (다음 tick 이 GONE)
            v.animate().cancel(); v.alpha = 0f
        }

        /** MainActivity 가 만들어질 때 한 번 */
        @JvmStatic
        fun attach(a: Activity) {
            if (cur?.get()?.a === a) return
            val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
            val v = MusicMiniBar(a)
            content.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, BtUi.dp(a, 64), Gravity.TOP))
            cur = WeakReference(v)
            v.loop()
        }
    }
}
