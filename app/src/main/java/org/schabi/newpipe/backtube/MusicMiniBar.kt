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
    private val bar = View(a)
    private val barBg = View(a)
    private var shownUrl: String? = null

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
        card.addView(play, LinearLayout.LayoutParams(dp(44), dp(44)))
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
        }
        // 누르기·위로 쓸기 = 음악 재생 화면, 아래로 쓸기 = 끄기
        var downY = 0f
        var downX = 0f
        card.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; downX = e.rawX; true }
                MotionEvent.ACTION_MOVE -> { card.translationY = (e.rawY - downY).coerceIn(-dp(30).toFloat(), dp(60).toFloat()); true }
                MotionEvent.ACTION_UP -> {
                    val dy = e.rawY - downY
                    card.animate().translationY(0f).setDuration(120).start()
                    when {
                        dy > dp(40) -> closePlayer()
                        dy < -dp(20) || (Math.abs(dy) < dp(10) && Math.abs(e.rawX - downX) < dp(10)) -> MusicNowPlaying.open(a)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> { card.animate().translationY(0f).setDuration(120).start(); true }
                else -> true
            }
        }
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
        if (visibility != VISIBLE) { visibility = VISIBLE; alpha = 0f; animate().alpha(1f).setDuration(150).start() }
        val it = q!!.item!!
        if (it.url != shownUrl) {
            shownUrl = it.url
            title.text = it.title
            artist.text = it.uploader
            CoilHelper.loadThumbnail(art, it.thumbnails)
            paintPlus(YtApi.videoIdFromUrl(it.url))
        }
        play.setImageResource(if (p!!.isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        val exo = p.exoPlayer
        val d = exo?.duration?.takeIf { it > 0 } ?: 0L
        bar.scaleX = if (d > 0) ((exo?.currentPosition ?: 0L).toFloat() / d).coerceIn(0f, 1f) else 0f
    }

    private fun loop() {
        if (!a.isFinishing && !a.isDestroyed) {
            runCatching { tick() }
            main.postDelayed({ loop() }, if (visibility == VISIBLE) 250L else 400L)
        }
    }

    companion object {
        private var cur: WeakReference<MusicMiniBar>? = null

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
