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
class MusicNowPlaying private constructor(
    private val a: FragmentActivity,
    /** 태블릿 음악 탭 오른쪽 칸에 끼워 넣은 것 (전체 화면과 똑같은 모양 + 아래에 재생목록) */
    private val embedded: Boolean = false,
) {
    private fun dp(v: Int) = BtUi.dp(a, v)

    /** 끼워 넣은 칸: 재생 중인 게 없으면 true (칸 숨김) */
    var onEmpty: ((Boolean) -> Unit)? = null
    /** 끼워 넣은 칸: 곡이 바뀌면 */
    var onItemChanged: (() -> Unit)? = null
    /** 끼워 넣은 칸: 그림 크기 (펼침 기준 px, 0 = 칸이 낮아 늘 작은 그림) 와 지금 펼친 정도 */
    private var embedArtFull = -1
    private var artFrac = 1f
    private var artTarget = 1f
    private var artAnim: android.animation.ValueAnimator? = null
    private var queueHost: FrameLayout? = null
    /** 재생목록이 칸 안에 늘 펼쳐져 있는지 (아니면 ≡·'재생목록 열기'로 창에 띄움) */
    private val inPanelQueue get() = embedded && queueHost != null
    /** 오른쪽 칸의 '다음 순서' 카드 */
    private var nextBox: LinearLayout? = null
    private var shownQ: PlayQueue? = null
    private var shownQSize = -1
    private val miniArt = ImageView(a).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = BtUi.rounded(0x33FFFFFF, BtUi.dp(a, 8).toFloat())
        clipToOutline = true
        visibility = View.GONE
    }
    private val main = Handler(Looper.getMainLooper())
    private val tint = View(a)
    private val bgGrad = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BASE_BG, BASE_BG, BASE_BG)).apply {
        if (embedded) cornerRadius = dp(18).toFloat()
    }
    private var bgColor = BASE_BG
    private var bgAnim: android.animation.ValueAnimator? = null
    private val white = Color.WHITE
    private val dim = 0xB3FFFFFF.toInt()

    val root = object : FrameLayout(a) {}
    private var bgUrl: String? = "-"
    private val art = ImageView(a)
    private val artBox = object : FrameLayout(a) {
        override fun onMeasure(w: Int, h: Int) {
            // 넓은 가로 화면: 왼쪽 칸 높이에서 위 줄·제목·진행 줄·조작 단추·아이콘 줄(약 360dp)을 뺀 만큼
            val maxH = if (wideFull) {
                val h = if (root.height > 0) root.height else resources.displayMetrics.heightPixels
                (h - BtUi.dp(a, 360)).coerceAtLeast(BtUi.dp(a, 110))
            } else (resources.displayMetrics.heightPixels * 0.42f).toInt()
            val side = if (embedded) minOf(MeasureSpec.getSize(w), (embedArtFull.coerceAtLeast(0) * artFrac).toInt())
                else minOf(MeasureSpec.getSize(w), maxH)
            val spec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
            super.onMeasure(spec, spec)
        }
    }
    private val title = BtUi.text(a, "", 24f, bold = true, lines = 1).apply {
        // 긴 제목은 스포티파이처럼 옆으로 흐르게 (maxLines 만으론 흐르지 않고 '…' 없이 잘렸음 → 한 줄 모드 필요)
        setTextColor(white); isSingleLine = true; setHorizontallyScrolling(true)
        ellipsize = TextUtils.TruncateAt.MARQUEE; marqueeRepeatLimit = -1; isSelected = true
    }
    private val artist = BtUi.text(a, "", 16f, lines = 1).apply { setTextColor(dim); ellipsize = TextUtils.TruncateAt.END }
    private val likeChip = chip(R.drawable.ic_thumb_up, "좋아요")
    private val plusBtn = ImageView(a).apply { setPadding(BtUi.dp(a, 10), BtUi.dp(a, 10), BtUi.dp(a, 10), BtUi.dp(a, 10)) }
    private val likesListener: () -> Unit = { paintPlus() }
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
    /** 받는 중이면 재생 단추 둘레에 도는 표시 */
    private val playSpin = android.widget.ProgressBar(a).apply {
        isIndeterminate = true; visibility = View.GONE
        indeterminateTintList = ColorStateList.valueOf(white)
    }
    private var dragging = false
    private var shownKey: String? = null
    private var liked = false
    private var running = false

    // 아래 창
    private var sheet: LinearLayout? = null
    private var sheetBody: FrameLayout? = null
    private var sheetTab = 0
    private var sheetFrame: View? = null
    private var sheetDim: View? = null
    private var tabViews = ArrayList<TextView>()
    private var lyricViews: List<TextView> = emptyList()
    private var lyric: BtLyrics.Lyrics? = null
    private var lyricScroll: ScrollView? = null
    private var lyricFor: String? = null
    private var lastLyricIdx = -1
    private val LYRIC_NEXT = 0x66FFFFFF
    private val LYRIC_PAST = 0xB3FFFFFF.toInt()
    private var queueList: RecyclerView? = null
    private var lyricsBox: FrameLayout? = null
    private var relatedBox: FrameLayout? = null
    private var relatedFor: String? = null

    /** 아래 가사 카드 채우기 (지금 부르는 줄이 밝게 따라감) */
    private fun fillLyricsCard() {
        val b = lyricsBox ?: return
        if (sheet != null && sheetTab == 1) return
        b.removeAllViews()
        b.addView(lyricsView(), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun fillRelatedCard() {
        val b = relatedBox ?: return
        val vid = videoId() ?: return
        if (relatedFor == vid) return
        relatedFor = vid
        b.removeAllViews()
        b.addView(relatedView(card = true))
    }
    private var touchHelper: androidx.recyclerview.widget.ItemTouchHelper? = null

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
        if (embedded) {
            root.background = BtUi.rounded(0xFF0B0E1A.toInt(), dp(18).toFloat())
            root.clipToOutline = true
        } else root.setBackgroundColor(0xFF0B0E1A.toInt())
        // 배경: 앨범 그림에서 뽑은 색 → 아래로 갈수록 어두워지는 그라데이션 (스포티파이처럼, 흐린 그림보다 깔끔하고 자연스러움)
        tint.background = bgGrad
        paintBg(BASE_BG)
        root.addView(tint, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            if (embedded) setPadding(dp(16), dp(4), dp(16), 0) else setPadding(dp(22), dp(6), dp(22), dp(8))
        }
        // 위: 닫기 · [노래|동영상] · ⋮  (오른쪽 칸에선 닫기 대신 빈칸 — 가운데 맞춤 유지)
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (embedded) top.addView(View(a), LinearLayout.LayoutParams(dp(44), dp(40)))
        else {
            val close = ctl(R.drawable.ic_expand_more, 30)
            BtUi.clickable(close) { close() }
            top.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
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
        top.addView(more, if (embedded) LinearLayout.LayoutParams(dp(44), dp(40)) else LinearLayout.LayoutParams(dp(48), dp(48)))
        if (embedded) {
            // 칸이 좁으니 [노래|동영상] 도 작게
            listOf(songT, videoT).forEach { it.textSize = 13f; it.setPadding(dp(13), dp(5), dp(13), dp(5)) }
            toggle.setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        col.addView(top)

        // 그림 (옆으로 밀어 곡 넘기기)
        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.background = BtUi.rounded(0x33FFFFFF, dp(14).toFloat())
        art.clipToOutline = true
        artBox.addView(art, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        artBox.setOnTouchListener(swipe())
        col.addView(artBox, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            if (embedded) { topMargin = dp(6); bottomMargin = dp(12) } else { topMargin = dp(14); bottomMargin = dp(22) }
        })
        // (전체 화면만) 남는 높이는 그림과 제목 사이에 — 오른쪽 칸에선 재생목록이 가져감
        if (!embedded) col.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))
        // 곡 이름 · 가수 · 오른쪽 ⊕ (좋아요 표시한 곡에 추가, 스포티파이처럼)
        val titleRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (embedded) {
            // 그림을 접었을 때(재생목록을 내리거나 칸이 낮을 때) 제목 옆 작은 그림 — 누르면 다시 크게
            titleRow.addView(miniArt, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) })
            title.textSize = 19f; artist.textSize = 14f
            BtUi.clickable(miniArt) { if (embedArtFull > 0) animateArt(1f) else showVideo() }
        }
        val tcol = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        tcol.addView(title); tcol.addView(artist, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        // 가수 이름을 누르면 그 아티스트 화면 (스포티파이처럼)
        BtUi.clickable(artist) {
            val n = artist.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return@clickable
            val vid = videoId()
            // 유튜브 뮤직이 이 곡에 붙여 둔 아티스트로 바로 (이름으로 찾으면 같은 이름의 다른 가수가 열리기도 함)
            val go = { s: BtTitles.Song? ->
                close()
                val id = s?.artistId
                if (id != null) YtmPageFragment.open(a.supportFragmentManager, id, s.artist ?: n)
                else YtmPageFragment.openArtistByName(a, BtLyrics.cleanArtist(n) ?: n)
            }
            val cached = BtTitles.songCached(vid)
            if (cached != null || vid == null) go(cached)
            else Thread {
                val s = runCatching { BtTitles.song(vid) }.getOrNull()
                main.post { if (!a.isFinishing) go(s) }
            }.start()
        }
        titleRow.addView(tcol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        BtUi.clickable(plusBtn) { togglePlus() }
        titleRow.addView(plusBtn, LinearLayout.LayoutParams(dp(if (embedded) 44 else 52), dp(if (embedded) 44 else 52)))
        col.addView(titleRow)

        BtUi.clickable(likeChip) { toggleLike() }


        col.addView(seek, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(if (embedded) 2 else 8) })
        val times = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), 0, dp(4), 0) }
        times.addView(pos, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)); times.addView(dur)
        col.addView(times)
        val ctls = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; if (embedded) setPadding(0, 0, 0, dp(4)) else setPadding(0, dp(6), 0, dp(6)) }
        fun slot(v: View, w: Float = 1f, h: Int = if (embedded) 46 else 56) = ctls.addView(v, LinearLayout.LayoutParams(0, dp(h), w))
        slot(shuffleBtn); slot(prevBtn)
        val playSz = if (embedded) 52 else 76
        if (embedded) {
            playBtn.setPadding(dp(13), dp(13), dp(13), dp(13))
            listOf(shuffleBtn, repeatBtn).forEach { it.setPadding(dp(12), dp(12), dp(12), dp(12)) }
            listOf(prevBtn, nextBtn).forEach { it.setPadding(dp(9), dp(9), dp(9), dp(9)) }
        }
        ctls.addView(FrameLayout(a).apply {
            addView(playSpin, FrameLayout.LayoutParams(dp(playSz + 8), dp(playSz + 8), Gravity.CENTER))
            addView(playBtn, FrameLayout.LayoutParams(dp(playSz), dp(playSz), Gravity.CENTER))
        },
            LinearLayout.LayoutParams(0, dp(playSz + if (embedded) 4 else 8), 1.4f))
        slot(nextBtn); slot(repeatBtn)
        col.addView(ctls)

        // 아래 아이콘 줄 (스포티파이처럼): 댓글 · 오프라인 저장 …… 공유 · ≡ 재생목록
        // (믹스 아이콘은 뭔지 알기 어려워 뺌 — ⋮ 메뉴 '믹스 시작'에 있음)
        // (오른쪽 칸은 좁아서 이 줄 없이 ⋮ 메뉴에 넣음)
        val icons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, dp(10)) }
        fun ico(res: Int, go: () -> Unit) = ctl(res, 26).also { v -> BtUi.clickable(v) { go() }; icons.addView(v, LinearLayout.LayoutParams(dp(48), dp(48))) }
        ico(R.drawable.ic_comment) { openComments() }
        ico(R.drawable.ic_file_download) { download() }
        icons.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        ico(R.drawable.ic_share) { share() }
        ico(R.drawable.ic_list) { openSheet(0) }
        col.addView(icons)
        if (embedded) buildPanel(col)
        if (!embedded) { if (wideFull) buildFullScreenWide(col) else buildFullScreen(col) }

        BtUi.clickable(playBtn) { player()?.playPause(); tick() }
        BtUi.clickable(prevBtn) { player()?.playPrevious() }
        BtUi.clickable(nextBtn) { player()?.playNext() }
        BtUi.clickable(shuffleBtn) { player()?.toggleShuffleModeEnabled(); main.postDelayed({ shownKey = null; tick(); refreshQueueIfShown() }, 150) }
        BtUi.clickable(repeatBtn) {
            val pl = player() ?: return@clickable
            pl.cycleNextRepeatMode()
            Toast.makeText(a, when (pl.repeatMode) {
                com.google.android.exoplayer2.Player.REPEAT_MODE_ALL -> "재생목록 전체 반복"
                com.google.android.exoplayer2.Player.REPEAT_MODE_ONE -> "지금 곡 한 개 반복"
                else -> "반복 끔"
            }, Toast.LENGTH_SHORT).show()
            tick(); paintQueueBar()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) pos.text = Localization.getDurationString(p / 1000L) }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { dragging = false; player()?.seekTo(s.progress.toLong()) }
        })
    }

    /**
     * 오른쪽 칸 (스포티파이처럼): [그림 · 제목 · 막대 · 단추 · 아이콘] 아래로 '가사' 카드 · '다음 순서' 카드 —
     * 칸 전체가 한 번에 위아래로 넘어감. 재생목록 전체는 ≡ 나 '재생목록 열기'로 창에.
     */
    private fun buildPanel(col: LinearLayout) {
        val page = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(16)) }
        page.addView(col, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        fun card(titleText: String, action: String?, go: (() -> Unit)?): LinearLayout {
            val c = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                background = BtUi.rounded(0x26FFFFFF, dp(16).toFloat())
                setPadding(dp(4), dp(10), dp(4), dp(10)); clipToOutline = true
            }
            val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), 0, dp(8), dp(2)) }
            head.addView(BtUi.text(a, titleText, 16f, bold = true).apply { setTextColor(white) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (go != null) {
                if (action != null) head.addView(BtUi.text(a, action, 13f, bold = true).apply {
                    setTextColor(BtUi.ACCENT); setPadding(dp(8), dp(6), dp(8), dp(6)); BtUi.clickable(this) { go() }
                })
                else head.addView(ctl(R.drawable.ic_fullscreen, 30).apply {
                    background = BtUi.rounded(0x33000000, dp(20).toFloat()); BtUi.clickable(this) { go() }
                }, LinearLayout.LayoutParams(dp(38), dp(38)))
            }
            c.addView(head)
            page.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(12), dp(4), dp(12), dp(10)) })
            return c
        }
        val lc = card("가사", null) { openSheet(1) }
        val lb = FrameLayout(a)
        lc.addView(lb, LinearLayout.LayoutParams(MATCH_PARENT, dp(300)))
        lyricsBox = lb
        val nc = card("다음 순서", "재생목록 열기") { openSheet(0) }
        val nb = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        nc.addView(nb, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        nextBox = nb
        val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = false; isFillViewport = true; addView(page) }
        root.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // 그림 크기: 칸 너비에 맞추되 높이의 절반을 넘지 않게 (아래 가사 카드가 조금 보이게)
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or2, ob ->
            if (b - t == ob - ot && r - l == or2 - ol && embedArtFull >= 0) return@addOnLayoutChangeListener
            val full = minOf((r - l) - dp(32), ((b - t) * 0.5f).toInt())
            embedArtFull = if (full < dp(120)) 0 else full
            root.post { applyArtFrac(1f) }
        }
    }

    /** '다음 순서' 카드: 다음 곡 한 줄 (누르면 그 곡으로) */
    private fun paintNext(q: PlayQueue?) {
        val b = nextBox ?: return
        b.removeAllViews()
        val n = q?.let { qq -> qq.getItem(qq.index + 1) }
        if (n == null) {
            b.addView(BtUi.text(a, "다음 곡이 없어요", 14f).apply { setTextColor(dim); setPadding(dp(14), dp(6), dp(14), dp(6)) })
            return
        }
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(6), dp(12), dp(4)) }
        val img = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = BtUi.rounded(0x33FFFFFF, dp(6).toFloat()); clipToOutline = true }
        CoilHelper.loadThumbnail(img, n.thumbnails)
        row.addView(img, LinearLayout.LayoutParams(dp(48), dp(48)))
        val tc = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        val t1 = BtUi.text(a, shownTitle(n), 15f, bold = true, lines = 1).apply { setTextColor(white); ellipsize = TextUtils.TruncateAt.END }
        val t2 = BtUi.text(a, BtTitles.channelName(n.url, n.uploader) ?: n.uploader, 13f, lines = 1).apply { setTextColor(dim); ellipsize = TextUtils.TruncateAt.END }
        tc.addView(t1); tc.addView(t2)
        row.addView(tc, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        BtUi.clickable(row) { player()?.playNext() }
        b.addView(row)
    }

    /** 넓은 가로 화면(태블릿 가로 등)에서 전체 화면: 가운데 좁은 한 줄 대신 [그림·조작 | 가사] 두 칸 (스포티파이처럼) */
    private val wideFull: Boolean get() =
        !embedded && a.resources.configuration.let { it.screenWidthDp >= 720 && it.screenWidthDp > it.screenHeightDp }

    /** 넓은 가로 전체 화면의 오른쪽 칸 (다음 트랙 · 가사 · 관련 항목 탭 내용) */
    private var wideBody: FrameLayout? = null
    private val tabShown get() = sheet != null || wideBody != null

    /**
     * 유튜브 뮤직·스포티파이 태블릿처럼: 왼쪽 [그림·곡·조작], 오른쪽 [다음 트랙 | 가사 | 관련 항목] 탭.
     * 마지막에 본 탭을 기억. 왼쪽을 아래로 끌어내리면 닫힘 (세로 화면과 같게).
     */
    private fun buildFullScreenWide(col: LinearLayout) {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(24), dp(16)) }
        // 왼쪽: 아래로 끌면 화면이 따라 내려오고, 조금 넘게 내리면 닫힘 (가로 끌기·진행 줄은 그대로)
        val left = object : FrameLayout(a) {
            private val slop = android.view.ViewConfiguration.get(a).scaledTouchSlop
            private var dx0 = 0f; private var dy0 = 0f; private var pulling = false
            override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dx0 = e.rawX; dy0 = e.rawY; pulling = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = e.rawY - dy0; val dx = kotlin.math.abs(e.rawX - dx0)
                        if (dy > slop * 2 && dy > dx * 1.5f) { pulling = true; parent?.requestDisallowInterceptTouchEvent(true) }
                    }
                }
                return pulling
            }
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> root.translationY = (e.rawY - dy0).coerceAtLeast(0f)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pulling = false
                        if (root.translationY > minOf(dp(80), root.height / 8)) close()
                        else root.animate().translationY(0f).setDuration(160).start()
                    }
                }
                return true
            }
        }
        left.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        row.addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = BtUi.rounded(0x26FFFFFF, dp(16).toFloat())
            setPadding(dp(4), dp(4), dp(4), dp(8)); clipToOutline = true
        }
        val tabs = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), 0, dp(8), 0) }
        tabViews = ArrayList()
        listOf("다음 트랙", "가사", "관련 항목").forEachIndexed { i, t ->
            val tv = BtUi.text(a, t, 15f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10)) }
            BtUi.clickable(tv) { showTab(i) }
            tabViews += tv
            tabs.addView(tv, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        card.addView(tabs)
        card.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
        val box = FrameLayout(a)
        card.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        wideBody = box
        lyricsBox = null
        row.addView(card, LinearLayout.LayoutParams(0, MATCH_PARENT, 1.1f).apply { setMargins(dp(20), dp(20), 0, 0) })
        root.addView(row, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val start = androidx.preference.PreferenceManager.getDefaultSharedPreferences(a).getInt("bt_wide_full_tab", 1).coerceIn(0, 2)
        main.post { showTab(start) }
    }

    /** 전체 화면: 한 화면(지금 곡) + 아래로 밀면 가사·관련 항목 카드, 맨 위에서 끌어내리면 닫힘 */
    private fun buildFullScreen(col: LinearLayout) {
        // 아래로 밀면 가사·관련 항목이 있다는 표시
        col.addView(View(a).apply { background = BtUi.rounded(0x55FFFFFF, dp(3).toFloat()) },
            LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(4) })

        // 한 화면(지금 곡) + 아래로 밀면 가사 카드 · 관련 항목 카드 (스포티파이처럼)
        val screen = object : FrameLayout(a) {
            override fun onMeasure(w: Int, h: Int) {
                val hh = if (root.height > 0) root.height else a.resources.displayMetrics.heightPixels
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(hh, MeasureSpec.EXACTLY))
            }
        }
        screen.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val page = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(40)) }
        page.addView(screen)
        fun card(titleText: String, expand: (() -> Unit)?): Pair<LinearLayout, FrameLayout> {
            val c = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                background = BtUi.rounded(0x26FFFFFF, dp(16).toFloat())
                setPadding(dp(4), dp(10), dp(4), dp(10)); clipToOutline = true
            }
            val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(8), 0) }
            head.addView(BtUi.text(a, titleText, 17f, bold = true).apply { setTextColor(white) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (expand != null) head.addView(ctl(R.drawable.ic_fullscreen, 30).apply {
                background = BtUi.rounded(0x33000000, dp(20).toFloat()); BtUi.clickable(this) { expand() }
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
            c.addView(head)
            val box = FrameLayout(a)
            c.addView(box)
            page.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(16), dp(4), dp(16), dp(14)) })
            return c to box
        }
        lyricsBox = card("가사") { openSheet(1) }.second
        lyricsBox!!.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(330))
        relatedBox = card("관련 항목", null).second
        val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = false; isFillViewport = true; addView(page) }
        // 맨 위에서 아래로 끌어내리면 접힘 (일반 영상 화면처럼)
        var pullFrom = -1f
        scroll.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (pullFrom < 0 && scroll.scrollY == 0) pullFrom = e.rawY
                    val dy = if (pullFrom >= 0) e.rawY - pullFrom else 0f
                    if (pullFrom >= 0 && dy > 0 && scroll.scrollY == 0) { root.translationY = dy; true }
                    else { if (dy < 0) pullFrom = -1f; false }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pullFrom = -1f
                    if (root.translationY > 0f) {
                        // 조금만(80dp 또는 화면 1/8) 끌어내려도 닫힘
                        if (root.translationY > minOf(dp(80), root.height / 8)) close() else root.animate().translationY(0f).setDuration(160).start()
                        true
                    } else false
                }
                else -> false
            }
        }
        root.addView(BtUi.centered(a, scroll, maxDp = 620), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // 아래로 내려 재생 버튼이 안 보이면 위에 '지금 곡' 막대 (제목 · ⊕ · 재생/멈춤 · 진행 줄). 누르면 맨 위로
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF121626.toInt()); elevation = dp(6).toFloat()
            visibility = View.GONE; alpha = 0f
            isClickable = true
            BtUi.clickable(this) { scroll.smoothScrollTo(0, 0) }
        }
        val barRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(8), dp(8), dp(8)) }
        val texts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val bt = BtUi.text(a, "", 16f, bold = true, lines = 1).apply { setTextColor(white); ellipsize = TextUtils.TruncateAt.END }
        val ba = BtUi.text(a, "", 13f, lines = 1).apply { setTextColor(dim); ellipsize = TextUtils.TruncateAt.END }
        texts.addView(bt); texts.addView(ba)
        barRow.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val bPlus = ImageView(a).apply { setPadding(dp(10), dp(10), dp(10), dp(10)); BtUi.clickable(this) { togglePlus() } }
        val bPlay = ImageView(a).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10)); imageTintList = ColorStateList.valueOf(white)
            BtUi.clickable(this) { player()?.playPause() }
        }
        barRow.addView(bPlus, LinearLayout.LayoutParams(dp(48), dp(48)))
        barRow.addView(bPlay, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(barRow)
        val prog = FrameLayout(a).apply { setBackgroundColor(0x33FFFFFF) }
        val progFill = View(a).apply { setBackgroundColor(white) }
        prog.addView(progFill, FrameLayout.LayoutParams(0, MATCH_PARENT))
        bar.addView(prog, LinearLayout.LayoutParams(MATCH_PARENT, dp(2)))
        root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        topBar = bar; topTitle = bt; topArtist = ba; topPlus = bPlus; topPlay = bPlay; topProg = progFill
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            // 재생 버튼 줄이 위로 사라질 즈음부터
            val want = y > playBtn.bottom.let { b -> var v: View = playBtn; var top = 0
                while (v !== screen && v.parent is View) { top += v.top; v = v.parent as View }
                top + playBtn.height } - dp(60)
            if (want && bar.visibility != View.VISIBLE) {
                paintTopBar(); bar.visibility = View.VISIBLE; bar.translationY = -dp(20).toFloat()
                bar.animate().alpha(1f).translationY(0f).setDuration(160).start()
            } else if (!want && bar.visibility == View.VISIBLE && bar.alpha == 1f) {
                bar.animate().alpha(0f).translationY(-dp(20).toFloat()).setDuration(140).withEndAction { bar.visibility = View.GONE }.start()
            }
        }
    }

    private var topBar: View? = null
    private var topTitle: TextView? = null
    private var topArtist: TextView? = null
    private var topPlus: ImageView? = null
    private var topPlay: ImageView? = null
    private var topProg: View? = null

    /** 위 '지금 곡' 막대를 지금 상태로 */
    private fun paintTopBar() {
        val b = topBar ?: return
        topTitle?.text = title.text
        topArtist?.text = artist.text
        topPlus?.let { it.setImageDrawable(plusBtn.drawable); it.imageTintList = plusBtn.imageTintList }
        val p = player()
        topPlay?.setImageResource(if (p != null && BtAudio.wantsPlay(p)) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        val exo = p?.exoPlayer
        val d = exo?.duration?.takeIf { it > 0 } ?: 0L
        val c = exo?.currentPosition ?: 0L
        topProg?.let { v ->
            val w = if (d > 0) (b.width * (c.toFloat() / d)).toInt() else 0
            val lp = v.layoutParams
            if (lp.width != w) { lp.width = w; v.layoutParams = lp }
        }
    }

    // ---------------- 오른쪽 칸(끼워 넣은 것): 그림 접기·펴기 · 재생목록 ----------------

    private fun applyArtFrac(f: Float) {
        artFrac = f
        val full = embedArtFull
        val eff = if (full <= 0) 0f else f
        (artBox.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.topMargin = (dp(6) * eff).toInt(); lp.bottomMargin = (dp(12) * eff).toInt()
            artBox.layoutParams = lp
        }
        artBox.alpha = eff
        artBox.visibility = if (eff <= 0.01f) View.GONE else View.VISIBLE
        miniArt.visibility = if (eff < 0.5f) View.VISIBLE else View.GONE
        miniArt.alpha = (1f - eff * 2f).coerceIn(0f, 1f)
        artBox.requestLayout()
    }

    private fun animateArt(target: Float) {
        if (embedArtFull <= 0 || artTarget == target) return
        artTarget = target
        artAnim?.cancel()
        artAnim = android.animation.ValueAnimator.ofFloat(artFrac, target).apply {
            duration = 240
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { applyArtFrac(it.animatedValue as Float) }
            start()
        }
    }

    /** 재생목록 다시 그리기 (오른쪽 칸 = 아래 칸, 전체 화면 = 아래 창의 재생목록 탭) */
    private fun refreshQueue() {
        if (inPanelQueue) {
            val h = queueHost ?: return
            h.removeAllViews()
            queueList = null
            h.addView(queueView(), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else showTab(0)
    }

    private fun refreshQueueIfShown() {
        if (inPanelQueue || (tabShown && sheetTab == 0)) refreshQueue()
    }

    /** 오른쪽 칸: 보이기 시작 */
    fun start() {
        if (!embedded) return
        embeddedCur = WeakReference(this)
        if (running) return
        running = true
        shownKey = null
        BtLikes.addListener(likesListener)
        loop()
    }

    /** 오른쪽 칸: 안 보임 (상태 읽기 멈춤) */
    fun stop() {
        if (!embedded) return
        running = false
        BtLikes.removeListener(likesListener)
        main.removeCallbacksAndMessages(null)
    }

    fun isRunning() = running

    /** 그림을 옆으로 밀면 다음/이전 곡 */
    /**
     * 그림을 옆으로 밀어 다음·이전 곡. 너무 쉽게 넘어가지 않게: 폭의 35% 이상 밀거나 빠르게 튕겨야 함.
     * 세로로 움직이면 화면 스크롤로 넘김. 넘길 때 새 곡 그림을 먼저 넣고 반대쪽에서 부드럽게 들어옴.
     */
    /** 곡이 바뀌면 뒤 배경(흐린 앨범 그림)을 뚝 바꾸지 않고 천천히 겹쳐 바꿈 */

    /** 위 = 앨범 색, 가운데쯤 어두워져서, 아래 = 바탕색 */
    private fun paintBg(c: Int) {
        bgColor = c
        // 스포티파이처럼 화면 2/3쯤까지 천천히 어두워짐 (반쯤에서 뚝 끊기지 않게)
        bgGrad.colors = intArrayOf(c, BtUi.blend(c, BASE_BG, 0.3f), BtUi.blend(c, BASE_BG, 0.68f), BtUi.blend(c, BASE_BG, 0.9f), BASE_BG)
        // 맨 위 상태 표시줄도 같은 색 (어두운 띠가 따로 놀지 않게)
        if (!embedded && savedStatus != null) runCatching { a.window.statusBarColor = c }
    }

    private var savedStatus: Int? = null
    private fun restoreStatus() {
        savedStatus?.let { runCatching { a.window.statusBarColor = it } }
        savedStatus = null
    }

    private fun setBg(url: String?) {
        if (url == bgUrl) return
        bgUrl = url
        CoilHelper.loadDrawable(a, url) { d ->
            if (bgUrl != url) return@loadDrawable
            val to = d?.let { runCatching { BtUi.albumColor(it) }.getOrNull() } ?: BASE_BG
            val from = bgColor
            if (from == to) return@loadDrawable
            bgAnim?.cancel()
            bgAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = BG_FADE
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { v -> paintBg(BtUi.blend(from, to, v.animatedValue as Float)) }
                start()
            }
        }
    }

    private var artTouching = false
    private var artAnimating = false
    private var artIdleSince = 0L

    /** 혹시라도 그림이 옆으로 걸친 채 남으면(손을 뗀 신호를 못 받은 경우 등) 제자리로 */
    private fun artSafety() {
        val off = art.translationX != 0f || art.alpha < 1f || art.scaleX != 1f
        if (!off || artTouching) { artIdleSince = 0L; return }
        val now = System.currentTimeMillis()
        if (artIdleSince == 0L) { artIdleSince = now; return }
        if (now - artIdleSince < 700) return
        artIdleSince = 0L
        artAnimating = false
        art.animate().cancel()
        current()?.let { CoilHelper.loadThumbnail(art, it.thumbnails) }
        art.animate().translationX(0f).alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start()
    }

    private fun swipe() = object : View.OnTouchListener {
        var downX = 0f; var downY = 0f
        var lastX = 0f; var lastT = 0L; var vx = 0f
        var horizontal = false
        var decided = false
        var vt: android.view.VelocityTracker? = null
        val slop = android.view.ViewConfiguration.get(a).scaledTouchSlop
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastT = e.eventTime; vx = 0f
                    horizontal = false; decided = false
                    artTouching = true
                    vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e)
                    // 넘어가는 중에 다시 잡으면 반쯤 걸친 채로 멈추지 않게 바로 제자리(새 곡 그림)로
                    if (artAnimating) {
                        art.animate().cancel(); artAnimating = false
                        current()?.let { CoilHelper.loadThumbnail(art, it.thumbnails) }
                    }
                    art.translationX = 0f; art.alpha = 1f; art.scaleX = 1f; art.scaleY = 1f
                    // 방향이 정해질 때까지는 화면 스크롤이 손가락을 가로채지 않게 (대각선으로 밀 때 곡이 안 넘어가던 문제)
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!decided && (abs(dx) > slop || abs(dy) > slop)) {
                        decided = true
                        // 대각선도 옆으로 더 갔으면 곡 넘기기로 봄
                        horizontal = abs(dx) > abs(dy) * 0.8f
                        if (!horizontal) { v.parent?.requestDisallowInterceptTouchEvent(false); return false }
                    }
                    if (horizontal) {
                        val dt = (e.eventTime - lastT).coerceAtLeast(1)
                        vx = (e.rawX - lastX) / dt; lastX = e.rawX; lastT = e.eventTime
                        art.translationX = dx * 0.9f
                        val f = minOf(1f, abs(dx) / v.width)
                        art.alpha = 1f - f * 0.5f
                        art.scaleX = 1f - f * 0.06f; art.scaleY = art.scaleX
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    artTouching = false
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    val dx = e.rawX - downX
                    vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                    val vel = vt?.xVelocity ?: 0f
                    vt?.recycle(); vt = null
                    // 빠르게 튕긴 것: 초당 2000dp 이상 + 100dp 이상 움직임 (살짝 스친 건 안 넘어감)
                    // 살짝 스친 건 안 넘어가되, 너무 뻑뻑하지 않게 (예전 35%·초당 2000dp → 25%·1200dp)
                    val fling = abs(vel) > dp(1200) && abs(dx) > dp(60) && (vel < 0) == (dx < 0)
                    val commit = horizontal && e.actionMasked == MotionEvent.ACTION_UP && (abs(dx) > maxOf(v.width * 0.25f, dp(80).toFloat()) || fling)
                    val q = player()?.playQueue
                    val next = dx < 0
                    val target = q?.let { if (next) it.index + 1 else it.index - 1 }
                    if (commit && q != null && target != null && target >= 0 && target < q.size()) {
                        val w = v.width.toFloat()
                        // 곡은 바로 넘기고(기다림 없이) 그림만 부드럽게 바뀜
                        if (next) player()?.playNext() else player()?.playPrevious()
                        artAnimating = true
                        art.animate().translationX(if (next) -w else w).alpha(0f).setDuration(150)
                            .setInterpolator(android.view.animation.AccelerateInterpolator()).withEndAction {
                                // 새 곡 그림을 먼저 넣어 두고(뚝 바뀌지 않게) 반대쪽에서 들어옴
                                q.getItem(target)?.let { CoilHelper.loadThumbnail(art, it.thumbnails) }
                                art.translationX = if (next) w * 0.5f else -w * 0.5f
                                art.scaleX = 0.94f; art.scaleY = 0.94f
                                art.animate().translationX(0f).alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
                                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                                    .withEndAction { artAnimating = false }.start()
                            }.start()
                    } else {
                        art.animate().translationX(0f).alpha(1f).scaleX(1f).scaleY(1f).setDuration(200)
                            .setInterpolator(android.view.animation.OvershootInterpolator(0.8f)).start()
                    }
                }
            }
            return true
        }
    }

    private fun current(): PlayQueueItem? = player()?.playQueue?.item

    /**
     * 음원 제목이 영어뿐이면 유튜브 뮤직에 내 언어 이름을 물어 바꿔 보여 줌 ('Somehow' → '몇 번의 우연', 'Kim Siwon' → '김시원').
     */
    private fun localName(it: PlayQueueItem) {
        if (!BtTitles.maybeTranslated(it.title)) return
        val vid = YtApi.videoIdFromUrl(it.url) ?: return
        val apply = { s: BtTitles.Song ->
            if (s.title != it.title && videoId() == vid) {
                title.text = s.title
                s.artist?.let { ar -> artist.text = ar }
            }
        }
        BtTitles.songCached(vid)?.let { s -> apply(s); return }
        Thread {
            val s = BtTitles.song(vid) ?: return@Thread
            main.post { apply(s) }
        }.start()
    }

    /** 다음 곡·그다음 곡 가사를 미리 (와이파이일 때만, 가사 화면을 열면 바로 보이게) */
    private fun prefetchLyrics(q: PlayQueue) {
        for (k in 1..2) {
            val n = q.getItem(q.index + k) ?: break
            val id = YtApi.videoIdFromUrl(n.url) ?: continue
            BtLyrics.prefetch(a, id, n.title, n.uploader, n.duration)
            BtTitles.want(n.url, n.title, null) // 재생목록에 보일 다음 곡 이름도
        }
    }

    /** 목록 줄에 보일 제목 (내 언어 이름을 받아 뒀으면 그것) */
    private fun shownTitle(it: PlayQueueItem): String =
        BtLyrics.displayTitle(BtTitles.songCached(YtApi.videoIdFromUrl(it.url))?.title?.takeIf { t -> t != it.title } ?: it.title)

    private fun videoId(): String? = current()?.url?.let { YtApi.videoIdFromUrl(it) }

    // ---------------- 주기적으로 상태 읽기 ----------------

    private fun loop() {
        if (!running) return
        tick()
        main.postDelayed({ loop() }, 300)
    }

    /** 막 튼 곡 (플레이어가 아직 그 곡을 안 잡았으면 이걸 보여 줌 — 화면이 바로 뜨게) */
    private var pendingId: String? = null
    private var pendingUntil = 0L

    fun showPending(t: String, who: String?, thumb: String?, id: String) {
        pendingId = id; pendingUntil = System.currentTimeMillis() + 12_000
        title.text = t; artist.text = who ?: ""
        CoilHelper.loadThumbnail(art, thumb); setBg(thumb)
        shownKey = null
        seek.progress = 0; pos.text = "0:00"; dur.text = ""
        playBtn.setImageResource(R.drawable.ic_pause)
        val on = BtLikes.isLiked(a, id)
        plusBtn.setImageResource(if (on) R.drawable.ic_bt_check_circle else R.drawable.ic_bt_add_circle)
        plusBtn.imageTintList = ColorStateList.valueOf(if (on) BtUi.ACCENT else white)
    }

    private fun tick() {
        val p = player()
        val q = p?.playQueue
        val it = q?.item
        // 오른쪽 칸은 음악(작은 음악 플레이어가 뜨는 재생)일 때만 — 영상을 보는 중엔 숨김
        if (p == null || q == null || it == null || (embedded && q !is org.schabi.newpipe.player.playqueue.MusicPlayQueue)) { onEmpty?.invoke(true); shownQ = null; return }
        onEmpty?.invoke(false)
        // 재생목록이 통째로 바뀌었거나(믹스 시작 등) 곡이 늘고 줄면 목록도
        if (q !== shownQ || (inPanelQueue && queueList == null)) {
            if (q !== shownQ) { editMode = false; picked.clear() }
            shownQ = q; shownQSize = q.size()
            refreshQueueIfShown()
        } else if (q.size() != shownQSize) {
            shownQSize = q.size()
            queueList?.takeIf { l -> l.scrollState == RecyclerView.SCROLL_STATE_IDLE && !editMode }?.adapter?.notifyDataSetChanged()
            paintNext(q)
        }
        pendingId?.let { pid ->
            if (YtApi.videoIdFromUrl(it.url) != pid && System.currentTimeMillis() < pendingUntil) return
            pendingId = null
        }
        val key = it.url + "#" + q.index
        if (key != shownKey) { shownKey = key; showItem(q, it) }
        val exo = p.exoPlayer
        val d = exo?.duration?.takeIf { it > 0 } ?: 0L
        val c = exo?.currentPosition ?: 0L
        artSafety()
        val lm = BtAudio.loadingMs(p)
        if (!dragging) {
            seek.max = d.toInt().coerceAtLeast(1); seek.progress = c.toInt()
            // 오래 받는 중이면 시간 자리에 '데이터 받는 중…' (멈춘 게 아니라는 걸 알게)
            pos.text = if (lm > 1500) BtAudio.loadingText(a) else Localization.getDurationString(c / 1000)
        }
        dur.text = if (d > 0) Localization.getDurationString(d / 1000) else ""
        playBtn.setImageResource(if (BtAudio.wantsPlay(p)) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        playSpin.visibility = if (lm > 600) View.VISIBLE else View.GONE
        val rep = p.repeatMode
        repeatBtn.setImageResource(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_ONE) R.drawable.ic_bt_repeat_one else R.drawable.ic_repeat)
        repeatBtn.imageTintList = ColorStateList.valueOf(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_OFF) dim else BtUi.ACCENT)
        shuffleBtn.imageTintList = ColorStateList.valueOf(if (q.isShuffled) BtUi.ACCENT else dim)
        // 좋아요 수는 영상 정보가 늦게 오므로 계속 확인
        if (!liked) p.currentStreamInfo.ifPresent { info ->
            if (info.likeCount >= 0) likeChip.text = Localization.shortCount(a, info.likeCount)
        }
        if (lyricScroll != null) highlightLyric(c)
        if (topBar?.visibility == View.VISIBLE) paintTopBar()
        if (qTimer != null && BtAudio.sleepActive()) qTimer?.text = BtAudio.sleepLabel()
    }

    private fun showItem(q: PlayQueue, it: PlayQueueItem) {
        title.text = BtLyrics.displayTitle(it.title)
        artist.text = BtLyrics.displayArtist(it.title, it.uploader)
        localName(it)
        prefetchLyrics(q)
        CoilHelper.loadThumbnail(art, it.thumbnails)
        setBg(org.schabi.newpipe.util.image.ImageStrategy.choosePreferredImage(it.thumbnails))
        if (embedded) CoilHelper.loadThumbnail(miniArt, it.thumbnails)
        likeChip.text = "좋아요"
        liked = false
        paintLike()
        paintPlus()
        // 내가 좋아요 눌렀는지 (로그인했을 때)
        val vid = videoId()
        if (vid != null && YtAccount.isLoggedIn(a)) {
            val app = a.applicationContext
            Thread {
                val r = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("x")).getRating(vid) }.getOrNull()
                main.post { if (videoId() == vid) { liked = r == "like"; paintLike() } }
            }.start()
        }
        // 열려 있는 아래 창도 새 곡으로. 재생목록 탭은 다시 만들지 않고 표시만 바꿈
        // (예전엔 목록을 새로 그리며 고른 곡을 맨 위로 '뚝' 끌어올렸음 → 제자리에서 부드럽게)
        val ql = queueList
        if ((inPanelQueue || (tabShown && sheetTab == 0)) && ql != null && !editMode) {
            ql.adapter?.notifyDataSetChanged()
            val lm = ql.layoutManager as? LinearLayoutManager
            val cur = q.index
            if (inPanelQueue && lm != null && ql.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
                // 오른쪽 칸은 목록이 낮으니 지금 곡을 맨 위로 (다음 곡들이 바로 아래 보이게)
                ql.post {
                    lm.startSmoothScroll(object : androidx.recyclerview.widget.LinearSmoothScroller(a) {
                        override fun getVerticalSnapPreference() = SNAP_TO_START
                    }.apply { targetPosition = cur })
                }
            } else if (lm != null && (cur < lm.findFirstCompletelyVisibleItemPosition() || cur > lm.findLastCompletelyVisibleItemPosition())) {
                ql.smoothScrollToPosition(cur)
            }
        }
        if (tabShown && (inPanelQueue || sheetTab != 0)) showTab(sheetTab)
        fillLyricsCard(); fillRelatedCard(); paintNext(q)
        onItemChanged?.invoke()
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

    private fun currentVideo(): YtApi.Video? {
        val it = current() ?: return null
        val vid = videoId() ?: return null
        return YtApi.Video(vid, it.title, it.uploader, it.thumbnails.lastOrNull()?.url)
    }

    private fun paintPlus() {
        val on = BtLikes.isLiked(a, videoId())
        plusBtn.setImageResource(if (on) R.drawable.ic_bt_check_circle else R.drawable.ic_bt_add_circle)
        plusBtn.imageTintList = ColorStateList.valueOf(if (on) BtUi.ACCENT else white)
    }

    private fun togglePlus() {
        val v = currentVideo() ?: return
        BtLikes.toggle(a, v)
        plusBtn.animate().scaleX(1.25f).scaleY(1.25f).setDuration(110).withEndAction {
            plusBtn.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
        }.start()
        paintPlus()
    }

    /** 재생목록을 고쳤으면 '이어 듣기'에도 (곡 추가·삭제 뒤 다른 곡에서 이어지던 것) */
    private fun queueEdited() {
        val mq = player()?.playQueue as? org.schabi.newpipe.player.playqueue.MusicPlayQueue ?: return
        // 큐 변경 이벤트가 먼저 반영되도록 한 박자 뒤에
        main.postDelayed({ runCatching { MusicResume.onQueueEdited(a.applicationContext, mq) } }, 300)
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

    private fun startMix() = mixFromCurrent(a)
    /** 오프라인 저장 (가사까지) — 이미 저장돼 있으면 지움 */
    private fun download() {
        val it = current() ?: return
        val id = YtApi.videoIdFromUrl(it.url) ?: return
        BtOffline.saveSong(a, id, it.title, it.uploader, it.thumbnails.lastOrNull()?.url, it.duration)
    }

    private var comments: ShortsComments? = null
    private fun openComments() {
        val it = current() ?: return
        val c = comments ?: ShortsComments(a, root) { _, _ -> }.also { comments = it }
        c.open(it.serviceId, it.url)
    }

    /** ⋮ 메뉴 (스포티파이처럼): 맨 위에 앨범 그림·곡 이름·아티스트, 아래로 자주 쓰는 것부터 */
    private fun moreMenu() {
        val it = current() ?: return
        BtSheet.show(a, null) { body, d ->
            val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(22), dp(8), dp(22), dp(14)) }
            val art = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = BtUi.rounded(0x33808080, dp(6).toFloat()); clipToOutline = true }
            CoilHelper.loadThumbnail(art, it.thumbnails)
            head.addView(art, LinearLayout.LayoutParams(dp(56), dp(56)))
            val tc = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
            tc.addView(BtUi.text(a, shownTitle(it), 17f, bold = true, lines = 2).apply { ellipsize = TextUtils.TruncateAt.END })
            tc.addView(BtUi.text(a, artist.text.toString().ifBlank { null } ?: BtTitles.channelName(it.url, it.uploader) ?: it.uploader, 14f, lines = 1).apply {
                setTextColor(BtSheet.sub(a)); ellipsize = TextUtils.TruncateAt.END
            })
            head.addView(tc, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            body.addView(head)
            body.addView(View(a).apply { setBackgroundColor(0x22808080) }, LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { bottomMargin = dp(4) })

            val likedNow = BtLikes.isLiked(a, videoId())
            body.addView(BtSheet.row(a, R.drawable.ic_share, "공유", null) { d.dismiss(); share() })
            body.addView(BtSheet.row(a, if (likedNow) R.drawable.ic_bt_check_circle else R.drawable.ic_bt_add_circle,
                if (likedNow) "좋아요 표시한 곡에서 빼기" else "좋아요 표시한 곡에 추가", null) { d.dismiss(); togglePlus() })
            body.addView(BtSheet.row(a, R.drawable.ic_add_circle_outline, "플레이리스트에 추가", "내 유튜브 재생목록에 저장") { d.dismiss(); save() })
            body.addView(BtSheet.row(a, R.drawable.ic_playlist_play, "재생 목록 보러가기", null) { d.dismiss(); openSheet(0) })
            if (embedded) {
                body.addView(BtSheet.row(a, R.drawable.ic_mic, "가사", null) { d.dismiss(); openSheet(1) })
                body.addView(BtSheet.row(a, R.drawable.ic_comment, "댓글", null) { d.dismiss(); openComments() })
            }
            body.addView(BtSheet.row(a, R.drawable.ic_bt_translate, "가사 번역", trLang()?.let { trName(it) } ?: "꺼짐") { d.dismiss(); chooseTrLang() })
            body.addView(BtSheet.row(a, R.drawable.ic_bt_album, "앨범으로 가기", null) {
                d.dismiss(); close(); YtmPageFragment.openAlbumOf(a, BtLyrics.cleanTitle(it.title), BtLyrics.cleanArtist(it.uploader))
            })
            val who = artist.text.toString().ifBlank { null } ?: BtLyrics.cleanArtist(it.uploader) ?: it.uploader
            body.addView(BtSheet.row(a, R.drawable.ic_person, "아티스트로 이동하기", who) {
                d.dismiss(); close(); YtmPageFragment.openArtistByName(a, who)
            })
            body.addView(BtSheet.row(a, R.drawable.ic_radio, "믹스 시작", "이 곡과 비슷한 노래로 끝없이") { d.dismiss(); startMix() })
            body.addView(BtSheet.row(a, R.drawable.ic_info_outline, "곡 크레딧 보기", "작사·작곡·편곡·발매일") { d.dismiss(); showCredits() })
            body.addView(BtSheet.row(a, R.drawable.ic_bt_timer, "수면 타이머",
                if (BtAudio.sleepActive()) "남은 시간 ${BtAudio.sleepLabel()}" else "정한 시간이 되면 서서히 꺼짐") { d.dismiss(); BtAudio.showSleepSheet(a) { paintQueueBar() } })
            val savedNow = BtOffline.isSaved(a, current()?.let { YtApi.videoIdFromUrl(it.url) }, BtOffline.USER)
            body.addView(BtSheet.row(a, R.drawable.ic_file_download, if (savedNow) "오프라인 저장됨 · 지우기" else "오프라인 저장",
                if (savedNow) "가사와 함께 폰에 저장돼 있어요" else "가사까지 폰에 받아 인터넷 없이 듣기") { d.dismiss(); download() })
            body.addView(BtSheet.row(a, R.drawable.ic_file_download, "파일로 내려받기", "음질·형식을 골라 폰 저장소에") { d.dismiss(); downloadCurrent(a) })
            body.addView(BtSheet.row(a, R.drawable.ic_bt_timer, "알람음으로 쓰기", "시계 앱 알람음 목록에 이 곡을 넣어요") {
                d.dismiss(); BtAlarmSound.save(a, it.url, it.title)
            })
            body.addView(BtSheet.row(a, R.drawable.ic_smart_display, "영상으로 보기", null) { d.dismiss(); showVideo() })
            it.uploaderUrl?.let { u ->
                body.addView(BtSheet.row(a, R.drawable.ic_person, "채널 보기", it.uploader) {
                    d.dismiss(); close()
                    org.schabi.newpipe.util.NavigationHelper.openChannelFragment(a.supportFragmentManager, it.serviceId, u, it.uploader)
                })
            }
        }
    }

    /** 곡 크레딧: 유튜브 음원 설명(자동 생성)의 작사·작곡·편곡·발매일 등을 정리해서 */
    private fun showCredits() {
        val it = current() ?: return
        val vid = videoId() ?: return
        val app = a.applicationContext
        Toast.makeText(a, "크레딧을 불러오는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val rows = YtMusic.songCredits(app, vid)
                ?: YtMusic.videoDescription(app, vid)?.let { d -> BtLyrics.parseCredits(d) } ?: emptyList()
            main.post {
                if (a.isFinishing) return@post
                BtSheet.show(a, "곡 크레딧") { body, _ ->
                    val who = artist.text.toString().ifBlank { null } ?: BtTitles.channelName(it.url, it.uploader) ?: it.uploader
                    val all = (if (rows.isEmpty()) listOf("곡" to shownTitle(it), "아티스트" to who) else listOf("곡" to shownTitle(it))) + rows
                    for ((k, v) in all) {
                        val r = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(10), dp(22), dp(10)) }
                        r.addView(BtUi.text(a, v, 16f, bold = true))
                        r.addView(BtUi.text(a, k, 13f).apply { setTextColor(BtSheet.sub(a)) })
                        body.addView(r)
                    }
                    if (rows.isEmpty()) body.addView(BtUi.text(a, "이 곡은 유튜브에 크레딧 정보가 없어요", 14f).apply {
                        setTextColor(BtSheet.sub(a)); setPadding(dp(22), dp(8), dp(22), dp(14))
                    })
                }
            }
        }.start()
    }

    /** 동영상: 이 화면을 닫고 원래 영상 화면을 크게 */
    private fun showVideo() {
        if (!embedded) close() else closeSheet()
        val holder = a.findViewById<View>(R.id.fragment_player_holder) ?: return
        // 오른쪽 칸이 떠 있는 동안 숨겨 둔 영상 패널(MusicMiniBar)도 바로 보이게
        holder.visibility = View.VISIBLE
        runCatching { BottomSheetBehavior.from(holder).state = BottomSheetBehavior.STATE_EXPANDED }
    }

    // ---------------- 아래 창: 다음 트랙 · 가사 · 관련 항목 ----------------

    private fun openSheet(tab: Int) {
        // 넓은 가로 전체 화면: 아래 창 대신 오른쪽 칸의 탭을 바꿈
        if (wideBody != null && sheet == null) { showTab(tab); return }
        if (inPanelQueue && tab == 0) {
            // 오른쪽 칸: 재생목록은 이미 아래에 → 지금 곡 자리로
            closeSheet()
            val q = player()?.playQueue
            queueList?.let { l -> q?.let { l.smoothScrollToPosition(it.index) } }
            return
        }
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
        // 탭 없이: ≡ 를 누르면 재생목록, 가사 카드의 ↗ 를 누르면 가사 전체
        // 머리를 아래로 끌면 닫힘
        var downY = 0f
        head.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> { s.translationY = (e.rawY - downY).coerceAtLeast(0f); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (s.translationY > dp(64)) closeSheet() else s.animate().translationY(0f).setDuration(150).start(); true
                }
                else -> true
            }
        }
        s.addView(head)
        s.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
        val body = FrameLayout(a)
        s.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        sheetBody = body
        val h = (root.height - dp(36)).coerceAtLeast(dp(300))
        // 팝업처럼: 뒤는 어둡게(누르면 닫힘), 창은 어디서든 맨 위에서 아래로 끌면 닫힘
        val dim = View(a).apply { setBackgroundColor(0x99000000.toInt()); alpha = 0f; setOnClickListener { closeSheet() } }
        root.addView(dim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        dim.animate().alpha(1f).setDuration(200).start()
        val fr = BtSheet.SwipeDownFrame(a) { closeSheet() }
        fr.addView(s, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(fr, FrameLayout.LayoutParams(MATCH_PARENT, h, Gravity.BOTTOM))
        sheetDim = dim; sheetFrame = fr
        s.translationY = h.toFloat()
        s.animate().translationY(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        sheet = s
    }

    fun closeSheet(): Boolean {
        val s = sheet ?: return false
        sheet = null; sheetBody = null; lyricScroll = null; lyricViews = emptyList(); lyricRows = emptyList(); lyricTrViews = emptyList(); lyricChip = null
        if (!inPanelQueue) queueList = null
        main.post { fillLyricsCard() }
        val fr = sheetFrame; val dim = sheetDim
        sheetFrame = null; sheetDim = null
        dim?.animate()?.alpha(0f)?.setDuration(180)?.withEndAction { root.removeView(dim) }?.start()
        s.animate().translationY(s.height.toFloat()).setDuration(180).withEndAction { root.removeView(fr ?: s) }.start()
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
        val body = sheetBody ?: wideBody ?: return
        if (sheetBody == null) androidx.preference.PreferenceManager.getDefaultSharedPreferences(a).edit().putInt("bt_wide_full_tab", i).apply()
        body.removeAllViews()
        if (!inPanelQueue) queueList = null
        lyricScroll = null; lyricViews = emptyList(); lyricRows = emptyList(); lyricTrViews = emptyList(); lyricChip = null; lastLyricIdx = -1
        when (i) {
            // 오른쪽 칸은 재생목록이 아래에 늘 있으니 창에는 가사만
            0 -> if (inPanelQueue) { closeSheet(); refreshQueue() } else body.addView(queueView())
            1 -> body.addView(lyricsView(full = true))
            else -> body.addView(relatedView())
        }
    }

    // 재생목록 탭: 머리(이름 · 수정) · 목록 · 아래(셔플 · 반복 · 타이머 / 수정 중엔 위로 이동 · 삭제)
    private var editMode = false
    private val picked = LinkedHashSet<PlayQueueItem>()
    private var qShuffle: TextView? = null
    private var qRepeat: TextView? = null
    private var qTimer: TextView? = null
    /** 오른쪽 칸: 믹스·셔플·반복·타이머 줄이 보이는지 (목록을 올리면 숨고 살짝 내리면 나옴 — 홈의 분류 칸처럼) */
    private var queueBarShown = true
    private var queueBarAnim: android.animation.ValueAnimator? = null

    private fun showQueueBar(bar: View, show: Boolean, animate: Boolean = true) {
        if (queueBarShown == show && queueBarAnim == null && (bar.visibility == View.VISIBLE) == show) return
        queueBarShown = show
        queueBarAnim?.cancel()
        val lp = bar.layoutParams ?: return
        val w = (bar.parent as? View)?.width ?: 0
        bar.measure(
            if (w > 0) View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY) else View.MeasureSpec.UNSPECIFIED,
            View.MeasureSpec.UNSPECIFIED
        )
        val full = bar.measuredHeight
        val from = if (bar.visibility == View.VISIBLE) (if (bar.height > 0) bar.height else full) else 0
        val to = if (show) full else 0
        if (!animate || full <= 0) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            bar.alpha = 1f
            bar.visibility = if (show) View.VISIBLE else View.GONE
            bar.layoutParams = lp
            return
        }
        bar.visibility = View.VISIBLE
        queueBarAnim = android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = 220
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                lp.height = it.animatedValue as Int
                bar.alpha = if (full > 0) lp.height / full.toFloat() else 1f
                bar.layoutParams = lp
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                var cancelled = false
                override fun onAnimationCancel(an: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(an: android.animation.Animator) {
                    if (cancelled) return
                    queueBarAnim = null
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    bar.alpha = 1f
                    bar.visibility = if (show) View.VISIBLE else View.GONE
                    bar.layoutParams = lp
                }
            })
            start()
        }
    }

    private fun box(icon: Int, label: String): TextView = BtUi.text(a, label, 13f, bold = true).apply {
        gravity = Gravity.CENTER
        setTextColor(white)
        background = BtUi.rounded(0x1FFFFFFF, dp(12).toFloat())
        setPadding(0, dp(10), 0, dp(10))
        compoundDrawablePadding = dp(4)
        setCompoundDrawablesWithIntrinsicBounds(null,
            androidx.core.content.ContextCompat.getDrawable(a, icon)?.mutate()?.apply { setTint(white) }, null, null)
    }

    private fun tintBox(t: TextView?, on: Boolean) {
        t ?: return
        val col = if (on) BtUi.ACCENT else white
        t.setTextColor(col)
        t.compoundDrawables[1]?.setTint(col)
    }

    private fun paintQueueBar() {
        val p = player() ?: return
        val q = p.playQueue ?: return
        tintBox(qShuffle, q.isShuffled)
        tintBox(qRepeat, p.repeatMode != com.google.android.exoplayer2.Player.REPEAT_MODE_OFF)
        qRepeat?.text = when (p.repeatMode) {
            com.google.android.exoplayer2.Player.REPEAT_MODE_ONE -> "한 곡 반복"
            com.google.android.exoplayer2.Player.REPEAT_MODE_ALL -> "반복"
            else -> "반복"
        }
        qTimer?.text = BtAudio.sleepLabel()
        tintBox(qTimer, BtAudio.sleepActive())
    }

    private fun queueView(): View {
        val q = player()?.playQueue
        val wrap = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        // 머리
        val head = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            if (embedded) setPadding(dp(16), dp(8), dp(8), dp(4)) else setPadding(dp(18), dp(12), dp(14), dp(6))
        }
        val names = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val hTitle = BtUi.text(a, if (editMode) "재생목록 수정" else "재생목록", if (embedded) 16f else 20f, bold = true).apply { setTextColor(white) }
        val from = if (q is org.schabi.newpipe.player.playqueue.MusicPlayQueue) MusicResume.load(a)?.title?.ifEmpty { null }?.let { BtLyrics.cleanMixName(it) } else null
        val hSub = BtUi.text(a, if (editMode) "고른 곡 ${picked.size}개" else "${from ?: "재생목록"} 재생 중", if (embedded) 12f else 13f, lines = 1).apply {
            setTextColor(dim); ellipsize = TextUtils.TruncateAt.END
        }
        names.addView(hTitle); names.addView(hSub)
        head.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        // 재생목록(믹스) 통째로 새 재생목록에 저장
        if (!editMode && (q?.size() ?: 0) > 1) {
            val save = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = BtUi.rounded(0x26FFFFFF, dp(18).toFloat())
                setPadding(dp(10), dp(6), dp(14), dp(6))
                addView(ImageView(a).apply { setImageResource(R.drawable.ic_playlist_add); imageTintList = ColorStateList.valueOf(white) },
                    LinearLayout.LayoutParams(dp(22), dp(22)))
                addView(BtUi.text(a, "저장", 14f, bold = true).apply { setTextColor(white); setPadding(dp(6), 0, 0, 0) })
            }
            BtUi.clickable(save) { BtSaveQueue.show(a, player()?.playQueue, from) }
            head.addView(save)
        }
        // (지우기·수정 버튼은 뺌 — 곡은 옆으로 밀어 빼기·다음에 재생, 길게 눌러 끌어 순서 바꾸기로 충분)
        var barRef: View? = null
        wrap.addView(head)

        val rv = RecyclerView(a)
        rv.layoutManager = LinearLayoutManager(a)
        // 보이는 곡·손가락 대는 곡을 미리 받아 둠 → 멀리 있는 곡을 눌러도 바로
        BtMusicPrefetch.watch(rv) { i -> q?.getItem(i)?.url?.let { org.schabi.newpipe.ytaccount.YtApi.videoIdFromUrl(it) } }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = q?.size() ?: 0
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    if (embedded) setPadding(dp(12), dp(5), dp(6), dp(5)) else setPadding(dp(16), dp(8), dp(12), dp(8))
                    layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                }
                row.addView(ImageView(a).apply { id = android.R.id.checkbox; setPadding(0, dp(4), dp(12), dp(4)) },
                    LinearLayout.LayoutParams(dp(40), dp(32)))
                val img = ImageView(a).apply { id = android.R.id.icon; scaleType = ImageView.ScaleType.CENTER_CROP; background = BtUi.rounded(0x33FFFFFF, dp(6).toFloat()); clipToOutline = true }
                // 그림 위에 '재생 중' 막대 (지금 곡만)
                val imgBox = FrameLayout(a)
                imgBox.addView(img, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                imgBox.addView(View(a).apply { id = android.R.id.background; setBackgroundColor(0x88000000.toInt()) },
                    FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                imgBox.addView(BtEqualizer(a).apply { id = android.R.id.progress },
                    FrameLayout.LayoutParams(dp(20), dp(18), Gravity.CENTER))
                val sz = if (embedded) 46 else 54
                row.addView(imgBox, LinearLayout.LayoutParams(dp(sz), dp(sz)))
                val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
                col.addView(BtUi.text(a, "", if (embedded) 14f else 15f, bold = true, lines = if (embedded) 1 else 2).apply { id = android.R.id.text1; setTextColor(white); ellipsize = TextUtils.TruncateAt.END })
                col.addView(BtUi.text(a, "", 13f, lines = 1).apply { id = android.R.id.text2; setTextColor(dim); ellipsize = TextUtils.TruncateAt.END })
                row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                // 오른쪽: 지금 곡이면 재생/일시정지, 아니면 ≡ (잡고 끌어서 순서 바꾸기)
                row.addView(ImageView(a).apply {
                    id = android.R.id.icon2
                    setPadding(dp(12), dp(12), dp(4), dp(12))
                }, LinearLayout.LayoutParams(dp(48), dp(52)))
                return object : RecyclerView.ViewHolder(row) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
                val qq = q ?: return
                val it = qq.getItem(position) ?: return
                val isCur = position == qq.index
                val t1 = h.itemView.findViewById<TextView>(android.R.id.text1).apply {
                    text = shownTitle(it); setTextColor(if (isCur) BtUi.ACCENT else white); tag = it.url
                }
                val t2 = h.itemView.findViewById<TextView>(android.R.id.text2)
                val sub = { BtTitles.channelName(it.url, it.uploader).orEmpty() + if (it.duration > 0) " · " + Localization.getDurationString(it.duration) else "" }
                t2.text = sub()
                // 아직 모르는 영어 음원 제목이면 유튜브 뮤직 이름을 받아 이 줄만 다시
                BtTitles.want(it.url, it.title) { if (t1.tag == it.url) { t1.text = shownTitle(it); t2.text = sub() } }
                CoilHelper.loadThumbnail(h.itemView.findViewById(android.R.id.icon), it.thumbnails)
                h.itemView.setBackgroundColor(if (isCur) 0x22FFFFFF else 0)
                val box = h.itemView.findViewById<ImageView>(android.R.id.checkbox)
                box.visibility = if (editMode && !isCur) View.VISIBLE else if (editMode) View.INVISIBLE else View.GONE
                val on = picked.contains(it)
                box.setImageResource(if (on) R.drawable.ic_bt_check_circle else R.drawable.ic_bt_circle_outline)
                box.imageTintList = ColorStateList.valueOf(if (on) BtUi.ACCENT else dim)
                val right = h.itemView.findViewById<ImageView>(android.R.id.icon2)
                h.itemView.findViewById<View>(android.R.id.background).visibility = if (isCur) View.VISIBLE else View.GONE
                h.itemView.findViewById<BtEqualizer>(android.R.id.progress).apply {
                    visibility = if (isCur) View.VISIBLE else View.GONE
                    playing = isCur && player()?.isPlaying == true
                }
                if (isCur && !editMode) {
                    // 지금 곡: 오른쪽은 비움 (누르면 재생/일시정지는 막대 그림으로 표시)
                    right.setImageDrawable(null); right.background = null
                    right.setOnTouchListener(null); right.setOnClickListener(null)
                } else {
                    right.setImageResource(R.drawable.ic_drag_handle)
                    right.imageTintList = ColorStateList.valueOf(dim)
                    right.background = null
                    right.setPadding(dp(12), dp(12), dp(4), dp(12))
                    right.setOnClickListener(null)
                    right.setOnTouchListener { _, e ->
                        if (e.actionMasked == MotionEvent.ACTION_DOWN) touchHelper?.startDrag(h)
                        false
                    }
                }
                // 옆으로 밀다 만 손짓(빼기에 못 미치게 짧게 밀었거나 지금 곡을 밀었을 때)이 '누름'으로 처리돼
                // 그 곡으로 넘어가거나 멈추던 문제 → 손가락이 움직였으면 누른 것으로 치지 않음
                var downX = 0f; var downY = 0f; var moved = false
                val rowSlop = android.view.ViewConfiguration.get(a).scaledTouchSlop
                h.itemView.setOnTouchListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; moved = false }
                        MotionEvent.ACTION_MOVE -> if (abs(e.rawX - downX) > rowSlop || abs(e.rawY - downY) > rowSlop) moved = true
                    }
                    false
                }
                h.itemView.setOnClickListener {
                    val p = h.bindingAdapterPosition
                    if (p < 0) return@setOnClickListener
                    if (moved) { moved = false; return@setOnClickListener }
                    if (editMode) {
                        if (p == qq.index) return@setOnClickListener
                        val item = qq.getItem(p) ?: return@setOnClickListener
                        if (!picked.remove(item)) picked.add(item)
                        hSub.text = "고른 곡 ${picked.size}개"
                        notifyItemChanged(p)
                    } else if (p == qq.index) {
                        player()?.playPause(); main.postDelayed({ notifyItemChanged(p) }, 250)
                    } else BtAudio.fadeThen { qq.setIndex(p) }
                }
            }
        }
        // 끌어서 순서 바꾸기 · 왼쪽으로 밀어서 빼기 (지금 곡은 못 뺌)
        val helper = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN,
            androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT) {
            override fun isLongPressDragEnabled() = true
            // 밀 때 뒤에 색 칸: 오른쪽으로 = 초록 '다음에 재생', 왼쪽으로 = 빨강 '빼기' (스포티파이처럼)
            override fun onChildDraw(cv: android.graphics.Canvas, r: RecyclerView, vh: RecyclerView.ViewHolder, dX: Float, dY: Float, state: Int, active: Boolean) {
                if (state == androidx.recyclerview.widget.ItemTouchHelper.ACTION_STATE_SWIPE && dX != 0f) {
                    val v = vh.itemView
                    val paint = android.graphics.Paint().apply { color = if (dX > 0) 0xFF1DB954.toInt() else 0xFFE53945.toInt() }
                    if (dX > 0) cv.drawRect(v.left.toFloat(), v.top.toFloat(), v.left + dX, v.bottom.toFloat(), paint)
                    else cv.drawRect(v.right + dX, v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat(), paint)
                    val ic = androidx.core.content.ContextCompat.getDrawable(a, if (dX > 0) R.drawable.ic_bt_queue_next else R.drawable.ic_delete)?.mutate()
                    if (ic != null) {
                        // 아이콘은 드러난 색 칸 안에만 (예전엔 밀기 전부터 줄 위에 겹쳐 보였음)
                        val sz = dp(28); val cy = (v.top + v.bottom) / 2
                        val x = if (dX > 0) v.left + dp(24) else v.right - dp(24) - sz
                        cv.save()
                        if (dX > 0) cv.clipRect(v.left.toFloat(), v.top.toFloat(), v.left + dX, v.bottom.toFloat())
                        else cv.clipRect(v.right + dX, v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat())
                        ic.setTint(Color.WHITE); ic.setBounds(x, cy - sz / 2, x + sz, cy + sz / 2)
                        ic.alpha = ((kotlin.math.abs(dX) - dp(16)) / dp(48).toFloat() * 255).toInt().coerceIn(0, 255)
                        ic.draw(cv)
                        cv.restore()
                    }
                }
                super.onChildDraw(cv, r, vh, dX, dY, state, active)
            }
            override fun onMove(r: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val qq = q ?: return false
                val from = vh.bindingAdapterPosition; val to = t.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                qq.move(from, to)
                r.adapter?.notifyItemMoved(from, to)
                return true
            }
            override fun getSwipeDirs(r: RecyclerView, vh: RecyclerView.ViewHolder): Int =
                if (editMode || vh.bindingAdapterPosition == q?.index) 0 else super.getSwipeDirs(r, vh)
            // 실수로 빠지지 않게: 폭의 절반 이상 밀어야 하고, 빠르게 튕긴 것만으로는 안 빠짐
            override fun getSwipeThreshold(vh: RecyclerView.ViewHolder) = 0.5f
            override fun getSwipeEscapeVelocity(defaultValue: Float) = defaultValue * 12f
            override fun getSwipeVelocityThreshold(defaultValue: Float) = defaultValue * 0.3f
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {
                val qq = q ?: return
                val pos = vh.bindingAdapterPosition
                if (pos < 0 || pos == qq.index) { rv.adapter?.notifyDataSetChanged(); return }
                if (dir == androidx.recyclerview.widget.ItemTouchHelper.RIGHT) {
                    // 다음에 재생: 지금 곡 바로 뒤로
                    val to = if (pos < qq.index) qq.index else qq.index + 1
                    if (pos != to) qq.move(pos, to)
                    Toast.makeText(a, "다음에 재생할게요", Toast.LENGTH_SHORT).show()
                    rv.post { rv.adapter?.notifyDataSetChanged() }
                    queueEdited()
                    return
                }
                val removed = qq.getItem(pos)
                qq.remove(pos)
                queueEdited()
                // 여러 개 빼도 빈 칸이 남지 않게 목록 전체를 다시 그림
                rv.post { rv.adapter?.notifyDataSetChanged() }
                // 실수로 밀었을 때 바로 되돌리기 (원래 자리로)
                if (removed != null) BtUi.undoBar(a, "목록에서 뺐어요") {
                    val cur = q ?: return@undoBar
                    cur.append(listOf(removed))
                    val last = cur.size() - 1
                    if (pos < last) cur.move(last, pos)
                    rv.post { rv.adapter?.notifyDataSetChanged() }
                    queueEdited()
                }
            }
            override fun clearView(r: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(r, vh); r.post { r.adapter?.notifyDataSetChanged() }
                queueEdited()
            }
        })
        helper.attachToRecyclerView(rv)
        touchHelper = helper
        q?.let { (rv.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(it.index, 0) }
        if (inPanelQueue) {
            // 오른쪽 칸: 재생목록을 손으로 내리면 큰 그림을 접어 목록을 넓게, 맨 위로 올리면 다시 펼침
            // 믹스·셔플·반복·타이머 줄: 목록을 올리면(손가락 위로) 숨고, 살짝 내리면(손가락 아래로) 다시 나옴
            var acc = 0
            rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) {
                    if (r.scrollState == RecyclerView.SCROLL_STATE_DRAGGING && dy > dp(4)) animateArt(0f)
                    if (dy == 0 || r.scrollState == RecyclerView.SCROLL_STATE_IDLE) return
                    acc = if ((acc > 0) == (dy > 0)) acc + dy else dy
                    val bar = barRef ?: return
                    if (acc > dp(16)) showQueueBar(bar, false)
                    else if (acc < -dp(8)) showQueueBar(bar, true)
                }
                override fun onScrollStateChanged(r: RecyclerView, st: Int) {
                    if (st == RecyclerView.SCROLL_STATE_IDLE && !r.canScrollVertically(-1)) {
                        animateArt(1f)
                        barRef?.let { showQueueBar(it, true) }
                    }
                }
            })
        }
        queueList = rv
        wrap.addView(rv, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // 아래 줄
        val bar = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(12)) }
        qShuffle = null; qRepeat = null; qTimer = null
        if (editMode) {
            fun pill(label: String, go: () -> Unit) = BtUi.text(a, label, 14f, bold = true).apply {
                setTextColor(white); gravity = Gravity.CENTER
                background = BtUi.rounded(0x26FFFFFF, dp(22).toFloat()); setPadding(dp(18), dp(11), dp(18), dp(11))
                BtUi.clickable(this) { go() }
            }
            bar.addView(pill("✕") { editMode = false; picked.clear(); refreshQueue() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
            bar.addView(pill("위로 이동") {
                val qq = q ?: return@pill
                if (picked.isEmpty()) { Toast.makeText(a, "옮길 곡을 골라 주세요", Toast.LENGTH_SHORT).show(); return@pill }
                // 고른 곡을 지금 곡 바로 다음으로 (고른 순서가 아니라 목록 순서대로)
                var k = 0
                picked.filter { qq.indexOf(it) >= 0 }.sortedBy { qq.indexOf(it) }.forEach { item ->
                    val from = qq.indexOf(item); val cur = qq.index
                    val to = if (from < cur) cur + k else cur + 1 + k
                    if (from != to && from >= 0) qq.move(from, to)
                    k++
                }
                Toast.makeText(a, "${picked.size}곡을 다음 순서로 옮겼어요", Toast.LENGTH_SHORT).show()
                queueEdited()
                picked.clear(); editMode = false; refreshQueue()
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
            bar.addView(pill("삭제") {
                val qq = q ?: return@pill
                if (picked.isEmpty()) { Toast.makeText(a, "뺄 곡을 골라 주세요", Toast.LENGTH_SHORT).show(); return@pill }
                val n = picked.size
                picked.forEach { item -> val i = qq.indexOf(item); if (i >= 0 && i != qq.index) qq.remove(i) }
                Toast.makeText(a, "${n}곡을 뺐어요", Toast.LENGTH_SHORT).show()
                queueEdited()
                picked.clear(); editMode = false; refreshQueue()
            })
        } else {
            val mx = box(R.drawable.ic_radio, "믹스")
            BtUi.clickable(mx) { closeSheet(); startMix() }
            val sh = box(R.drawable.ic_shuffle, "셔플")
            val rp = box(R.drawable.ic_repeat, "반복")
            val tm = box(R.drawable.ic_bt_timer, "타이머")
            BtUi.clickable(sh) {
                player()?.toggleShuffleModeEnabled()
                main.postDelayed({ shownKey = null; tick(); refreshQueue() }, 200)
            }
            BtUi.clickable(rp) { player()?.cycleNextRepeatMode(); main.postDelayed({ paintQueueBar() }, 100) }
            BtUi.clickable(tm) { BtAudio.showSleepSheet(a) { paintQueueBar() } }
            listOf(mx, sh, rp, tm).forEachIndexed { i, b ->
                bar.addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i < 3) marginEnd = dp(8) })
            }
            qShuffle = sh; qRepeat = rp; qTimer = tm
            paintQueueBar()
        }
        if (inPanelQueue && !editMode) {
            // 오른쪽 칸: 홈의 분류 칸처럼 목록 위에 두고, 목록을 올리면 숨김
            barRef = bar
            bar.setPadding(dp(10), dp(2), dp(10), dp(8))
            wrap.addView(bar, 1)
            showQueueBar(bar, queueBarShown, animate = false)
        } else {
            wrap.addView(bar)
        }
        return wrap
    }

    // ---- 가사 번역 · 손으로 스크롤할 때 ----
    /** 가사 줄(원문 + 번역)을 담은 칸들 — 스크롤 위치 계산용 */
    private var lyricRows: List<View> = emptyList()
    private var lyricTrViews: List<TextView> = emptyList()
    /** 번역 결과: 어떤 곡·언어인지("영상id|언어") 와 줄별 번역 */
    private var lyricTrFor: String? = null
    private var lyricTr: List<String>? = null
    private var lyricTrBusy: String? = null
    /** 지금 부르는 줄을 따라가는지 (손으로 다른 곳을 보고 있으면 끌고 오지 않음) */
    private var lyricFollow = true
    private var lyricTouchAt = 0L
    private var lyricJump: View? = null
    private var lyricChip: TextView? = null
    private val prefs by lazy { androidx.preference.PreferenceManager.getDefaultSharedPreferences(a) }
    private val trLangs = listOf(
        null to "꺼짐", "ko" to "한국어", "en" to "영어", "ja" to "일본어", "zh" to "중국어",
        "es" to "스페인어", "id" to "인도네시아어", "vi" to "베트남어", "th" to "태국어"
    )
    private fun trLang(): String? = prefs.getString("bt_lyric_tr", null)
    private fun trName(l: String?) = trLangs.firstOrNull { it.first == l }?.second ?: "번역"

    /** 가사 번역 언어 고르기 (꺼짐 · 한국어 · 영어 …) */
    private fun chooseTrLang() {
        val now = trLang()
        BtSheet.show(a, "가사 번역") { body, d ->
            trLangs.forEach { (code, name) ->
                body.addView(BtSheet.row(a, null, name, null, checked = code == now) {
                    d.dismiss()
                    prefs.edit().putString("bt_lyric_tr", code).apply()
                    paintTrChip()
                    applyLyricTr()
                    if (code != null) requestLyricTr(manual = true)
                })
            }
        }
    }

    private fun paintTrChip(busy: String? = null) {
        val c = lyricChip ?: return
        val l = trLang()
        c.text = busy ?: if (l == null) "번역" else trName(l)
        val on = l != null && busy == null
        c.setTextColor(if (on) Color.BLACK else white)
        c.compoundDrawablesRelative[0]?.mutate()?.setTint(if (on) Color.BLACK else white)
        c.background = BtUi.rounded(if (on) white else 0x59000000, dp(22).toFloat())
    }

    /** 번역을 가사 줄 아래에 (없거나 꺼져 있으면 숨김) */
    private fun applyLyricTr() {
        val l = trLang()
        val tr = if (l != null && lyricTrFor == "$lyricFor|$l") lyricTr else null
        val lines = lyric?.lines
        lyricTrViews.forEachIndexed { i, tv ->
            val t = tr?.getOrNull(i)?.trim().orEmpty()
            val show = t.isNotEmpty() && t != lines?.getOrNull(i)?.text?.trim()
            tv.text = if (show) t else ""
            tv.visibility = if (show) View.VISIBLE else View.GONE
        }
        lastLyricIdx = -2
    }

    private fun requestLyricTr(manual: Boolean = false) {
        val lang = trLang() ?: return
        val vid = lyricFor ?: return
        val l = lyric ?: return
        val key = "$vid|$lang"
        if (lyricTrFor == key && lyricTr != null) { applyLyricTr(); return }
        if (lyricTrBusy == key) return
        lyricTrBusy = key
        paintTrChip("번역 중…")
        BtTranslate.translateLines(a, l.lines.map { it.text }, lang, onModel = { paintTrChip("번역 준비 중…") }) { r ->
            if (lyricTrBusy == key) lyricTrBusy = null
            if (lyricFor != vid || trLang() != lang) { paintTrChip(); return@translateLines }
            r.onSuccess { out ->
                lyricTrFor = key; lyricTr = out ?: emptyList()
                paintTrChip()
                applyLyricTr()
                if (out == null && manual) Toast.makeText(a, "가사가 이미 ${trName(lang)}예요", Toast.LENGTH_SHORT).show()
            }.onFailure {
                paintTrChip()
                Toast.makeText(a, "번역하지 못했어요. 인터넷을 확인해 주세요", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 지금 부르는 줄로 다시 (따라가기 켜기) */
    private fun followLyricsAgain() {
        lyricFollow = true
        lyricJump?.visibility = View.GONE
        lastLyricIdx = -2
        player()?.exoPlayer?.currentPosition?.let { highlightLyric(it) }
    }

    private fun lyricsView(full: Boolean = false): View {
        val host = FrameLayout(a)
        val sv = ScrollView(a).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(120)) }
        sv.addView(col)
        host.addView(sv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        lyricScroll = sv
        lyricFollow = true
        lyricRows = emptyList(); lyricTrViews = emptyList()
        // '지금 부분으로' — 손으로 다른 곳을 보고 있을 때만 보임
        val jump = BtUi.text(a, "지금 부분으로", 13f, bold = true).apply {
            setTextColor(Color.BLACK); background = BtUi.rounded(white, dp(18).toFloat())
            setPadding(dp(14), dp(8), dp(14), dp(8)); visibility = View.GONE; elevation = dp(4).toFloat()
            BtUi.clickable(this) { followLyricsAgain() }
        }
        host.addView(jump, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
            Gravity.BOTTOM or (if (full) Gravity.END else Gravity.CENTER_HORIZONTAL)).apply { setMargins(dp(16), 0, dp(16), dp(16)) })
        lyricJump = jump
        // 손으로 스크롤하면 그때부터는 억지로 끌고 오지 않음
        sv.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    lyricTouchAt = System.currentTimeMillis()
                    if (lyricFollow && lyric?.synced == true) { lyricFollow = false; jump.visibility = View.VISIBLE }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lyricTouchAt = System.currentTimeMillis()
            }
            false
        }
        // 가사 번역 (전체 가사 화면): 왼쪽 아래 '번역' → 언어 고르기
        lyricChip = null
        if (full) {
            val chip = BtUi.text(a, "번역", 14f, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_bt_translate, 0, 0, 0)
                compoundDrawablePadding = dp(8)
                setPadding(dp(14), dp(9), dp(16), dp(9)); elevation = dp(4).toFloat()
                visibility = View.GONE
                BtUi.clickable(this) { chooseTrLang() }
            }
            host.addView(chip, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
                .apply { setMargins(dp(16), 0, dp(16), dp(16)) })
            lyricChip = chip
            paintTrChip()
        }
        val it = current() ?: return host
        val vid = videoId() ?: return host
        fun render(l: BtLyrics.Lyrics?) {
            col.removeAllViews()
            if (l == null) {
                lyricChip?.visibility = View.GONE
                col.addView(BtUi.text(a, "이 곡의 가사를 찾지 못했어요", 16f).apply { setTextColor(dim); setPadding(0, dp(30), 0, 0) })
                col.addView(BtUi.text(a, "다시 찾기", 14f, bold = true).apply {
                    setTextColor(white); background = BtUi.rounded(0x33FFFFFF, dp(18).toFloat())
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    BtUi.clickable(this) {
                        BtLyrics.forget(vid); lyricFor = null; lyric = null
                        (host.parent as? ViewGroup)?.let { parent ->
                            val i = parent.indexOfChild(host); val lp = host.layoutParams
                            parent.removeView(host); parent.addView(lyricsView(full), i, lp)
                        }
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(14) })
                return
            }
            lyricChip?.visibility = View.VISIBLE
            lyric = l
            val rows = ArrayList<View>(); val mains = ArrayList<TextView>(); val trs = ArrayList<TextView>()
            l.lines.forEach { line ->
                val row = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(if (l.synced) 10 else 4), if (l.synced) dp(18) else 0, dp(if (l.synced) 10 else 4))
                }
                val tv = BtUi.text(a, line.text.ifBlank { " " }, if (l.synced) 22f else 18f).apply {
                    // 오른쪽 여백: 지금 줄이 살짝 커질 때(1.04배) 끝 글자가 잘리지 않게
                    setTextColor(if (l.synced) LYRIC_NEXT else 0xDDFFFFFF.toInt())
                    pivotX = 0f
                }
                val tr = BtUi.text(a, "", if (l.synced) 15f else 14f).apply {
                    setTextColor(if (l.synced) LYRIC_NEXT else 0xAAFFFFFF.toInt()); visibility = View.GONE
                    setPadding(0, dp(2), 0, 0); pivotX = 0f
                }
                row.addView(tv); row.addView(tr)
                // 줄을 누르면 그 부분으로 (스포티파이처럼), 멈춰 있었으면 바로 재생
                if (l.synced && line.ms >= 0) BtUi.clickable(row) {
                    player()?.let { p ->
                        p.seekTo(line.ms)
                        if (!p.isPlaying) p.play()
                    }
                    lyricFollow = true; jump.visibility = View.GONE
                    lastLyricIdx = -2
                    highlightLyric(line.ms)
                    BtUi.haptic(row)
                }
                rows += row; mains += tv; trs += tr
                col.addView(row)
            }
            lyricRows = rows; lyricViews = mains; lyricTrViews = trs
            col.addView(BtUi.text(a, "가사 출처: ${l.source}", 12f).apply { setTextColor(0x66FFFFFF); setPadding(0, dp(24), 0, 0) })
            applyLyricTr()
            if (trLang() != null) requestLyricTr()
        }
        if (lyricFor == vid && lyric != null) { render(lyric); return host }
        col.addView(BtUi.text(a, "가사 찾는 중…", 16f).apply { setTextColor(dim); setPadding(0, dp(30), 0, 0) })
        val app = a.applicationContext
        val durS = (player()?.exoPlayer?.duration ?: 0L).let { if (it > 0) it / 1000 else it.coerceAtLeast(0) }.takeIf { it > 0 } ?: it.duration
        // 목록의 제목이 번역된 제목(영어 등)일 수 있어 실제 영상 제목도 함께 (일본 노래에 영어 가사가 붙던 것)
        val realTitle = player()?.currentStreamInfo?.orElse(null)?.takeIf { YtApi.videoIdFromUrl(it.url) == vid }?.name
        Thread {
            var shownEarly: BtLyrics.Lyrics? = null
            val l = BtLyrics.get(app, vid, it.title, it.uploader, durS, realTitle) { e ->
                // 먼저 찾은 가사부터 띄움 (자막으로 시간 맞추기는 뒤에서 계속)
                main.post {
                    if (videoId() != vid || lyricScroll !== sv || lyricFor == vid) return@post
                    shownEarly = e; lyric = e; lastLyricIdx = -1
                    render(e)
                }
            }
            main.post {
                if (videoId() != vid || lyricScroll !== sv) return@post
                // 먼저 띄운 것과 같으면 다시 그리지 않음 (보던 자리·번역이 흔들리지 않게)
                val same = shownEarly != null && l != null && shownEarly!!.lines.map { x -> x.text } == l.lines.map { x -> x.text }
                lyricFor = vid; lyric = l ?: shownEarly; lastLyricIdx = -1
                if (!same && !(l == null && shownEarly != null)) render(l)
            }
        }.start()
        return host
    }

    /** 시간 붙은 가사: 지금 부르는 줄을 밝게 + 가운데로 (손으로 다른 곳을 보고 있으면 가운데로 끌고 오지 않음) */
    private fun highlightLyric(posMs: Long) {
        val l = lyric ?: return
        if (!l.synced || lyricViews.isEmpty() || lyricFor != videoId()) return
        var idx = -1
        for ((i, line) in l.lines.withIndex()) { if (line.ms <= posMs + 300) idx = i else break }
        if (idx == lastLyricIdx) return
        lastLyricIdx = idx
        // 스포티파이처럼: 지금 줄 = 굵게·하양·살짝 크게, 지난 줄 = 하양(옅게), 다음 줄 = 흐리게
        lyricViews.forEachIndexed { i, tv ->
            val cur = i == idx
            val color = if (cur) white else if (i < idx) LYRIC_PAST else LYRIC_NEXT
            tv.setTextColor(color)
            tv.setTypeface(android.graphics.Typeface.create(tv.typeface, if (cur) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL))
            lyricTrViews.getOrNull(i)?.setTextColor(color)
            val sc = if (cur) 1.04f else 1f
            if (tv.scaleX != sc) tv.animate().scaleX(sc).scaleY(sc).setDuration(180).start()
        }
        val row = lyricRows.getOrNull(idx) ?: return
        val sv = lyricScroll ?: return
        if (!lyricFollow) {
            // 손을 뗀 지 조금 지났고 지금 줄이 화면에 보이면(돌아와서 보는 중) 다시 따라감
            val visible = row.top >= sv.scrollY && row.bottom <= sv.scrollY + sv.height
            if (!visible || System.currentTimeMillis() - lyricTouchAt < 1500) return
            lyricFollow = true; lyricJump?.visibility = View.GONE
        }
        sv.smoothScrollTo(0, (row.top - sv.height / 3).coerceAtLeast(0))
    }

    private fun relatedView(card: Boolean = false): View {
        val sv: FrameLayout = if (card) FrameLayout(a) else ScrollView(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(60)) }
        sv.addView(col)
        val vid = videoId() ?: return sv
        col.addView(BtUi.text(a, "불러오는 중…", 15f).apply { setTextColor(dim); setPadding(dp(20), dp(20), dp(20), 0) })
        val ui = YtmUi({ a }, { running }) { }
        val app = a.applicationContext
        Thread {
            val r = runCatching { YtMusic.related(app, vid) }.let { r ->
                // 유튜브 뮤직이 모르는 영상(직캠·커버 등)은 관련 항목이 비어 있음 → 유튜브의 관련 영상으로
                if (r.getOrNull().isNullOrEmpty()) runCatching { youtubeRelated(vid) }.takeIf { it.getOrNull().orEmpty().isNotEmpty() } ?: r else r
            }
            main.post {
                if (!running || videoId() != vid) return@post
                col.removeAllViews()
                val secs = r.getOrNull().orEmpty()
                if (secs.isEmpty()) col.addView(BtUi.text(a, "관련 항목이 없어요", 15f).apply { setTextColor(dim); setPadding(dp(20), dp(20), dp(20), 0) })
                secs.forEach { s -> runCatching { col.addView(ui.shelf(s).also { v -> recolor(v) }) } }
            }
        }.start()
        return sv
    }

    private fun youtubeRelated(videoId: String): List<YtMusic.Section> {
        val info = org.schabi.newpipe.util.ExtractorHelper.getStreamInfo(
            YtAccount.youtubeServiceId, "https://www.youtube.com/watch?v=$videoId", false
        ).blockingGet()
        val items = info.relatedItems.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>()
            .filter { !it.isShortFormContent }
            .mapNotNull { s ->
                val id = YtApi.videoIdFromUrl(s.url) ?: return@mapNotNull null
                YtMusic.Item(s.name, s.uploaderName.orEmpty(), s.thumbnails.lastOrNull()?.url, id, null, null, YtMusic.Kind.VIDEO)
            }
            .take(20)
        return if (items.isEmpty()) emptyList() else listOf(YtMusic.Section("관련 영상", items))
    }

    /** 칸 글씨를 어두운 배경에 맞게 흰색으로 */
    private fun recolor(v: View) {
        if (v is TextView && v.currentTextColor != Color.BLACK) v.setTextColor(if (v.alpha < 1f) dim else white)
        if (v is ViewGroup) for (i in 0 until v.childCount) recolor(v.getChildAt(i))
    }

    // ---------------- 열기 · 닫기 ----------------

    /** 아이폰처럼 처음엔 빠르게, 끝은 부드럽게 멈춤 */
    private val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)

    /** 아래 작은 플레이어 윗변 (화면 기준). 작은 플레이어가 없으면 화면 아래 */
    private fun barTop(content: ViewGroup): Float {
        val h = a.findViewById<View>(R.id.fragment_player_holder)
        if (h != null && h.visibility == View.VISIBLE) {
            val l = IntArray(2); val c = IntArray(2)
            h.getLocationInWindow(l); content.getLocationInWindow(c)
            val y = (l[1] - c[1]).toFloat()
            if (y > 0 && y < content.height) return y
        }
        return content.height.toFloat().coerceAtLeast(dp(600).toFloat())
    }

    /** 끌어올리기 시작한 자리 (작은 플레이어 윗변) */
    private var dragBase = 0f

    /** 작은 플레이어에서 위로 끄는 중: 화면 윗변이 손가락을 따라옴 */
    fun dragBy(dy: Float) {
        root.animate().cancel()
        root.translationY = (dragBase + dy).coerceIn(0f, dragBase)
    }

    /** 손을 뗌: 휙 올렸거나 30% 넘게 올렸으면 끝까지 열고, 아니면 작은 플레이어로 돌아감 */
    fun dragEnd(vy: Float) {
        val y = root.translationY
        val open = vy < -dp(600) || (vy < dp(600) && y < dragBase * 0.7f)
        if (open) {
            val d = (260 * (y / dragBase.coerceAtLeast(1f))).toLong().coerceIn(140, 300)
            root.animate().translationY(0f).setDuration(d).setInterpolator(ease).start()
        } else {
            root.animate().translationY(dragBase).setDuration(200).setInterpolator(ease).withEndAction { dismissNow() }.start()
        }
    }

    /** 애니메이션 없이 바로 치움 (끌다 만 것) */
    private fun dismissNow() {
        BtLikes.removeListener(likesListener)
        running = false
        main.removeCallbacksAndMessages(null)
        if (cur?.get() === this) cur = null
        restoreStatus()
        (root.parent as? ViewGroup)?.removeView(root)
    }

    /** startFromBar = 작은 플레이어 자리에서 솟아오르듯 (예전엔 화면 맨 아래에서 올라와 작은 플레이어와 따로 놀았음) */
    private fun show(animate: Boolean = true) {
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        // 작은 음악 패널(높이 16dp)보다 위에 그려지게 + 패널은 바로 숨김 (올릴 때 패널이 앞에 겹쳐 깜빡였음)
        root.elevation = dp(24).toFloat()
        MusicMiniBar.hideForOpen()
        // 검색 화면의 키보드가 음악 화면 위에 남지 않게
        runCatching {
            a.currentFocus?.let { f ->
                (a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(f.windowToken, 0)
                f.clearFocus()
            }
        }
        content.addView(root, ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (savedStatus == null) savedStatus = runCatching { a.window.statusBarColor }.getOrNull()
        paintBg(bgColor)
        dragBase = barTop(content)
        root.translationY = dragBase
        if (animate) root.animate().translationY(0f).setDuration(320).setInterpolator(ease).start()
        running = true
        BtLikes.addListener(likesListener)
        loop()
    }

    fun close() {
        // 오른쪽 칸은 닫지 않음 (앨범·채널로 갈 때 등): 열린 창만 닫음
        if (embedded) { closeSheet(); return }
        BtLikes.removeListener(likesListener)
        running = false
        main.removeCallbacksAndMessages(null)
        if (cur?.get() === this) cur = null
        onClosed?.invoke()
        restoreStatus()
        root.animate().translationY(root.height.toFloat()).setDuration(240).setInterpolator(ease).withEndAction {
            (root.parent as? ViewGroup)?.removeView(root)
        }.start()
    }

    companion object {
        private const val BASE_BG = 0xFF0B0E1A.toInt()
        private const val BG_FADE = 700L
        private var cur: WeakReference<MusicNowPlaying>? = null
        private var embeddedCur: WeakReference<MusicNowPlaying>? = null

        /** 태블릿 음악 탭 오른쪽 칸용 (전체 화면과 같은 모양 + 재생목록). 보일 때 start(), 숨을 때 stop() */
        @JvmStatic
        fun embedded(a: FragmentActivity) = MusicNowPlaying(a, embedded = true)

        /** 음악 화면을 닫을 때 (음악 탭의 '이어 듣기/듣는 중' 카드 새로 그리기) */
        @JvmStatic
        var onClosed: (() -> Unit)? = null

        /** 지금 곡으로 믹스 시작 */
        @JvmStatic
        fun mixFromCurrent(a: Activity) {
            val p = PlayerHolder.getInstance().playerOrNull
            val it = p?.playQueue?.item ?: return
            val vid = YtApi.videoIdFromUrl(it.url) ?: return
            // 듣던 곳에서 끊김 없이 이어서
            val at = runCatching { p.exoPlayer?.currentPosition ?: 0L }.getOrDefault(0L)
            BtMix.start(a, vid, it.title, it.uploader, it.thumbnails.lastOrNull()?.url, at)
        }

        /** 오프라인 저장 = 원래 있던 내려받기 창 ('오디오'를 먼저 골라 둠) */
        @JvmStatic
        fun downloadCurrent(a: Activity) {
            val fa = a as? FragmentActivity ?: return
            val info = PlayerHolder.getInstance().playerOrNull?.currentStreamInfo?.orElse(null)
            if (info == null) { Toast.makeText(a, "곡 정보를 불러오는 중이에요. 잠시 뒤 다시 눌러 주세요", Toast.LENGTH_SHORT).show(); return }
            runCatching {
                org.schabi.newpipe.download.DownloadDialog(fa, info).apply { preferAudio = true }.show(fa.supportFragmentManager, "downloadDialog")
            }.onFailure { Toast.makeText(a, "내려받기 창을 열지 못했어요", Toast.LENGTH_SHORT).show() }
        }

        /**
         * 지금 떠 있는 음악 화면. 화면이 다시 만들어져(가로·세로, 창 크기 바뀜 등) 옛 화면에 붙어 있던 창은 정리하고 null.
         * (예전엔 옛 창이 '열려 있음'으로 남아 음악을 틀어도 음악 화면이 안 뜨고 일반 영상처럼 나왔고, 작은 플레이어를 눌러도 안 열렸음)
         */
        private fun live(want: Activity? = null): MusicNowPlaying? {
            val v = cur?.get() ?: return null
            val stale = !v.running || v.a.isFinishing || v.a.isDestroyed || v.root.parent == null || (want != null && v.a !== want)
            if (!stale) return v
            runCatching {
                v.running = false
                v.main.removeCallbacksAndMessages(null)
                BtLikes.removeListener(v.likesListener)
                (v.root.parent as? ViewGroup)?.removeView(v.root)
            }
            if (cur?.get() === v) cur = null
            return null
        }

        @JvmStatic
        fun isOpen() = live() != null

        /** 음악 재생 화면 열기 (이미 열려 있으면 그대로) */
        @JvmStatic
        fun open(a: Activity) {
            val fa = a as? FragmentActivity ?: return
            if (live(a) != null) return
            if (PlayerHolder.getInstance().playerOrNull?.playQueue == null) return
            val v = MusicNowPlaying(fa)
            cur = WeakReference(v)
            v.show()
        }

        /** 작은 플레이어를 위로 끌기 시작 → 음악 화면을 작은 플레이어 자리에 붙여 띄움 (손가락을 따라 올라옴) */
        @JvmStatic
        fun dragStart(a: Activity): MusicNowPlaying? {
            val fa = a as? FragmentActivity ?: return null
            if (live(a) != null) return null
            if (PlayerHolder.getInstance().playerOrNull?.playQueue == null) return null
            val v = MusicNowPlaying(fa)
            cur = WeakReference(v)
            v.show(animate = false)
            return v
        }

        /** 곡을 틀자마자 음악 재생 화면부터 띄움 (일반 영상 화면을 거치지 않게) */
        @JvmStatic
        fun openPending(a: Activity, t: String, who: String?, thumb: String?, id: String) {
            val fa = a as? FragmentActivity ?: return
            live(a)?.let { it.showPending(t, who, thumb, id); return }
            val v = MusicNowPlaying(fa)
            cur = WeakReference(v)
            v.showPending(t, who, thumb, id)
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
            val v = live()
            if (v == null) {
                // 오른쪽 칸에 띄운 가사 창
                val e = embeddedCur?.get() ?: return false
                return e.running && e.closeSheet()
            }
            if (!v.closeSheet()) v.close()
            return true
        }
    }
}
