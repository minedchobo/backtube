package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.schabi.newpipe.R
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.image.CoilHelper

/**
 * 귤튜브: 음악 탭 오른쪽 '지금 재생 중' 칸 (태블릿 가로, 스포티파이처럼).
 * 큰 앨범 그림 · 곡 이름 · 진행 막대 · 섞기/이전/재생/다음/반복 · 다음 곡 목록.
 * 재생 중인 게 없으면 숨김. 화면에 보일 때만 0.5초마다 플레이어 상태를 읽어 옴.
 */
class NowPlayingPanel(private val a: Activity) {
    private fun dp(v: Int) = BtUi.dp(a, v)
    private val main = Handler(Looper.getMainLooper())
    private var running = false
    /** 곡이 바뀌면 부름 (음악 탭의 '이어 듣기' 카드 새로 그리기) */
    var onSongChanged: (() -> Unit)? = null
    private var plusView: TextView? = null
    private var scroller: androidx.core.widget.NestedScrollView? = null
    private var dragHelper: androidx.recyclerview.widget.ItemTouchHelper? = null

    val view: LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF5A3500.toInt(), 0xFF2A1A08.toInt(), 0xFF161616.toInt())).apply {
            cornerRadius = BtUi.dp(a, 18).toFloat()
        }
        setPadding(dp(18), dp(14), dp(18), dp(8))
    }
    private val from = BtUi.text(a, "", 13f, alpha = 0.75f, lines = 1).apply { gravity = Gravity.CENTER }
    private val art = ImageView(a).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = BtUi.rounded(0x33000000, dp(14).toFloat())
        clipToOutline = true
    }
    private val title = BtUi.text(a, "", 21f, bold = true, lines = 2).apply {
        ellipsize = TextUtils.TruncateAt.END; setTextColor(Color.WHITE)
    }
    private val artist = BtUi.text(a, "", 15f, lines = 1).apply {
        ellipsize = TextUtils.TruncateAt.END; setTextColor(0xCCFFFFFF.toInt())
    }
    private val seek = SeekBar(a).apply {
        progressTintList = ColorStateList.valueOf(Color.WHITE)
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        progressBackgroundTintList = ColorStateList.valueOf(0x55FFFFFF)
    }
    private val pos = BtUi.text(a, "0:00", 12f).apply { setTextColor(0xAAFFFFFF.toInt()) }
    private val dur = BtUi.text(a, "0:00", 12f).apply { setTextColor(0xAAFFFFFF.toInt()) }
    private val shuffleBtn = ctl(R.drawable.ic_shuffle, 26)
    private val prevBtn = ctl(R.drawable.ic_previous, 34)
    private val playBtn = ImageView(a).apply {
        setImageResource(R.drawable.ic_play_arrow)
        imageTintList = ColorStateList.valueOf(Color.BLACK)
        background = BtUi.rounded(Color.WHITE, dp(32).toFloat())
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }
    private val nextBtn = ctl(R.drawable.ic_next, 34)
    private val repeatBtn = ctl(R.drawable.ic_repeat, 26)
    private val list = RecyclerView(a)
    private var dragging = false
    private var shownIndex = -1
    private var shownQueue: PlayQueue? = null
    private var shownSize = -1

    private fun ctl(res: Int, size: Int) = ImageView(a).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        val p = dp((48 - size) / 2 + 4)
        setPadding(p, p, p, p)
    }

    init {
        // 화면이 낮아도 버튼까지 내려 볼 수 있게 칸 전체가 위아래로 움직임
        val v = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        view.addView(androidx.core.widget.NestedScrollView(a).also { scroller = it }.apply {
            isVerticalScrollBarEnabled = false
            addView(v, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // 위: 접기 · 재생목록 이름
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val head = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        head.addView(BtUi.text(a, "재생 중", 12f, alpha = 0.6f).apply { gravity = Gravity.CENTER; setTextColor(Color.WHITE) })
        from.setTextColor(Color.WHITE)
        head.addView(from)
        top.addView(head, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        v.addView(top)
        // 앨범 그림 (정사각형). 누르면 영상 크게
        // 화면이 낮으면 그림을 줄여 버튼이 가려지지 않게 (높이의 38% 까지)
        val square = object : FrameLayout(a) {
            override fun onMeasure(w: Int, h: Int) {
                val maxH = (a.resources.displayMetrics.heightPixels * 0.34f).toInt()
                val side = minOf(MeasureSpec.getSize(w), maxH)
                val spec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
                super.onMeasure(spec, spec)
            }
        }
        square.addView(art, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val watch = BtUi.text(a, "▶ 영상 보기", 13f, bold = true).apply {
            setTextColor(Color.WHITE)
            background = BtUi.rounded(0x99000000.toInt(), dp(14).toFloat())
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        square.addView(watch, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM)
            .apply { setMargins(0, 0, dp(10), dp(10)) })
        BtUi.clickable(square) { expandPlayer() }
        v.addView(square, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10); bottomMargin = dp(12)
        })
        v.addView(title)
        v.addView(artist)
        // 믹스 · 오프라인 저장 · 크게 보기(가사·댓글·순서 바꾸기)
        val acts = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        fun act(icon: Int, label: String, go: () -> Unit) {
            val c = BtUi.text(a, label, 13f, bold = true, lines = 1).apply {
                setTextColor(Color.WHITE)
                background = BtUi.rounded(0x33FFFFFF, dp(18).toFloat())
                setPadding(dp(12), dp(8), dp(14), dp(8))
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = dp(6)
                setCompoundDrawablesRelativeWithIntrinsicBounds(
                    androidx.core.content.ContextCompat.getDrawable(a, icon)?.mutate()?.apply {
                        setTint(Color.WHITE); setBounds(0, 0, dp(18), dp(18))
                    }, null, null, null)
            }
            BtUi.clickable(c) { go() }
            acts.addView(c, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        // ⊕ 좋아요 표시한 곡 (누르면 ✓)
        val plus = BtUi.text(a, "", 13f, bold = true, lines = 1).apply {
            setTextColor(Color.WHITE)
            background = BtUi.rounded(0x33FFFFFF, dp(18).toFloat())
            setPadding(dp(10), dp(8), dp(10), dp(8))
            gravity = Gravity.CENTER_VERTICAL
        }
        plusView = plus
        BtUi.clickable(plus) {
            val it = player()?.playQueue?.item ?: return@clickable
            val vid = org.schabi.newpipe.ytaccount.YtApi.videoIdFromUrl(it.url) ?: return@clickable
            BtLikes.toggle(a, org.schabi.newpipe.ytaccount.YtApi.Video(vid, it.title, it.uploader, it.thumbnails.lastOrNull()?.url))
            paintPlus()
        }
        acts.addView(plus, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        act(R.drawable.ic_radio, "믹스") { MusicNowPlaying.mixFromCurrent(a) }
        act(R.drawable.ic_file_download, "오프라인 저장") { MusicNowPlaying.downloadCurrent(a) }
        act(R.drawable.ic_fullscreen, "가사·크게") { MusicNowPlaying.open(a) }
        v.addView(android.widget.HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            addView(acts)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        v.addView(seek, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        val times = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), 0, dp(4), 0) }
        times.addView(pos, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        times.addView(dur)
        v.addView(times)
        val ctls = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun slot(x: View, w: Int = 0) = ctls.addView(x, LinearLayout.LayoutParams(0, dp(52), 1f).apply { gravity = Gravity.CENTER })
        slot(shuffleBtn); slot(prevBtn)
        val playWrap = FrameLayout(a).apply {
            addView(playBtn, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        }
        ctls.addView(playWrap, LinearLayout.LayoutParams(0, dp(72), 1.3f))
        slot(nextBtn); slot(repeatBtn)
        v.addView(ctls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        // 다음 곡
        v.addView(BtUi.text(a, "다음 곡  ·  꾹 눌러 끌면 순서 바꾸기, 옆으로 밀면 빼기", 13f, bold = true).apply {
            setTextColor(Color.WHITE); setPadding(dp(2), dp(14), 0, dp(6))
        })
        list.layoutManager = LinearLayoutManager(a)
        list.adapter = Adapter()
        list.isNestedScrollingEnabled = false
        v.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // 다음 곡 끌어서 순서 바꾸기 / 옆으로 밀어서 빼기 (목록 0번 = 지금 곡 다음)
        dragHelper = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN,
            androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT) {
            override fun onMove(r: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val q = shownQueue ?: return false
                val f = vh.bindingAdapterPosition; val to = t.bindingAdapterPosition
                if (f < 0 || to < 0) return false
                q.move(q.index + 1 + f, q.index + 1 + to)
                r.adapter?.notifyItemMoved(f, to)
                return true
            }
            // 실수로 빠지지 않게: 폭의 70% 이상 밀어야 하고, 빠르게 튕긴 것만으로는 안 빠짐
            override fun getSwipeThreshold(vh: RecyclerView.ViewHolder) = 0.7f
            override fun getSwipeEscapeVelocity(defaultValue: Float) = defaultValue * 12f
            override fun getSwipeVelocityThreshold(defaultValue: Float) = defaultValue * 0.3f
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {
                val q = shownQueue ?: return
                val f = vh.bindingAdapterPosition
                if (f < 0) return
                q.remove(q.index + 1 + f)
                shownSize = q.size()
                // 여러 개 빼도 빈 칸이 남지 않게 목록 전체를 다시 그림
                list.post { list.adapter?.notifyDataSetChanged(); list.requestLayout() }
            }
            override fun clearView(r: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(r, vh); r.post { r.adapter?.notifyDataSetChanged() }
            }
        }).also { it.attachToRecyclerView(list) }

        BtUi.clickable(playBtn) { player()?.playPause(); tick() }
        BtUi.clickable(prevBtn) { player()?.playPrevious() }
        BtUi.clickable(nextBtn) { player()?.playNext() }
        BtUi.clickable(shuffleBtn) { player()?.toggleShuffleModeEnabled(); main.postDelayed({ refresh(true) }, 150) }
        BtUi.clickable(repeatBtn) { player()?.cycleNextRepeatMode(); tick() }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) pos.text = Localization.getDurationString(p / 1000L)
            }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) {
                dragging = false
                player()?.seekTo(s.progress.toLong())
            }
        })
    }

    private fun player(): Player? = PlayerHolder.getInstance().playerOrNull

    private fun paintPlus() {
        val t = plusView ?: return
        val vid = player()?.playQueue?.item?.url?.let { org.schabi.newpipe.ytaccount.YtApi.videoIdFromUrl(it) }
        val on = BtLikes.isLiked(a, vid)
        val d = androidx.core.content.ContextCompat.getDrawable(a, if (on) R.drawable.ic_bt_check_circle else R.drawable.ic_bt_add_circle)?.mutate()
        d?.setTint(if (on) BtUi.ACCENT else Color.WHITE)
        t.setCompoundDrawablesRelativeWithIntrinsicBounds(d, null, null, null)
    }

    fun start() {
        active = java.lang.ref.WeakReference(this)
        if (running) return
        running = true
        loop()
    }

    fun stop() {
        if (active?.get() === this) active = null
        running = false
        main.removeCallbacksAndMessages(null)
    }

    private fun loop() {
        if (!running) return
        tick()
        main.postDelayed({ loop() }, 500)
    }

    private fun tick() {
        val p = player()
        val q = p?.playQueue
        if (p == null || q == null || q.item == null) {
            view.visibility = View.GONE
            shownQueue = null
            return
        }
        view.visibility = View.VISIBLE
        refresh(false)
        val exo = p.exoPlayer
        val d = exo?.duration?.takeIf { it > 0 } ?: 0L
        val c = exo?.currentPosition ?: 0L
        if (!dragging) {
            seek.max = d.toInt().coerceAtLeast(1)
            seek.progress = c.toInt()
            pos.text = Localization.getDurationString(c / 1000)
        }
        dur.text = if (d > 0) Localization.getDurationString(d / 1000) else ""
        playBtn.setImageResource(if (p.isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        val rep = p.repeatMode
        repeatBtn.setImageResource(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_ONE) R.drawable.ic_bt_repeat_one else R.drawable.ic_repeat)
        repeatBtn.imageTintList = ColorStateList.valueOf(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_OFF) 0x99FFFFFF.toInt() else BtUi.ACCENT)
        shuffleBtn.imageTintList = ColorStateList.valueOf(if (q.isShuffled) BtUi.ACCENT else 0x99FFFFFF.toInt())
    }

    /** 곡·목록이 바뀌었으면 다시 그림 */
    private fun refresh(force: Boolean) {
        val q = player()?.playQueue ?: return
        if (!force && q === shownQueue && q.index == shownIndex && q.size() == shownSize) return
        // 새 목록(믹스 등)이 시작되면 맨 위(앨범 그림)로
        if (q !== shownQueue) scroller?.post { scroller?.smoothScrollTo(0, 0) }
        shownQueue = q; shownIndex = q.index; shownSize = q.size()
        val it = q.item ?: return
        title.text = BtLyrics.displayTitle(it.title)
        artist.text = it.uploader
        CoilHelper.loadThumbnail(art, it.thumbnails)
        from.text = if (q is org.schabi.newpipe.player.playqueue.MusicPlayQueue)
            MusicResume.load(a)?.title?.ifEmpty { null } ?: "재생목록" else if (q.size() > 1) "재생목록" else "동영상"
        list.adapter?.notifyDataSetChanged()
        paintPlus()
        onSongChanged?.invoke()
    }

    /** 아래 작은 플레이어를 크게 (영상 보기) */
    private fun expandPlayer() {
        val holder = a.findViewById<View>(R.id.fragment_player_holder) ?: return
        runCatching { BottomSheetBehavior.from(holder).state = BottomSheetBehavior.STATE_EXPANDED }
    }

    private class VH(v: View, val img: ImageView, val t: TextView, val s: TextView) : RecyclerView.ViewHolder(v)

    private inner class Adapter : RecyclerView.Adapter<VH>() {
        /** 지금 곡 다음부터 */
        private fun q() = shownQueue
        override fun getItemCount(): Int {
            val q = q() ?: return 0
            return (q.size() - q.index - 1).coerceIn(0, 30)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(6), dp(2), dp(6))
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            val img = ImageView(a).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = BtUi.rounded(0x33000000, dp(6).toFloat()); clipToOutline = true
            }
            row.addView(img, LinearLayout.LayoutParams(dp(48), dp(48)))
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
            val t = BtUi.text(a, "", 15f, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END; setTextColor(Color.WHITE) }
            val s = BtUi.text(a, "", 13f, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END; setTextColor(0x99FFFFFF.toInt()) }
            col.addView(t); col.addView(s)
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            // ≡ 잡고 끌어서 순서 바꾸기 (유튜브·스포티파이처럼)
            row.addView(ImageView(a).apply {
                id = android.R.id.icon2
                setImageResource(R.drawable.ic_drag_handle)
                imageTintList = ColorStateList.valueOf(0x99FFFFFF.toInt())
                setPadding(dp(12), dp(12), dp(6), dp(12))
            }, LinearLayout.LayoutParams(dp(44), dp(48)))
            return VH(row, img, t, s)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val q = q() ?: return
            val idx = q.index + 1 + position
            val it = q.getItem(idx) ?: return
            h.t.text = BtLyrics.displayTitle(it.title)
            h.s.text = it.uploader + if (it.duration > 0) " · " + Localization.getDurationString(it.duration) else ""
            CoilHelper.loadThumbnail(h.img, it.thumbnails)
            h.itemView.setOnClickListener { val p = h.bindingAdapterPosition; if (p >= 0) q.setIndex(q.index + 1 + p) }
            h.itemView.findViewById<View>(android.R.id.icon2).setOnTouchListener { _, e ->
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) dragHelper?.startDrag(h)
                false
            }
        }
    }

    companion object {
        private var active: java.lang.ref.WeakReference<NowPlayingPanel>? = null

        /** 음악 탭의 오른쪽 '재생 중' 칸이 지금 화면에 보이는지 */
        @JvmStatic
        fun isSidePanelShowing(): Boolean {
            val p = active?.get() ?: return false
            return p.running && (p.view.parent as? View)?.isShown == true
        }
        /** 플레이어를 작게 접기 (음악 탭에서 틀면 오른쪽 칸으로 보게) */
        /** 넓은 화면(오른쪽 '재생 중' 칸이 있는 곳)이면 영상 플레이어를 접음 */
        @JvmStatic
        fun collapsePlayerIfWide(a: Activity) {
            if (a.resources.configuration.screenWidthDp < 840) return
            val root = a.window.decorView
            listOf(700L, 1500L).forEach { d -> root.postDelayed({ collapsePlayer(a) }, d) }
        }

        @JvmStatic
        fun collapsePlayer(a: Activity) {
            val holder = a.findViewById<View>(R.id.fragment_player_holder) ?: return
            runCatching { BottomSheetBehavior.from(holder).state = BottomSheetBehavior.STATE_COLLAPSED }
        }
    }
}
