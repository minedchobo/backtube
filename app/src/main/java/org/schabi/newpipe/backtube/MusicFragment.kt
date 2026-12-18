package org.schabi.newpipe.backtube

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.AccountActivity
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi
import org.schabi.newpipe.ytaccount.YtListActivity

/**
 * 귤튜브 '음악' 탭: 이어 듣기 카드 + 계정 재생목록 타일.
 * 타일을 누르면 일반 플레이어로 재생(뮤비 보임), 꾹 누르면 곡 목록.
 */
class MusicFragment : BaseFragment() {

    private lateinit var resumeBox: LinearLayout
    private lateinit var body: LinearLayout
    private var shownFor: String? = null

    /** 마지막으로 받은 재생목록 (화면이 다시 만들어져도 바로 보여 줌) */
    private var cachedLists: Pair<String?, List<YtApi.Playlist>>? = null
    private var busy = false
    private lateinit var mine: LinearLayout
    private lateinit var ytm: LinearLayout
    private var page = 0
    private val ytmCache = HashMap<String, YtMusic.Result>()
    private var shownAt = 0L
    private val likesChanged: () -> Unit = {
        if (isAdded && view != null && YtAccount.isLoggedIn(requireContext())) {
            shownFor = null
            loadPlaylists()
        }
    }

    private fun dp(v: Int) = BtUi.dp(requireContext(), v)

    // ---------- 최근 들은 음악 (음악 재생 기록, 영상 기록과 따로) ----------

    private var historyBox: LinearLayout? = null
    private val historyChanged = Runnable { fillHistory() }

    /** 음악 탭 한 줄: '최근 들은 음악 ........ 더보기' + 옆으로 넘기는 카드 (그림 · 곡 · 가수 · 날짜) */
    private fun addHistory(body: LinearLayout) {
        val box = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
        historyBox = box
        body.addView(box)
        fillHistory()
    }

