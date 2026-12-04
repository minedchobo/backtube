package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.schabi.newpipe.R
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.PlayQueueItem
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * 귤튜브 음악 재생 화면 (유튜브 뮤직처럼).
 *  - 큰 앨범 그림 (옆으로 밀면 다음/이전 곡), 곡·가수
 *  - 좋아요 · 가사 · 댓글 · 저장 · 공유
 *  - 진행 막대 · 섞기/이전/재생/다음/반복
 *  - 위 [노래 | 동영상] : 동영상 = 원래 영상 화면으로
 *  - 아래 '다음 트랙 · 가사 · 관련 항목' 창
 * 영상 플레이어는 그대로 뒤에서 돌고, 이 화면은 그 위에 덮는 것 (뒤로 가기 = 닫기).
 */
class MusicNowPlaying private constructor(private val a: FragmentActivity) {
    private fun dp(v: Int) = BtUi.dp(a, v)
    private val main = Handler(Looper.getMainLooper())
    private val white = Color.WHITE
    private val dim = 0xB3FFFFFF.toInt()

    val root = object : FrameLayout(a) {}
    private val bgArt = ImageView(a)
    private val art = ImageView(a)
    private val artBox = object : FrameLayout(a) {
        override fun onMeasure(w: Int, h: Int) {
            val maxH = (resources.displayMetrics.heightPixels * 0.42f).toInt()
            val side = minOf(MeasureSpec.getSize(w), maxH)
            val spec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
            super.onMeasure(spec, spec)
        }
    }
    private val title = BtUi.text(a, "", 24f, bold = true, lines = 1).apply {
        setTextColor(white); ellipsize = TextUtils.TruncateAt.MARQUEE; marqueeRepeatLimit = -1; isSelected = true
    }
    private val artist = BtUi.text(a, "", 16f, lines = 1).apply { setTextColor(dim); ellipsize = TextUtils.TruncateAt.END }
    private val likeChip = chip(R.drawable.ic_thumb_up, "좋아요")
    private val seek = SeekBar(a).apply {
        progressTintList = ColorStateList.valueOf(white); thumbTintList = ColorStateList.valueOf(white)
        progressBackgroundTintList = ColorStateList.valueOf(0x44FFFFFF)
    }
    private val pos = BtUi.text(a, "0:00", 12f).apply { setTextColor(dim) }
    private val dur = BtUi.text(a, "", 12f).apply { setTextColor(dim) }
    private val shuffleBtn = ctl(R.drawable.ic_shuffle, 26)
    private val prevBtn = ctl(R.drawable.ic_previous, 36)
    private val nextBtn = ctl(R.drawable.ic_next, 36)
    private val repeatBtn = ctl(R.drawable.ic_repeat, 26)
    private val playBtn = ImageView(a).apply {
        setImageResource(R.drawable.ic_play_arrow)
        imageTintList = ColorStateList.valueOf(Color.BLACK)
        background = BtUi.rounded(white, dp(38).toFloat())
        setPadding(dp(18), dp(18), dp(18), dp(18))
    }
    private var dragging = false
    private var shownKey: String? = null
    private var liked = false
    private var running = false

    // 아래 창
    private var sheet: LinearLayout? = null
    private var sheetBody: FrameLayout? = null
    private var sheetTab = 0
    private var tabViews = ArrayList<TextView>()
    private var lyricViews: List<TextView> = emptyList()
    private var lyric: BtLyrics.Lyrics? = null
    private var lyricScroll: ScrollView? = null
    private var lyricFor: String? = null
    private var lastLyricIdx = -1
    private var queueList: RecyclerView? = null

    private fun player(): Player? = PlayerHolder.getInstance().playerOrNull

