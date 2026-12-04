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
import android.widget.Switch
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
 * 귤튜브 '음악' 탭: 이어 듣기 카드 + 섞어 듣기 스위치 + 내 재생목록 타일.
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

    private fun dp(v: Int) = BtUi.dp(requireContext(), v)

    /** 태블릿 가로처럼 넓으면 오른쪽에 '지금 재생 중' 칸 */
    private var nowPlaying: NowPlayingPanel? = null
    private fun wide() = resources.configuration.screenWidthDp >= 840

    /** 넓은 화면에서 음악 탭으로 틀면 영상은 작게 접고 오른쪽 칸으로 보여 줌 */
    private fun afterPlay() {
        if (!wide()) return
        val act = activity ?: return
        // 플레이어가 열리며 크게 펼쳐진 뒤에 접어야 해서 조금 기다림
        listOf(700L, 1500L).forEach { d -> view?.postDelayed({ if (isAdded) NowPlayingPanel.collapsePlayer(act) }, d) }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // 화면이 새로 만들어지면 재생목록도 다시 그려야 함 (예전엔 빈 칸으로 남았음)
        shownFor = null
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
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
        outer.addView(android.widget.HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        })
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        mine = root
        outer.addView(root)
        ytm = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        outer.addView(ytm)
        resumeBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        root.addView(resumeBox)

        // 섞어 듣기 스위치
        val shuffleRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
        }
        shuffleRow.addView(BtUi.icon(c, R.drawable.ic_shuffle, 26))
        shuffleRow.addView(
            BtUi.text(c, "섞어서 듣기", 17f, bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(14) }
        )
        val sw = Switch(c).apply { isChecked = MusicResume.shuffleOn(c) }
        sw.setOnCheckedChangeListener { _, on -> MusicResume.setShuffle(c, on) }
        shuffleRow.addView(sw)
        BtUi.clickable(shuffleRow) { sw.toggle() }
        root.addView(shuffleRow)

        body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        root.addView(body)

        selectPage(page)
        val scroll = ScrollView(c).apply { addView(BtUi.centered(c, outer, maxDp = 1100, wrapHeight = true)) }
        if (!wide()) { nowPlaying = null; return scroll }
        // 넓은 화면: [음악 목록 | 지금 재생 중]
        val np = NowPlayingPanel(requireActivity())
        np.onSongChanged = { if (isAdded && view != null) view?.postDelayed({ if (isAdded) showResume() }, 600) }
        nowPlaying = np
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(scroll, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(np.view, LinearLayout.LayoutParams(dp(400), MATCH_PARENT).apply { setMargins(dp(4), dp(10), dp(14), dp(14)) })
        }
    }

    private var pills: List<TextView> = emptyList()

    private fun selectPage(i: Int) {
        page = i
        pills.forEachIndexed { n, t ->
            val on = n == i
            t.background = BtUi.rounded(if (on) BtUi.ACCENT else 0x33808080, dp(22).toFloat())
            t.setTextColor(if (on) Color.BLACK else BtUi.textColor(requireContext()))
        }
        mine.visibility = if (i == 0) View.VISIBLE else View.GONE
        ytm.visibility = if (i == 0) View.GONE else View.VISIBLE
        if (i != 0) loadYtm(when (i) {
            1 -> YtMusic.HOME
            2 -> YtMusic.NEW_RELEASES
            else -> YtMusic.CHARTS
        })
    }

    // ---------- 유튜브 뮤직 (새 릴리스·차트) ----------

    private fun loadYtm(id: String) {
        val c = requireContext()
        ytmCache[id]?.let { showYtm(it); return }
        ytm.removeAllViews()
        ytm.addView(BtUi.text(c, "불러오는 중…", 15f, alpha = 0.6f).apply { setPadding(dp(18), dp(8), dp(18), dp(8)) })
        val app = c.applicationContext
        Thread {
            val r = runCatching { YtMusic.browse(app, id) }
            view?.post {
                if (!isAdded) return@post
                r.onSuccess { ytmCache[id] = it; if (page != 0) showYtm(it) }
                    .onFailure {
                        ytm.removeAllViews()
                        ytm.addView(regionBar())
                        ytm.addView(BtUi.text(c, "불러오지 못했어요: ${it.message}", 15f, alpha = 0.7f).apply {
                            setPadding(dp(18), dp(8), dp(18), dp(8))
                        })
                    }
            }
        }.start()
    }

    /** 맨 위 '위치: 일본 ▾' (유튜브 앱 설정의 '위치'와 같은 것) */
    private fun regionBar(): View {
        val c = requireContext()
        val code = YtMusic.country(c)
        val auto = YtMusic.chosenRegion(c) == null
        val pill = BtUi.text(c, "위치: ${YtMusic.regionName(code)}${if (auto) " (자동)" else ""}  ▾", 14f, bold = true).apply {
            background = BtUi.rounded(0x33808080, dp(18).toFloat())
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        BtUi.clickable(pill) {
            val a = requireActivity()
            BtSheet.show(a, "위치 (사는 나라)") { body, d ->
                body.addView(BtSheet.row(a, null, "자동", "지금 접속한 나라: ${YtMusic.regionName(YtMusic.autoRegion(a))}", checked = auto) {
                    d.dismiss(); YtMusic.setRegion(a, null); ytmCache.clear(); selectPage(page)
                })
                YtMusic.REGIONS.sortedBy { YtMusic.regionName(it) }.forEach { k ->
                    body.addView(BtSheet.row(a, null, YtMusic.regionName(k), null, checked = !auto && k == code) {
                        d.dismiss(); YtMusic.setRegion(a, k); ytmCache.clear(); selectPage(page)
                    })
                }
            }
        }
        // 새로고침 (VPN 등으로 다른 나라에서 접속한 사람이 다시 시도)
        val refresh = BtUi.text(c, "새로고침  ⟳", 14f, bold = true).apply {
            background = BtUi.rounded(0x33808080, dp(18).toFloat())
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        BtUi.clickable(refresh) { ytmCache.clear(); selectPage(page) }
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
        ytm.addView(BtUi.text(c,
            if (page == 3) "차트는 고른 나라의 차트를 그대로 보여 줘요."
            else "둘러보기·새 릴리스는 유튜브가 실제로 접속한 곳(인터넷 위치)을 보고 정해요. 다른 나라 것은 '차트'에서 나라를 골라 보세요.",
            12f, alpha = 0.55f).apply { setPadding(dp(18), 0, dp(18), dp(4)) })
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
                card.addView(BtUi.text(
                    c,
                    "‘$name’에서는 YouTube Music 차트·새 릴리스·둘러보기를 들으려면 YouTube Premium이 있어야 해요.\n" +
                        "'내 음악'의 재생목록과 홈·검색의 뮤직비디오는 Premium 없이도 그대로 들을 수 있어요.\n" +
                        "다른 나라에서(예: VPN) 접속한다면 위의 '위치'에서 그 나라를 고르고 '새로고침'을 눌러 주세요.",
                    15f, alpha = 0.8f
                ))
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

    private val tabletLike get() = resources.configuration.smallestScreenWidthDp >= 600

    /** 유튜브 뮤직처럼 칸마다 모양이 다름: 노래=4줄씩 넘기는 목록, 뮤비=넓은 그림, 아티스트=동그라미, 앨범·재생목록=네모 */
    private fun shelf(sec: YtMusic.Section): View {
        val c = requireContext()
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, dp(4)) }
        val playable = sec.items.filter { it.videoId != null }
        // 머리: 작은 윗글 + 제목 + [모두 재생]
        val head = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(14), dp(8))
        }
        val titles = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        if (sec.strapline.isNotBlank()) titles.addView(BtUi.text(c, sec.strapline.uppercase(), 12f, alpha = 0.6f, lines = 1))
        if (sec.title.isNotBlank()) titles.addView(BtUi.text(c, sec.title, 20f, bold = true, lines = 2))
        head.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (playable.size >= 2) {
            val all = BtUi.text(c, "▶ 모두 재생", 13f, bold = true).apply {
                background = BtUi.rounded(0x00000000, dp(16).toFloat()).apply { setStroke(dp(1), 0x66808080) }
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            BtUi.clickable(all) { playSection(sec, playable.first()) }
            head.addView(all)
        }
        box.addView(head)

        val songs = sec.items.count { it.kind == YtMusic.Kind.SONG }
        val content: View = if (songs * 2 >= sec.items.size) songPages(sec) else {
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), 0, dp(10), 0) }
            sec.items.forEach { item ->
                row.addView(when (item.kind) {
                    YtMusic.Kind.VIDEO -> videoTile(sec, item)
                    YtMusic.Kind.ARTIST -> artistTile(item)
                    YtMusic.Kind.SONG -> squareTile(item) { playSection(sec, item) }
                    else -> squareTile(item, null)
                })
            }
            android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        }
        box.addView(content)
        return box
    }

    /** 노래 칸: 4줄씩 한 묶음, 옆으로 넘김 (유튜브 뮤직 '빠른 선곡'처럼) */
    private fun songPages(sec: YtMusic.Section): View {
        val c = requireContext()
        val colW = if (tabletLike) 380 else 300
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), 0, dp(8), 0) }
        sec.items.chunked(4).forEach { group ->
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            group.forEach { col.addView(songRow(sec, it)) }
            row.addView(col, LinearLayout.LayoutParams(dp(colW), WRAP_CONTENT))
        }
        return android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    private fun songRow(sec: YtMusic.Section, it: YtMusic.Item): View {
        val c = requireContext()
        val r = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        if (it.rank != null) r.addView(BtUi.text(c, it.rank, 15f, bold = true).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(30), WRAP_CONTENT))
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(6).toFloat()); clipToOutline = true
        }
        CoilHelper.loadThumbnail(img, it.thumb)
        r.addView(img, LinearLayout.LayoutParams(dp(52), dp(52)))
        val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        t.addView(BtUi.text(c, it.title, 15f, bold = true, lines = 1).apply { ellipsize = android.text.TextUtils.TruncateAt.END })
        t.addView(BtUi.text(c, it.subtitle, 13f, alpha = 0.65f, lines = 1).apply { ellipsize = android.text.TextUtils.TruncateAt.END })
        r.addView(t, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        BtUi.clickable(r) { if (it.videoId != null) playSection(sec, it) else openYtm(it) }
        return r
    }

    /** 뮤직비디오: 넓은 16:9 그림 */
    private fun videoTile(sec: YtMusic.Section, it: YtMusic.Item): View {
        val c = requireContext()
        val w = if (tabletLike) 300 else 250
        val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(4), dp(6), dp(8)) }
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(12).toFloat()); clipToOutline = true
        }
        CoilHelper.loadThumbnail(img, it.thumb)
        t.addView(img, LinearLayout.LayoutParams(dp(w), dp(w * 9 / 16)))
        t.addView(BtUi.text(c, it.title, 15f, bold = true, lines = 2).apply { setPadding(0, dp(6), 0, 0) }, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        t.addView(BtUi.text(c, it.subtitle, 13f, alpha = 0.65f, lines = 1), LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        BtUi.clickable(t) { if (it.videoId != null) playSection(sec, it) else openYtm(it) }
        return t
    }

    /** 아티스트: 동그라미 */
    private fun artistTile(it: YtMusic.Item): View {
        val c = requireContext()
        val w = if (tabletLike) 160 else 130
        val t = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(4), dp(8), dp(8))
        }
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(w / 2).toFloat()); clipToOutline = true
        }
        CoilHelper.loadAvatar(img, it.thumb)
        t.addView(img, LinearLayout.LayoutParams(dp(w), dp(w)))
        t.addView(BtUi.text(c, it.title, 15f, bold = true, lines = 1).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0)
        }, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        BtUi.clickable(t) { openYtm(it) }
        return t
    }

    /** 앨범·재생목록: 네모 그림 + 오른쪽 아래 재생 동그라미 (누르면 바로 재생, 그림을 누르면 곡 목록) */
    private fun squareTile(it: YtMusic.Item, onPlay: (() -> Unit)?): View {
        val c = requireContext()
        val w = if (tabletLike) 180 else 150
        val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(4), dp(6), dp(8)) }
        val frame = FrameLayout(c)
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(12).toFloat()); clipToOutline = true
        }
        CoilHelper.loadThumbnail(img, it.thumb)
        frame.addView(img, FrameLayout.LayoutParams(dp(w), dp(w)))
        val play = onPlay ?: it.playlistId?.let { pl -> { playPlaylist(pl, it.title, it.thumb) } }
        if (play != null) {
            val btn = ImageView(c).apply {
                setImageResource(R.drawable.ic_play_arrow)
                imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(20).toFloat())
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            BtUi.clickable(btn) { play() }
            frame.addView(btn, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(8), dp(8)) })
        }
        t.addView(frame)
        t.addView(BtUi.text(c, it.title, 15f, bold = true, lines = 2).apply { setPadding(0, dp(6), 0, 0) }, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        t.addView(BtUi.text(c, it.subtitle, 13f, alpha = 0.65f, lines = 1), LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        BtUi.clickable(t) { if (onPlay != null) onPlay() else openYtm(it) }
        return t
    }

    /** 칸 안의 노래들을 이어서 재생 (누른 곡부터) */
    private fun playSection(sec: YtMusic.Section, from: YtMusic.Item) {
        val songs = sec.items.filter { it.videoId != null }
        if (songs.isEmpty()) return
        val start = songs.indexOf(from).coerceAtLeast(0)
        MusicResume.play(
            requireContext(), "ytm:" + sec.title.ifEmpty { "music" }, sec.title.ifEmpty { "유튜브 뮤직" },
            songs.first().thumb, songs.map { YtApi.Video(it.videoId!!, it.title, it.subtitle, it.thumb) },
            start = start, shuffle = false
        )
        showResume()
        afterPlay()
    }

    /** 앨범·재생목록을 곡 목록으로 받아 바로 재생 */
    private fun playPlaylist(playlistId: String, title: String, thumb: String?) {
        if (busy) return
        busy = true
        val c = requireContext()
        Toast.makeText(c, "'$title' 불러오는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching {
                val info = org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(
                    org.schabi.newpipe.extractor.NewPipe.getService(YtAccount.youtubeServiceId),
                    "https://www.youtube.com/playlist?list=$playlistId"
                )
                info.relatedItems.mapNotNull { s ->
                    val id = Regex("[?&]v=([\\w-]{11})").find(s.url)?.groupValues?.get(1) ?: return@mapNotNull null
                    YtApi.Video(id, s.name, s.uploaderName, s.thumbnails.lastOrNull()?.url)
                }
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                busy = false
                if (!isAdded) return@post
                r.onSuccess { songs ->
                    MusicResume.play(requireContext(), "ytm:$playlistId", title, thumb ?: songs.firstOrNull()?.thumbnail, songs, shuffle = false)
                    showResume()
                    afterPlay()
                }.onFailure { Toast.makeText(requireContext(), "불러오지 못했어요: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun openYtm(it: YtMusic.Item) {
        val fm = requireActivity().supportFragmentManager
        val yt = YtAccount.youtubeServiceId
        when {
            it.videoId != null -> MusicResume.play(
                requireContext(), "ytm:" + it.videoId, it.title, it.thumb,
                listOf(YtApi.Video(it.videoId, it.title, it.subtitle, it.thumb)), shuffle = false
            )
            it.playlistId != null -> org.schabi.newpipe.util.NavigationHelper.openPlaylistFragment(
                fm, yt, "https://www.youtube.com/playlist?list=" + it.playlistId, it.title
            )
            it.browseId?.startsWith("VL") == true -> org.schabi.newpipe.util.NavigationHelper.openPlaylistFragment(
                fm, yt, "https://www.youtube.com/playlist?list=" + it.browseId.removePrefix("VL"), it.title
            )
            it.browseId?.startsWith("UC") == true -> org.schabi.newpipe.util.NavigationHelper.openChannelFragment(
                fm, yt, "https://www.youtube.com/channel/" + it.browseId, it.title
            )
            else -> Toast.makeText(requireContext(), "이 항목은 열 수 없어요.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPause() {
        super.onPause()
        nowPlaying?.stop()
    }

    override fun onResume() {
        super.onResume()
        nowPlaying?.start()
        showResume()
        val c = requireContext()
        if (!YtAccount.isLoggedIn(c)) {
            shownFor = null
            showLogin()
        } else if (shownFor != YtAccount.channelTitle(c)) {
            shownFor = YtAccount.channelTitle(c)
            loadPlaylists()
        }
    }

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
        texts.addView(BtUi.text(c, "이어 듣기", 20f, bold = true))
        texts.addView(BtUi.text(c, s.title, 15f, lines = 1).apply { setPadding(0, dp(2), 0, 0) })
        texts.addView(BtUi.text(c, "${s.index + 1}번째 곡 · ${s.songs[s.index].title}", 13f, alpha = 0.7f, lines = 1))
        card.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
        card.addView(ImageView(c).apply {
            setImageResource(R.drawable.ic_play_arrow)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        BtUi.clickable(card) { MusicResume.resume(c); afterPlay() }
        resumeBox.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(14), dp(8), dp(14), dp(4))
        })
    }

    // ---------- 재생목록 타일 ----------

    private fun showLogin() {
        val c = requireContext()
        body.removeAllViews()
        body.addView(BtUi.text(c, "구글 계정으로 로그인하면 내 유튜브 재생목록이 여기에 나와요.", 16f, alpha = 0.8f).apply {
            setPadding(dp(18), dp(8), dp(18), dp(12))
        })
        val btn = BtUi.text(c, "구글 계정으로 로그인", 18f, bold = true).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, dp(28).toFloat())
            minHeight = dp(56)
        }
        BtUi.clickable(btn) { AccountActivity.open(requireActivity()) }
        // 넓은 화면에서 버튼이 끝까지 늘어나지 않게
        val w = minOf(resources.configuration.screenWidthDp - 36, 480)
        body.addView(btn, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT).apply {
            setMargins(dp(18), 0, dp(18), 0)
        })
    }

    private fun loadPlaylists() {
        val c = requireContext()
        val who = YtAccount.channelTitle(c)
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
                if (view == null || !isAdded) { shownFor = null; return@post }
                if (r.isFailure && cached != null) return@post   // 받아 둔 목록은 그대로
                showPlaylists(r)
            }
        }.start()
    }

    private fun showPlaylists(r: Result<List<YtApi.Playlist>>) {
        if (!isAdded) return
        val c = requireContext()
        body.removeAllViews()
        val lists = r.getOrElse {
            shownFor = null
            body.addView(BtUi.text(c, AccountActivity.errorText(it) + "\n눌러서 다시 불러오기 ⟳", 15f, alpha = 0.7f).apply {
                setPadding(dp(18), dp(8), dp(18), dp(8))
                setOnClickListener { shownFor = YtAccount.channelTitle(c); loadPlaylists() }
            })
            return
        }
        // 맨 앞에 '좋아요 표시한 동영상'
        val tiles = ArrayList<Triple<String, String, YtApi.Playlist?>>()
        tiles += Triple(LIKED, "좋아요 표시한 동영상", null)
        lists.forEach { tiles += Triple(it.id, it.title, it) }

        // 1) 빠른 선곡: 작은 줄 바둑판 (스포티파이 첫 화면처럼) — 위 8개
        val contentDp = minOf(resources.configuration.screenWidthDp - (if (wide()) 420 else 0), 1100)
        val qcols = if (contentDp >= 700) 4 else 2
        body.addView(BtUi.section(c, "빠른 선곡"))
        val quick = tiles.take(8)
        var row: LinearLayout? = null
        quick.forEachIndexed { i, t ->
            if (i % qcols == 0) {
                row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(12), 0) }
                body.addView(row)
            }
            row!!.addView(quickRow(t.first, t.second, t.third), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val rest = (qcols - quick.size % qcols) % qcols
        repeat(rest) { row!!.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f)) }

        // 2) 내 재생목록: 옆으로 넘기는 큰 앨범 줄 (유튜브 뮤직처럼)
        body.addView(BtUi.section(c, "내 재생목록"))
        body.addView(BtUi.text(c, "누르면 재생 · 꾹 누르면 곡 목록", 13f, alpha = 0.55f).apply {
            setPadding(dp(18), 0, dp(18), dp(6))
        })
        val w = if (resources.configuration.smallestScreenWidthDp >= 600) 180 else 150
        val strip = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), 0, dp(10), 0) }
        tiles.forEach { t -> strip.addView(tile(t.first, t.second, t.third), LinearLayout.LayoutParams(dp(w), WRAP_CONTENT)) }
        body.addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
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
        if (p == null) {
            img.setImageResource(R.drawable.ic_thumb_up)
            img.scaleType = ImageView.ScaleType.CENTER
            img.imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
            img.setBackgroundColor(BtUi.ACCENT)
        } else CoilHelper.loadThumbnail(img, p.thumbnail)
        r.addView(img, LinearLayout.LayoutParams(dp(60), dp(60)))
        r.addView(BtUi.text(c, title, 14f, bold = true, lines = 2).apply {
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(10), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        BtUi.clickable(r) { playList(id, title, p?.thumbnail) }
        r.setOnLongClickListener {
            if (p == null) YtListActivity.openLiked(c) else YtListActivity.openPlaylist(c, id, title)
            true
        }
        return FrameLayout(c).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(r, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun tile(id: String, title: String, p: YtApi.Playlist?): View {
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
        if (p == null) {
            img.setImageResource(R.drawable.ic_thumb_up)
            img.scaleType = ImageView.ScaleType.CENTER
            img.imageTintList = android.content.res.ColorStateList.valueOf(BtUi.ACCENT)
        } else {
            CoilHelper.loadThumbnail(img, p.thumbnail)
        }
        // 오른쪽 아래 재생 동그라미
        square.addView(ImageView(c).apply {
            setImageResource(R.drawable.ic_play_arrow)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, dp(20).toFloat())
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }, android.widget.FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END or Gravity.BOTTOM).apply {
            setMargins(0, 0, dp(8), dp(8))
        })
        t.addView(square, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        t.addView(BtUi.text(c, title, 16f, bold = true, lines = 2).apply { setPadding(dp(2), dp(8), dp(2), 0) })
        if (p != null) t.addView(BtUi.text(c, "${p.count}곡", 13f, alpha = 0.65f).apply { setPadding(dp(2), 0, dp(2), 0) })

        BtUi.clickable(t) { playList(id, title, p?.thumbnail) }
        t.setOnLongClickListener {
            if (p == null) YtListActivity.openLiked(c) else YtListActivity.openPlaylist(c, id, title)
            true
        }
        return t
    }

    private fun playList(id: String, title: String, thumb: String?) {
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
        private const val LIKED = "__liked__"
    }
}
