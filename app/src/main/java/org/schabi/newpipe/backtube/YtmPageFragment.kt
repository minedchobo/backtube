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
    private val ui by lazy {
        YtmUi(this) {
            NowPlayingPanel.collapsePlayerIfWide(requireActivity())
            // 목록의 ▶ 표시를 지금 곡으로
            // (새 목록을 틀 땐 플레이어가 늦게 바뀌어 한 번 더)
            for (ms in longArrayOf(900, 2500)) view?.postDelayed({ if (isAdded && view != null) pageData?.let { show(it) } }, ms)
        }.also { it.openMixAsList = false; it.openPlayerOnPlay = false; it.autoMix = { browseId == null }; it.artistPlay = { item -> playArtist(item) } }
    }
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
        return object : ScrollView(c) {
            // 손가락을 대는 순간 그 곡 정보를 받기 시작 (누를 때쯤 거의 다 받아져 있음)
            override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) runCatching { BtMusicPrefetch.touchRows(c.applicationContext, prefetchRows, ev.rawX, ev.rawY) }
                return super.onInterceptTouchEvent(ev)
            }
        }.apply {
            setOnScrollChangeListener { _, _, _, _, _ -> BtMusicPrefetch.later(prefetchVisible, 500) }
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
        main.removeCallbacks(markerTick)
        main.postDelayed(markerTick, 1500)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(markerTick)
    }

    private fun playingId(): String? = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull
        ?.playQueue?.item?.url?.let { YtApi.videoIdFromUrl(it) }

    /** 그린 때의 지금 곡 — 곡이 저절로 넘어가도 목록의 ▶ 표시가 따라가게 */
    private var drawnPlayingId: String? = null
    private val markerTick = object : Runnable {
        override fun run() {
            if (!isAdded || view == null) return
            val p = pageData
            val now = playingId()
            if (p != null && !p.header.isArtist && now != drawnPlayingId &&
                p.tracks.any { it.videoId == now || it.videoId == drawnPlayingId }
            ) {
                show(p)
            }
            main.postDelayed(this, 1500)
        }
    }

    private fun loading(): TextView = BtUi.text(requireContext(), "불러오는 중…", 15f, alpha = 0.6f).apply {
        setPadding(dp(18), dp(20), dp(18), dp(20)); gravity = Gravity.CENTER
    }

    private fun bg(work: () -> Unit) = Thread(work).start()

    // ---------------- 아티스트 · 앨범 · 재생목록 ----------------

    private fun load(id: String) {
        if (id == LIKED_ID) { likedPage().let { pageData = it; show(it) }; return }
        if (id == HISTORY_ID) { historyPage().let { pageData = it; show(it) }; return }
        if (id.startsWith(ACCOUNT_PREFIX)) { loadAccountList(id.removePrefix(ACCOUNT_PREFIX)); return }
        if (id.startsWith(MIX_PREFIX)) { loadMix(id.removePrefix(MIX_PREFIX)); return }
        if (id.startsWith(SEC_PREFIX)) {
            val sec = sections[id.removePrefix(SEC_PREFIX)] ?: return
            val songs = sec.items.filter { it.videoId != null }
            val p = YtMusic.Page(YtMusic.Header(sec.title, songs.mapNotNull { it.subtitle.substringBefore(" • ").substringBefore(" · ").ifBlank { null } }.distinct().take(4).joinToString(", "),
                "${songs.size}곡", songs.firstOrNull()?.thumb, null, null, null, null, false), songs, emptyList())
            pageData = p; show(p)
            return
        }
        pageData?.let { show(it); return }
        // 조금 전에 연 화면이면 기다리지 않고 바로
        cachedPage(id)?.let { pageData = it; show(it); return }
        body.removeAllViews()
        body.addView(loading())
        val app = requireContext().applicationContext
        bg {
            // 재생목록: 유튜브 재생목록 쪽도 동시에 받아 둠 (유튜브 뮤직이 곡을 안 주면 차례로 받느라 두 배 걸리던 것)
            val ytF = if (id.startsWith("VL")) ytPool.submit<Pair<String, List<YtMusic.Item>>> {
                YtMusic.youtubePlaylist(app, id.removePrefix("VL"))
            } else null
            val r = runCatching {
                val p = YtMusic.page(app, id)
                // 유튜브 뮤직이 곡 목록을 안 줄 때가 있음(일부 재생목록) → 유튜브 재생목록에서 곡을 받아 채움
                if (!p.header.isArtist && p.tracks.isEmpty() && ytF != null) {
                    // (한국 등 Premium 전용 지역에선 유튜브 뮤직이 재생목록도 안 줌) → 유튜브 재생목록 페이지에서
                    val (name, tr) = ytF.get(25, java.util.concurrent.TimeUnit.SECONDS)
                    p.copy(header = p.header.copy(title = p.header.title.ifBlank { name }, thumb = p.header.thumb ?: tr.firstOrNull()?.thumb,
                        subtitle = p.header.subtitle.ifBlank { "${tr.size}곡" }), tracks = tr)
                } else p
            }
            main.post {
                if (!isAdded || view == null) return@post
                r.onSuccess { pageData = it; putPage(id, it); show(it) }.onFailure {
                    body.removeAllViews()
                    body.addView(BtUi.text(requireContext(), "불러오지 못했어요.\n${BtErrors.friendly(it.message)}", 15f, alpha = 0.7f).apply {
                        setPadding(dp(18), dp(20), dp(18), dp(20))
                    })
                }
            }
        }
    }

    /** 미리 받기용: 화면의 곡 줄과 그 영상 id */
    private val prefetchRows = ArrayList<Pair<View, String>>()
    private val prefetchVisible = Runnable { context?.let { BtMusicPrefetch.visibleRows(it.applicationContext, prefetchRows) } }

    private fun show(p: YtMusic.Page) {
        drawnPlayingId = playingId()
        body.removeAllViews()
        prefetchRows.clear()
        if (p.header.title.isNotBlank()) setTitle(p.header.title)
        if (p.header.isArtist) artistHeader(p) else listHeader(p)
        if (p.tracks.isNotEmpty()) {
            val sec = YtMusic.Section(p.header.title, p.tracks)
            body.addView(View(requireContext()), LinearLayout.LayoutParams(1, dp(6)))
            p.tracks.forEachIndexed { i, t ->
                val row = numberedRow(sec, t, i + 1)
                t.videoId?.let { prefetchRows += row to it }
                body.addView(row)
            }
            // 처음 보이는 곡들 + 첫 곡(▶ 로 틀 곡)은 바로
            p.tracks.firstOrNull()?.videoId?.let { BtMusicPrefetch.video(requireContext().applicationContext, it, force = true) }
            BtMusicPrefetch.later(prefetchVisible, 700)
        }
        p.sections.forEach { runCatching { body.addView(ui.shelf(it)) } }
    }

    /** 아티스트 이름이 글에 있는지 — 'Yorushika(ヨルシカ)' 는 Yorushika · ヨルシカ 둘 다 */
    private fun byArtist(artist: String, text: String): Boolean {
        fun n(x: String) = x.lowercase().replace(Regex("""[\s\p{Punct}]"""), "")
        val t = n(text)
        return (artist.split('(', ')', '（', '）', '/', '、', ',') + artist).map { n(it) }.filter { it.length >= 2 }.any { t.contains(it) }
    }

    /** 아티스트 화면에서 곡을 누르면: 그 곡부터 이 아티스트 노래를 섞은 믹스 (가끔 비슷한 곡) */
    private fun playArtist(from: YtMusic.Item): Boolean {
        val p = pageData ?: return false
        if (!p.header.isArtist) return false
        val vid = from.videoId ?: return false
        val h = p.header
        val key = "artist:" + (h.channelId ?: browseId ?: h.title)
        // 이미 이 아티스트 믹스를 듣는 중이고 그 곡이 들어 있으면 그 곡으로 넘기기만
        if (MusicResume.jumpInPlaying(key, vid)) return true
        // 이 아티스트 곡만 (아티스트 화면에 섞여 오는 남의 커버·모음 영상은 빼고)
        val all = (topSongs.orEmpty() + p.sections.flatMap { it.items })
            .filter { it.videoId != null && (it.kind == YtMusic.Kind.SONG || it.kind == YtMusic.Kind.VIDEO) &&
                byArtist(h.title, it.title + " " + it.subtitle) }
        fun v(i: YtMusic.Item) = org.schabi.newpipe.ytaccount.YtApi.Video(i.videoId!!, i.title, h.title, i.thumb)
        val albums = p.sections.flatMap { it.items }.filter { it.browseId?.startsWith("MPRE") == true }.distinctBy { it.browseId }
        BtMix.startArtist(requireActivity(), key, h.title, h.thumb, v(from), all.map { v(it) }, albums, openScreen = false)
        return true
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
            // 이 화면에서 바로 구독 (채널 화면으로 넘어가지 않음). 구독한 아티스트는 믹스·음악 홈에 더 자주
            val ch = h.channelId ?: browseId
            var subbed = false
            fun paintSub() {
                subBtn.text = if (subbed) "구독중" else "구독  " + (h.subscribers ?: "")
                subBtn.setTextColor(if (subbed) Color.WHITE else Color.BLACK)
                subBtn.background = if (subbed) BtUi.rounded(0x00000000, dp(22).toFloat()).apply { setStroke(dp(1), 0x88FFFFFF.toInt()) }
                    else BtUi.rounded(Color.WHITE, dp(22).toFloat())
            }
            val app0 = c.applicationContext
            if (ch != null) bg {
                val s = BtArtists.isSubscribed(app0, ch)
                main.post { if (isAdded) { subbed = s; paintSub() } }
            }
            BtUi.clickable(subBtn) {
                ch ?: return@clickable
                subbed = !subbed
                paintSub()
                subBtn.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80).withEndAction {
                    subBtn.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                }.start()
                val on = subbed
                val song = top?.items?.firstOrNull { it.videoId != null }?.let {
                    org.schabi.newpipe.ytaccount.YtApi.Video(it.videoId!!, it.title, h.title, it.thumb)
                }
                val artist = BtArtists.Artist(ch, h.title, h.thumb, song)
                Thread { runCatching { BtArtists.setSubscribed(app0, artist, on) } }.start()
                Toast.makeText(c, if (on) "'${h.title}' 구독했어요. 믹스에 이 아티스트 노래가 더 자주 나와요." else "구독을 취소했어요.", Toast.LENGTH_SHORT).show()
            }
            row.addView(subBtn)
        }
        row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        if (h.radioPlaylistId != null) {
            val radio = iconBtn(R.drawable.ic_radio, 30, false)
            // 라디오 = 믹스 (인기곡 첫 곡에서 시작, 없으면 유튜브 라디오 재생목록)
            BtUi.clickable(radio) {
                val first = top?.items?.firstOrNull()
                if (first?.videoId != null) BtMix.start(requireActivity(), first.videoId, first.title, h.title, first.thumb)
                else ui.playPlaylist(h.radioPlaylistId, h.title + " 라디오", h.thumb)
            }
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
                val ytm = YtMusic.search(app, h.title, YtMusic.FILTER_VIDEOS).firstOrNull()?.items.orEmpty().filter { it.videoId != null }
                // 'Yorushika(ヨルシカ)' 처럼 괄호 속 다른 이름이 있으면 둘 중 하나만 맞아도 (예전엔 통째로 비교해 못 찾고 남의 커버 영상이 인기곡에 떴음)
                var l = ytm.filter { byArtist(h.title, it.subtitle) }
                // 한국 등 로그인 없이는 유튜브 뮤직 결과가 몇 개 안 옴 (뉴진스 → 1곡) → 일반 유튜브의 뮤직비디오·음원으로 채움
                if (l.size < 6) {
                    val yt = runCatching { youtubeSongs(h.title) }.getOrDefault(emptyList()).filter {
                        byArtist(h.title, it.title + " " + it.subtitle)
                    }
                    val have = HashSet<String>()
                    l = (yt + l).filter { have.add(it.videoId!!) }
                }
                l.ifEmpty { ytm.filter { byArtist(h.title, it.title + " " + it.subtitle) } }.take(12).map { it.copy(kind = YtMusic.Kind.SONG) }
            }
            main.post {
                if (!isAdded || view == null) return@post
                val items = r.getOrNull().orEmpty()
                if (r.isSuccess) topSongs = items
                if (items.isNotEmpty()) {
                    val sec = YtMusic.Section("인기곡", items)
                    top = sec
                    topBox.addView(ui.shelf(sec))
                    // 구독한 아티스트면 대표곡을 기억 (음악 홈의 '아티스트 믹스' 카드)
                    val chId = h.channelId ?: browseId
                    items.firstOrNull { it.videoId != null }?.let { f ->
                        if (chId != null) BtArtists.updateSong(app, chId, org.schabi.newpipe.ytaccount.YtApi.Video(f.videoId!!, f.title, h.title, f.thumb))
                    }
                }
            }
        }
    }

    /** 앨범·재생목록 머리 (스포티파이처럼): 큰 그림 · 제목 · 가수 · 앨범 정보 · 공유 ⋮ … 셔플 ▶ */
    private var shuffleOn = false

    private fun listHeader(p: YtMusic.Page) {
        val c = requireContext()
        val h = p.header
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(4))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x55FF9500, 0x00000000))
        }
        val side = (resources.displayMetrics.widthPixels / resources.displayMetrics.density * 0.66f).toInt().coerceIn(180, 300)
        val art = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(6).toFloat()); clipToOutline = true; elevation = dp(10).toFloat()
        }
        if (browseId == LIKED_ID && h.thumb == null) {
            art.setImageResource(R.drawable.ic_bt_check_circle)
            art.imageTintList = ColorStateList.valueOf(Color.WHITE)
            art.setPadding(dp(50), dp(50), dp(50), dp(50))
            art.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFFFF9500.toInt(), 0xFF8E2DE2.toInt())).apply { cornerRadius = dp(6).toFloat() }
        } else CoilHelper.loadThumbnail(art, h.thumb)
        col.addView(art, LinearLayout.LayoutParams(dp(side), dp(side)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(18) })
        col.addView(BtUi.text(c, h.title.ifEmpty { titleArg }, 26f, bold = true, lines = 2).apply { ellipsize = TextUtils.TruncateAt.END; setTextColor(BtUi.textColor(c)) })
        if (h.subtitle.isNotBlank()) col.addView(BtUi.text(c, h.subtitle, 15f, bold = true, alpha = 0.9f, lines = 2).apply { setPadding(0, dp(8), 0, 0); setTextColor(BtUi.textColor(c)) })
        if (h.second.isNotBlank()) col.addView(BtUi.text(c, h.second, 13f, alpha = 0.6f, lines = 2).apply { setPadding(0, dp(4), 0, 0) })

        val songs = p.tracks.filter { it.videoId != null }
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, dp(6)) }
        fun small(res: Int) = ImageView(c).apply {
            setImageResource(res); imageTintList = ColorStateList.valueOf(BtUi.textColor(c)); alpha = 0.85f
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val share = small(R.drawable.ic_share)
        BtUi.clickable(share) {
            val url = when {
                browseId == LIKED_ID -> null
                browseId?.startsWith(ACCOUNT_PREFIX + org.schabi.newpipe.ytaccount.DeviceLists.PREFIX) == true -> null
                browseId?.startsWith(ACCOUNT_PREFIX) == true -> "https://www.youtube.com/playlist?list=" + browseId!!.removePrefix(ACCOUNT_PREFIX)
                browseId?.startsWith("VL") == true -> "https://music.youtube.com/playlist?list=" + browseId!!.removePrefix("VL")
                browseId != null -> "https://music.youtube.com/browse/$browseId"
                else -> null
            } ?: return@clickable
            startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, url); putExtra(android.content.Intent.EXTRA_SUBJECT, h.title)
            }, "공유"))
        }
        if (browseId != LIKED_ID && browseId != HISTORY_ID && browseId?.startsWith(ACCOUNT_PREFIX + org.schabi.newpipe.ytaccount.DeviceLists.PREFIX) != true) row.addView(share, LinearLayout.LayoutParams(dp(46), dp(46)))
        val more = small(R.drawable.ic_more_vert)
        BtUi.clickable(more) {
            val a = requireActivity()
            BtSheet.show(a, h.title) { body, d ->
                if (browseId == HISTORY_ID) body.addView(BtSheet.row(a, R.drawable.ic_delete, "음악 기록 모두 지우기", "영상 기록은 그대로") {
                    d.dismiss()
                    androidx.appcompat.app.AlertDialog.Builder(a).setMessage("최근 들은 음악 기록을 모두 지울까요?")
                        .setPositiveButton("지우기") { _, _ ->
                            BtMusicHistory.clear(a)
                            historyPage().let { pageData = it; show(it) }
                        }
                        .setNegativeButton("취소", null).show()
                })
                songs.firstOrNull()?.let { f ->
                    body.addView(BtSheet.row(a, R.drawable.ic_radio, "믹스 시작", "이 목록 첫 곡과 비슷한 노래로") {
                        d.dismiss(); BtMix.start(a, f.videoId!!, f.title, f.subtitle.substringBefore(" · "), f.thumb)
                    })
                }
                if (songs.isNotEmpty() && org.schabi.newpipe.player.helper.PlayerHolder.getInstance().isPlayQueueReady) {
                    body.addView(BtSheet.row(a, R.drawable.ic_playlist_add, "재생목록 맨 끝에 모두 추가", "${songs.size}곡") {
                        d.dismiss(); songs.forEach { s -> BtQueue.addToEnd(a, YtApi.Video(s.videoId!!, s.title, s.subtitle.substringBefore(" · "), s.thumb)) }
                    })
                }
                if (h.channelId != null || h.subtitle.isNotBlank()) {
                    val who = h.subtitle.split(" • ", " · ").map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.matches(Regex("\\d{4}")) && it !in listOf("앨범", "Album", "싱글", "Single", "EP", "재생목록", "Playlist") }
                    if (who != null) body.addView(BtSheet.row(a, R.drawable.ic_person, "아티스트로 이동하기", who) {
                        d.dismiss(); openArtistByName(a, who)
                    })
                }
                body.addView(BtSheet.row(a, R.drawable.ic_bt_timer, "수면 타이머", null) { d.dismiss(); BtAudio.showSleepSheet(a) })
            }
        }
        row.addView(more, LinearLayout.LayoutParams(dp(46), dp(46)))
        row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        val shuffle = small(R.drawable.ic_shuffle).apply { setPadding(dp(11), dp(11), dp(11), dp(11)) }
        fun paintShuffle() {
            shuffle.imageTintList = ColorStateList.valueOf(if (shuffleOn) BtUi.ACCENT else BtUi.textColor(c))
            shuffle.alpha = if (shuffleOn) 1f else 0.85f
        }
        paintShuffle()
        BtUi.clickable(shuffle) {
            shuffleOn = !shuffleOn; paintShuffle()
            android.widget.Toast.makeText(c, if (shuffleOn) "섞어서 재생" else "순서대로 재생", android.widget.Toast.LENGTH_SHORT).show()
        }
        row.addView(shuffle, LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginEnd = dp(10) })
        val play = ImageView(c).apply {
            setImageResource(R.drawable.ic_play_arrow)
            imageTintList = ColorStateList.valueOf(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, dp(30).toFloat())
            setPadding(dp(14), dp(14), dp(14), dp(14))
            elevation = dp(4).toFloat()
        }
        BtUi.clickable(play) {
            if (songs.isNotEmpty()) {
                MusicResume.play(c, "ytm:" + (browseId ?: h.title), h.title, h.thumb ?: songs.first().thumb,
                    songs.map { YtApi.Video(it.videoId!!, it.title, it.subtitle.substringBefore(" · ").ifBlank { null }, it.thumb) },
                    shuffle = shuffleOn)
                NowPlayingPanel.collapsePlayerIfWide(requireActivity())
            } else h.playPlaylistId?.let { ui.playPlaylist(it, h.title, h.thumb) }
        }
        row.addView(play, LinearLayout.LayoutParams(dp(60), dp(60)))
        col.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(col)
        if (browseId == LIKED_ID && songs.isEmpty()) {
            body.addView(BtUi.text(c, "아직 없어요.\n음악 재생 화면에서 곡 이름 옆 ⊕ 를 누르면 여기에 모여요.", 15f, alpha = 0.7f).apply {
                gravity = Gravity.CENTER; setPadding(dp(24), dp(30), dp(24), dp(30))
            })
        }
    }

    /** 곡 목록 한 줄. 앨범은 그림 없이 (스포티파이처럼), 재생목록은 그림과 함께 */
    private fun numberedRow(sec: YtMusic.Section, it: YtMusic.Item, n: Int): View =
        ui.songRow(sec, it.copy(rank = null), showArt = browseId?.startsWith("MPRE") != true)

    /** 믹스 목록 화면 (만들어서 보여 주고 ▶ 로 재생) */
    private fun loadMix(arg: String) {
        pageData?.let { show(it); return }
        val f = arg.split('	')
        val seedId = f.getOrNull(0) ?: return
        val t = f.getOrNull(1).orEmpty(); val who = f.getOrNull(2)?.ifEmpty { null }; val th = f.getOrNull(3)?.ifEmpty { null }
        body.removeAllViews()
        body.addView(loading())
        val app = requireContext().applicationContext
        bg {
            val r = runCatching { BtMix.build(app, seedId, t, who, th) }
            main.post {
                if (!isAdded || view == null) return@post
                val vids = r.getOrDefault(emptyList())
                val tracks = vids.map { YtMusic.Item(it.title, it.channel ?: "", it.thumbnail, it.id, null, null, YtMusic.Kind.SONG) }
                val names = vids.mapNotNull { v ->
                    BtLyrics.cleanArtist(BtTitles.channelName("https://www.youtube.com/watch?v=" + v.id, v.channel))
                }.distinct().take(4).joinToString(", ")
                val p = YtMusic.Page(YtMusic.Header(titleArg, names, "믹스 · ${vids.size}곡", th, null, null, null, null, false), tracks, emptyList())
                pageData = p; show(p)
            }
        }
    }

    /** 내 유튜브 재생목록 (계정) — 바로 틀지 않고 곡 목록 · ▶ */
    private fun loadAccountList(plId: String) {
        pageData?.let { show(it); return }
        body.removeAllViews()
        body.addView(loading())
        val app = requireContext().applicationContext
        bg {
            val r = runCatching {
                val api = org.schabi.newpipe.ytaccount.YtApi(org.schabi.newpipe.ytaccount.YtAccount.tokenBlocking(app) ?: error("로그인이 필요해요"))
                if (plId == "__liked__") api.likedVideos() else api.playlistVideos(plId)
            }
            main.post {
                if (!isAdded || view == null) return@post
                r.onSuccess { vids ->
                    val tracks = vids.map { YtMusic.Item(it.title, it.channel ?: "", it.thumbnail, it.id, null, null, YtMusic.Kind.SONG) }
                    val total = vids.size
                    val p = YtMusic.Page(YtMusic.Header(titleArg, "${total}곡", "내 재생목록", vids.firstOrNull()?.thumbnail, null, null, null, null, false), tracks, emptyList())
                    pageData = p; show(p)
                }.onFailure {
                    body.removeAllViews()
                    body.addView(BtUi.text(requireContext(), "불러오지 못했어요.\n${BtErrors.friendly(it.message)}", 15f, alpha = 0.7f).apply { setPadding(dp(18), dp(20), dp(18), dp(20)) })
                }
            }
        }
    }

    /** 최근 들은 음악 (음악 재생 기록) — 곡마다 '가수 · 들은 날' */
    private fun historyPage(): YtMusic.Page {
        val l = BtMusicHistory.list(requireContext())
        val tracks = l.map { e ->
            YtMusic.Item(e.title, listOfNotNull(e.artist, BtMusicHistory.dateText(e.at)).joinToString(" · "), e.thumb, e.id, null, null, YtMusic.Kind.SONG)
        }
        return YtMusic.Page(
            YtMusic.Header("최근 들은 음악", "${l.size}곡", "음악 화면에서 들은 노래", l.firstOrNull()?.thumb, null, null, null, null, false),
            tracks, emptyList())
    }

    /** 좋아요 표시한 곡 (폰에 저장된 것) */
    private fun likedPage(): YtMusic.Page {
        val songs = BtLikes.songs(requireContext())
        val tracks = songs.map { YtMusic.Item(it.title, it.channel ?: "", it.thumbnail, it.id, null, null, YtMusic.Kind.SONG) }
        return YtMusic.Page(
            YtMusic.Header("좋아요 표시한 곡", "${songs.size}곡", "⊕ 를 눌러 모은 노래", null, null, null, null, null, false),
            tracks, emptyList())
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
        body.addView(BtHScroll(c).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) })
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
                    if (f == null) {
                        // 전체: 노래(음악 영상) 목록을 맨 위에 쭉, 그 아래 유튜브 뮤직 결과(최상위·아티스트·앨범…)
                        val songsF = java.util.concurrent.Executors.newSingleThreadExecutor().submit<List<YtMusic.Item>> {
                            runCatching { youtubeSongs(q) }.getOrDefault(emptyList())
                        }
                        val ytm = runCatching { YtMusic.search(app, q) }.getOrDefault(emptyList())
                        var songs = runCatching { songsF.get(20, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(emptyList())
                        // '팝송'·'발라드'·'드라이브' 같은 큰 장르·분위기: 곡 검색엔 모음 영상(1시간짜리)만 나와 노래가 거의 없음
                        // → 그 장르 재생목록들에 든 곡을 모아 보여 줌
                        if (songs.size < 10) songs = songs + runCatching { genreSongs(q, songs.mapNotNull { it.videoId }.toSet()) }.getOrDefault(emptyList())
                        val podcast = Regex("(?i)에피소드|episode|팟캐스트|podcast|エピソード|ポッドキャスト")
                        val rest = ytm.map { sec ->
                            sec.copy(items = sec.items.filter {
                                !podcast.containsMatchIn(it.subtitle) && !(it.videoId != null && BtMix.isTalk(it.title, it.subtitle))
                            })
                        }
                            .filter { it.items.isNotEmpty() }
                        // '뉴진스'처럼 가수·앨범을 찾은 거면 그 최상위 결과를 노래 목록보다 먼저 (스포티파이처럼)
                        val topFirst = rest.filter { sec ->
                            sec.title == "최상위 결과" && sec.items.firstOrNull()?.kind in
                                listOf(YtMusic.Kind.ARTIST, YtMusic.Kind.ALBUM, YtMusic.Kind.PLAYLIST)
                        }
                        topFirst + (if (songs.isNotEmpty()) listOf(YtMusic.Section("노래·동영상", songs.map { it.copy(kind = YtMusic.Kind.SONG) })) else emptyList()) +
                            (rest - topFirst.toSet())
                    } else {
                        var items = YtMusic.search(app, q, f).firstOrNull()?.items.orEmpty()
                        // 노래 검색이 막힌 곳(예: 한국 로그아웃)은 뮤직비디오·음원 영상으로 대신
                        // 노래 검색이 막힌 곳(예: 한국 로그아웃)은 일반 유튜브 검색의 뮤직비디오·음원으로 대신
                        if (items.count { it.videoId != null } < 3 && f == YtMusic.FILTER_SONGS) items = youtubeSongs(q)
                        if (f == YtMusic.FILTER_SONGS && items.count { it.videoId != null } < 10)
                            items = items + runCatching { genreSongs(q, items.mapNotNull { it.videoId }.toSet()) }.getOrDefault(emptyList())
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
    /** 장르·분위기 검색: 유튜브 재생목록 검색 위쪽 3개의 곡들을 번갈아 섞어 최대 40곡 */
    private fun genreSongs(q: String, have: Set<String>): List<YtMusic.Item> {
        val yt = org.schabi.newpipe.extractor.NewPipe.getService(YtAccount.youtubeServiceId)
        val h = yt.searchQHFactory.fromQuery(q, listOf("playlists"), "")
        val pls = org.schabi.newpipe.extractor.search.SearchInfo.getInfo(yt, h).relatedItems
            .filterIsInstance<org.schabi.newpipe.extractor.playlist.PlaylistInfoItem>()
            .filter { it.streamCount !in 0..4 }
            .take(3)
        if (pls.isEmpty()) return emptyList()
        val ex = java.util.concurrent.Executors.newFixedThreadPool(pls.size)
        val lists = try {
            pls.map { pl -> ex.submit<List<org.schabi.newpipe.extractor.stream.StreamInfoItem>> {
                runCatching {
                    org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(yt, pl.url).relatedItems
                        .filter { it.duration in 90..600 && !BtMix.isTalk(it.name, it.uploaderName) }
                }.getOrDefault(emptyList())
            } }.map { runCatching { it.get(15, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(emptyList()) }
        } finally { ex.shutdown() }
        val seen = HashSet(have)
        val out = ArrayList<YtMusic.Item>()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) for (l in lists) {
            val s = l.getOrNull(i) ?: continue
            val id = YtApi.videoIdFromUrl(s.url) ?: continue
            if (!seen.add(id)) continue
            out += YtMusic.Item(
                s.name, s.uploaderName.orEmpty().removeSuffix(" - Topic") + " · " + org.schabi.newpipe.util.Localization.getDurationString(s.duration),
                s.thumbnails.lastOrNull()?.url, id, null, null, YtMusic.Kind.SONG,
            )
            if (out.size >= 40) return out
        }
        return out
    }

    private fun youtubeSongs(q: String): List<YtMusic.Item> {
        val yt = org.schabi.newpipe.extractor.NewPipe.getService(YtAccount.youtubeServiceId)
        val h = yt.searchQHFactory.fromQuery(q, listOf("videos"), "")
        val found = org.schabi.newpipe.extractor.search.SearchInfo.getInfo(yt, h).relatedItems
            .filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>()
            .filter { it.duration in 60..900 }   // 노래 길이쯤 (1~15분)
            // 강의·설명·공부 영상은 빼기 ('2인칭' 을 찾으면 영어 인칭대명사 강의가 잔뜩 나오던 것)
            .filterNot { BtMix.isTalk(it.name, it.uploaderName) }
        // 로그인돼 있으면 유튜브에 '음악' 분류인지 물어봄 → 음악 분류이거나 노래처럼 보이는 것(커버 등)만
        val app = context?.applicationContext
        val musicIds = app?.let { c ->
            runCatching {
                YtAccount.tokenBlocking(c)?.let { t ->
                    YtApi(t).musicVideoIds(found.mapNotNull { Regex("[?&]v=([\\w-]{11})").find(it.url)?.groupValues?.get(1) })
                }
            }.getOrNull()
        }
        return found
            .filter { s ->
                if (musicIds == null) return@filter true
                val id = Regex("[?&]v=([\\w-]{11})").find(s.url)?.groupValues?.get(1)
                id in musicIds || BtMix.looksLikeMusic(s.name, s.uploaderName)
            }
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
        /** 조금 전에 연 재생목록·앨범·아티스트 화면 (15분) — 다시 열 때 기다림 없이 */
        private val pages = object : LinkedHashMap<String, Pair<Long, YtMusic.Page>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, YtMusic.Page>>?) = size > 24
        }
        private fun cachedPage(id: String): YtMusic.Page? = synchronized(pages) {
            pages[id]?.takeIf { System.currentTimeMillis() - it.first < 15 * 60_000L }?.second
        }
        private fun putPage(id: String, p: YtMusic.Page) = synchronized(pages) { pages[id] = System.currentTimeMillis() to p }

        private val ytPool = BtThreads.pool(2, "ytpl")

        private const val ARG_ID = "id"
        private const val ARG_TITLE = "title"

        /** '좋아요 표시한 곡' 화면 */
        const val LIKED_ID = "BT_LIKED"
        const val HISTORY_ID = "BT_MUSIC_HISTORY"

        @JvmStatic
        fun openHistory(fm: FragmentManager) = open(fm, HISTORY_ID, "최근 들은 음악")
        const val MIX_PREFIX = "BT_MIX:"
        const val SEC_PREFIX = "BT_SEC:"
        private val sections = HashMap<String, YtMusic.Section>()

        /** 칸(예: 노래 믹스) → 곡 목록 화면 */
        @JvmStatic
        fun openSection(fm: FragmentManager, sec: YtMusic.Section) {
            val key = sec.title + "#" + sec.items.size + "#" + (sec.items.firstOrNull()?.videoId ?: "")
            sections[key] = sec
            open(fm, SEC_PREFIX + key, sec.title)
        }

        /** 믹스 카드 → 믹스 목록 화면 */
        @JvmStatic
        fun openMix(fm: FragmentManager, v: org.schabi.newpipe.ytaccount.YtApi.Video) =
            open(fm, MIX_PREFIX + listOf(v.id, v.title, v.channel ?: "", v.thumbnail ?: "").joinToString("	"),
                BtLyrics.cleanTitle(BtTitles.shown("https://www.youtube.com/watch?v=" + v.id, v.title) ?: v.title).take(24) + " 믹스")

        /** 내 계정 재생목록: ACCOUNT_PREFIX + 재생목록 id */
        const val ACCOUNT_PREFIX = "BT_PL:"

        @JvmStatic
        fun openLiked(fm: FragmentManager) = open(fm, LIKED_ID, "좋아요 표시한 곡")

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

        /** 이름으로 아티스트 화면 찾아 열기 */
        @JvmStatic
        fun openArtistByName(a: androidx.fragment.app.FragmentActivity, name: String?) {
            if (name.isNullOrBlank()) return
            val app = a.applicationContext
            android.widget.Toast.makeText(a, "'$name' 찾는 중…", android.widget.Toast.LENGTH_SHORT).show()
            Thread {
                val hit = runCatching {
                    YtMusic.search(app, name, YtMusic.FILTER_ARTISTS).flatMap { it.items }.firstOrNull { it.browseId?.startsWith("UC") == true }
                }.getOrNull()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (a.isFinishing) return@post
                    if (hit == null) android.widget.Toast.makeText(a, "아티스트를 찾지 못했어요", android.widget.Toast.LENGTH_SHORT).show()
                    else open(a.supportFragmentManager, hit.browseId, hit.title)
                }
            }.start()
        }

        /** 곡 이름 + 가수로 앨범 화면 찾아 열기 */
        @JvmStatic
        fun openAlbumOf(a: androidx.fragment.app.FragmentActivity, title: String, artist: String?) {
            val app = a.applicationContext
            android.widget.Toast.makeText(a, "앨범 찾는 중…", android.widget.Toast.LENGTH_SHORT).show()
            Thread {
                val q = listOfNotNull(title, artist).joinToString(" ")
                val items = runCatching { YtMusic.search(app, q, YtMusic.FILTER_ALBUMS).flatMap { it.items } }.getOrDefault(emptyList())
                    .filter { it.browseId?.startsWith("MPRE") == true }
                val hit = items.firstOrNull { artist != null && it.subtitle.contains(artist, true) } ?: items.firstOrNull()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (a.isFinishing) return@post
                    if (hit == null) android.widget.Toast.makeText(a, "앨범을 찾지 못했어요", android.widget.Toast.LENGTH_SHORT).show()
                    else open(a.supportFragmentManager, hit.browseId, hit.title)
                }
            }.start()
        }

        /** 음악 검색 화면 열기 */
        @JvmStatic
        fun openSearch(fm: FragmentManager) = open(fm, null, "음악 검색")
    }
}