    private fun ctl(res: Int, size: Int) = ImageView(a).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(white)
        val p = dp((52 - size) / 2)
        setPadding(p, p, p, p)
    }

    private fun chip(icon: Int, label: String): TextView = BtUi.text(a, label, 14f, bold = true).apply {
        setTextColor(white)
        background = BtUi.rounded(0x2EFFFFFF, dp(20).toFloat())
        setPadding(dp(14), dp(9), dp(16), dp(9))
        gravity = Gravity.CENTER_VERTICAL
        val d = androidx.core.content.ContextCompat.getDrawable(a, icon)?.mutate()
        d?.setTint(white)
        d?.setBounds(0, 0, dp(18), dp(18))
        setCompoundDrawables(d, null, null, null)
        compoundDrawablePadding = dp(8)
    }

    init {
        root.isClickable = true
        root.setBackgroundColor(0xFF0B0E1A.toInt())
        bgArt.scaleType = ImageView.ScaleType.CENTER_CROP
        bgArt.alpha = 0.55f
        if (Build.VERSION.SDK_INT >= 31) {
            bgArt.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(dp(40).toFloat(), dp(40).toFloat(), android.graphics.Shader.TileMode.CLAMP))
        }
        root.addView(bgArt, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x660B0E1A, 0xCC0B0E1A.toInt(), 0xFF0B0E1A.toInt()))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(6), dp(22), dp(8)) }
        // 위: 닫기 · [노래|동영상] · ⋮
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val close = ctl(R.drawable.ic_expand_more, 30)
        BtUi.clickable(close) { close() }
        top.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        top.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        val toggle = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            background = BtUi.rounded(0x33000000, dp(22).toFloat())
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val songT = BtUi.text(a, "노래", 14f, bold = true).apply {
            setTextColor(white); background = BtUi.rounded(0x44FFFFFF, dp(18).toFloat()); setPadding(dp(16), dp(7), dp(16), dp(7))
        }
        val videoT = BtUi.text(a, "동영상", 14f, bold = true).apply { setTextColor(dim); setPadding(dp(16), dp(7), dp(16), dp(7)) }
        BtUi.clickable(videoT) { showVideo() }
        toggle.addView(songT); toggle.addView(videoT)
        top.addView(toggle)
        top.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        val more = ctl(R.drawable.ic_more_vert, 26)
        BtUi.clickable(more) { moreMenu() }
        top.addView(more, LinearLayout.LayoutParams(dp(48), dp(48)))
        col.addView(top)

        // 그림 (옆으로 밀어 곡 넘기기)
        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.background = BtUi.rounded(0x33FFFFFF, dp(14).toFloat())
        art.clipToOutline = true
        artBox.addView(art, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        artBox.setOnTouchListener(swipe())
        col.addView(artBox, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(14); bottomMargin = dp(22)
        })
        col.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))
        col.addView(title)
        col.addView(artist)

        // 좋아요 · 가사 · 댓글 · 저장 · 공유
        val chips = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, dp(6)) }
        fun addChip(v: View) = chips.addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        BtUi.clickable(likeChip) { toggleLike() }
        addChip(likeChip)
        addChip(chip(R.drawable.ic_description, "가사").also { BtUi.clickable(it) { openSheet(1) } })
        addChip(chip(R.drawable.ic_comment, "댓글").also { BtUi.clickable(it) { openComments() } })
        addChip(chip(R.drawable.ic_playlist_add, "저장").also { BtUi.clickable(it) { save() } })
        addChip(chip(R.drawable.ic_share, "공유").also { BtUi.clickable(it) { share() } })
        col.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        col.addView(seek, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        val times = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), 0, dp(4), 0) }
        times.addView(pos, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); times.addView(dur)
        col.addView(times)
        val ctls = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        fun slot(v: View, w: Float = 1f, h: Int = 56) = ctls.addView(v, LinearLayout.LayoutParams(0, dp(h), w))
        slot(shuffleBtn); slot(prevBtn)
        ctls.addView(FrameLayout(a).apply { addView(playBtn, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER)) },
            LinearLayout.LayoutParams(0, dp(84), 1.4f))
        slot(nextBtn); slot(repeatBtn)
        col.addView(ctls)

        // 아래: 다음 트랙 · 가사 · 관련 항목
        val bottom = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(6), 0, dp(4)) }
        bottom.addView(View(a).apply { background = BtUi.rounded(0x66FFFFFF, dp(3).toFloat()) }, LinearLayout.LayoutParams(dp(40), dp(5)))
        val tabsRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) }
        listOf("다음 트랙", "가사", "관련 항목").forEachIndexed { i, s ->
            tabsRow.addView(BtUi.text(a, s, 14f, bold = true).apply {
                setTextColor(dim); setPadding(dp(14), dp(6), dp(14), dp(6))
                BtUi.clickable(this) { openSheet(i) }
            })
        }
        bottom.addView(tabsRow)
        // 아래 줄을 위로 쓸어 올려도 열림
        var downY = 0f
        bottom.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; true }
                MotionEvent.ACTION_UP -> { if (downY - e.rawY > dp(30)) openSheet(sheetTab) else openSheet(0); true }
                else -> true
            }
        }
        col.addView(bottom)

        val centered = BtUi.centered(a, col, maxDp = 620)
        root.addView(centered, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        BtUi.clickable(playBtn) { player()?.playPause(); tick() }
        BtUi.clickable(prevBtn) { player()?.playPrevious() }
        BtUi.clickable(nextBtn) { player()?.playNext() }
        BtUi.clickable(shuffleBtn) { player()?.toggleShuffleModeEnabled(); main.postDelayed({ shownKey = null; tick() }, 150) }
        BtUi.clickable(repeatBtn) {
            val pl = player() ?: return@clickable
            pl.cycleNextRepeatMode()
            Toast.makeText(a, when (pl.repeatMode) {
                com.google.android.exoplayer2.Player.REPEAT_MODE_ALL -> "재생목록 전체 반복"
                com.google.android.exoplayer2.Player.REPEAT_MODE_ONE -> "지금 곡 한 개 반복"
                else -> "반복 끔"
            }, Toast.LENGTH_SHORT).show()
            tick()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) pos.text = Localization.getDurationString(p / 1000L) }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { dragging = false; player()?.seekTo(s.progress.toLong()) }
        })
    }

    /** 그림을 옆으로 밀면 다음/이전 곡 */
    private fun swipe() = object : View.OnTouchListener {
        var downX = 0f
        var moved = false
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; moved = false; v.parent?.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    if (abs(dx) > dp(8)) moved = true
                    art.translationX = dx; art.alpha = 1f - minOf(0.6f, abs(dx) / v.width)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = e.rawX - downX
                    if (abs(dx) > v.width / 4f) {
                        val next = dx < 0
                        art.animate().translationX(if (next) -v.width.toFloat() else v.width.toFloat()).alpha(0f).setDuration(140).withEndAction {
                            if (next) player()?.playNext() else player()?.playPrevious()
                            art.translationX = if (next) v.width * 0.6f else -v.width * 0.6f
                            art.animate().translationX(0f).alpha(1f).setDuration(180).start()
                        }.start()
                    } else {
                        art.animate().translationX(0f).alpha(1f).setDuration(150).start()
                    }
                }
            }
            return true
        }
    }

    private fun current(): PlayQueueItem? = player()?.playQueue?.item

    private fun videoId(): String? = current()?.url?.let { YtApi.videoIdFromUrl(it) }

    // ---------------- 주기적으로 상태 읽기 ----------------

    private fun loop() {
        if (!running) return
        tick()
        main.postDelayed({ loop() }, 300)
    }

    private fun tick() {
        val p = player() ?: return
        val q = p.playQueue ?: return
        val it = q.item ?: return
        val key = it.url + "#" + q.index
        if (key != shownKey) { shownKey = key; showItem(q, it) }
        val exo = p.exoPlayer
        val d = exo?.duration?.takeIf { it > 0 } ?: 0L
        val c = exo?.currentPosition ?: 0L
        if (!dragging) {
            seek.max = d.toInt().coerceAtLeast(1); seek.progress = c.toInt()
            pos.text = Localization.getDurationString(c / 1000)
        }
        dur.text = if (d > 0) Localization.getDurationString(d / 1000) else ""
        playBtn.setImageResource(if (p.isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        val rep = p.repeatMode
        repeatBtn.setImageResource(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_ONE) R.drawable.ic_bt_repeat_one else R.drawable.ic_repeat)
        repeatBtn.imageTintList = ColorStateList.valueOf(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_OFF) dim else BtUi.ACCENT)
        shuffleBtn.imageTintList = ColorStateList.valueOf(if (q.isShuffled) BtUi.ACCENT else dim)
        // 좋아요 수는 영상 정보가 늦게 오므로 계속 확인
        if (!liked) p.currentStreamInfo.ifPresent { info ->
            if (info.likeCount >= 0) likeChip.text = Localization.shortCount(a, info.likeCount)
        }
        if (sheetTab == 1 && sheet != null) highlightLyric(c)
    }

    private fun showItem(q: PlayQueue, it: PlayQueueItem) {
        title.text = it.title
        artist.text = it.uploader
        CoilHelper.loadThumbnail(art, it.thumbnails)
        CoilHelper.loadThumbnail(bgArt, it.thumbnails)
        likeChip.text = "좋아요"
        liked = false
        paintLike()
        // 내가 좋아요 눌렀는지 (로그인했을 때)
        val vid = videoId()
        if (vid != null && YtAccount.isLoggedIn(a)) {
            val app = a.applicationContext
            Thread {
                val r = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("x")).getRating(vid) }.getOrNull()
                main.post { if (videoId() == vid) { liked = r == "like"; paintLike() } }
            }.start()
        }
        // 열려 있는 아래 창도 새 곡으로
        if (sheet != null) showTab(sheetTab)
    }

    private fun paintLike() {
        val d = likeChip.compoundDrawables[0]
        d?.setTint(if (liked) BtUi.ACCENT else white)
        likeChip.setTextColor(if (liked) BtUi.ACCENT else white)
    }

    // ---------------- 버튼들 ----------------

    private fun toggleLike() {
        val vid = videoId() ?: return
        if (!YtAccount.isLoggedIn(a)) {
            Toast.makeText(a, "보관함 → 유튜브 계정에서 로그인하면 좋아요를 누를 수 있어요", Toast.LENGTH_LONG).show(); return
        }
        val want = !liked
        liked = want; paintLike()
        val app = a.applicationContext
        Thread {
            val ok = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("x")).rate(vid, if (want) "like" else "none") }.isSuccess
            main.post {
                if (!ok) { liked = !want; paintLike(); Toast.makeText(a, "좋아요를 바꾸지 못했어요", Toast.LENGTH_SHORT).show() }
                else Toast.makeText(a, if (want) "좋아요 표시한 음악에 넣었어요" else "좋아요를 취소했어요", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun save() {
        val it = current() ?: return
        SaveToPlaylist.show(a, it.url, it.thumbnails)
    }

    private fun share() {
        val it = current() ?: return
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, it.url); putExtra(Intent.EXTRA_SUBJECT, it.title)
        }, "공유"))
    }

    private var comments: ShortsComments? = null
    private fun openComments() {
        val it = current() ?: return
        val c = comments ?: ShortsComments(a, root) { _, _ -> }.also { comments = it }
        c.open(it.serviceId, it.url)
    }

    private fun moreMenu() {
        val it = current() ?: return
        BtSheet.show(a, it.title) { body, d ->
            body.addView(BtSheet.row(a, R.drawable.ic_playlist_add, "재생목록에 저장", null) { d.dismiss(); save() })
            body.addView(BtSheet.row(a, R.drawable.ic_share, "공유", null) { d.dismiss(); share() })
            body.addView(BtSheet.row(a, R.drawable.ic_smart_display, "영상으로 보기", null) { d.dismiss(); showVideo() })
            it.uploaderUrl?.let { u ->
                body.addView(BtSheet.row(a, R.drawable.ic_person, "채널 보기", it.uploader) {
                    d.dismiss(); close()
                    org.schabi.newpipe.util.NavigationHelper.openChannelFragment(a.supportFragmentManager, it.serviceId, u, it.uploader)
                })
            }
        }
    }

    /** 동영상: 이 화면을 닫고 원래 영상 화면을 크게 */
    private fun showVideo() {
        close()
        val holder = a.findViewById<View>(R.id.fragment_player_holder) ?: return
        runCatching { BottomSheetBehavior.from(holder).state = BottomSheetBehavior.STATE_EXPANDED }
    }

    // ---------------- 아래 창: 다음 트랙 · 가사 · 관련 항목 ----------------

    private fun openSheet(tab: Int) {
        if (sheet == null) buildSheet()
        showTab(tab)
    }

    private fun buildSheet() {
        val s = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF151A2E.toInt())
                val r = dp(20).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            isClickable = true
            elevation = dp(12).toFloat()
        }
        val head = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        head.addView(View(a).apply { background = BtUi.rounded(0x66FFFFFF, dp(3).toFloat()) }, LinearLayout.LayoutParams(dp(40), dp(5)))
        val tabs = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(10), dp(8), 0) }
        tabViews = ArrayList()
        listOf("다음 트랙", "가사", "관련 항목").forEachIndexed { i, t ->
            val tv = BtUi.text(a, t, 15f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10)) }
            BtUi.clickable(tv) { showTab(i) }
            tabViews += tv
            tabs.addView(tv, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        head.addView(tabs, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // 머리를 아래로 끌면 닫힘
        var downY = 0f
        head.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> { s.translationY = (e.rawY - downY).coerceAtLeast(0f); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (s.translationY > dp(90)) closeSheet() else s.animate().translationY(0f).setDuration(150).start(); true
                }
                else -> true
            }
        }
        s.addView(head)
        s.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
        val body = FrameLayout(a)
        s.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        sheetBody = body
        val h = (root.height * 0.86f).toInt().coerceAtLeast(dp(300))
        root.addView(s, FrameLayout.LayoutParams(MATCH_PARENT, h, Gravity.BOTTOM))
        s.translationY = h.toFloat()
        s.animate().translationY(0f).setDuration(220).start()
        sheet = s
    }

    fun closeSheet(): Boolean {
        val s = sheet ?: return false
        sheet = null; sheetBody = null; queueList = null; lyricScroll = null; lyricViews = emptyList()
        s.animate().translationY(s.height.toFloat()).setDuration(180).withEndAction { root.removeView(s) }.start()
        return true
    }

    private fun showTab(i: Int) {
        sheetTab = i
        tabViews.forEachIndexed { n, t ->
            t.setTextColor(if (n == i) white else 0x80FFFFFF.toInt())
            t.background = if (n == i) GradientDrawable().apply { setColor(0x00000000); setStroke(0, 0) } else null
        }
        tabViews.getOrNull(i)?.let { t ->
            t.background = android.graphics.drawable.LayerDrawable(arrayOf(GradientDrawable().apply { setColor(white) })).apply {
                setLayerInset(0, dp(28), dp(40), dp(28), 0)
            }
        }
        val body = sheetBody ?: return
        body.removeAllViews()
        queueList = null; lyricScroll = null; lyricViews = emptyList(); lastLyricIdx = -1
        when (i) {
            0 -> body.addView(queueView())
            1 -> body.addView(lyricsView())
            else -> body.addView(relatedView())
        }
    }

    private fun queueView(): View {
        val q = player()?.playQueue
        val rv = RecyclerView(a)
        rv.layoutManager = LinearLayoutManager(a)
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = q?.size() ?: 0
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                }
                val img = ImageView(a).apply { id = android.R.id.icon; scaleType = ImageView.ScaleType.CENTER_CROP; background = BtUi.rounded(0x33FFFFFF, dp(6).toFloat()); clipToOutline = true }
                row.addView(img, LinearLayout.LayoutParams(dp(54), dp(54)))
                val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
                col.addView(BtUi.text(a, "", 15f, bold = true, lines = 2).apply { id = android.R.id.text1; setTextColor(white); ellipsize = TextUtils.TruncateAt.END })
                col.addView(BtUi.text(a, "", 13f, lines = 1).apply { id = android.R.id.text2; setTextColor(dim); ellipsize = TextUtils.TruncateAt.END })
                row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                return object : RecyclerView.ViewHolder(row) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
                val qq = q ?: return
                val it = qq.getItem(position) ?: return
                h.itemView.findViewById<TextView>(android.R.id.text1).apply {
                    text = it.title; setTextColor(if (position == qq.index) BtUi.ACCENT else white)
                }
                h.itemView.findViewById<TextView>(android.R.id.text2).text =
                    it.uploader + if (it.duration > 0) " · " + Localization.getDurationString(it.duration) else ""
                CoilHelper.loadThumbnail(h.itemView.findViewById(android.R.id.icon), it.thumbnails)
                h.itemView.setBackgroundColor(if (position == qq.index) 0x22FFFFFF else 0)
                h.itemView.setOnClickListener { qq.setIndex(position) }
            }
        }
        q?.let { rv.scrollToPosition(it.index) }
        queueList = rv
        return rv
    }

    private fun lyricsView(): View {
        val sv = ScrollView(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(120)) }
        sv.addView(col)
        lyricScroll = sv
        val it = current() ?: return sv
        val vid = videoId() ?: return sv
        fun render(l: BtLyrics.Lyrics?) {
            col.removeAllViews()
            if (l == null) {
                col.addView(BtUi.text(a, "이 곡의 가사를 찾지 못했어요", 16f).apply { setTextColor(dim); setPadding(0, dp(30), 0, 0) })
                return
            }
            lyric = l
            lyricViews = l.lines.map { line ->
                BtUi.text(a, line.text.ifBlank { " " }, if (l.synced) 22f else 18f, bold = l.synced).apply {
                    setTextColor(if (l.synced) 0x66FFFFFF else 0xDDFFFFFF.toInt()); setPadding(0, dp(if (l.synced) 10 else 4), 0, dp(if (l.synced) 10 else 4))
                    if (l.synced && line.ms >= 0) BtUi.clickable(this) { player()?.seekTo(line.ms) }
                }
            }
            lyricViews.forEach { v -> col.addView(v) }
            col.addView(BtUi.text(a, "가사 출처: ${l.source}", 12f).apply { setTextColor(0x66FFFFFF); setPadding(0, dp(24), 0, 0) })
        }
        if (lyricFor == vid && lyric != null) { render(lyric); return sv }
        col.addView(BtUi.text(a, "가사 찾는 중…", 16f).apply { setTextColor(dim); setPadding(0, dp(30), 0, 0) })
        val app = a.applicationContext
        val durS = (player()?.exoPlayer?.duration ?: 0L).let { if (it > 0) it / 1000 else it.coerceAtLeast(0) }.takeIf { it > 0 } ?: it.duration
        Thread {
            val l = BtLyrics.get(app, vid, it.title, it.uploader, durS)
            main.post {
                if (videoId() != vid || lyricScroll !== sv) return@post
                lyricFor = vid; lyric = l; lastLyricIdx = -1
                render(l)
            }
        }.start()
        return sv
    }

    /** 시간 붙은 가사: 지금 부르는 줄을 밝게 + 가운데로 */
    private fun highlightLyric(posMs: Long) {
        val l = lyric ?: return
        if (!l.synced || lyricViews.isEmpty() || lyricFor != videoId()) return
        var idx = -1
        for ((i, line) in l.lines.withIndex()) { if (line.ms <= posMs + 300) idx = i else break }
        if (idx == lastLyricIdx) return
        lyricViews.getOrNull(lastLyricIdx)?.setTextColor(0x66FFFFFF)
        lastLyricIdx = idx
        val v = lyricViews.getOrNull(idx) ?: return
        v.setTextColor(white)
        lyricScroll?.let { sv -> sv.smoothScrollTo(0, (v.top - sv.height / 3).coerceAtLeast(0)) }
    }

    private fun relatedView(): View {
        val sv = ScrollView(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(60)) }
        sv.addView(col)
        val vid = videoId() ?: return sv
        col.addView(BtUi.text(a, "불러오는 중…", 15f).apply { setTextColor(dim); setPadding(dp(20), dp(20), dp(20), 0) })
        val ui = YtmUi({ a }, { sheet != null }) { }
        val app = a.applicationContext
        Thread {
            val r = runCatching { YtMusic.related(app, vid) }
            main.post {
                if (sheet == null || videoId() != vid) return@post
                col.removeAllViews()
                val secs = r.getOrNull().orEmpty()
                if (secs.isEmpty()) col.addView(BtUi.text(a, "관련 항목이 없어요", 15f).apply { setTextColor(dim); setPadding(dp(20), dp(20), dp(20), 0) })
                secs.forEach { s -> runCatching { col.addView(ui.shelf(s).also { v -> recolor(v) }) } }
            }
        }.start()
        return sv
    }

    /** 칸 글씨를 어두운 배경에 맞게 흰색으로 */
    private fun recolor(v: View) {
        if (v is TextView && v.currentTextColor != Color.BLACK) v.setTextColor(if (v.alpha < 1f) dim else white)
        if (v is ViewGroup) for (i in 0 until v.childCount) recolor(v.getChildAt(i))
    }

    // ---------------- 열기 · 닫기 ----------------

    private fun show() {
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        content.addView(root, ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.translationY = content.height.toFloat().coerceAtLeast(dp(600).toFloat())
        root.animate().translationY(0f).setDuration(240).start()
        running = true
        loop()
    }

    fun close() {
        running = false
        main.removeCallbacksAndMessages(null)
        if (cur?.get() === this) cur = null
        root.animate().translationY(root.height.toFloat()).setDuration(200).withEndAction {
            (root.parent as? ViewGroup)?.removeView(root)
        }.start()
    }

    companion object {
        private var cur: WeakReference<MusicNowPlaying>? = null

        @JvmStatic
        fun isOpen() = cur?.get() != null

        /** 음악 재생 화면 열기 (이미 열려 있으면 그대로) */
        @JvmStatic
        fun open(a: Activity) {
            val fa = a as? FragmentActivity ?: return
            if (cur?.get() != null) return
            if (PlayerHolder.getInstance().playerOrNull?.playQueue == null) return
            val v = MusicNowPlaying(fa)
            cur = WeakReference(v)
            v.show()
        }

        /** 플레이어가 준비되면 (최대 8초 기다리며) 열고, 영상은 작게 접어 둠 */
        @JvmStatic
        fun openWhenReady(a: Activity, tries: Int = 0) {
            val h = Handler(Looper.getMainLooper())
            h.postDelayed({
                if (a.isFinishing) return@postDelayed
                if (PlayerHolder.getInstance().playerOrNull?.playQueue != null) {
                    NowPlayingPanel.collapsePlayer(a)
                    open(a)
                    h.postDelayed({ NowPlayingPanel.collapsePlayer(a) }, 800)
                } else if (tries < 16) openWhenReady(a, tries + 1)
            }, 500)
        }

        /** 뒤로 가기: 아래 창 → 화면 순서로 닫기 */
        @JvmStatic
        fun closeOpen(): Boolean {
            val v = cur?.get() ?: return false
            if (!v.closeSheet()) v.close()
            return true
        }
    }
}