    private fun fillHistory() {
        val box = historyBox ?: return
        if (!isAdded) return
        val c = requireContext()
        val l = BtMusicHistory.list(c)
        box.removeAllViews()
        if (l.isEmpty()) { box.visibility = View.GONE; return }
        box.visibility = View.VISIBLE
        val head = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(BtUi.section(c, "최근 들은 음악"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val more = BtUi.text(c, "더보기", 15f, bold = true).apply {
            setTextColor(BtUi.ACCENT)
            setPadding(dp(14), dp(22), dp(18), dp(8))
        }
        BtUi.clickable(more) { YtmPageFragment.openHistory(requireActivity().supportFragmentManager) }
        head.addView(more)
        box.addView(head)
        val w = if (resources.configuration.smallestScreenWidthDp >= 600) 170 else 140
        val strip = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(12), 0) }
        l.take(20).forEach { e ->
            val card = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(5), 0, dp(5), dp(4)) }
            val img = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = BtUi.rounded(0x33808080, dp(12).toFloat()); clipToOutline = true
            }
            CoilHelper.loadThumbnail(img, e.thumb)
            card.addView(img, LinearLayout.LayoutParams(dp(w), dp(w)))
            card.addView(BtUi.text(c, e.title, 15f, bold = true, lines = 1).apply {
                ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(8), 0, 0)
            }, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
            card.addView(BtUi.text(c, e.artist.orEmpty(), 13f, alpha = 0.7f, lines = 1).apply {
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
            card.addView(BtUi.text(c, BtMusicHistory.dateText(e.at), 12f, alpha = 0.5f, lines = 1),
                LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
            // 누르면 그 곡부터 (비슷한 곡이 이어지는 믹스)
            BtUi.clickable(card) { BtMix.start(requireActivity(), e.id, e.title, e.artist, e.thumb) }
            // 꾹 누르면 기록에서 지우기 (노래가 아닌 게 남았을 때 등)
            card.setOnLongClickListener {
                BtSheet.show(requireActivity(), e.title) { sheet, d ->
                    sheet.addView(BtSheet.row(requireActivity(), R.drawable.ic_delete, "음악 기록에서 지우기", "영상 기록은 그대로") {
                        d.dismiss()
                        BtMusicHistory.remove(c, e.id)
                    })
                }
                true
            }
            strip.addView(card)
        }
        box.addView(BtHScroll(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        })
    }

    private fun wide() = resources.configuration.screenWidthDp >= 840

    /** 넓은 화면에서 음악 탭으로 틀면 영상은 작게 접고 오른쪽 칸으로 보여 줌 */
    private fun afterPlay() {
        if (!wide()) return
        val act = activity ?: return
        // 플레이어가 열리며 크게 펼쳐진 뒤에 접어야 해서 조금 기다림
        listOf(700L, 1500L).forEach { d -> view?.postDelayed({ if (isAdded) NowPlayingPanel.collapsePlayer(act) }, d) }
    }

    /** 믹스·재생목록 화면에 갔다 뒤로 오면 화면이 새로 만들어져 맨 위로 튀었음 → 보던 자리 기억 */
    private var scrollView: ScrollView? = null

    override fun onDestroyView() {
        scrollView?.let { savedScrollY = it.scrollY }
        scrollView = null
        super.onDestroyView()
        // 화면이 새로 만들어지면 재생목록도 다시 그려야 함 (예전엔 빈 칸으로 남았음)
        shownFor = null
    }

    /** 귤튜브 오프라인 모드: 인터넷이 없으면 이 탭 위에 저장해 둔 곡 목록을 덮음 */
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        BtOffline.wrap(requireActivity(), createInner(inflater, container, savedInstanceState), music = true)

    private fun createInner(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val c = requireContext()
        val outer = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(32))
        }
        // 위쪽: [내 음악 | 새 릴리스 | 차트]
        val tabs = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        val names = listOf("내 음악", "둘러보기", "새 릴리스", "차트")
        val pills = names.mapIndexed { i, n ->
            BtUi.text(c, n, 16f, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(10), dp(18), dp(10))
                BtUi.clickable(this) { selectPage(i) }
            }
        }
        pills.forEach { tabs.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) }) }
        this.pills = pills
        // 탭이 4개라 좁은 화면에서 넘칠 수 있으니 가로 스크롤
        // 귤튜브: 내 음악·둘러보기·새 릴리스·차트로 나누지 않고 한 화면으로 (유튜브 뮤직이 되는 곳이면
        // 아래 추천이 유튜브 뮤직 홈·새 릴리스·차트를 그대로 따라감). 탭 줄은 숨김
        @Suppress("UNUSED_VARIABLE")
        val unusedTabs = tabs
        // 검색 막대 (유튜브 뮤직처럼): 노래·아티스트·앨범 — 한국에서도 됨
        val search = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = BtUi.rounded(0x26808080, dp(24).toFloat())
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        search.addView(BtUi.icon(c, R.drawable.ic_search, 22))
        search.addView(BtUi.text(c, "노래, 아티스트, 앨범 검색", 16f, alpha = 0.7f).apply { setPadding(dp(12), 0, 0, 0) })
        BtUi.clickable(search) { YtmPageFragment.openSearch(requireActivity().supportFragmentManager) }
        outer.addView(search, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(2), dp(14), dp(8)) })
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        mine = root
        outer.addView(root)
        ytm = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        outer.addView(ytm)
        resumeBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        root.addView(resumeBox)

        body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        root.addView(body)

        selectPage(page)
        val scroll = ScrollView(c).apply { addView(BtUi.centered(c, outer, maxDp = 1100, wrapHeight = true)) }
        scrollView = scroll
        restoreScroll(scroll)
        // 넓은 화면의 오른쪽 '지금 재생 중' 칸은 이제 앱 전체에 하나(BtSidePanel, 어느 탭이든) — 여기엔 따로 두지 않음.
        // 곡이 바뀌면 '이어 듣기' 카드만 새로 (onResume 에서 연결)
        return scroll
    }

    private var pills: List<TextView> = emptyList()

    /** 내용이 뒤늦게 채워지므로(추천 선반 등) 높이가 늘 때마다 그 자리로 — 손대면 그만 */
    private fun restoreScroll(scroll: ScrollView) {
        val target = savedScrollY
        if (target <= 0) return
        var done = false
        val started = System.currentTimeMillis()
        val content = scroll.getChildAt(0) ?: return
        val l = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, a: Int, b: Int, cc: Int, d: Int, e: Int, f: Int, g: Int, h: Int) {
                if (done || System.currentTimeMillis() - started > 4000) {
                    content.removeOnLayoutChangeListener(this); return
                }
                scroll.scrollTo(0, target)
                if (scroll.scrollY >= target) { done = true; content.removeOnLayoutChangeListener(this) }
            }
        }
        content.addOnLayoutChangeListener(l)
        scroll.setOnTouchListener { _, _ -> done = true; false }
    }

    private fun selectPage(i: Int) {
        page = i
        pills.forEachIndexed { n, t ->
            val on = n == i
            t.background = BtUi.rounded(if (on) BtUi.ACCENT else 0x33808080, dp(22).toFloat())
            t.setTextColor(if (on) Color.BLACK else BtUi.textColor(requireContext()))
        }
        mine.visibility = if (i == 0) View.VISIBLE else View.GONE
        ytm.visibility = if (i == 0) View.GONE else View.VISIBLE
        if (i != 0) {
            loadYtm(
                when (i) {
                    1 -> YtMusic.HOME
                    2 -> YtMusic.NEW_RELEASES
                    else -> YtMusic.CHARTS
                }
            )
        }
    }

    // ---------- 유튜브 뮤직 (새 릴리스·차트) ----------

    private fun loadYtm(id: String) {
        val c = requireContext()
        ytmCache[id]?.let {
            showYtm(it)
            return
        }
        ytm.removeAllViews()
        ytm.addView(BtUi.text(c, "불러오는 중…", 15f, alpha = 0.6f).apply { setPadding(dp(18), dp(8), dp(18), dp(8)) })
        val app = c.applicationContext
        Thread {
            val r = runCatching { YtMusic.browse(app, id) }
            view?.post {
                if (!isAdded) return@post
                r.onSuccess {
                    ytmCache[id] = it
                    if (page != 0) showYtm(it)
                }
                    .onFailure {
                        ytm.removeAllViews()
                        ytm.addView(regionBar())
                        ytm.addView(
                            BtUi.text(c, "불러오지 못했어요: ${it.message}", 15f, alpha = 0.7f).apply {
                                setPadding(dp(18), dp(8), dp(18), dp(8))
                            }
                        )
                    }
            }
        }.start()
    }

    /** 맨 위 '위치: 일본 ▾' (유튜브 앱 설정의 '위치'와 같은 것) */
    private fun regionBar(): View {
        val c = requireContext()
        val code = YtMusic.country(c)
        val auto = YtMusic.chosenRegion(c) == null
        val autoLabel = if (YtAccount.channelCountry(c) != null) " (계정)" else " (자동)"
        val pill = BtUi.text(c, "위치: ${YtMusic.regionName(code)}${if (auto) autoLabel else ""}  ▾", 14f, bold = true).apply {
            background = BtUi.rounded(0x33808080, dp(18).toFloat())
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        BtUi.clickable(pill) {
            val a = requireActivity()
            BtSheet.show(a, "위치 (사는 나라)") { body, d ->
                val acct = YtAccount.channelCountry(a)
                val autoSub = if (acct != null) {
                    "연결된 유튜브 채널 국가: ${YtMusic.regionName(acct)}"
                } else {
                    "지금 접속한 나라: ${YtMusic.regionName(YtMusic.autoRegion(a))}"
                }
                body.addView(
                    BtSheet.row(a, null, "자동", autoSub, checked = auto) {
                        d.dismiss()
                        YtMusic.setRegion(a, null)
                        ytmCache.clear()
                        selectPage(page)
                    }
                )
                YtMusic.REGIONS.sortedBy { YtMusic.regionName(it) }.forEach { k ->
                    body.addView(
                        BtSheet.row(a, null, YtMusic.regionName(k), null, checked = !auto && k == code) {
                            d.dismiss()
                            YtMusic.setRegion(a, k)
                            ytmCache.clear()
                            selectPage(page)
                        }
                    )
                }
            }
        }
        // 새로고침 (VPN 등으로 다른 나라에서 접속한 사람이 다시 시도)
        val refresh = BtUi.text(c, "새로고침  ⟳", 14f, bold = true).apply {
            background = BtUi.rounded(0x33808080, dp(18).toFloat())
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        BtUi.clickable(refresh) {
            ytmCache.clear()
            selectPage(page)
        }
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(4))
            addView(pill)
            addView(refresh, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) })
        }
    }

    private fun showYtm(r: YtMusic.Result) {
        val c = requireContext()
        ytm.removeAllViews()
        ytm.addView(regionBar())
        ytm.addView(
            BtUi.text(
                c,
                if (page == 3) {
                    "차트는 고른 나라의 차트를 그대로 보여 줘요."
                } else {
                    "둘러보기·새 릴리스는 유튜브가 실제로 접속한 곳(인터넷 위치)을 보고 정해요. 다른 나라 것은 '차트'에서 나라를 골라 보세요."
                },
                12f,
                alpha = 0.55f
            ).apply { setPadding(dp(18), 0, dp(18), dp(4)) }
        )
        when (r) {
            is YtMusic.Result.Unavailable -> {
                val name = YtMusic.regionName(YtMusic.country(c))
                val card = LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(20), dp(20), dp(20))
                    background = BtUi.rounded(0x22808080, dp(18).toFloat())
                }
                card.addView(BtUi.icon(c, R.drawable.ic_music_note, 40, BtUi.ACCENT))
                card.addView(BtUi.text(c, "지금 계신 곳에서는 Premium이 필요해요", 19f, bold = true).apply { setPadding(0, dp(12), 0, dp(6)) })
                card.addView(
                    BtUi.text(
                        c,
                        "‘$name’에서는 YouTube Music 차트·새 릴리스·둘러보기를 들으려면 YouTube Premium이 있어야 해요.\n" +
                            "'내 음악'의 재생목록과 홈·검색의 뮤직비디오는 Premium 없이도 그대로 들을 수 있어요.\n" +
                            "다른 나라에서(예: VPN) 접속한다면 위의 '위치'에서 그 나라를 고르고 '새로고침'을 눌러 주세요.",
                        15f,
                        alpha = 0.8f
                    )
                )
                ytm.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(8), dp(14), 0) })
            }

            is YtMusic.Result.Ok -> {
                if (r.sections.isEmpty()) {
                    ytm.addView(BtUi.text(c, "아직 보여 줄 게 없어요.", 15f, alpha = 0.7f).apply { setPadding(dp(18), dp(8), dp(18), dp(8)) })
                }
                for (sec in r.sections) {
                    // 이상한 칸 하나 때문에 화면 전체가 꺼지지 않게
                    runCatching { ytm.addView(shelf(sec)) }
                }
            }
        }
    }

    /** 유튜브 뮤직 칸 그리기·재생 (아티스트·앨범 화면과 같이 씀) */
    private var musicLists: Map<String, List<String>>?
        get() = cachedMusicLists
        set(v) {
            cachedMusicLists = v
        }
    private var musicListsAt: Long
        get() = cachedMusicListsAt
        set(v) {
            cachedMusicListsAt = v
        }

    private val ytmUi by lazy {
        YtmUi(this) {
            showResume()
            afterPlay()
        }
    }
    private fun shelf(sec: YtMusic.Section): View = ytmUi.shelf(sec)

    override fun onPause() {
        super.onPause()
        activity?.let { BtSidePanel.panel(it)?.onSongChanged = null }
        MusicNowPlaying.onClosed = null
        BtLikes.removeListener(likesChanged)
        BtMusicHistory.removeListener(historyChanged)
    }

    override fun onResume() {
        super.onResume()
        BtSidePanel.panel(requireActivity())?.onSongChanged = { if (isAdded && view != null) view?.postDelayed({ if (isAdded) showResume() }, 600) }
        showResume()
        fillHistory()
        BtMusicHistory.addListener(historyChanged)
        MusicNowPlaying.onClosed = { view?.postDelayed({ if (isAdded && view != null) showResume() }, 250) }
        val c = requireContext()
        BtLikes.addListener(likesChanged)
        if (!YtAccount.isLoggedIn(c)) {
            shownFor = null
            showLogin()
        } else {
            // 계정이 바뀌었거나 오래됐을 때만 다시 그림 (돌아올 때마다 목록이 깜빡이지 않게)
            if (shownFor != accountKey(c) || System.currentTimeMillis() - shownAt > 5 * 60_000) {
                shownFor = accountKey(c)
                shownAt = System.currentTimeMillis()
                loadPlaylists()
            }
            BtLikes.sync(c)
            DriveMusicSync.syncIfConnected(c) { restored ->
                if (restored && isAdded && view != null) {
                    recCache = null
                    recCacheKey = null
                    mixSeedCache = null
                    musicLists = loadMusicLists(c)
                    showResume()
                    shownFor = accountKey(c)
                    loadPlaylists()
                }
            }
        }
    }

    private fun accountKey(c: android.content.Context) = YtAccount.channelId(c) ?: YtAccount.channelTitle(c).orEmpty()

    // ---------- 이어 듣기 ----------

    private fun showResume() {
        val c = requireContext()
        resumeBox.removeAllViews()
        val s = MusicResume.load(c) ?: return
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(16), dp(12))
            background = BtUi.rounded(0x33FF9500, dp(18).toFloat())
        }
        val (box, img, _) = BtUi.thumbBox(c, 120, playlist = false)
        CoilHelper.loadThumbnail(img, s.songs[s.index].thumbnail ?: s.thumb)
        card.addView(box)
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        // 지금 이 목록을 듣는 중이면 '이어 듣기'(▶) 대신 '듣는 중' — 누르면 음악 화면만 열림
        val p = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull
        val playingThis = p != null && !p.isStopped && p.isPlaying &&
            (p.playQueue as? org.schabi.newpipe.player.playqueue.MusicPlayQueue)?.key == s.key
        texts.addView(BtUi.text(c, if (playingThis) "듣는 중" else "이어 듣기", 20f, bold = true))
        // 영어로 저장된 곡 이름·믹스 이름도 내 언어로 ('Love Expiry Date 믹스' → '이별기한 믹스')
        val cur = s.songs[s.index]
        val curUrl = "https://www.youtube.com/watch?v=" + cur.id
        texts.addView(BtUi.text(c, BtLyrics.cleanMixName(BtTitles.text(s.title) ?: s.title), 15f, lines = 1).apply { setPadding(0, dp(2), 0, 0) })
        texts.addView(BtUi.text(c, "${s.index + 1}번째 곡 · ${BtLyrics.displayTitle(BtTitles.shown(curUrl, cur.title) ?: cur.title)}", 13f, alpha = 0.7f, lines = 1))
        BtTitles.want(curUrl, cur.title) { if (isAdded && view != null) showResume() }
        // 믹스 이름의 첫 곡(시작 곡)도
        s.songs.firstOrNull()?.let { f -> BtTitles.want("https://www.youtube.com/watch?v=" + f.id, f.title) { if (isAdded && view != null) showResume() } }
        card.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
        card.addView(
            ImageView(c).apply {
                setImageResource(if (playingThis) R.drawable.ic_bt_expand_less else R.drawable.ic_play_arrow)
                imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
                setPadding(dp(10), dp(10), dp(10), dp(10))
            },
            LinearLayout.LayoutParams(dp(52), dp(52))
        )
        BtUi.clickable(card) {
            MusicResume.resume(c)
            afterPlay()
        }
        resumeBox.addView(
            card,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(dp(14), dp(8), dp(14), dp(4))
            }
        )
    }

    // ---------- 재생목록 타일 ----------

    private fun showLogin() {
        val c = requireContext()
        body.removeAllViews()
        body.addView(
            BtUi.text(c, "구글 계정으로 로그인하면 내 유튜브 재생목록이 여기에 나와요.", 16f, alpha = 0.8f).apply {
                setPadding(dp(18), dp(8), dp(18), dp(12))
            }
        )
        val btn = BtUi.text(c, "구글 계정으로 로그인", 18f, bold = true).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, dp(28).toFloat())
            minHeight = dp(56)
        }
        BtUi.clickable(btn) { AccountActivity.open(requireActivity()) }
        // 넓은 화면에서 버튼이 끝까지 늘어나지 않게
        val w = minOf(resources.configuration.screenWidthDp - 36, 480)
        body.addView(
            btn,
            LinearLayout.LayoutParams(dp(w), WRAP_CONTENT).apply {
                setMargins(dp(18), 0, dp(18), 0)
            }
        )
        addHistory(body)
        // 로그인 안 해도 바로 들을 수 있게: 인기 곡에서 시작하는 믹스
        val mixBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        body.addView(mixBox)
        val app = c.applicationContext
        popularCache?.let { showMixCards(mixBox, it, "인기 곡 믹스"); return }
        Thread {
            val list = popularSeeds(app, null)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!isAdded || view == null || list.isEmpty() || mixBox.parent == null) return@post
                popularCache = list
                mixBox.removeAllViews()
                showMixCards(mixBox, list, "인기 곡 믹스")
            }
        }.start()
    }

    /** 유튜브 뮤직 홈·차트에 나온 노래 (가수 안 겹치게). 백그라운드 스레드. */
    private fun popularSeeds(app: android.content.Context, home: YtMusic.Result?): List<YtApi.Video> {
        val secs = ArrayList<YtMusic.Section>()
        (home as? YtMusic.Result.Ok)?.sections?.let { secs += it }
        for (id in listOf(YtMusic.CHARTS, YtMusic.HOME)) {
            if (secs.sumOf { it.items.count { i -> i.videoId != null } } >= MIX_MAX * 2) break
            if (id == YtMusic.HOME && home != null) continue
            (runCatching { YtMusic.browse(app, id) }.getOrNull() as? YtMusic.Result.Ok)?.sections?.let { secs += it }
        }
        val artists = HashSet<String>()
        val songs = HashSet<String>()
        val out = ArrayList<YtApi.Video>()
        for (it in secs.flatMap { s -> s.items }) {
            if (out.size >= MIX_MAX) break
            val vid = it.videoId ?: continue
            if (it.kind != YtMusic.Kind.SONG && it.kind != YtMusic.Kind.VIDEO) continue
            if (JUNK.containsMatchIn(it.title)) continue
            val artist = it.subtitle.split(" • ").firstOrNull { p -> p.isNotBlank() && !p.contains("조회수") && !p.contains("views") }
                ?.trim()
            val key = songKey(it.title)
            if (songs.any { k -> sameSongKey(k, key) }) continue
            if (!artists.add((BtLyrics.cleanArtist(artist) ?: vid).lowercase())) continue
            songs.add(key)
            out += YtApi.Video(vid, it.title, artist, it.thumb)
        }
        return out
    }

    private fun loadPlaylists() {
        val c = requireContext()
        val who = accountKey(c)
        val cached = cachedLists?.takeIf { it.first == who }?.second
        if (cached != null) {
            showPlaylists(Result.success(cached))
        } else {
            body.removeAllViews()
            body.addView(BtUi.text(c, "불러오는 중…", 15f, alpha = 0.6f).apply { setPadding(dp(18), dp(8), dp(18), dp(8)) })
        }
        val app = c.applicationContext
        Thread {
            var r = runCatching {
                val token = YtAccount.tokenBlocking(app) ?: error("보관함 → 계정에서 다시 로그인해 주세요.")
                YtApi(token).playlists()
            }
            // 잠깐 끊긴 거면 한 번 더
            if (r.isFailure) {
                Thread.sleep(1500)
                r = runCatching {
                    val token = YtAccount.tokenBlocking(app) ?: error("보관함 → 계정에서 다시 로그인해 주세요.")
                    YtApi(token).playlists()
                }
            }
            r.onSuccess { cachedLists = who to it }
            // view.post 는 그 사이 화면이 바뀌면 영영 안 불림 → 메인 스레드에 직접
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (view == null || !isAdded) {
                    shownFor = null
                    return@post
                }
                if (r.isFailure && cached != null) return@post // 받아 둔 목록은 그대로
                showPlaylists(r)
            }
        }.start()
    }

    private fun showPlaylists(r: Result<List<YtApi.Playlist>>) {
        if (!isAdded) return
        val c = requireContext()
        body.removeAllViews()
        // 귤튜브: 채널 없는 계정이면 재생목록만 빼고 나머지(빠른 선곡·믹스…)는 그대로 + 이유와 '계정 바꾸기' 단추
        val noChannel = r.exceptionOrNull() is YtApi.NoChannel
        if (noChannel) {
            body.addView(BtUi.text(c, YtApi.NO_CHANNEL_MSG, 15f, alpha = 0.75f).apply { setPadding(dp(18), dp(8), dp(18), dp(8)) })
            body.addView(
                BtUi.text(c, "다른 계정으로 로그인", 16f, bold = true).apply {
                    gravity = Gravity.CENTER
                    setTextColor(Color.BLACK)
                    background = BtUi.rounded(BtUi.ACCENT, dp(24).toFloat())
                    minHeight = dp(48)
                    BtUi.clickable(this) { AccountActivity.open(requireActivity()) }
                },
                LinearLayout.LayoutParams(dp(minOf(resources.configuration.screenWidthDp - 36, 360)), WRAP_CONTENT).apply {
                    setMargins(dp(18), 0, dp(18), dp(6))
                }
            )
        }
        val lists = if (noChannel) emptyList() else r.getOrElse {
            shownFor = null
            val msg = AccountActivity.errorText(it)
            // 로그인이 풀린 거면 '다시 불러오기'로는 안 됨 → 큰 단추 하나로 바로 다시 로그인
            if (msg.startsWith("로그인이")) {
                body.addView(BtUi.text(c, msg, 15f, alpha = 0.75f).apply { setPadding(dp(18), dp(8), dp(18), dp(10)) })
                body.addView(
                    BtUi.text(c, "다시 로그인하기", 17f, bold = true).apply {
                        gravity = Gravity.CENTER
                        setTextColor(Color.BLACK)
                        background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
                        minHeight = dp(52)
                        BtUi.clickable(this) { AccountActivity.open(requireActivity()) }
                    },
                    LinearLayout.LayoutParams(dp(minOf(resources.configuration.screenWidthDp - 36, 420)), WRAP_CONTENT).apply {
                        setMargins(dp(18), 0, dp(18), 0)
                    }
                )
                return
            }
            body.addView(
                BtUi.text(c, msg + "\n눌러서 다시 불러오기 ⟳", 15f, alpha = 0.7f).apply {
                    setPadding(dp(18), dp(8), dp(18), dp(8))
                    setOnClickListener {
                        shownFor = accountKey(c)
                        loadPlaylists()
                    }
                }
            )
            return
        }
        // 맨 앞에 '좋아요 표시한 동영상'
        val tiles = ArrayList<Triple<String, String, YtApi.Playlist?>>()
        tiles += Triple(YtmPageFragment.LIKED_ID, "좋아요 표시한 곡", null)
        tiles += Triple(LIKED, "좋아요 표시한 동영상", null)
        // '좋아요 표시한 곡 (귤튜브)' 재생목록은 기기 연동용 — 위의 '좋아요 표시한 곡'과 같아서 숨김
        lists.filter { it.title != "좋아요 표시한 곡 (귤튜브)" }
            .sortedBy { it.title.lowercase() }
            .forEach { tiles += Triple(it.id, it.title, it) }

        // 1) 빠른 선곡: 작은 줄 바둑판 (스포티파이 첫 화면처럼) — 위 8개
        val contentDp = minOf(resources.configuration.screenWidthDp - (if (wide()) 420 else 0), 1100)
        val qcols = if (contentDp >= 700) 4 else 2
        body.addView(BtUi.section(c, "빠른 선곡"))
        val quick = tiles.take(8)
        var row: LinearLayout? = null
        quick.forEachIndexed { i, t ->
            if (i % qcols == 0) {
                row = LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(12), 0, dp(12), 0)
                }
                body.addView(row)
            }
            row!!.addView(quickRow(t.first, t.second, t.third), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val rest = (qcols - quick.size % qcols) % qcols
        repeat(rest) { row!!.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f)) }

        // 최근 들은 음악 (음악 재생 기록)
        addHistory(body)

        // 2) 내 재생목록: 옆으로 넘기는 큰 앨범 줄 (유튜브 뮤직처럼)
        // 노래 믹스 (유튜브 뮤직처럼 맨 위 쪽에): 마지막에 들은 곡에서 시작하는 믹스
        val mixBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        body.addView(mixBox)
        // 내 보관함에 있는 음악: 음악이 든 재생목록만 (사진 4장 모음)
        // 더보기 → 음악 재생목록 전체를 바둑판으로
        body.addView(BtUi.sectionWithMore(c, "내 보관함에 있는 음악") {
            val m = musicLists
            showAllLibraryMusic(tiles.filter { t -> t.third == null || (m != null && m.containsKey(t.first)) }, m)
        })
        val w = if (resources.configuration.smallestScreenWidthDp >= 600) 180 else 150
        val strip = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), 0)
        }
        fun fill(music: Map<String, List<String>>?) {
            strip.removeAllViews()
            // 아직 음악 재생목록을 모르면 좋아요 목록만 (일반 재생목록이 잠깐 떴다 사라지지 않게)
            tiles.filter { t -> t.third == null || (music != null && music.containsKey(t.first)) }.forEach { t ->
                strip.addView(tile(t.first, t.second, t.third, music?.get(t.first)), LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
            }
        }
        if (musicLists == null) musicLists = loadMusicLists(c)
        fill(musicLists)
        body.addView(
            BtHScroll(c).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            }
        )
        if (musicLists == null || System.currentTimeMillis() - musicListsAt > 30 * 60_000) {
            val app = c.applicationContext
            val pls = tiles.mapNotNull { it.third }.take(25)
            Thread {
                val res = runCatching {
                    val api = YtApi(YtAccount.tokenBlocking(app) ?: error("x"))
                    val firsts = pls.associate { pl -> pl.id to runCatching { api.playlistFirst(pl.id, 8) }.getOrDefault(emptyList()) }
                    val music = api.musicVideoIds(firsts.values.flatten().map { it.id })
                    firsts.filter { (_, v) -> v.isNotEmpty() && v.count { it.id in music } * 2 >= v.size }
                        .mapValues { (_, v) -> v.mapNotNull { it.thumbnail }.take(4) }
                }.getOrNull()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (res != null) {
                        musicLists = res
                        musicListsAt = System.currentTimeMillis()
                        saveMusicLists(app, res)
                    }
                    if (isAdded && view != null && res != null) fill(res)
                }
            }.start()
        }
        addAccountMusic(mixBox, lists.filter { it.title != "좋아요 표시한 곡 (귤튜브)" }, accountKey(c))
    }

    /**
     * YouTube Music 공개 홈 선반을 표시하고, 지역에서 홈이 막히면 계정 좋아요·재생목록의 곡을 기준으로 관련 선반을 만듭니다.
     */
    private fun addAccountMusic(mixBox: LinearLayout, playlists: List<YtApi.Playlist>, account: String) {
        val c = requireContext()
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        body.addView(box)
        val app = c.applicationContext
        val cacheKey = "$account:${YtMusic.country(c)}"
        val persisted = DriveMusicSync.recommendationCache(app, cacheKey)
        // 지금 화면에 그려 둔 선반 제목들 (새로 받은 것과 같으면 다시 그리지 않아 화면이 튀지 않게)
        var drawn: List<String>? = null
        if (persisted != null) {
            val clean = dedupeSongs(persisted.seeds.filterNot {
                isJunk(it) || it.title.contains("#shorts", true) || BtShorts.knownShort(app, it.id)
            })
            mixSeedCache = account to clean
            if (clean.isNotEmpty()) showMixCards(mixBox, clean)
            // 예전에 저장된 믹스에 쇼츠가 섞여 있었으면 뒤에서 확인해 빼고 다시 그림
            if (clean.isNotEmpty()) Thread {
                val shorts = BtShorts.shortIds(app, clean.map { it.id })
                if (shorts.isEmpty()) return@Thread
                val kept = clean.filterNot { it.id in shorts }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!isAdded || view == null || mixBox.parent == null) return@post
                    mixSeedCache = account to kept
                    mixBox.removeAllViews()
                    if (kept.isNotEmpty()) showMixCards(mixBox, kept)
                }
            }.start()
            // 앱을 켜고 바로 와도 '~들었으니' 선반이 보이게: 오래된 저장본이라도 먼저 그림
            if (persisted.sections.isNotEmpty()) {
                persisted.sections.forEach { s -> runCatching { box.addView(shelf(s)) } }
                drawn = persisted.sections.map { it.title }
            }
            // 믹스가 하나도 없으면 저장본으로 끝내지 않고 새로 만듦 (인기 곡 믹스라도)
            if (clean.isNotEmpty() && persisted.sections.isNotEmpty() && System.currentTimeMillis() - persisted.updatedAt < 10 * 60_000) {
                recCache = persisted.sections
                recCacheKey = cacheKey
                recCacheAt = persisted.updatedAt
                return
            }
        }
        val cachedSeeds = mixSeedCache?.takeIf { it.first == account }?.second
        // 저장해 둔 걸 이미 그렸으면 또 그리지 않음 ('나만의 믹스'가 잠깐 두 번 보였음)
        if (persisted?.seeds.isNullOrEmpty() && !cachedSeeds.isNullOrEmpty()) showMixCards(mixBox, cachedSeeds)
        // Cache is account + region scoped so changing account never shows the previous user's cards.
        recCache?.takeIf { recCacheKey == cacheKey && System.currentTimeMillis() - recCacheAt < 10 * 60_000 && mixBox.childCount > 0 }?.let { cached ->
            if (drawn == null) cached.forEach { s -> runCatching { box.addView(shelf(s)) } }
            return
        }
        Thread {
            val api = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("로그인이 풀렸어요.")) }.getOrNull()
            val candidates = api?.let { ytApi ->
                val liked = runCatching { ytApi.likedVideos(100) }.getOrDefault(emptyList())
                val fromLists = pmap(playlists.sortedBy { it.id }.take(20)) { playlist ->
                    runCatching { ytApi.playlistFirst(playlist.id, 8) }.getOrDefault(emptyList())
                }.flatten()
                // 최근에 들은 곡(이어 듣기·좋아요 표시한 곡)도 믹스 시작 곡 후보로
                // (목록에서 지금 곡 하나만 — 차트 목록 중간 곡을 누르면 그 앞 곡들은 듣지 않았는데 '들은 곡'으로 쳐서 믹스가 생겼음)
                val recent = MusicResume.load(app)?.let { r -> listOfNotNull(r.songs.getOrNull(r.index)) }.orEmpty() + BtLikes.songs(app)
                // 이 기기·다른 기기(Drive로 합친)에서 최근 본 영상 중 노래인 것도
                val watched = runCatching {
                    org.schabi.newpipe.NewPipeDatabase.getInstance(app).streamHistoryDAO().history.blockingFirst()
                        .map { it.streamEntity }.filter { it.serviceId == 0 }.distinctBy { it.url }.take(80)
                        .mapNotNull { e -> YtApi.videoIdFromUrl(e.url)?.let { YtApi.Video(it, e.title, e.uploader, e.thumbnailUrl) } }
                }.getOrDefault(emptyList())
                (recent + liked + fromLists + watched).distinctBy { it.id }.take(200)
            }.orEmpty()
            // 노래 길이인 음악 영상만 (쇼츠·모음 영상 빼고). 유튜브에 물어볼 수 없을 때만 제목으로 짐작
            val musicIds = api?.let { ytApi ->
                runCatching { ytApi.musicVideoIds(candidates.map { it.id }, songsOnly = true) }.getOrNull()
            }
            val musicLike = candidates.filter { v ->
                !v.title.contains("#shorts", true) &&
                    (if (musicIds != null) v.id in musicIds else BtMix.looksLikeMusic(v.title, v.channel))
            }
            // 쇼츠는 믹스에 절대 넣지 않음 (1분 넘고 #shorts 없는 쇼츠도 있어 유튜브에 직접 확인)
            val shortIds = BtShorts.shortIds(app, musicLike.map { it.id })
            val seeds = musicLike.filterNot { it.id in shortIds }
                .distinctBy { (BtLyrics.cleanArtist(it.channel) ?: it.id).lowercase() }
                // 같은 노래를 다른 채널이 올린 것(커버·가사 영상)도 한 번만 ('APT. 믹스'가 여러 개 뜨던 것)
                .filterNot { isJunk(it) }
                .let { dedupeSongs(it) }
                // 태블릿 가로에서도 옆으로 넘겨 볼 만큼 (예전 6개는 넓은 화면에서 반도 안 찼음)
                .take(MIX_MAX)
                .toMutableList()
                .also { list ->
                    // 구독한 아티스트 믹스를 맨 앞에 (구독하면 그 가수 노래가 더 자주)
                    val fol = BtArtists.seeds(app)
                    if (fol.isNotEmpty()) {
                        val ids = fol.map { it.id }.toHashSet()
                        val names = fol.mapNotNull { BtLyrics.cleanArtist(it.channel)?.lowercase() }.toHashSet()
                        list.removeAll { it.id in ids || (BtLyrics.cleanArtist(it.channel)?.lowercase() in names) }
                        list.addAll(0, fol)
                        while (list.size > MIX_MAX) list.removeAt(list.size - 1)
                    }
                    // 들은 곡이 적어 가수가 몇 명 안 되면: 그 곡들의 유튜브 뮤직 '비슷한 곡'에서 다른 가수 곡으로 채움
                    if (list.isNotEmpty() && list.size < MIX_MAX) {
                        val artists = list.map { (BtLyrics.cleanArtist(it.channel) ?: it.id).lowercase() }.toHashSet()
                        val songs = list.map { songKey(it.title) }.toHashSet()
                        for (seed in list.take(4).toList()) {
                            if (list.size >= MIX_MAX) break
                            val rel = runCatching { YtMusic.related(app, seed.id) }.getOrDefault(emptyList())
                            for (it in rel.flatMap { s -> s.items }) {
                                if (list.size >= MIX_MAX) break
                                val vid = it.videoId ?: continue
                                // 공식 노래만 (노래방·가사·커버 영상이 'APT. 믹스'처럼 같은 곡으로 여러 개 생겼음)
                                if (it.kind != YtMusic.Kind.SONG) continue
                                if (JUNK.containsMatchIn(it.title)) continue
                                val artist = it.subtitle.substringBefore(" • ").trim().ifBlank { null }
                                val key = songKey(it.title)
                                if (songs.any { k -> sameSongKey(k, key) }) continue
                                if (!artists.add((BtLyrics.cleanArtist(artist) ?: vid).lowercase())) continue
                                songs.add(songKey(it.title))
                                list += YtApi.Video(vid, it.title, artist, it.thumb)
                            }
                        }
                    }
                }
            val cachedAccountSeeds = mixSeedCache?.takeIf { it.first == account }?.second
            val home = runCatching { YtMusic.browse(app, YtMusic.HOME) }.getOrNull()
            // 아직 들은 노래가 없으면(앱 처음 켬 등) 믹스가 하나도 안 떴음 → 인기 곡에서 시작하는 믹스
            val popular = if (seeds.isEmpty() && cachedAccountSeeds.isNullOrEmpty()) {
                popularSeeds(app, home).let { p -> val s = BtShorts.shortIds(app, p.map { it.id }); p.filterNot { it.id in s } }
            } else emptyList()
            val visibleSeeds = seeds.ifEmpty { cachedAccountSeeds.orEmpty() }.ifEmpty { popular }
            // 유튜브 뮤직이 열리는 곳: 홈 + 새 릴리스 + 차트를 한 줄로 이어서 (유튜브 뮤직 알고리즘 그대로)
            val more = if (home is YtMusic.Result.Ok && home.sections.isNotEmpty()) {
                listOf(YtMusic.NEW_RELEASES, YtMusic.CHARTS).flatMap { id ->
                    (runCatching { YtMusic.browse(app, id) }.getOrNull() as? YtMusic.Result.Ok)?.sections.orEmpty().take(4)
                }
            } else {
                emptyList()
            }
            val secs = (home as? YtMusic.Result.Ok)?.sections?.takeIf { it.isNotEmpty() }?.plus(more)
                ?: run {
                    val seen = HashSet<String>()
                    pmap(visibleSeeds.take(3)) { v ->
                        runCatching { YtMusic.related(app, v.id) }.getOrNull().orEmpty().map { s ->
                            s.copy(strapline = "'${YtLyricsTitle(v.title)}' 들었으니")
                        }
                    }.flatten().filter { seen.add(it.title) }
                }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!isAdded || view == null) return@post
                if (secs.isNotEmpty()) {
                    recCache = secs
                    recCacheAt = System.currentTimeMillis()
                }
                if (secs.isNotEmpty() || seeds.isNotEmpty()) {
                    DriveMusicSync.saveRecommendations(app, cacheKey, secs, seeds)
                }
                if (seeds.isNotEmpty()) {
                    mixSeedCache = account to seeds
                    mixBox.removeAllViews()
                    showMixCards(mixBox, seeds)
                } else if (popular.isNotEmpty() && mixBox.childCount == 0) {
                    showMixCards(mixBox, popular, "인기 곡 믹스")
                }
                if (secs.isNotEmpty()) recCacheKey = cacheKey
                // 먼저 그려 둔 저장본과 다를 때만 바꿔 끼움
                if (secs.isNotEmpty() && secs.map { it.title } != drawn) {
                    box.removeAllViews()
                    secs.forEach { s -> runCatching { box.addView(shelf(s)) } }
                }
            }
        }.start()
    }

    private fun YtLyricsTitle(t: String) = BtLyrics.cleanTitle(t).take(24)

    /** 네트워크 요청 여러 개를 동시에 (순서 유지) */
    private fun <T, R> pmap(list: List<T>, f: (T) -> R): List<R> {
        if (list.size <= 1) return list.map(f)
        val ex = BtThreads.pool(minOf(6, list.size), "music")
        try {
            return list.map { ex.submit(java.util.concurrent.Callable { f(it) }) }.map { it.get() }
        } finally {
            ex.shutdown()
        }
    }

    /** 빠른 선곡 한 칸: [작은 그림 | 이름] */
    private fun quickRow(id: String, title: String, p: YtApi.Playlist?): View {
        val c = requireContext()
        val r = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = BtUi.rounded(0x26808080, dp(8).toFloat())
            clipToOutline = true
        }
        val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        if (id == YtmPageFragment.LIKED_ID) {
            img.setImageResource(R.drawable.ic_bt_check_circle)
            img.scaleType = ImageView.ScaleType.CENTER
            img.imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            img.background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFF9500.toInt(), 0xFF8E2DE2.toInt())
            )
        } else if (p == null) {
            img.setImageResource(R.drawable.ic_thumb_up)
            img.scaleType = ImageView.ScaleType.CENTER
            img.imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
            img.setBackgroundColor(BtUi.ACCENT)
        } else {
            CoilHelper.loadThumbnail(img, p.thumbnail)
        }
        r.addView(img, LinearLayout.LayoutParams(dp(60), dp(60)))
        r.addView(
            BtUi.text(c, title, 14f, bold = true, lines = 2).apply {
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(10), 0, dp(8), 0)
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        )
        BtUi.clickable(r) { openList(id, title) }
        r.setOnLongClickListener {
            if (id == YtmPageFragment.LIKED_ID) {
                YtmPageFragment.openLiked(requireActivity().supportFragmentManager)
            } else if (p == null) {
                YtListActivity.openLiked(c)
            } else {
                YtListActivity.openPlaylist(c, id, title)
            }
            true
        }
        return FrameLayout(c).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(r, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    /**
     * 나만의 믹스: 믹스 하나 = 카드 하나 (유튜브 뮤직처럼). 시작 곡은 마지막에 들은 곡 · 좋아요 표시한 곡 ·
     * 최근 재생목록의 다른 가수 곡 (가수가 겹치지 않게 최대 6개). 누르면 그 곡에서 시작하는 믹스를 만들어 재생.
     */
    /** 노래 이름만 남긴 비교용 글자 (가수·괄호·[MV] 등 뺌) */
    private fun songKey(title: String) =
        BtLyrics.cleanTitle(title.substringBefore(" | ")).lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "").take(24)

    /** 'apt' 와 'rosébrunomarsapt' 처럼 한쪽이 다른 쪽을 품으면 같은 노래 */
    private fun sameSongKey(a: String, b: String) =
        a == b || (a.length >= 3 && b.length >= 3 && (a.contains(b) || b.contains(a)))

    private fun isJunk(v: YtApi.Video) =
        JUNK_HARD.containsMatchIn(v.title) || JUNK_HARD.containsMatchIn(v.channel.orEmpty()) ||
            // 노래가 아닌 말하는 영상(강의·설명·브이로그)은 믹스 시작 곡이 될 수 없음
            BtMix.isTalk(v.title, v.channel)

    /** 같은 노래(가사·방송·커버 영상)는 처음 것 하나만 */
    private fun dedupeSongs(list: List<YtApi.Video>): List<YtApi.Video> {
        val keys = ArrayList<String>()
        return list.filter { v ->
            val k = songKey(v.title)
            if (keys.any { sameSongKey(it, k) }) false else keys.add(k)
        }
    }

    private fun showMixCards(box: LinearLayout, seeds: List<YtApi.Video>, title: String = "나만의 믹스") {
        val c = requireContext()
        box.addView(BtUi.section(c, title))
        val strip = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), 0)
        }
        val w = if (resources.configuration.smallestScreenWidthDp >= 600) 180 else 150
        // 처음 보이는 믹스 몇 개는 뒤에서 미리 만들어 둠 → 눌렀을 때 '불러오는 중' 없이
        BtMix.prebuild(c, seeds)
        seeds.forEach { v ->
            val t = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6), dp(6), dp(6), dp(10))
            }
            val sq = object : android.widget.FrameLayout(c) {
                override fun onMeasure(a: Int, b: Int) = super.onMeasure(a, a)
            }
            sq.background = BtUi.rounded(0x33808080, dp(14).toFloat())
            sq.clipToOutline = true
            sq.addView(
                ImageView(c).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    CoilHelper.loadThumbnail(this, v.thumbnail)
                },
                android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            )
            // 아래쪽 어둡게 + '믹스' 글자 (유튜브 뮤직 믹스 카드처럼)
            sq.addView(
                View(c).apply {
                    background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0xCC000000.toInt()))
                },
                android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            )
            sq.addView(
                BtUi.text(c, "믹스", 22f, bold = true).apply { setTextColor(Color.WHITE) },
                android.widget.FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.START or Gravity.BOTTOM).apply { setMargins(dp(10), 0, 0, dp(8)) }
            )
            sq.addView(
                ImageView(c).apply {
                    setImageResource(R.drawable.ic_play_arrow)
                    imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
                    background = BtUi.rounded(BtUi.ACCENT, dp(20).toFloat())
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                },
                android.widget.FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(8), dp(8)) }
            )
            t.addView(sq, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            // 곡 이름이 영어로 왔어도 내 언어로 ('A Love Cliché 믹스' → '흔해 빠진 사랑 노래 믹스')
            val vUrl = "https://www.youtube.com/watch?v=" + v.id
            val mixName = { "${BtLyrics.displayTitle(BtTitles.shown(vUrl, v.title) ?: v.title).take(18)} 믹스" }
            val nameView = BtUi.text(c, mixName(), 15f, bold = true, lines = 1).apply {
                setPadding(dp(2), dp(8), dp(2), 0)
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            t.addView(nameView)
            BtTitles.want(vUrl, v.title) { nameView.text = mixName() }
            t.addView(
                BtUi.text(c, "${BtLyrics.cleanArtist(v.channel) ?: ""} 외", 13f, alpha = 0.65f, lines = 1).apply {
                    setPadding(dp(2), 0, dp(2), 0)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
            )
            BtUi.clickable(t) { YtmPageFragment.openMix(requireActivity().supportFragmentManager, v) }
            strip.addView(t, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        }
        box.addView(
            BtHScroll(c).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            }
        )
    }

    /** 음악 재생목록 고른 결과를 폰에 저장 (다음 실행 때 바로) */
    private fun saveMusicLists(c: android.content.Context, m: Map<String, List<String>>) {
        val o = org.json.JSONObject()
        m.forEach { (k, v) -> o.put(k, org.json.JSONArray(v)) }
        c.getSharedPreferences("bt_music_lists", 0).edit().putString("m", o.toString()).apply()
        DriveMusicSync.markDirty(c)
    }

    private fun loadMusicLists(c: android.content.Context): Map<String, List<String>>? = runCatching {
        val o = org.json.JSONObject(c.getSharedPreferences("bt_music_lists", 0).getString("m", null) ?: return null)
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } } }
    }.getOrNull()

    /** '내 보관함에 있는 음악 · 더보기' 로 연 전체 화면 (곡 목록을 열거나 재생하면 닫음) */
    private var moreDialog: android.app.Dialog? = null

    /** '내 보관함에 있는 음악' 전체: 위 줄과 같은 칸을 바둑판으로 (유튜브 뮤직 보관함처럼) */
    private fun showAllLibraryMusic(list: List<Triple<String, String, YtApi.Playlist?>>, music: Map<String, List<String>>?) {
        val a = activity ?: return
        moreDialog?.dismiss()
        val d = android.app.Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar)
        val bg = org.schabi.newpipe.util.ThemeHelper.resolveColorFromAttr(a, android.R.attr.colorBackground)
            .takeIf { it != 0 } ?: BtSheet.bg(a)
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            // 앱 화면과 같은 바탕 (테마 색을 그대로 쓰면 회색으로 떠 보였음)
            val appBg = a.window?.decorView?.background?.constantState?.newDrawable()
            if (appBg != null) background = appBg else setBackgroundColor(bg)
        }
        // 맨 위: ← 내 보관함에 있는 음악
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(16), dp(6))
        }
        val back = BtUi.icon(a, R.drawable.ic_arrow_back, 26).apply { setPadding(dp(12), dp(12), dp(12), dp(12)) }
        BtUi.clickable(back) { d.dismiss() }
        bar.addView(back, LinearLayout.LayoutParams(dp(50), dp(50)))
        bar.addView(BtUi.text(a, "내 보관함에 있는 음악", 20f, bold = true).apply { setPadding(dp(8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(bar)
        val grid = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(10), dp(24)) }
        val sw = resources.configuration.screenWidthDp
        val cols = (sw / 180).coerceIn(2, 6)
        var row: LinearLayout? = null
        list.forEachIndexed { i, t ->
            if (i % cols == 0) {
                row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row)
            }
            row!!.addView(tile(t.first, t.second, t.third, music?.get(t.first)), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val rest = (cols - list.size % cols) % cols
        repeat(rest) { row?.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f)) }
        if (music == null) {
            grid.addView(BtUi.text(a, "음악 재생목록을 확인하는 중이에요. 잠시 뒤 다시 열면 더 보여요.", 14f, alpha = 0.6f).apply {
                setPadding(dp(10), dp(12), dp(10), 0)
            })
        }
        root.addView(ScrollView(a).apply { addView(grid) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        d.setContentView(root)
        d.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        a.window?.statusBarColor?.let { d.window?.statusBarColor = it }
        d.setOnDismissListener { if (moreDialog === d) moreDialog = null }
        moreDialog = d
        d.show()
    }

    /** 재생목록 화면 열기 (바로 틀지 않고 곡 목록 · ▶ 로 시작) */
    private fun openList(id: String, title: String) {
        moreDialog?.dismiss()
        val fm = requireActivity().supportFragmentManager
        when (id) {
            YtmPageFragment.LIKED_ID -> YtmPageFragment.openLiked(fm)
            else -> YtmPageFragment.open(fm, YtmPageFragment.ACCOUNT_PREFIX + id, title)
        }
    }

    private fun tile(id: String, title: String, p: YtApi.Playlist?, collage: List<String>? = null): View {
        val c = requireContext()
        val t = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(10))
        }
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(14).toFloat())
            clipToOutline = true
            adjustViewBounds = true
        }
        // 정사각형 앨범 느낌
        val square = object : android.widget.FrameLayout(c) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, w)
        }
        square.addView(img, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (id == YtmPageFragment.LIKED_ID) {
            img.setImageResource(R.drawable.ic_bt_check_circle)
            img.scaleType = ImageView.ScaleType.CENTER
            img.imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            img.background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFF9500.toInt(), 0xFF8E2DE2.toInt())
            )
        } else if (p == null) {
            img.setImageResource(R.drawable.ic_thumb_up)
            img.scaleType = ImageView.ScaleType.CENTER
            img.imageTintList = android.content.res.ColorStateList.valueOf(BtUi.ACCENT)
        } else if (collage != null && collage.size >= 4) {
            // 사진 4장 모음 (유튜브 뮤직 '내 보관함에 있는 음악'처럼)
            val grid = android.widget.GridLayout(c).apply {
                columnCount = 2
                rowCount = 2
                background = BtUi.rounded(0x33808080, dp(14).toFloat())
                clipToOutline = true
            }
            val half = dp(if (resources.configuration.smallestScreenWidthDp >= 600) 84 else 69)
            collage.take(4).forEach { u ->
                grid.addView(
                    ImageView(c).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        CoilHelper.loadThumbnail(this, u)
                    },
                    android.widget.GridLayout.LayoutParams().apply {
                        width = half
                        height = half
                    }
                )
            }
            square.removeView(img)
            square.addView(grid, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            CoilHelper.loadThumbnail(img, p.thumbnail)
        }
        // 오른쪽 아래 재생 동그라미 (누르면 바로 재생, 나머지를 누르면 곡 목록)
        square.addView(
            ImageView(c).apply {
                BtUi.clickable(this) { if (id == YtmPageFragment.LIKED_ID) openList(id, title) else playList(id, title, p?.thumbnail) }
                setImageResource(R.drawable.ic_play_arrow)
                imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(20).toFloat())
                setPadding(dp(8), dp(8), dp(8), dp(8))
            },
            android.widget.FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END or Gravity.BOTTOM).apply {
                setMargins(0, 0, dp(8), dp(8))
            }
        )
        t.addView(square, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        t.addView(BtUi.text(c, title, 16f, bold = true, lines = 2).apply { setPadding(dp(2), dp(8), dp(2), 0) })
        if (p != null) t.addView(BtUi.text(c, "${p.count}곡", 13f, alpha = 0.65f).apply { setPadding(dp(2), 0, dp(2), 0) })

        if (id == YtmPageFragment.LIKED_ID) t.addView(BtUi.text(c, "${BtLikes.songs(c).size}곡", 13f, alpha = 0.65f).apply { setPadding(dp(2), 0, dp(2), 0) })
        BtUi.clickable(t) { openList(id, title) }
        t.setOnLongClickListener {
            if (id == YtmPageFragment.LIKED_ID) {
                YtmPageFragment.openLiked(requireActivity().supportFragmentManager)
            } else if (p == null) {
                YtListActivity.openLiked(c)
            } else {
                YtListActivity.openPlaylist(c, id, title)
            }
            true
        }
        return t
    }

    private fun playList(id: String, title: String, thumb: String?) {
        moreDialog?.dismiss()
        if (busy) return
        busy = true
        val c = requireContext()
        Toast.makeText(c, "'$title' 불러오는 중…", Toast.LENGTH_SHORT).show()
        val app = c.applicationContext
        Thread {
            val r = runCatching {
                val token = YtAccount.tokenBlocking(app) ?: error("다시 로그인해 주세요.")
                val api = YtApi(token)
                if (id == LIKED) api.likedVideos() else api.playlistVideos(id)
            }
            view?.post {
                busy = false
                if (!isAdded) return@post
                r.onSuccess { songs ->
                    MusicResume.play(requireContext(), id, title, thumb ?: songs.firstOrNull()?.thumbnail, songs)
                    showResume()
                    afterPlay()
                }.onFailure {
                    Toast.makeText(requireContext(), AccountActivity.errorText(it), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    companion object {
        private var savedScrollY = 0
        private const val LIKED = "__liked__"
        private const val MIX_MAX = 16
        private var popularCache: List<YtApi.Video>? = null
        // 내가 들은 곡 중에선 노래방·속도 바꾼 영상만 뺌 (커버·가사 영상은 실제로 즐겨 듣는 경우가 많음)
        private val JUNK_HARD = Regex("(?i)karaoke|노래방|sped ?up|slowed|nightcore|1 ?hour|1시간")
        private val JUNK = Regex("(?i)karaoke|노래방|instrumental|inst\\.|lyrics?|가사|cover|커버|sped ?up|slowed|reverb|nightcore|1 ?hour|1시간|loop|반복")
        private var cachedMusicLists: Map<String, List<String>>? = null
        private var recCache: List<YtMusic.Section>? = null
        private var recCacheKey: String? = null
        private var recCacheAt = 0L
        private var mixSeedCache: Pair<String, List<YtApi.Video>>? = null
        private var cachedMusicListsAt = 0L
    }
}
