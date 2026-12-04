package org.schabi.newpipe.backtube

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentManager
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브: 유튜브 뮤직처럼 생긴 화면 하나로
 *  - 아티스트(UC…): 큰 사진 · 이름 · 월간 시청자 · 구독/라디오/재생 · 인기곡 · 앨범 · 싱글 · 동영상 · 재생목록 · 비슷한 아티스트
 *  - 앨범(MPREb…)/재생목록(VL…): 그림 · 제목 · 섞기/재생 · 곡 목록 · 비슷한 것
 *  - 검색: 노래·아티스트·앨범·재생목록
 * (유튜브 뮤직 웹과 같은 공개 요청. 한국에서도 됨)
 */
class YtmPageFragment : BaseFragment() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout
    private val ui by lazy { YtmUi(this) { NowPlayingPanel.collapsePlayerIfWide(requireActivity()) } }
    private val browseId get() = arguments?.getString(ARG_ID)
    private val titleArg get() = arguments?.getString(ARG_TITLE).orEmpty()
    /** 받아 둔 화면 (뒤로 가기로 돌아오면 화면이 새로 만들어지므로 이걸로 다시 그림 — 예전엔 검은 화면) */
    private var pageData: YtMusic.Page? = null
    private var topSongs: List<YtMusic.Item>? = null
    /** 검색 화면: 돌아왔을 때 같은 검색을 다시 보여 주기 */
    private var lastQuery: String? = null
    private var lastFilter: String? = null

    private fun dp(v: Int) = BtUi.dp(requireContext(), v)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val c = requireContext()
        body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(40)) }
        return ScrollView(c).apply {
            isVerticalScrollBarEnabled = false
            addView(BtUi.centered(c, body, maxDp = 1100, wrapHeight = true))
        }
    }

    override fun onViewCreated(rootView: View, savedInstanceState: Bundle?) {
        super.onViewCreated(rootView, savedInstanceState)
        val id = browseId
        if (id == null) showSearch() else load(id)
    }

    override fun onResume() {
        super.onResume()
        setTitle(titleArg.ifEmpty { "음악 검색" })
    }

    private fun loading(): TextView = BtUi.text(requireContext(), "불러오는 중…", 15f, alpha = 0.6f).apply {
        setPadding(dp(18), dp(20), dp(18), dp(20)); gravity = Gravity.CENTER
    }

    private fun bg(work: () -> Unit) = Thread(work).start()

    // ---------------- 아티스트 · 앨범 · 재생목록 ----------------

    private fun load(id: String) {
        pageData?.let { show(it); return }
        body.removeAllViews()
        body.addView(loading())
        val app = requireContext().applicationContext
        bg {
            val r = runCatching { YtMusic.page(app, id) }
            main.post {
                if (!isAdded || view == null) return@post
                r.onSuccess { pageData = it; show(it) }.onFailure {
                    body.removeAllViews()
                    body.addView(BtUi.text(requireContext(), "불러오지 못했어요.\n${BtErrors.friendly(it.message)}", 15f, alpha = 0.7f).apply {
                        setPadding(dp(18), dp(20), dp(18), dp(20))
                    })
                }
            }
        }
    }

    private fun show(p: YtMusic.Page) {
        body.removeAllViews()
        if (p.header.title.isNotBlank()) setTitle(p.header.title)
        if (p.header.isArtist) artistHeader(p) else listHeader(p)
        if (p.tracks.isNotEmpty()) {
            val sec = YtMusic.Section(p.header.title, p.tracks)
            body.addView(View(requireContext()), LinearLayout.LayoutParams(1, dp(6)))
            p.tracks.forEachIndexed { i, t -> body.addView(numberedRow(sec, t, i + 1)) }
        }
        p.sections.forEach { runCatching { body.addView(ui.shelf(it)) } }
    }

    /** 아티스트 머리: 큰 사진 위에 이름, 아래 구독 · 라디오 · 재생 */
    private fun artistHeader(p: YtMusic.Page) {
        val c = requireContext()
        val h = p.header
        val hero = FrameLayout(c)
        val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF222222.toInt()) }
        CoilHelper.loadThumbnail(img, h.thumb)
        hero.addView(img, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        hero.addView(View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000, 0x33000000, 0xEE000000.toInt()))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        hero.addView(BtUi.text(c, h.title, 34f, bold = true, lines = 2).apply {
            setTextColor(Color.WHITE); setPadding(dp(18), 0, dp(18), dp(12))
        }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        body.addView(hero, LinearLayout.LayoutParams(MATCH_PARENT, dp(if (resources.configuration.smallestScreenWidthDp >= 600) 340 else 280)))
        if (h.subtitle.isNotBlank()) body.addView(BtUi.text(c, h.subtitle, 14f, alpha = 0.7f).apply { setPadding(dp(18), dp(6), dp(18), 0) })

        // 인기곡은 유튜브 뮤직 '동영상' 검색으로 채움 (로그인 없이는 아티스트 화면에 인기곡이 안 옴)
        val topBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        var top: YtMusic.Section? = null

        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(6))
        }
        if (h.subscribers != null || h.channelId != null) {
            val subBtn = BtUi.text(c, "구독  " + (h.subscribers ?: ""), 15f, bold = true).apply {
                setTextColor(Color.BLACK); background = BtUi.rounded(Color.WHITE, dp(22).toFloat())
                setPadding(dp(18), dp(10), dp(18), dp(10))
            }
            BtUi.clickable(subBtn) {
                val ch = h.channelId ?: browseId ?: return@clickable
                NavigationHelper.openChannelFragment(requireActivity().supportFragmentManager,
                    YtAccount.youtubeServiceId, "https://www.youtube.com/channel/$ch", h.title)
            }
            row.addView(subBtn)
        }
        row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        if (h.radioPlaylistId != null) {
            val radio = iconBtn(R.drawable.ic_radio, 30, false)
            BtUi.clickable(radio) { ui.playPlaylist(h.radioPlaylistId, h.title + " 라디오", h.thumb) }
            row.addView(radio, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(10) })
        }
        val play = iconBtn(R.drawable.ic_play_arrow, 34, true)
        BtUi.clickable(play) {
            val t = top
            if (t != null && t.items.isNotEmpty()) ui.playSection(t, t.items.first())
            else h.playPlaylistId?.let { ui.playPlaylist(it, h.title, h.thumb) }
                ?: Toast.makeText(c, "인기곡을 불러오는 중이에요.", Toast.LENGTH_SHORT).show()
        }
        row.addView(play, LinearLayout.LayoutParams(dp(64), dp(64)))
        body.addView(row)
        body.addView(topBox)
        val app = c.applicationContext
        topSongs?.let { items ->
            if (items.isNotEmpty()) { val sec = YtMusic.Section("인기곡", items); top = sec; topBox.addView(ui.shelf(sec)) }
            return
        }
        bg {
            val r = runCatching {
                val key = h.title.lowercase()
                YtMusic.search(app, h.title, YtMusic.FILTER_VIDEOS).firstOrNull()?.items.orEmpty()
                    .filter { it.videoId != null && it.subtitle.lowercase().contains(key) }
                    .ifEmpty { YtMusic.search(app, h.title, YtMusic.FILTER_VIDEOS).firstOrNull()?.items.orEmpty().filter { it.videoId != null } }
                    .take(12).map { it.copy(kind = YtMusic.Kind.SONG) }
            }
            main.post {
                if (!isAdded || view == null) return@post
                val items = r.getOrNull().orEmpty()
                if (r.isSuccess) topSongs = items
                if (items.isNotEmpty()) {
                    val sec = YtMusic.Section("인기곡", items)
                    top = sec
                    topBox.addView(ui.shelf(sec))
                }
            }
        }
    }

    /** 앨범·재생목록 머리: 네모 그림 · 제목 · 섞기 · 재생 */
    private fun listHeader(p: YtMusic.Page) {
        val c = requireContext()
        val h = p.header
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(16), dp(18), dp(4))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x40FF9500, 0x00000000))
        }
        val art = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(14).toFloat()); clipToOutline = true; elevation = dp(8).toFloat()
        }
        CoilHelper.loadThumbnail(art, h.thumb)
        col.addView(art, LinearLayout.LayoutParams(dp(230), dp(230)))
        col.addView(BtUi.text(c, h.title.ifEmpty { titleArg }, 24f, bold = true, lines = 2).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(4)); ellipsize = TextUtils.TruncateAt.END
        })
        if (h.subtitle.isNotBlank()) col.addView(BtUi.text(c, h.subtitle, 14f, alpha = 0.75f, lines = 2).apply { gravity = Gravity.CENTER })
        if (h.second.isNotBlank()) col.addView(BtUi.text(c, h.second, 13f, alpha = 0.55f, lines = 2).apply { gravity = Gravity.CENTER })
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(6)) }
        val shuffle = iconBtn(R.drawable.ic_shuffle, 28, false)
        BtUi.clickable(shuffle) {
            if (p.tracks.isEmpty()) return@clickable
            MusicResume.play(c, "ytm:" + (browseId ?: h.title), h.title, h.thumb,
                p.tracks.map { YtApi.Video(it.videoId!!, it.title, it.subtitle, it.thumb) }, shuffle = true)
            NowPlayingPanel.collapsePlayerIfWide(requireActivity())
        }
        row.addView(shuffle, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(18) })
        val play = iconBtn(R.drawable.ic_play_arrow, 34, true)
        BtUi.clickable(play) {
            if (p.tracks.isNotEmpty()) ui.playSection(YtMusic.Section(h.title, p.tracks), p.tracks.first())
            else h.playPlaylistId?.let { ui.playPlaylist(it, h.title, h.thumb) }
        }
        row.addView(play, LinearLayout.LayoutParams(dp(64), dp(64)))
        col.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(col)
    }

    /** 곡 목록 한 줄 (번호 · 그림 · 제목 · 가수) */
    private fun numberedRow(sec: YtMusic.Section, it: YtMusic.Item, n: Int): View {
        val v = ui.songRow(sec, it.copy(rank = it.rank ?: n.toString()))
        return v
    }

    private fun iconBtn(res: Int, size: Int, big: Boolean): ImageView = ImageView(requireContext()).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(if (big) Color.BLACK else BtUi.textColor(requireContext()))
        background = if (big) BtUi.rounded(Color.WHITE, dp(32).toFloat()) else BtUi.rounded(0x26808080, dp(26).toFloat())
        val pad = dp(if (big) 15 else 12)
        setPadding(pad, pad, pad, pad)
    }

    // ---------------- 검색 ----------------

    private fun showSearch() {
        val c = requireContext()
        val box = EditText(c).apply {
            hint = "노래, 아티스트, 앨범 검색"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = BtUi.rounded(0x26808080, dp(24).toFloat())
            setPadding(dp(18), dp(12), dp(18), dp(12))
            textSize = 16f
        }
        body.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(12), dp(14), dp(6)) })
        // 종류 고르기 (유튜브 뮤직처럼): 전체 · 노래 · 동영상 · 아티스트 · 앨범 · 재생목록
        val kinds = listOf<Pair<String, String?>>(
            "전체" to null, "노래" to YtMusic.FILTER_SONGS, "동영상" to YtMusic.FILTER_VIDEOS,
            "아티스트" to YtMusic.FILTER_ARTISTS, "앨범" to YtMusic.FILTER_ALBUMS, "재생목록" to YtMusic.FILTER_PLAYLISTS,
        )
        var filter: String? = null
        val chipRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(2), dp(12), dp(6)) }
        val chips = ArrayList<TextView>()
        val results = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        lateinit var goRef: () -> Unit
        kinds.forEach { (name, f) ->
            val chip = BtUi.text(c, name, 15f, bold = true).apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
            BtUi.clickable(chip) {
                filter = f
                chips.forEachIndexed { i, ch ->
                    val on = kinds[i].second == f
                    ch.background = BtUi.rounded(if (on) BtUi.ACCENT else 0x26808080, dp(18).toFloat())
                    ch.setTextColor(if (on) Color.BLACK else BtUi.textColor(c))
                }
                goRef()
            }
            chips += chip
            chipRow.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        chips.forEachIndexed { i, ch ->
            val on = i == 0
            ch.background = BtUi.rounded(if (on) BtUi.ACCENT else 0x26808080, dp(18).toFloat())
            ch.setTextColor(if (on) Color.BLACK else BtUi.textColor(c))
        }
        body.addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) })
        body.addView(results)
        fun go() {
            val q = box.text.toString().trim()
            if (q.isEmpty()) return
            val f = filter
            lastQuery = q; lastFilter = f
            (c.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0)
            box.clearFocus()   // 재생 화면에서 돌아올 때 키보드가 다시 뜨지 않게
            results.removeAllViews()
            results.addView(loading())
            val app = c.applicationContext
            bg {
                val r = runCatching {
                    if (f == null) YtMusic.search(app, q)
                    else {
                        var items = YtMusic.search(app, q, f).firstOrNull()?.items.orEmpty()
                        // 노래 검색이 막힌 곳(예: 한국 로그아웃)은 뮤직비디오·음원 영상으로 대신
                        // 노래 검색이 막힌 곳(예: 한국 로그아웃)은 일반 유튜브 검색의 뮤직비디오·음원으로 대신
                        if (items.count { it.videoId != null } < 3 && f == YtMusic.FILTER_SONGS) items = youtubeSongs(q)
                        val title = kinds.firstOrNull { it.second == f }?.first.orEmpty()
                        listOf(YtMusic.Section(if (f == YtMusic.FILTER_SONGS || f == YtMusic.FILTER_VIDEOS) "노래·동영상" else title,
                            items.map { if (it.videoId != null) it.copy(kind = YtMusic.Kind.SONG) else it }))
                    }
                }
                main.post {
                    if (!isAdded || view == null) return@post
                    results.removeAllViews()
                    r.onSuccess { secs ->
                        if (secs.isEmpty()) results.addView(BtUi.text(c, "결과가 없어요.", 15f, alpha = 0.7f).apply { setPadding(dp(18), dp(16), dp(18), 0) })
                        secs.forEach { s -> runCatching { results.addView(searchSection(s)) } }
                    }.onFailure {
                        results.addView(BtUi.text(c, "검색하지 못했어요. ${BtErrors.friendly(it.message)}", 15f, alpha = 0.7f).apply { setPadding(dp(18), dp(16), dp(18), 0) })
                    }
                }
            }
        }
        goRef = { go() }
        box.setOnEditorActionListener { _, action, ev ->
            if (action == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { go(); true } else false
        }
        val again = lastQuery
        if (again != null) {
            // 뒤로 가기로 돌아옴: 같은 검색·같은 칩으로 다시
            box.setText(again)
            val idx = kinds.indexOfFirst { it.second == lastFilter }.coerceAtLeast(0)
            chips[idx].performClick()
            return
        }
        box.requestFocus()
        box.postDelayed({
            (c.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(box, 0)
        }, 200)
    }

    /** 일반 유튜브 검색(영상)으로 노래 찾기 */
    private fun youtubeSongs(q: String): List<YtMusic.Item> {
        val yt = org.schabi.newpipe.extractor.NewPipe.getService(YtAccount.youtubeServiceId)
        val h = yt.searchQHFactory.fromQuery(q, listOf("videos"), "")
        return org.schabi.newpipe.extractor.search.SearchInfo.getInfo(yt, h).relatedItems
            .filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>()
            .filter { it.duration in 60..900 }   // 노래 길이쯤 (1~15분)
            .mapNotNull { s ->
                val id = Regex("[?&]v=([\\w-]{11})").find(s.url)?.groupValues?.get(1) ?: return@mapNotNull null
                YtMusic.Item(
                    s.name, s.uploaderName + " · " + org.schabi.newpipe.util.Localization.getDurationString(s.duration),
                    s.thumbnails.lastOrNull()?.url, id, null, null, YtMusic.Kind.SONG,
                )
            }
    }

    /** 검색 결과 묶음: 노래·동영상은 줄 목록, 나머지는 칸 */
    private fun searchSection(s: YtMusic.Section): View {
        val c = requireContext()
        if (s.title == "노래·동영상" || s.title == "최상위 결과" || s.title in listOf("아티스트", "앨범", "재생목록") && s.items.size > 12) {
            val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            box.addView(BtUi.text(c, s.title, 20f, bold = true).apply { setPadding(dp(16), dp(14), dp(16), dp(4)) })
            s.items.forEach { box.addView(ui.songRow(s, it)) }
            return box
        }
        return ui.shelf(s)
    }

    companion object {
        private const val ARG_ID = "id"
        private const val ARG_TITLE = "title"

        @JvmStatic
        fun open(fm: FragmentManager, browseId: String?, title: String) {
            val f = YtmPageFragment().apply {
                arguments = Bundle().apply { putString(ARG_ID, browseId); putString(ARG_TITLE, title) }
            }
            fm.beginTransaction()
                .setCustomAnimations(R.animator.custom_fade_in, R.animator.custom_fade_out, R.animator.custom_fade_in, R.animator.custom_fade_out)
                .replace(R.id.fragment_holder, f)
                .addToBackStack(null)
                .commit()
        }

        /** 음악 검색 화면 열기 */
        @JvmStatic
        fun openSearch(fm: FragmentManager) = open(fm, null, "음악 검색")
    }
}
