package org.schabi.newpipe.backtube

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.info_list.InfoListAdapter
import org.schabi.newpipe.info_list.ItemViewMode
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.OnClickGesture
import org.schabi.newpipe.util.ThemeHelper
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 귤튜브 홈의 '기본·음악·뉴스' 목록 (그린튜브처럼).
 *  - 기본: 최근 본 영상들과 이어지는 영상을 섞어서 (유튜브 홈 추천처럼). 본 게 없으면 라이브.
 *  - 음악: 유튜브 '음악' 채널의 인기 차트 재생목록 곡들
 *  - 뉴스: '뉴스' 검색 결과
 * 생김새는 다른 목록과 같은 카드(InfoListAdapter). 아래로 당기면 새로고침.
 */
class BtFeedFragment : Fragment() {
    private val main = Handler(Looper.getMainLooper())
    private var adapter: InfoListAdapter? = null
    private var swipe: SwipeRefreshLayout? = null
    private var msg: TextView? = null
    private var loading = false

    private val kind get() = requireArguments().getString(ARG_KIND).orEmpty()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val c = requireContext()
        val ad = InfoListAdapter(c)
        adapter = ad
        val mode0 = ThemeHelper.getItemViewMode(c)
        // 귤튜브: 넓은 화면은 칸을 꽉 채우는 카드로 (고정 폭 그리드는 영상 사이가 멀고 작아 보였음)
        val wideGrid = mode0 == ItemViewMode.GRID
        val mode = if (wideGrid) ItemViewMode.CARD else mode0
        ad.setItemViewMode(mode)
        val rv = RecyclerView(c).apply {
            layoutManager = if (wideGrid) {
                // 유튜브 태블릿처럼 큰 카드 최대 3칸 (예전엔 작은 줄 4칸이라 영상만 빽빽했음)
                val span = gridSpan(resources.configuration.screenWidthDp)
                GridLayoutManager(c, span).also { it.spanSizeLookup = ad.getSpanSizeLookup(span) }
            } else LinearLayoutManager(c)
            this.adapter = ad
            clipToPadding = false
            // 큰 카드 사이 여백 (유튜브 태블릿처럼 칸마다 띄움)
            if (wideGrid) {
                val g = BtUi.dp(c, 8)
                setPadding(g, 0, g, 0)
                addItemDecoration(object : RecyclerView.ItemDecoration() {
                    override fun getItemOffsets(o: android.graphics.Rect, v: View, p: RecyclerView, st: RecyclerView.State) {
                        o.set(g, g, g, g)
                    }
                })
            }
        }
        list = rv
        // 끝까지 내리면 더 불러오기 (태블릿 가로에서 금방 끝에 닿았음)
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                maybeLoadMore()
            }
        })
        ad.setOnStreamSelectedListener(object : OnClickGesture<StreamInfoItem> {
            override fun held(selectedItem: StreamInfoItem) {
                BtVideoMenu.show(this@BtFeedFragment, selectedItem) { lastItems?.let { show(it) } }
            }
            override fun selected(selectedItem: StreamInfoItem) {
                NavigationHelper.openVideoDetailFragment(
                    requireContext(), requireActivity().supportFragmentManager,
                    selectedItem.serviceId, selectedItem.url, selectedItem.name, null, false
                )
            }
        })
        val frame = FrameLayout(c)
        frame.addView(rv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        msg = BtUi.text(c, "불러오는 중…", 15f, alpha = 0.7f).apply {
            gravity = Gravity.CENTER
            setPadding(BtUi.dp(c, 24), BtUi.dp(c, 40), BtUi.dp(c, 24), 0)
        }
        msg?.visibility = View.GONE
        frame.addView(msg, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        // 처음 불러오는 동안: '불러오는 중…' 글자 대신 카드 모양 틀
        val sk = BtUi.skeleton(c, if (wideGrid) gridSpan(resources.configuration.screenWidthDp) else 1, rows = if (wideGrid) 3 else 3)
        skel = sk
        frame.addView(sk, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        val sw = SwipeRefreshLayout(c).apply {
            setColorSchemeColors(BtUi.ACCENT)
            addView(frame)
            setOnRefreshListener { load(force = true) }
        }
        swipe = sw
        return sw
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        cache[kind]?.takeIf { System.currentTimeMillis() - it.first < 20 * 60_000 }?.let { show(it.second); return }
        // 지난번 목록을 폰에 저장해 둔 게 있으면 먼저 바로 보여 주고, 뒤에서 새로 받음
        val saved = loadDisk(requireContext(), kind)
        if (saved != null && saved.isNotEmpty()) {
            show(saved)
            savedShownAt = System.currentTimeMillis()
            load(force = false, quiet = true)
        }
        else load(force = false)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        adapter = null; swipe = null; msg = null; skel = null
    }

    /** quiet = 저장해 둔 목록을 보여 주는 중 (새 목록은 맨 위를 보고 있을 때만 바꿔 끼움) */
    private fun load(force: Boolean, quiet: Boolean = false) {
        if (loading) return
        loading = true
        val k = kind
        val app = requireContext().applicationContext
        if (!force && !quiet && (adapter?.itemsList?.isEmpty() != false)) skel?.visibility = View.VISIBLE
        // 일부라도 먼저 오면 바로 보여 줌 (기본 탭: 영상 여러 개를 동시에 받음)
        val partial: (List<InfoItem>) -> Unit = { items ->
            main.post { if (adapter != null && !quiet && items.isNotEmpty()) show(items) }
        }
        Thread {
            val r = runCatching {
                when (k) {
                    KIND_BASIC -> basic(app, partial)
                    KIND_MUSIC -> music()
                    else -> news()
                }
            }
            main.post {
                loading = false
                swipe?.isRefreshing = false
                if (adapter == null) return@post
                r.onSuccess { items ->
                    cache[k] = System.currentTimeMillis() to items
                    saveDisk(app, k, items)
                    // 저장해 둔 목록을 보는 중이면, 금방(2초 안) 온 새 목록만 바꿔 끼움 — 늦게 바꾸면
                    // 누르려던 카드가 손가락 밑에서 다른 영상으로 바뀌었음 (다음에 열 때·당겨 새로고침 때 보임)
                    if (!quiet || (atTop() && System.currentTimeMillis() - savedShownAt < 2_000)) show(items)
                }.onFailure {
                    if (quiet) return@onFailure
                    skel?.visibility = View.GONE
                    msg?.visibility = View.VISIBLE
                    msg?.text = "불러오지 못했어요. 아래로 당겨 다시 시도해 주세요.\n(${BtErrors.friendly(it.message)})"
                }
            }
        }.start()
    }

    private var savedShownAt = 0L
    private var skel: View? = null
    private var list: RecyclerView? = null
    private fun atTop() = list?.canScrollVertically(-1) != true

    /**
     * 끝에 닿기 한참 전부터 미리 더 받음. 예전엔 끝에서 8개 전이었는데, 태블릿은 한 줄에 3개라
     * 3줄도 안 남았을 때 받기 시작해 금방 끝이 보였음 → 화면 줄 수로 넉넉히 (폰 15개·태블릿 10줄).
     */
    private fun maybeLoadMore() {
        val r = list ?: return
        val lm = r.layoutManager as? LinearLayoutManager ?: return
        val span = (lm as? GridLayoutManager)?.spanCount ?: 1
        val ahead = if (span > 1) span * 10 else 15
        val last = lm.findLastVisibleItemPosition()
        if (last >= 0 && last >= (r.adapter?.itemCount ?: 0) - ahead) loadMore()
    }

    private var lastItems: List<InfoItem>? = null
    private var loadingMore = false
    private val usedSeeds = HashSet<String>()

    /** 지금 보이는 영상들(과 최근 본 영상)의 '이어지는 영상'을 더 받아 아래에 붙임. */
    private fun loadMore() {
        if (loadingMore || loading) return
        val shown = lastItems ?: return
        if (shown.isEmpty()) return
        loadingMore = true
        val app = requireContext().applicationContext
        val shownUrls = shown.map { it.url }.toHashSet()
        val seeds = ArrayList<String>()
        if (kind == KIND_BASIC) seeds += recentUrls(app, 30)
        seeds += shown.filterIsInstance<StreamInfoItem>().map { it.url }
        val span = ((list?.layoutManager as? GridLayoutManager)?.spanCount ?: 1)
        val pick = seeds.filter { usedSeeds.add(it) }.take(if (span > 1) 6 else 4)
        if (pick.isEmpty()) { loadingMore = false; return }
        Thread {
            val lists = pick.map { u -> pool.submit<List<StreamInfoItem>?> { runCatching { related(u) }.getOrNull() } }
                .mapNotNull { runCatching { it.get(20, TimeUnit.SECONDS) }.getOrNull() }
                .map { l -> l.filter { it.url !in shownUrls }.shuffled() }.filter { it.isNotEmpty() }
            val more = interleave(lists, limit = if (span > 1) 90 else 60)
            main.post {
                loadingMore = false
                val ad = adapter ?: return@post
                val c = context ?: return@post
                // 못 받았으면(시작 영상이 막힘 등) 다른 시작 영상으로 바로 다시 — 예전엔 거기서 끝났음
                if (more.isEmpty()) { list?.postDelayed({ maybeLoadMore() }, 500); return@post }
                val visible = more.filter { it !is StreamInfoItem || !BtHide.isHidden(c, it) }
                lastItems = shown + more
                ad.addInfoItemList(visible)
                // 아직도 끝이 가까우면(빨리 내리는 중) 한 번 더
                list?.post { maybeLoadMore() }
            }
        }.start()
    }

    private fun show(all: List<InfoItem>) {
        val ad = adapter ?: return
        lastItems = all
        usedSeeds.clear()
        val c = context ?: return
        // '관심 없음' 영상 · '채널 추천 안함' 채널은 빼고
        val visible = all.filter { it !is StreamInfoItem || !BtHide.isHidden(c, it) }
        // 같은 채널이 줄줄이 이어지지 않게 (바로 앞 3개 안에 같은 채널이면 조금 뒤로)
        val items = ArrayList<InfoItem>(visible.size)
        val wait = ArrayList<InfoItem>()
        fun ch(i: InfoItem) = (i as? StreamInfoItem)?.uploaderName
        fun ok(i: InfoItem) = ch(i) == null || items.takeLast(3).none { ch(it) == ch(i) }
        for (it in visible) {
            wait.firstOrNull { ok(it) }?.let { w -> wait.remove(w); items += w }
            if (ok(it)) items += it else wait += it
        }
        items += wait
        ad.clearStreamItemList()
        ad.addInfoItemList(items)
        // 첫 목록이 짧으면(태블릿은 몇 줄 안 됨) 내리기 전에 미리 더 받아 둠
        list?.post { maybeLoadMore() }
        skel?.visibility = View.GONE
        msg?.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        if (items.isEmpty()) msg?.text = "보여 줄 영상이 없어요. 아래로 당겨 새로고침해 보세요."
    }

    companion object {
        const val KIND_BASIC = "bt_basic"
        const val KIND_MUSIC = "bt_music"
        const val KIND_NEWS = "bt_news"
        private const val ARG_KIND = "kind"
        private val cache = HashMap<String, Pair<Long, List<InfoItem>>>()
        private val http = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

        @JvmStatic
        fun newInstance(kind: String) = BtFeedFragment().apply { arguments = Bundle().apply { putString(ARG_KIND, kind) } }

        private val yt get() = NewPipe.getService(0)

        /** 폰 언어 (영어면 null = 원래대로) */
        fun phoneLang(): org.schabi.newpipe.extractor.localization.Localization? {
            val l = java.util.Locale.getDefault().language
            return if (l.isNullOrEmpty() || l == "en") null else org.schabi.newpipe.extractor.localization.Localization(l)
        }

        /** 여러 목록을 한 개씩 번갈아 섞고 겹치는 영상은 뺌 */
        private fun interleave(lists: List<List<StreamInfoItem>>, limit: Int = 150): List<InfoItem> {
            val seen = HashSet<String>()
            val out = ArrayList<InfoItem>()
            var i = 0
            while (out.size < limit && lists.any { i < it.size }) {
                for (l in lists) if (i < l.size && seen.add(l[i].url)) out.add(l[i])
                i++
            }
            return out
        }

        private val pool = java.util.concurrent.Executors.newFixedThreadPool(6)

        /** 칸 수: 넓은 태블릿 가로 3, 그보다 좁으면 2 (유튜브 앱과 같게) */
        fun gridSpan(widthDp: Int) = if (widthDp >= 1000) 3 else 2

        private fun recentUrls(app: android.content.Context, n: Int): List<String> = runCatching {
            NewPipeDatabase.getInstance(app).streamHistoryDAO().history.blockingFirst()
                .map { it.streamEntity }.filter { it.serviceId == 0 }.map { it.url }.distinct().take(n)
        }.getOrDefault(emptyList())

        /** 영상의 '이어지는 영상'만 가볍게 (재생 주소 풀기 같은 무거운 일은 안 함) */
        private val titlePool = java.util.concurrent.Executors.newFixedThreadPool(6)

        private fun related(url: String): List<StreamInfoItem> {
            // 유튜브 쪽 기본 언어(영국 영어)로 받으면 조회수는 정확하지만 '번역된 영어 제목'이 섞여 나옴.
            // 폰 언어로도 동시에 받아 제목만 원래 제목(폰 언어)으로 바꿈 (조회수는 영어 쪽이 정확)
            val lang = phoneLang()
            val koTitles = lang?.let { l ->
                titlePool.submit<Map<String, String>> {
                    runCatching {
                        val e2 = yt.getStreamExtractor(url)
                        e2.forceLocalization(l)
                        e2.fetchPage()
                        e2.relatedItems?.items?.filterIsInstance<StreamInfoItem>().orEmpty().associate { it.url to it.name }
                    }.getOrDefault(emptyMap())
                }
            }
            val ex = yt.getStreamExtractor(url)
            ex.fetchPage()
            val items = ex.relatedItems?.items?.filterIsInstance<StreamInfoItem>().orEmpty()
            val names = runCatching { koTitles?.get(15, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull().orEmpty()
            return items.map { o ->
                val n = names[o.url]
                if (!n.isNullOrBlank() && n != o.name) BtTitles.put(o.url, n)
                if (n.isNullOrBlank() || n == o.name) o else StreamInfoItem(o.serviceId, o.url, n, o.streamType).apply {
                    duration = o.duration; uploaderName = o.uploaderName; uploaderUrl = o.uploaderUrl
                    viewCount = o.viewCount; textualUploadDate = o.textualUploadDate; uploadDate = o.uploadDate
                    thumbnails = o.thumbnails; uploaderAvatars = o.uploaderAvatars; isShortFormContent = o.isShortFormContent
                    isUploaderVerified = o.isUploaderVerified; shortDescription = o.shortDescription
                }
            }
        }

        /** 기본: 최근 본 영상 6개의 '이어지는 영상'을 동시에 받아 섞음. 먼저 온 것부터 partial 로 보여 줌 */
        private fun basic(app: android.content.Context, partial: (List<InfoItem>) -> Unit): List<InfoItem> {
            val recent = runCatching {
                NewPipeDatabase.getInstance(app).streamHistoryDAO().history.blockingFirst()
                    .map { it.streamEntity }.filter { it.serviceId == 0 }.distinctBy { it.url }.take(6)
            }.getOrDefault(emptyList())
            val watched = recent.map { it.url }.toSet()
            val done = java.util.Collections.synchronizedList(ArrayList<List<StreamInfoItem>>())
            val futures = recent.map { s ->
                pool.submit<Unit> {
                    runCatching { related(s.url).filter { it.url !in watched }.shuffled() }.getOrNull()
                        ?.takeIf { it.isNotEmpty() }?.let { l ->
                            done.add(l)
                            // 처음 두 개가 오면 우선 보여 줌
                            if (done.size == 1 || done.size == 2) partial(interleave(synchronized(done) { done.toList() }))
                        }
                }
            }
            futures.forEach { runCatching { it.get(20, TimeUnit.SECONDS) } }
            val lists = synchronized(done) { done.toList() }
            if (lists.isNotEmpty()) return interleave(lists)
            // 본 게 없으면 라이브
            return KioskInfo.getInfo(yt, yt.kioskList.getListLinkHandlerFactoryByType("live").fromId("live").url)
                .relatedItems.filterIsInstance<StreamInfoItem>()
        }

        /** 음악: 유튜브 '음악' 채널(지역별)의 차트 재생목록 앞의 것들 */
        private fun music(): List<InfoItem> {
            val gl = Locale.getDefault().country.ifEmpty { "KR" }
            val body = JSONObject()
                .put("context", JSONObject().put("client", JSONObject()
                    .put("clientName", "WEB").put("clientVersion", "2.20261202.10.00")
                    .put("hl", Locale.getDefault().language.ifEmpty { "ko" }).put("gl", gl)))
                .put("browseId", "UC-9-kyTW8ZkZNDHQJ6FgpwQ")
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0 Safari/537.36")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val json = http.newCall(req).execute().use { JSONObject(it.body.string()) }
            // 재생목록 칸(lockupViewModel) 들: 제목에 차트/인기/Top/Hits 가 있는 걸 먼저
            val lists = ArrayList<Pair<String, String>>()
            walk(json) { key, o ->
                if (key == "lockupViewModel") {
                    val id = o.optString("contentId")
                    val title = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                        ?.optJSONObject("title")?.optString("content").orEmpty()
                    if (id.startsWith("PL") || id.startsWith("OLAK") || id.startsWith("RD")) lists += id to title
                    true
                } else false
            }
            val hot = Regex("(?i)chart|차트|인기|top|hit|best|トップ|ヒット")
            val pick = (lists.filter { hot.containsMatchIn(it.second) } + lists).distinctBy { it.first }.take(3)
            val songs = pick.map { (id, _) ->
                pool.submit<List<StreamInfoItem>?> {
                    runCatching {
                        PlaylistInfo.getInfo(yt, "https://www.youtube.com/playlist?list=$id")
                            .relatedItems.filterIsInstance<StreamInfoItem>()
                    }.getOrNull()
                }
            }.mapNotNull { runCatching { it.get(20, TimeUnit.SECONDS) }.getOrNull() }.filter { it.isNotEmpty() }
            if (songs.isNotEmpty()) return interleave(songs)
            return search(if (gl == "KR") "인기 뮤직비디오" else "music video")
        }

        private fun news(): List<InfoItem> =
            search(if (Locale.getDefault().language == "ko") "뉴스" else "news")

        // ---- 지난 목록을 폰에 저장 (다음에 열 때 바로 보이게) ----
        private fun file(c: android.content.Context, k: String) = java.io.File(c.cacheDir, "home_$k.bin")

        fun loadDisk(c: android.content.Context, k: String): List<InfoItem>? = runCatching {
            val f = file(c, k)
            if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 3L * 24 * 3600_000) return null
            @Suppress("UNCHECKED_CAST")
            java.io.ObjectInputStream(f.inputStream().buffered()).use { it.readObject() as ArrayList<InfoItem> }
        }.getOrNull()

        fun saveDisk(c: android.content.Context, k: String, items: List<InfoItem>) {
            if (items.isEmpty()) return
            Thread {
                runCatching {
                    java.io.ObjectOutputStream(file(c, k).outputStream().buffered()).use { it.writeObject(ArrayList(items.take(120))) }
                }
            }.start()
        }

        private fun search(q: String): List<InfoItem> {
            val h = yt.searchQHFactory.fromQuery(q, listOf("videos"), "")
            return SearchInfo.getInfo(yt, h).relatedItems.filterIsInstance<StreamInfoItem>()
        }

        private fun walk(node: Any?, visit: (String, JSONObject) -> Boolean) {
            when (node) {
                is JSONObject -> for (k in node.keys()) {
                    val v = node.opt(k)
                    if (v is JSONObject && visit(k, v)) continue
                    walk(v, visit)
                }
                is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
            }
        }
    }
}
