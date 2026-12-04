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
        val mode = ThemeHelper.getItemViewMode(c)
        ad.setItemViewMode(mode)
        val rv = RecyclerView(c).apply {
            layoutManager = if (mode == ItemViewMode.GRID) {
                var w = resources.getDimensionPixelSize(R.dimen.video_item_grid_thumbnail_image_width)
                w += (24 * resources.displayMetrics.density).toInt()
                val span = maxOf(1, resources.displayMetrics.widthPixels / w)
                GridLayoutManager(c, span).also { it.spanSizeLookup = ad.getSpanSizeLookup(span) }
            } else LinearLayoutManager(c)
            this.adapter = ad
            clipToPadding = false
        }
        ad.setOnStreamSelectedListener(object : OnClickGesture<StreamInfoItem> {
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
        frame.addView(msg, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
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
        load(force = false)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        adapter = null; swipe = null; msg = null
    }

    private fun load(force: Boolean) {
        if (loading) return
        loading = true
        val k = kind
        val app = requireContext().applicationContext
        if (!force) msg?.visibility = View.VISIBLE
        Thread {
            val r = runCatching {
                when (k) {
                    KIND_BASIC -> basic(app)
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
                    show(items)
                }.onFailure {
                    msg?.visibility = View.VISIBLE
                    msg?.text = "불러오지 못했어요. 아래로 당겨 다시 시도해 주세요.\n(${BtErrors.friendly(it.message)})"
                }
            }
        }.start()
    }

    private fun show(items: List<InfoItem>) {
        val ad = adapter ?: return
        ad.clearStreamItemList()
        ad.addInfoItemList(items)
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

        /** 기본: 최근 본 영상 6개의 '이어지는 영상'을 섞음 */
        private fun basic(app: android.content.Context): List<InfoItem> {
            val recent = runCatching {
                NewPipeDatabase.getInstance(app).streamHistoryDAO().history.blockingFirst()
                    .map { it.streamEntity }.filter { it.serviceId == 0 }.distinctBy { it.url }.take(6)
            }.getOrDefault(emptyList())
            val watched = recent.map { it.url }.toSet()
            val lists = recent.mapNotNull { s ->
                runCatching {
                    StreamInfo.getInfo(yt, s.url).relatedItems.filterIsInstance<StreamInfoItem>()
                        .filter { it.url !in watched }.shuffled()
                }.getOrNull()
            }.filter { it.isNotEmpty() }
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
            val songs = pick.mapNotNull { (id, _) ->
                runCatching {
                    PlaylistInfo.getInfo(yt, "https://www.youtube.com/playlist?list=$id")
                        .relatedItems.filterIsInstance<StreamInfoItem>()
                }.getOrNull()
            }.filter { it.isNotEmpty() }
            if (songs.isNotEmpty()) return interleave(songs)
            return search(if (gl == "KR") "인기 뮤직비디오" else "music video")
        }

        private fun news(): List<InfoItem> =
            search(if (Locale.getDefault().language == "ko") "뉴스" else "news")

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
