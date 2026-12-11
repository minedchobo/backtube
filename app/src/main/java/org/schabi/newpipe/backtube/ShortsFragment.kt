package org.schabi.newpipe.backtube

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.PlaybackParameters
import com.google.android.exoplayer2.Player
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.local.subscription.SubscriptionManager
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브 Shorts 탭: 구독 채널들의 최신 쇼츠를 세로로 넘기며 본다.
 * 화면 왼쪽·오른쪽 가장자리를 꾹 누르고 있으면 2배속, 가운데 짧게 누르면 멈춤/재생.
 */
class ShortsFragment : BaseFragment() {

    companion object {
        private const val A_URLS = "bt_list_urls"
        private const val A_NAMES = "bt_list_names"
        private const val A_UP = "bt_list_up"
        private const val A_UPURL = "bt_list_upurl"
        private const val A_THUMB = "bt_list_thumb"
        private const val A_AVATAR = "bt_list_avatar"
        private const val A_START = "bt_list_start"
        private const val FEED_PREFS = "bt_shorts_feed"

        /** 채널 '쇼츠' 칸·검색 결과에서 쇼츠를 누르면: 그 목록을 쇼츠 화면처럼 세로로 넘기며 봄 */
        @JvmStatic
        fun openList(fm: androidx.fragment.app.FragmentManager, list: List<StreamInfoItem>, start: Int) {
            if (start !in list.indices) return
            val from = (start - 10).coerceIn(0, maxOf(0, list.size - 60))
            val sub = list.subList(from, minOf(list.size, from + 60))
            fun img(l: List<org.schabi.newpipe.extractor.Image>?) = l?.maxByOrNull { it.height }?.url ?: ""
            val f = ShortsFragment().apply {
                arguments = Bundle().apply {
                    putStringArrayList(A_URLS, ArrayList(sub.map { it.url }))
                    putStringArrayList(A_NAMES, ArrayList(sub.map { it.name ?: "" }))
                    putStringArrayList(A_UP, ArrayList(sub.map { it.uploaderName ?: "" }))
                    putStringArrayList(A_UPURL, ArrayList(sub.map { it.uploaderUrl ?: "" }))
                    putStringArrayList(A_THUMB, ArrayList(sub.map { img(it.thumbnails) }))
                    putStringArrayList(A_AVATAR, ArrayList(sub.map { img(it.uploaderAvatars) }))
                    putInt(A_START, start - from)
                }
            }
            fm.beginTransaction()
                .setCustomAnimations(R.animator.custom_fade_in, R.animator.custom_fade_out,
                    R.animator.custom_fade_in, R.animator.custom_fade_out)
                .replace(R.id.fragment_holder, f)
                .addToBackStack(null)
                .commit()
        }
    }

    /** 목록에서 연 쇼츠 화면 (탭이 아님): 새로고침·모으기 없이 받은 목록만 */
    private val listMode get() = arguments?.containsKey(A_URLS) == true

    private val items = ArrayList<StreamInfoItem>()
    private lateinit var pager: ViewPager2
    private lateinit var status: TextView
    private var player: ExoPlayer? = null
    private var textureOrNull: TextureView? = null
    private val texture: TextureView get() = textureOrNull ?: TextureView(requireContext()).also { textureOrNull = it }

    /** 다음 쇼츠를 미리 준비해 둔 플레이어 (넘기자마자 바로 재생) */
    private class Pre(val pos: Int, val url: String, val player: ExoPlayer, val tex: TextureView, var rendered: Boolean = false)
    private var pre: Pre? = null

    /** 다른 탭에 갔다 옴 → 돌아오면 다음 쇼츠 */
    private var leftTab = false
    private val urlCache = ConcurrentHashMap<String, StreamInfo>()

    /** 재생 준비(영상 정보) 전용 — 채널 모으기에 밀리지 않게 따로 */
    private val pool = Executors.newFixedThreadPool(4)

    /** 채널별 쇼츠 모으기 전용 */
    private val feedPool = BtThreads.pool(6, "shorts-feed", BtThreads.BACKGROUND)
    private var current = -1

    /** 지금 2배속을 걸고 있는 칸 (넘기기·쇼츠 바뀜 때 바로 끄려고). */
    private var boostOwner: TouchFrame? = null
    private var loaded = false

    /** 구독한 채널 주소들 (구독 버튼 숨김 판단용) */
    private val subscribed = java.util.Collections.synchronizedSet(HashSet<String>())

    /** 이 화면에서 방금 구독/취소한 채널 (유튜브처럼 그 자리에선 '구독중' 버튼을 남김) */
    private val toggledHere = HashSet<String>()

    /** 영상별 좋아요 상태·개수 */
    private val liked = HashMap<String, Boolean>()
    private val likeCount = HashMap<String, Long>()

    /** 마지막으로 튼 칸 (다른 탭 갔다 오면 그다음 새 쇼츠부터) */
    private var lastPlayed = -1

    /** 2배속 고정 (꾹 누른 채 아래로 쓸기 → 고정, 다시 꾹 → 풀기) */
    private var speedLocked = false
    private var lastSheetH = 0
    private var rotating = false
    private var rootFrame: FrameLayout? = null
    private var comments: ShortsComments? = null

    private fun dp(v: Int) = BtUi.dp(requireContext(), v)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val c = requireContext()
        val root = FrameLayout(c).apply { setBackgroundColor(Color.BLACK) }
        pager = ViewPager2(c).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            adapter = PageAdapter()
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    boostOwner?.cancelBoost()
                    comments?.close()
                    playAt(position)
                }
                override fun onPageScrollStateChanged(state: Int) {
                    // 넘기기가 시작되면 2배속은 무조건 끈다
                    if (state != ViewPager2.SCROLL_STATE_IDLE) boostOwner?.cancelBoost()
                }
            })
        }
        // 첫 쇼츠에서 아래로 당기면 전체 새로고침
        val sw = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(c).apply {
            setColorSchemeColors(BtUi.ACCENT)
            setOnChildScrollUpCallback { _, _ -> pager.currentItem > 0 || items.isEmpty() || listMode }
            setOnRefreshListener {
                refreshAll()
                isRefreshing = false
            }
        }
        sw.addView(pager, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(sw, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        status = BtUi.text(c, "쇼츠를 모으는 중…", 16f).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        root.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        if (items.isNotEmpty()) {
            status.visibility = View.GONE
            // 다른 탭에 갔다 돌아옴: 보던 쇼츠 그대로
            val target = lastPlayed.coerceIn(0, items.size - 1)
            pager.setCurrentItem(target, false)
        }
        rootFrame = root
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (listMode || items.isNotEmpty() || loaded || restoreItem != null) return
        val app = requireContext().applicationContext
        Thread {
            val cached = runCatching { loadFeedCache(app) }.getOrDefault(emptyList())
            view.post {
                if (!isAdded || items.isNotEmpty() || cached.isEmpty()) return@post
                append(cached)
            }
        }.start()
    }

    /** 지난번에 모았지만 아직 안 본 쇼츠 (다음에 쇼츠 탭을 열면 기다리지 않고 바로 보여 줌) */
    private fun saveFeedCache() {
        if (listMode || items.isEmpty() || !isAdded) return
        val app = requireContext().applicationContext
        val from = maxOf(current, lastPlayed, 0) + 1
        val seen = SeenShorts.load(app)
        val left = items.drop(from).filter { SeenShorts.id(it.url) !in seen }.take(20)
        val arr = org.json.JSONArray()
        left.forEach {
            arr.put(
                org.json.JSONObject()
                    .put("u", it.url).put("n", it.name ?: "")
                    .put("up", it.uploaderName ?: "").put("uu", it.uploaderUrl ?: "")
                    .put("t", it.thumbnails.maxByOrNull { i -> i.height }?.url ?: "")
                    .put("a", it.uploaderAvatars.maxByOrNull { i -> i.height }?.url ?: "")
            )
        }
        app.getSharedPreferences(FEED_PREFS, 0).edit().putString("items", arr.toString()).apply()
    }

    private fun loadFeedCache(app: android.content.Context): List<StreamInfoItem> {
        val raw = app.getSharedPreferences(FEED_PREFS, 0).getString("items", null) ?: return emptyList()
        val arr = org.json.JSONArray(raw)
        val seen = SeenShorts.load(app)
        fun img(u: String) = if (u.isEmpty()) emptyList()
            else listOf(org.schabi.newpipe.extractor.Image(u, -1, -1, org.schabi.newpipe.extractor.Image.ResolutionLevel.UNKNOWN))
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val u = o.optString("u").ifEmpty { return@mapNotNull null }
            if (SeenShorts.id(u) in seen) return@mapNotNull null
            StreamInfoItem(YtAccount.youtubeServiceId, u, o.optString("n"),
                org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM).apply {
                uploaderName = o.optString("up").ifEmpty { null }
                uploaderUrl = o.optString("uu").ifEmpty { null }
                thumbnails = img(o.optString("t"))
                uploaderAvatars = img(o.optString("a"))
            }
        }
    }

    /** 탭 화면이 다시 만들어질 때 잠깐 '재생 중' 상태가 됐다가 바로 내려가는 경우가 있어
     *  (음악 화면에서 뒤로 올 때 쇼츠 소리가 갑자기 나던 원인) → 잠깐 기다렸다 진짜 보이는 탭일 때만 재생 */
    private val resumeRun = Runnable { if (isResumed && view?.isShown == true) doResume() }

    override fun onResume() {
        super.onResume()
        view?.removeCallbacks(resumeRun)
        view?.postDelayed(resumeRun, 200)
    }

    private fun doResume() {
        BtAudio.shortsTakingOver()
        refreshSubscribed()
        if (!loaded) {
            loaded = true
            loadFeed()
            // 미리 꺼내 둔 쇼츠가 있으면 모으기를 기다리지 않고 바로 재생
            if (items.isNotEmpty() && current == -1) pager.post { if (current == -1) playAt(pager.currentItem) }
        } else if (player == null || current !in items.indices) {
            if (items.isNotEmpty()) pager.post { playAt(pager.currentItem) }
        } else {
            player?.play()
        }
        leftTab = false
    }

    override fun onPause() {
        super.onPause()
        view?.removeCallbacks(resumeRun)
        player?.pause()
        saveFeedCache()
        // 앱은 그대로인데 이 탭만 멈춤 = 다른 탭으로 감 (앱을 나간 거면 돌아와서 같은 쇼츠)
        leftTab = activity?.lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true
        // 다른 탭으로 옮겼으면 쇼츠 때문에 멈췄던 음악·영상을 이어서 (앱을 나간 거면 그대로)
        if (leftTab) context?.let { BtAudio.shortsLeft(it) }
    }

    override fun onDestroyView() {
        view?.removeCallbacks(tick)
        comments?.release()
        comments = null
        rootFrame = null
        // 화면 회전이면 같은 쇼츠 그대로, 다른 탭에 갔다 온 거면 다음 쇼츠
        rotating = activity?.isChangingConfigurations == true
        super.onDestroyView()
        releasePre()
        player?.release()
        player = null
        textureOrNull = null
        current = -1
    }

    override fun onDestroy() {
        super.onDestroy()
        pool.shutdownNow()
        feedPool.shutdownNow()
    }

    // ---------- 쇼츠 모으기 ----------

    /** 화면을 돌리면 화면 전체가 새로 만들어짐 → 보던 쇼츠·위치를 기억해 두었다가 그대로 이어서 */
    private var restoreItem: StreamInfoItem? = null
    private var restorePos = 0L
    private var pendingSeek: Pair<String, Long>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = savedInstanceState?.getString("bt_cur_url") ?: return
        restoreItem = StreamInfoItem(
            YtAccount.youtubeServiceId,
            url,
            savedInstanceState.getString("bt_cur_name") ?: "",
            org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM
        ).apply {
            uploaderName = savedInstanceState.getString("bt_cur_up")
            uploaderUrl = savedInstanceState.getString("bt_cur_upurl")
            savedInstanceState.getString("bt_cur_thumb")?.let {
                thumbnails = listOf(org.schabi.newpipe.extractor.Image(it, -1, -1, org.schabi.newpipe.extractor.Image.ResolutionLevel.UNKNOWN))
            }
        }
        restorePos = savedInstanceState.getLong("bt_cur_pos", 0L)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val it = items.getOrNull(current) ?: return
        outState.putString("bt_cur_url", it.url)
        outState.putString("bt_cur_name", urlCache[it.url]?.name ?: it.name)
        outState.putString("bt_cur_up", it.uploaderName)
        outState.putString("bt_cur_upurl", it.uploaderUrl)
        outState.putString("bt_cur_thumb", it.thumbnails.firstOrNull()?.url)
        outState.putLong("bt_cur_pos", player?.currentPosition ?: 0L)
    }

    /** 전체 새로고침 (첫 쇼츠에서 아래로 당김) */
    private fun refreshAll() {
        // 지금까지 화면에 나온 쇼츠는 본 것으로 → 새로고침하면 새 쇼츠부터
        val upto = maxOf(current, lastPlayed, 0)
        items.take(upto + 1).forEach { SeenShorts.mark(requireContext(), it.url) }
        releasePre()
        player?.release()
        player = null
        current = -1
        lastPlayed = 0
        items.clear()
        pager.adapter?.notifyDataSetChanged()
        status.text = "새 쇼츠를 모으는 중…"
        status.visibility = View.VISIBLE
        loadFeed()
    }

    private fun loadFeed() {
        if (listMode) {
            loadList()
            return
        }
        // 돌리기 전 보던 쇼츠를 맨 앞에 두고 그 자리부터 이어서 재생
        restoreItem?.let { r ->
            restoreItem = null
            append(listOf(r))
            if (restorePos > 0) pendingSeek = r.url to restorePos
        }
        val app = requireContext().applicationContext
        Thread {
            runCatching { collect(app) { batch -> view?.post { append(batch) } } }
                .onFailure { android.util.Log.w("BtShorts", "collect failed", it) }
            view?.post {
                if (!isAdded) return@post
                saveFeedCache()
                if (items.isEmpty()) {
                    status.visibility = View.VISIBLE
                    status.text = "쇼츠를 찾지 못했어요. 인터넷 연결을 확인해 주세요."
                }
            }
        }.start()
    }

    private fun loadList() {
        val a = requireArguments()
        val urls = a.getStringArrayList(A_URLS).orEmpty()
        fun col(k: String) = a.getStringArrayList(k).orEmpty()
        val names = col(A_NAMES); val ups = col(A_UP); val upUrls = col(A_UPURL)
        val thumbs = col(A_THUMB); val avatars = col(A_AVATAR)
        fun img(u: String?) = if (u.isNullOrEmpty()) emptyList()
            else listOf(org.schabi.newpipe.extractor.Image(u, -1, -1, org.schabi.newpipe.extractor.Image.ResolutionLevel.UNKNOWN))
        val list = urls.mapIndexed { i, u ->
            StreamInfoItem(YtAccount.youtubeServiceId, u, names.getOrNull(i) ?: "",
                org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM).apply {
                uploaderName = ups.getOrNull(i)
                uploaderUrl = upUrls.getOrNull(i)?.ifEmpty { null }
                thumbnails = img(thumbs.getOrNull(i))
                uploaderAvatars = img(avatars.getOrNull(i))
            }
        }
        if (list.isEmpty()) return
        var start = a.getInt(A_START).coerceIn(0, list.size - 1)
        // 화면을 돌렸으면 보던 쇼츠·자리 그대로
        restoreItem?.let { r ->
            restoreItem = null
            val i = urls.indexOf(r.url)
            if (i >= 0) {
                start = i
                if (restorePos > 0) pendingSeek = r.url to restorePos
            }
        }
        items.clear()
        items.addAll(list)
        pager.adapter?.notifyDataSetChanged()
        status.visibility = View.GONE
        pager.setCurrentItem(start, false)
        pager.post { if (current != start) playAt(start) }
    }

    /** 새로 모인 쇼츠를 뒤에 붙인다 (처음 것이면 바로 재생). */
    private fun append(batch: List<StreamInfoItem>) {
        if (!isAdded) return
        val have = items.map { it.url }.toHashSet()
        val add = batch.filter { have.add(it.url) }
        if (add.isEmpty()) return
        val start = items.size
        items.addAll(add)
        pager.adapter?.notifyItemRangeInserted(start, add.size)
        status.visibility = View.GONE
        if (start == 0) playAt(pager.currentItem) else prefetchAround(current)
    }

    /** 구독 채널(최대 15곳)의 쇼츠를 번갈아 섞는다. 구독이 없으면 검색으로. */
    private fun collect(app: android.content.Context, emit: (List<StreamInfoItem>) -> Unit) {
        val yt = NewPipe.getService(YtAccount.youtubeServiceId)
        val subs: List<SubscriptionEntity> = runCatching {
            SubscriptionManager(app).subscriptionTable().getAll().blockingFirst()
                .filter { it.serviceId == YtAccount.youtubeServiceId }
        }.getOrDefault(emptyList()).shuffled().take(15)
        var channelUrls = subs.map { it.url }
        if (channelUrls.size < 5) {
            // 구독이 적으면 홈 목록에 나온 채널들로 채움
            val extra = LinkedHashSet<String>()
            for (k in listOf("trending_gaming", "live", "trending_podcasts_episodes")) {
                runCatching {
                    val ex = yt.kioskList.getExtractorById(k, null)
                    ex.fetchPage()
                    ex.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull { it.uploaderUrl }
                }.onFailure { android.util.Log.w("BtShorts", "kiosk $k failed", it) }
                    .getOrNull()?.let { extra.addAll(it) }
            }
            channelUrls = (channelUrls + extra.shuffled()).distinct().take(15)
        }

        // 채널마다 끝나는 대로: 처음 2개씩은 바로 보여 주고, 나머지는 다 모인 뒤 섞어서 뒤에
        val done = java.util.concurrent.ExecutorCompletionService<List<StreamInfoItem>>(feedPool)
        channelUrls.forEach { u ->
            done.submit {
                runCatching {
                    val ch = ChannelInfo.getInfo(yt, u)
                    val tab = ch.tabs.firstOrNull { it.contentFilters.contains(ChannelTabs.SHORTS) }
                        ?: return@runCatching emptyList<StreamInfoItem>()
                    ChannelTabInfo.getInfo(yt, tab).relatedItems.filterIsInstance<StreamInfoItem>().take(15)
                }.onFailure { android.util.Log.w("BtShorts", "channel $u failed: $it") }.getOrDefault(emptyList())
            }
        }
        val perChannel = ArrayList<List<StreamInfoItem>>()
        val seenLeft = ArrayList<StreamInfoItem>()
        val seen = SeenShorts.load(app)
        repeat(channelUrls.size) {
            val all = runCatching { done.take().get() }.getOrDefault(emptyList())
            // 이미 본 쇼츠는 맨 끝으로 (새 게 없을 때만 다시 보여 줌)
            val got = all.filter { s -> SeenShorts.id(s.url) !in seen }
            seenLeft += all.filter { s -> SeenShorts.id(s.url) in seen }
            perChannel += got
            if (got.isNotEmpty()) emit(got.take(2))
        }

        val mixed = ArrayList<StreamInfoItem>()
        val maxLen = perChannel.maxOfOrNull { it.size } ?: 0
        for (i in 2 until maxLen) perChannel.forEach { if (i < it.size) mixed += it[i] }

        if (mixed.size < 5) {
            runCatching {
                val q = yt.searchQHFactory.fromQuery("#shorts")
                val all = SearchInfo.getInfo(yt, q).relatedItems.filterIsInstance<StreamInfoItem>()
                android.util.Log.i("BtShorts", "search items=${all.size}")
                all.filter { it.isShortFormContent || it.duration in 1..70 }.ifEmpty { all }
            }.onFailure { android.util.Log.w("BtShorts", "search failed", it) }
                .getOrNull()?.let { mixed += it }
        }
        android.util.Log.i("BtShorts", "subs=${subs.size} channels=${channelUrls.size} rest=${mixed.size}")
        emit(mixed.filter { SeenShorts.id(it.url) !in seen }.distinctBy { it.url })
        emit(seenLeft.shuffled())
    }

    // ---------- 재생 ----------

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val p = buildPlayer(texture)
        player = p
        return p
    }

    private fun buildPlayer(tex: TextureView): ExoPlayer {
        val load = com.google.android.exoplayer2.DefaultLoadControl.Builder()
            // 이동 중(망이 자주 흔들림)에도 안 끊기게: 쇼츠는 짧으니 15초치 이상 늘 쌓아 둠
            // (예전엔 1초치까지 비어야 다시 받기 시작 → 신호가 잠깐 약해지면 바로 멈췄음). 시작은 0.4초치면 바로
            .setBufferDurationsMs(15_000, 40_000, 400, 1_500)
            .build()
        // 오디오 포커스를 받아야 음악·영상(메인 플레이어)이 쇼츠를 틀 때 멈추고, 음악을 다시 틀면 쇼츠가 멈춤
        // (예전엔 둘이 같이 소리 났음)
        val attrs = com.google.android.exoplayer2.audio.AudioAttributes.Builder()
            .setUsage(com.google.android.exoplayer2.C.USAGE_MEDIA)
            .setContentType(com.google.android.exoplayer2.C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val p = ExoPlayer.Builder(requireContext()).setLoadControl(load)
            .setAudioAttributes(attrs, true)
            .build()
        p.repeatMode = Player.REPEAT_MODE_ONE
        p.setVideoTextureView(tex)
        p.addListener(object : Player.Listener {
            private var retries = 0
            override fun onPlayerError(error: com.google.android.exoplayer2.PlaybackException) {
                android.util.Log.w("BtShorts", "player error", error)
                // 이동 중 망이 바뀌며 끊김(주소 못 찾음·시간 초과): 멈춘 자리부터 조용히 다시 (점점 천천히, 최대 8번)
                val net = error.errorCode in 2000..2002
                if (net && retries < 8) {
                    val wait = 800L * (1 shl minOf(retries, 4))
                    retries++
                    tex.postDelayed({ if (isAdded && (p === player || pre?.player === p)) runCatching { p.prepare() } }, wait)
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) retries = 0
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (p === player) showPaused(!isPlaying && p.playbackState == Player.STATE_READY)
            }
            override fun onVideoSizeChanged(size: com.google.android.exoplayer2.video.VideoSize) {
                tex.tag = intArrayOf(size.width, size.height)
                fitTexture(tex)
            }
            override fun onRenderedFirstFrame() {
                // 첫 화면이 나오면 썸네일 숨김 (미리 준비한 다음 쇼츠도)
                if (p === player) {
                    tex.alpha = 1f
                    holderAt(current)?.thumb?.visibility = View.INVISIBLE
                } else {
                    pre?.takeIf { it.player === p }?.let {
                        it.rendered = true
                        holderAt(it.pos)?.thumb?.visibility = View.INVISIBLE
                    }
                }
            }
        })
        return p
    }

    /** 다음 쇼츠를 미리 받아 첫 화면까지 준비 (소리 없이 멈춘 채). */
    private fun preloadNext() {
        val pos = current + 1
        if (pos !in items.indices || !isAdded) return
        val url = items[pos].url
        if (pre?.url == url) return
        val info = urlCache[url] ?: return // 정보가 오면 다시 불림
        releasePre()
        val src = runCatching { resolver.resolve(info) }.getOrNull() ?: return
        val tex = TextureView(requireContext())
        val p = buildPlayer(tex)
        p.setMediaSource(src)
        p.playWhenReady = false
        p.prepare()
        pre = Pre(pos, url, p, tex)
        attachPre()
    }

    private fun attachPre() {
        val pr = pre ?: return
        val h = holderAt(pr.pos) ?: return
        if (pr.tex.parent === h.videoBox) return
        (pr.tex.parent as? ViewGroup)?.removeView(pr.tex)
        // 처음부터 영상 비율대로 붙임 (태블릿처럼 넓은 화면에서 가로로 늘어났다가 돌아오며 깜빡였음)
        h.videoBox.addView(pr.tex, fitParams(pr.tex, h.videoBox))
        h.videoBox.post { fitTexture(pr.tex) }
        if (pr.rendered) h.thumb.visibility = View.INVISIBLE
    }

    private fun releasePre() {
        pre?.let {
            it.player.release()
            (it.tex.parent as? ViewGroup)?.removeView(it.tex)
        }
        pre = null
    }

    private fun playAt(pos: Int) {
        if (pos !in items.indices || !isAdded) return
        lastPlayed = pos
        // 다른 탭을 보는 중(쇼츠 목록이 뒤에서 다 모임 등)이면 소리 내지 않음 — 쇼츠 탭에 오면 그때 재생
        if (!isResumed || view?.isShown != true) {
            current = -1
            // 쇼츠 탭을 아직 안 열었으면: 와이파이(또는 데이터 미리 받기 허용)일 때만 미리 받아 둠
            if (BtPrefetch.allowed(requireContext())) prefetchAround(pos - 1)
            return
        }
        current = pos
        val item = items[pos]
        SeenShorts.mark(requireContext(), item.url)
        val pr = pre
        if (pr != null && pr.url == item.url) {
            // 미리 준비해 둔 것으로 바꿔 끼우고 바로 재생
            pre = null
            player?.release()
            textureOrNull?.let { (it.parent as? ViewGroup)?.removeView(it) }
            player = pr.player
            textureOrNull = pr.tex
            pr.player.setPlaybackParameters(PlaybackParameters(if (speedLocked) 2f else 1f))
            pr.player.seekTo(0)
            pr.player.playWhenReady = isResumed
            (pager.getChildAt(0) as? RecyclerView)?.let { rv ->
                for (i in 0 until rv.childCount) (rv.getChildViewHolder(rv.getChildAt(i)) as? PageHolder)?.speedBadge?.visibility = View.GONE
                if (speedLocked) {
                    pager.post {
                        holderAt(pos)?.speedBadge?.apply {
                            text = "2배 ▶▶ 고정"
                            visibility = View.VISIBLE
                        }
                    }
                }
            }
            attachTexture(pos)
            if (pr.rendered) holderAt(pos)?.thumb?.visibility = View.INVISIBLE
            urlCache[item.url]?.let { info ->
                holderAt(pos)?.title?.text = info.name
                onInfo(info)
            }
            view?.removeCallbacks(tick)
            view?.post(tick)
            prefetchAround(pos)
            preloadNext()
            return
        }
        val p = ensurePlayer()
        p.stop()
        p.setPlaybackParameters(PlaybackParameters(if (speedLocked) 2f else 1f))
        p.playWhenReady = true
        // 다른 칸에 남아 있던 2배속 표시도 지움
        (pager.getChildAt(0) as? RecyclerView)?.let { rv ->
            for (i in 0 until rv.childCount) (rv.getChildViewHolder(rv.getChildAt(i)) as? PageHolder)?.speedBadge?.visibility = View.GONE
            if (speedLocked) {
                pager.post {
                    holderAt(pos)?.speedBadge?.apply {
                        text = "2배 ▶▶ 고정"
                        visibility = View.VISIBLE
                    }
                }
            }
        }
        attachTexture(pos)
        val url = item.url
        val cached = urlCache[url]
        if (cached != null) {
            start(p, cached)
        } else {
            pool.execute {
                val res = runCatching { resolve(url) }
                    .onFailure { android.util.Log.w("BtShorts", "resolve failed $url", it) }
                val stream = res.getOrNull()
                val why = (res.exceptionOrNull() as? org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException)
                    ?.let { BtErrors.friendly(it.message) }

                view?.post {
                    if (current != pos || !isAdded) return@post
                    if (stream == null) {
                        Toast.makeText(requireContext(), (why ?: "이 쇼츠는 재생할 수 없어요.") + " 넘겨 주세요.", Toast.LENGTH_LONG).show()
                    } else {
                        urlCache[url] = stream
                        start(p, stream)
                    }
                }
            }
        }
        prefetchAround(pos)
    }

    private val inFlight = java.util.Collections.synchronizedSet(HashSet<String>())

    /** 다음 3개·이전 1개를 미리 받아 두어 넘기자마자 재생되게. */
    private fun prefetchAround(pos: Int) {
        if (pos < -1) return
        for (i in listOf(pos + 1, pos + 2, pos + 3, pos + 4, pos - 1)) {
            if (i !in items.indices) continue
            val u = items[i].url
            if (urlCache.containsKey(u) || !inFlight.add(u)) continue
            pool.execute {
                runCatching { resolve(u) }.getOrNull()?.let { urlCache[u] = it }
                inFlight.remove(u)
                // 바로 다음 쇼츠 정보가 왔으면 영상까지 미리 준비
                view?.post { if (current + 1 in items.indices && items[current + 1].url == u) preloadNext() }
            }
        }
    }

    /** 영상 정보 (영상·소리가 따로인 요즘 방식도 본 플레이어와 같은 방법으로 재생). */
    private fun resolve(url: String): StreamInfo = StreamInfo.getInfo(NewPipe.getService(YtAccount.youtubeServiceId), url)

    private val resolver by lazy {
        val c = requireContext().applicationContext
        org.schabi.newpipe.player.resolver.VideoPlaybackResolver(
            c,
            org.schabi.newpipe.player.helper.PlayerDataSource(
                c,
                com.google.android.exoplayer2.upstream.DefaultBandwidthMeter.Builder(c).build()
            ),
            object : org.schabi.newpipe.player.resolver.VideoPlaybackResolver.QualityResolver {
                override fun getDefaultResolutionIndex(sortedVideos: List<org.schabi.newpipe.extractor.stream.VideoStream>) = org.schabi.newpipe.util.ListHelper.getDefaultResolutionIndex(c, sortedVideos)
                override fun getOverrideResolutionIndex(
                    sortedVideos: List<org.schabi.newpipe.extractor.stream.VideoStream>,
                    playbackQuality: String?
                ) = org.schabi.newpipe.util.ListHelper.getDefaultResolutionIndex(c, sortedVideos)
            }
        )
    }

    /** 아래 진행 막대를 끌고 있는 중 */
    private var seeking = false

    private fun fmt(ms: Long): String { val t = ms / 1000; return "%d:%02d".format(t / 60, t % 60) }

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val h = holderAt(current)
            if (h != null && p.duration > 0 && !seeking) h.progress.progress = (p.currentPosition * 1000 / p.duration).toInt()
            view?.postDelayed(this, 200L)
        }
    }

    private fun start(p: ExoPlayer, info: StreamInfo) {
        // 채널 탭 목록의 제목은 유튜브가 영어로 바꿔 줄 때가 있어 → 영상 정보의 제목으로 교체
        if (current in items.indices && items[current].url == info.url) {
            holderAt(current)?.title?.text = info.name
        }
        onInfo(info)
        view?.removeCallbacks(tick)
        view?.post(tick)
        val source = runCatching { resolver.resolve(info) }
            .onFailure { android.util.Log.w("BtShorts", "resolve source failed", it) }.getOrNull()
        if (source == null) {
            Toast.makeText(requireContext(), "이 쇼츠는 재생할 수 없어요. 넘겨 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        p.setMediaSource(source)
        pendingSeek?.takeIf { it.first == info.url }?.let {
            p.seekTo(it.second)
            pendingSeek = null
        }
        p.prepare()
        if (isResumed) p.play()
        preloadNext()
    }

    /** 영상 비율 그대로 화면 안에 맞춤 (늘어나지 않게). */
    private fun fitTexture(tex: TextureView) {
        val box = tex.parent as? View ?: return
        val lp = fitParams(tex, box)
        val old = tex.layoutParams as? FrameLayout.LayoutParams
        if (old == null || old.width != lp.width || old.height != lp.height) tex.layoutParams = lp
    }

    /** 영상 크기를 알고 칸 크기도 알면 그 비율대로, 아니면 칸 가득 (아직 그려진 게 없을 때) */
    private fun fitParams(tex: TextureView, box: View): FrameLayout.LayoutParams {
        val size = tex.tag as? IntArray
        // 칸이 아직 안 그려졌으면 화면(쇼츠 화면) 크기로 계산
        val bw = box.width.takeIf { it > 0 } ?: pager.width
        val bh = box.height.takeIf { it > 0 } ?: pager.height
        if (size == null || size[0] <= 0 || size[1] <= 0 || bw <= 0 || bh <= 0) {
            return FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER)
        }
        val scale = minOf(bw / size[0].toFloat(), bh / size[1].toFloat())
        return FrameLayout.LayoutParams((size[0] * scale).toInt(), (size[1] * scale).toInt(), Gravity.CENTER)
    }

    private fun showPaused(paused: Boolean) {
        holderAt(current)?.pauseIcon?.visibility = if (paused) View.VISIBLE else View.GONE
    }

    private fun holderAt(pos: Int) = (pager.getChildAt(0) as? RecyclerView)?.findViewHolderForAdapterPosition(pos) as? PageHolder

    private fun attachTexture(pos: Int, tries: Int = 0) {
        val holder = holderAt(pos)
        if (holder == null) {
            if (tries < 10) pager.postDelayed({ if (current == pos) attachTexture(pos, tries + 1) }, 100L)
            return
        }
        if (texture.parent === holder.videoBox) return
        (texture.parent as? ViewGroup)?.removeView(texture)
        // 영상은 썸네일 위에, 글자·버튼 아래에.
        // 앞 쇼츠의 마지막 화면이 남아 있으므로 새 영상 첫 화면이 나올 때까지 숨김 (썸네일만 보이게)
        texture.alpha = 0f
        holder.videoBox.addView(texture, fitParams(texture, holder.videoBox))
        holder.thumb.visibility = View.VISIBLE
        holder.videoBox.post { fitTexture(texture) }
    }

    // ---------- 한 장(쇼츠 하나) ----------

    private fun refreshSubscribed() {
        val app = context?.applicationContext ?: return
        Thread {
            runCatching {
                val all = SubscriptionManager(app).subscriptionTable().getAll().blockingFirst()
                    .filter { it.serviceId == YtAccount.youtubeServiceId }.map { normalize(it.url) }
                subscribed.clear()
                subscribed.addAll(all)
            }
            view?.post { if (isAdded) pager.adapter?.notifyDataSetChanged() }
        }.start()
    }

    private fun normalize(url: String?) = (url ?: "").trimEnd('/').replace("://m.youtube.com", "://www.youtube.com")

    private fun onInfo(info: StreamInfo) {
        val url = info.url
        if (info.likeCount >= 0) likeCount[url] = info.likeCount
        // 채널 프사·주소는 영상 정보 쪽이 더 정확
        val pos = items.indexOfFirst { it.url == url }
        if (pos >= 0) {
            holderAt(pos)?.let { h ->
                CoilHelper.loadAvatar(h.avatar, info.uploaderAvatars)
                h.channelUrl = info.uploaderUrl
                bindSide(h, pos)
            }
        }
        // 로그인했으면 내가 좋아요 눌렀는지
        val app = context?.applicationContext ?: return
        if (YtAccount.isLoggedIn(app) && liked[url] == null) {
            pool.execute {
                val r = runCatching {
                    YtApi(YtAccount.tokenBlocking(app) ?: return@execute).getRating(info.id)
                }.getOrNull() ?: return@execute
                liked[url] = r == "like"
                view?.post { if (pos >= 0) holderAt(pos)?.let { bindSide(it, pos) } }
            }
        }
    }

    private fun fmtCount(n: Long): String = when {
        n < 0 -> "좋아요"
        n >= 100_000_000 -> String.format("%.1f억", n / 100_000_000.0).replace(".0억", "억")
        n >= 10_000 -> String.format("%.1f만", n / 10_000.0).replace(".0만", "만")
        n >= 1_000 -> String.format("%.1f천", n / 1_000.0).replace(".0천", "천")
        else -> n.toString()
    }

    /** 좋아요 하트·구독 버튼 모양 맞추기. */
    private fun bindSide(h: PageHolder, pos: Int) {
        if (pos !in items.indices) return
        val it = items[pos]
        val isLiked = liked[it.url] == true
        h.likeIcon.setImageResource(R.drawable.ic_thumb_up)
        h.likeIcon.imageTintList = android.content.res.ColorStateList.valueOf(if (isLiked) BtUi.ACCENT else Color.WHITE)
        h.likeText.text = fmtCount(likeCount[it.url] ?: -1)
        val ch = normalize(h.channelUrl ?: it.uploaderUrl)
        val isSub = ch in subscribed
        when {
            isSub && ch !in toggledHere -> h.subBtn.visibility = View.GONE

            // 유튜브처럼: 이미 구독한 채널은 버튼 없음
            isSub -> h.subBtn.apply {
                visibility = View.VISIBLE
                text = "구독중"
                setTextColor(Color.WHITE)
                background = BtUi.rounded(0x55FFFFFF, BtUi.dp(context, 16).toFloat())
            }

            else -> h.subBtn.apply {
                visibility = View.VISIBLE
                text = "구독"
                setTextColor(Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, BtUi.dp(context, 16).toFloat())
            }
        }
    }

    private inner class PageHolder(val root: FrameLayout) : RecyclerView.ViewHolder(root) {
        val videoBox = FrameLayout(root.context).apply {
            // 칸 크기가 바뀌면(화면 돌리기·댓글 창) 영상도 다시 비율대로
            addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
                if (r - l != or - ol || b - t != ob - ot) {
                    val box = v as ViewGroup
                    for (i in 0 until box.childCount) (box.getChildAt(i) as? TextureView)?.let { tv -> box.post { fitTexture(tv) } }
                }
            }
        }
        val thumb = ImageView(root.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val title = BtUi.text(root.context, "", 15f, lines = 2).apply { setTextColor(Color.WHITE) }
        val avatar = ImageView(root.context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x55FFFFFF, BtUi.dp(root.context, 18).toFloat())
            clipToOutline = true
        }
        val channel = BtUi.text(root.context, "", 15f, bold = true, lines = 1).apply { setTextColor(Color.WHITE) }
        val subBtn = BtUi.text(root.context, "구독", 14f, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(BtUi.dp(root.context, 14), BtUi.dp(root.context, 6), BtUi.dp(root.context, 14), BtUi.dp(root.context, 6))
        }
        val likeIcon = BtUi.icon(root.context, R.drawable.ic_thumb_up, 32, Color.WHITE)
        val likeText = BtUi.text(root.context, "좋아요", 12f).apply { setTextColor(Color.WHITE) }
        val pauseIcon = BtUi.icon(root.context, R.drawable.ic_play_arrow, 84, Color.WHITE).apply {
            visibility = View.GONE
            alpha = 0.85f
            background = BtUi.rounded(0x66000000, BtUi.dp(root.context, 60).toFloat())
            setPadding(BtUi.dp(root.context, 18), BtUi.dp(root.context, 18), BtUi.dp(root.context, 18), BtUi.dp(root.context, 18))
        }
        val bigHeart = BtUi.icon(root.context, R.drawable.ic_thumb_up, 110, BtUi.ACCENT).apply { visibility = View.GONE }
        var channelUrl: String? = null

        // 유튜브 쇼츠처럼: 위 가운데 작은 회색 '2배 ▶▶' · 아래 '↓ 아래로 당기세요' 안내
        val speedBadge = BtUi.text(root.context, "2배 ▶▶", 14f, bold = true).apply {
            setTextColor(0xE6FFFFFF.toInt())
            background = BtUi.rounded(0x66000000, BtUi.dp(root.context, 18).toFloat())
            setPadding(BtUi.dp(root.context, 16), BtUi.dp(root.context, 7), BtUi.dp(root.context, 16), BtUi.dp(root.context, 7))
            visibility = View.GONE
        }
        val speedHint = BtUi.text(root.context, "", 15f).apply {
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt())
            gravity = Gravity.CENTER
            visibility = View.GONE
        }

        /** 2배속 누르는 동안 숨길 것들 (제목·채널·오른쪽 버튼) */
        var chrome: List<View> = emptyList()

        fun boostUi(on: Boolean, hint: String?) {
            chrome.forEach { v ->
                v.animate().cancel()
                v.animate().alpha(if (on) 0f else 1f).setDuration(150).start()
            }
            speedHint.text = hint ?: ""
            speedHint.visibility = if (on && hint != null) View.VISIBLE else View.GONE
        }
        val loading = ProgressBar(root.context)
        val progress = ProgressBar(root.context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(BtUi.ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x55FFFFFF)
        }
    }

    private inner class PageAdapter : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val c = parent.context
            fun dp(v: Int) = BtUi.dp(c, v)
            val root = TouchFrame(c).apply { layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT) }
            val h = PageHolder(root)
            h.videoBox.addView(h.thumb, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            root.addView(h.videoBox, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            // 아래쪽 글자 가독성용 그림자
            root.addView(
                View(c).apply {
                    background = android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                        intArrayOf(0xCC000000.toInt(), 0x00000000)
                    )
                },
                FrameLayout.LayoutParams(MATCH_PARENT, dp(240), Gravity.BOTTOM)
            )

            // 아래 왼쪽: [프사][@채널][구독] / 제목  (유튜브 쇼츠처럼)
            val info = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(84), dp(22))
            }
            val chRow = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            chRow.addView(h.avatar, LinearLayout.LayoutParams(dp(36), dp(36)))
            chRow.addView(
                h.channel,
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 0f).apply {
                    marginStart = dp(10)
                    marginEnd = dp(10)
                }
            )
            chRow.addView(h.subBtn)
            // 프사·채널 이름 누르면 그 채널로
            val openCh = View.OnClickListener { openChannel(h.bindingAdapterPosition, h.channelUrl) }
            h.avatar.setOnClickListener(openCh)
            h.channel.setOnClickListener(openCh)
            h.subBtn.setOnClickListener { toggleSubscribe(h) }
            info.addView(chRow)
            info.addView(h.title.apply { setPadding(0, dp(10), 0, 0) })
            root.addView(info, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))

            // 오른쪽: 좋아요 · 댓글 · 공유
            val side = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, 0, dp(8), dp(28))
            }
            fun sideBtn(iconView: View, label: TextView, act: () -> Unit) {
                val b = LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                }
                // 하얀 영상 위에서도 보이게: 아이콘은 옅은 검은 동그라미 안에, 글자엔 그림자 (유튜브 쇼츠처럼)
                val circle = FrameLayout(c).apply { background = BtUi.rounded(0x40000000, dp(26).toFloat()) }
                (iconView.parent as? ViewGroup)?.removeView(iconView)
                circle.addView(iconView, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
                b.addView(circle, LinearLayout.LayoutParams(dp(52), dp(52)))
                label.setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
                label.setPadding(0, dp(3), 0, 0)
                b.addView(label)
                BtUi.clickable(b, act)
                side.addView(b)
            }
            sideBtn(h.likeIcon, h.likeText) { toggleLike(h) }
            sideBtn(BtUi.icon(c, R.drawable.ic_comment, 32, Color.WHITE), BtUi.text(c, "댓글", 12f).apply { setTextColor(Color.WHITE) }) {
                openComments(h.bindingAdapterPosition)
            }
            sideBtn(BtUi.icon(c, R.drawable.ic_share, 32, Color.WHITE), BtUi.text(c, "공유", 12f).apply { setTextColor(Color.WHITE) }) {
                share(h.bindingAdapterPosition)
            }
            root.addView(side, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM))
            root.side = side
            root.addView(h.pauseIcon, FrameLayout.LayoutParams(dp(120), dp(120), Gravity.CENTER))
            root.addView(h.bigHeart, FrameLayout.LayoutParams(dp(110), dp(110), Gravity.CENTER))
            root.addView(h.progress, FrameLayout.LayoutParams(MATCH_PARENT, dp(4), Gravity.BOTTOM))
            // 아래 진행 막대를 잡고 끌면 앞뒤로 (유튜브 쇼츠처럼): 끄는 동안 막대가 굵어지고 시간이 보임
            val seekTime = BtUi.text(c, "", 20f, bold = true).apply {
                setTextColor(Color.WHITE); visibility = View.GONE
                // 채널 이름 위에 겹쳐도 읽히게 어두운 둥근 바탕
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xCC000000.toInt()); cornerRadius = dp(20).toFloat()
                }
                setPadding(dp(16), dp(6), dp(16), dp(6))
            }
            root.addView(seekTime, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                .apply { bottomMargin = dp(56) })
            val seekStrip = object : View(c) {
                private fun frac(x: Float) = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                private fun show(f: Float) {
                    val p = player ?: return
                    h.progress.progress = (f * 1000).toInt()
                    if (p.duration > 0) seekTime.text = "${fmt((f * p.duration).toLong())} / ${fmt(p.duration)}"
                }
                @SuppressLint("ClickableViewAccessibility")
                override fun onTouchEvent(e: MotionEvent): Boolean {
                    if (h.bindingAdapterPosition != current) return false
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            seeking = true
                            h.progress.animate().scaleY(2.5f).setDuration(120).start()
                            seekTime.visibility = View.VISIBLE
                            show(frac(e.x))
                        }
                        MotionEvent.ACTION_MOVE -> show(frac(e.x))
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            val p = player
                            if (p != null && p.duration > 0 && e.actionMasked == MotionEvent.ACTION_UP) p.seekTo((frac(e.x) * p.duration).toLong())
                            seeking = false
                            h.progress.animate().scaleY(1f).setDuration(120).start()
                            seekTime.visibility = View.GONE
                        }
                    }
                    return true
                }
            }.apply { isClickable = true }
            root.addView(seekStrip, FrameLayout.LayoutParams(MATCH_PARENT, dp(26), Gravity.BOTTOM))
            root.addView(
                h.speedBadge,
                FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = dp(24)
                }
            )
            root.addView(
                h.speedHint,
                FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
                    bottomMargin = dp(36)
                }
            )
            h.chrome = listOf(info, side)
            root.holder = h
            return h
        }

        override fun onBindViewHolder(h: PageHolder, position: Int) {
            val it = items[position]
            h.title.text = urlCache[it.url]?.name ?: it.name
            h.channel.text = "@" + (it.uploaderName ?: "")
            h.channelUrl = urlCache[it.url]?.uploaderUrl ?: it.uploaderUrl
            h.avatar.setImageDrawable(null)
            urlCache[it.url]?.let { info -> CoilHelper.loadAvatar(h.avatar, info.uploaderAvatars) }
                ?: CoilHelper.loadAvatar(h.avatar, it.uploaderAvatars)
            CoilHelper.loadThumbnail(h.thumb, it.thumbnails)
            h.bigHeart.visibility = View.GONE
            h.pauseIcon.visibility = View.GONE
            // 댓글 창 때 줄였던 모양 되돌리기 (칸 재사용)
            h.videoBox.scaleX = 1f
            h.videoBox.scaleY = 1f
            h.videoBox.translationX = 0f
            for (i in 0 until h.root.childCount) h.root.getChildAt(i).alpha = 1f
            bindSide(h, position)
            // 재사용된 칸에 다른 쇼츠의 화면이 남아 있으면 떼어 냄
            for (i in h.videoBox.childCount - 1 downTo 0) {
                val v = h.videoBox.getChildAt(i)
                if (v is TextureView && !(v === textureOrNull && position == current) && !(v === pre?.tex && position == pre?.pos)) h.videoBox.removeView(v)
            }
            if (position == current) h.root.post { attachTexture(position) }
            // 다른 앱 갔다 와서 칸이 다시 그려져도 댓글 창이 열려 있으면 그 모양 그대로
            if (position == current && comments?.isOpen == true) h.root.post { onCommentsState(true, lastSheetH) }
            if (position == pre?.pos) h.root.post { attachPre() }
        }
    }

    /** 댓글: 아래에서 올라오는 창, 영상은 위로 줄어든 채 계속 재생. */
    private fun openComments(pos: Int) {
        if (pos !in items.indices) return
        val root = rootFrame ?: return
        val c = comments ?: ShortsComments(requireActivity(), root) { open, sheetH -> onCommentsState(open, sheetH) }
            .also { comments = it }
        c.open(items[pos].serviceId, items[pos].url)
    }

    private fun onCommentsState(open: Boolean, sheetH: Int) {
        lastSheetH = if (open) sheetH else 0
        val root = rootFrame ?: return
        pager.isUserInputEnabled = !open
        val h = holderAt(current) ?: return
        val box = h.videoBox
        if (sheetH < 0) {
            // 가로: 댓글이 오른쪽 → 영상은 왼쪽 남은 칸 가운데로
            box.animate().translationX(if (open) sheetH / 2f else 0f).setDuration(220).start()
        } else {
            box.pivotX = box.width / 2f
            box.pivotY = 0f
            // Keep portrait video full width while the comments sheet overlays its lower part.
            // Scaling both axes made the video look like a tiny thumbnail on narrow phones.
            val visibleHeight = (root.height - sheetH).coerceAtLeast(0)
            val videoOffset = if (open) -((box.height - visibleHeight).coerceAtLeast(0) / 2f) else 0f
            box.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(videoOffset).setDuration(220).start()
        }
        // 영상 위 글자·버튼은 댓글 보는 동안 숨김
        for (i in 0 until h.root.childCount) {
            val v = h.root.getChildAt(i)
            if (v !== box) v.animate().alpha(if (open) 0f else 1f).setDuration(150).start()
        }
    }

    private fun openChannel(pos: Int, chUrl: String?) {
        if (pos !in items.indices) return
        val url = chUrl ?: items[pos].uploaderUrl ?: return
        player?.pause()
        NavigationHelper.openChannelFragment(
            requireActivity().supportFragmentManager,
            items[pos].serviceId,
            url,
            items[pos].uploaderName ?: ""
        )
    }

    /** 구독 ↔ 구독 취소 (구독 탭·유튜브 계정에도 반영). */
    private fun toggleSubscribe(h: PageHolder) {
        val pos = h.bindingAdapterPosition
        if (pos !in items.indices) return
        val it = items[pos]
        val url = h.channelUrl ?: it.uploaderUrl ?: return
        val key = normalize(url)
        val app = requireContext().applicationContext
        val wasSub = key in subscribed
        toggledHere += key
        if (wasSub) subscribed -= key else subscribed += key
        bindSide(h, pos)
        Thread {
            runCatching {
                val m = SubscriptionManager(app)
                if (wasSub) {
                    m.deleteSubscription(it.serviceId, url).blockingAwait()
                } else {
                    val ch = ChannelInfo.getInfo(NewPipe.getService(it.serviceId), url)
                    m.insertSubscription(SubscriptionEntity.from(ch))
                }
            }.onFailure { e ->
                android.util.Log.w("BtShorts", "subscribe toggle failed", e)
                view?.post { Toast.makeText(app, "구독을 바꾸지 못했어요. 다시 눌러 주세요.", Toast.LENGTH_SHORT).show() }
            }
        }.start()
        Toast.makeText(app, if (wasSub) "구독을 취소했어요" else "'${it.uploaderName}' 구독했어요", Toast.LENGTH_SHORT).show()
    }

    /** 좋아요 ↔ 취소 (유튜브 계정에 반영, 로그인 필요). force=true 면 '좋아요'만 (두 번 눌렀을 때). */
    private fun toggleLike(h: PageHolder, force: Boolean = false) {
        val pos = h.bindingAdapterPosition
        if (pos !in items.indices) return
        val app = requireContext().applicationContext
        if (!YtAccount.isLoggedIn(app)) {
            Toast.makeText(app, "좋아요는 보관함 → 로그인 후에 누를 수 있어요", Toast.LENGTH_SHORT).show()
            return
        }
        val it = items[pos]
        val was = liked[it.url] == true
        if (force && was) return
        val now = !was
        liked[it.url] = now
        likeCount[it.url]?.let { n -> likeCount[it.url] = n + if (now) 1 else -1 }
        bindSide(h, pos)
        val videoId = urlCache[it.url]?.id ?: org.schabi.newpipe.ytaccount.YtApi.videoIdFromUrl(it.url) ?: return
        pool.execute {
            runCatching {
                YtApi(YtAccount.tokenBlocking(app) ?: error("로그인 필요")).rate(videoId, if (now) "like" else "none")
            }.onFailure { e ->
                android.util.Log.w("BtShorts", "rate failed", e)
                liked[it.url] = was
                view?.post {
                    holderAt(pos)?.let { hh -> bindSide(hh, pos) }
                    Toast.makeText(app, "좋아요를 보내지 못했어요", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** 두 번 누르기: 가운데 큰 엄지가 잠깐 뜨고 좋아요. */
    private fun doubleTapLike(h: PageHolder) {
        h.bigHeart.apply {
            visibility = View.VISIBLE
            alpha = 1f
            scaleX = 0.6f
            scaleY = 0.6f
            animate().scaleX(1.1f).scaleY(1.1f).setDuration(180).withEndAction {
                animate().alpha(0f).setStartDelay(350).setDuration(250).withEndAction { visibility = View.GONE }.start()
            }.start()
        }
        toggleLike(h, force = true)
    }

    private fun share(pos: Int) {
        if (pos !in items.indices) return
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, items[pos].url),
                "공유"
            )
        )
    }

    private fun openFull(pos: Int) {
        if (pos !in items.indices) return
        player?.pause()
        val it = items[pos]
        NavigationHelper.openVideoDetailFragment(
            requireContext(),
            requireActivity().supportFragmentManager,
            it.serviceId,
            it.url,
            it.name,
            null,
            false
        )
    }

    /**
     * 터치를 '엿보기만' 하는 칸: 세로 넘기기는 ViewPager2 가 그대로 받고,
     * 가장자리 꾹 = 2배속, 가운데 짧게 = 멈춤/재생.
     */
    @SuppressLint("ViewConstructor")
    private inner class TouchFrame(c: android.content.Context) : FrameLayout(c) {
        var holder: PageHolder? = null
        var side: View? = null
        private val slop = ViewConfiguration.get(c).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var downAt = 0L
        private var moved = false
        private var boosted = false
        private var down = false
        private var lastTapAt = 0L
        private var onControl = false

        /** (x, y)(이 뷰 기준) 아래에 눌리는 뷰가 있나. */
        private fun hitsClickable(g: android.view.ViewGroup, x: Float, y: Float): Boolean {
            for (i in g.childCount - 1 downTo 0) {
                val v = g.getChildAt(i)
                if (v.visibility != View.VISIBLE) continue
                if (x < v.left || x >= v.right || y < v.top || y >= v.bottom) continue
                if (v.isClickable && v !is TouchFrame) return true
                if (v is android.view.ViewGroup && hitsClickable(v, x - v.left + v.scrollX, y - v.top + v.scrollY)) return true
            }
            return false
        }
        private val singleTap = Runnable { player?.let { if (it.isPlaying) it.pause() else it.play() } }
        private val boost = Runnable {
            // 2배속 고정 상태에서 꾹 누르면 → 화면을 비우고 '아래로 당기면 종료' 안내 (유튜브처럼)
            if (down && !moved && speedLocked) {
                boosted = true
                unlockedNow = true
                parent?.requestDisallowInterceptTouchEvent(true)
                holder?.boostUi(true, "↓  2배속을 종료하려면 아래로 당기세요.")
                boostOwner = this
                return@Runnable
            }
            // 손가락이 아직 그대로 있고, 이 칸이 지금 재생 중인 쇼츠일 때만
            if (down && !moved && holder?.bindingAdapterPosition == current) {
                boosted = true
                parent?.requestDisallowInterceptTouchEvent(true) // 2배속 중엔 넘기기 막기
                player?.setPlaybackParameters(PlaybackParameters(2f))
                holder?.speedBadge?.apply {
                    text = "2배 ▶▶"
                    visibility = View.VISIBLE
                }
                holder?.boostUi(true, "↓  2배속을 고정하려면 아래로 당기세요.")
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                boostOwner = this
            }
        }

        /** 2배속 끄기 (손 뗌·넘기기 시작·쇼츠 바뀜 등 어떤 경우든). */
        fun cancelBoost() {
            removeCallbacks(boost)
            // 2배속 고정이면 손을 떼도·넘겨도 그대로 2배속
            if (boosted && !speedLocked) player?.setPlaybackParameters(PlaybackParameters(1f))
            boosted = false
            if (!speedLocked) holder?.speedBadge?.visibility = View.GONE
            holder?.boostUi(false, null)
            toggled = false
            if (boostOwner === this) boostOwner = null
        }
        private var unlockedNow = false

        /** 이번 누름에서 이미 고정/해제를 했는지 */
        private var toggled = false

        // 이 칸으로 오는 모든 터치를 정확히 한 번씩 본다 (부모가 넘기기를 가로채면 CANCEL 도 여기로 옴)
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            watch(ev)
            super.dispatchTouchEvent(ev)
            return true
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean = true

        private fun watch(ev: MotionEvent) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelBoost()
                    down = true
                    downX = ev.x
                    downY = ev.y
                    downAt = ev.eventTime
                    moved = false
                    unlockedNow = false
                    // 가장자리 + (태블릿 가로처럼) 영상 양옆 빈 곳 어디든
                    val tex = holder?.videoBox?.let { vb ->
                        (0 until vb.childCount).map { vb.getChildAt(it) }
                            .firstOrNull { it is TextureView && it.width > 0 && it.visibility == View.VISIBLE }
                    }
                    val outside = tex != null && tex.width < width * 0.8f && (ev.x < tex.left || ev.x > tex.right)

                    @Suppress("UNUSED_VARIABLE")
                    val edge = outside || ev.x < width * 0.25f || ev.x > width * 0.75f
                    // 버튼(좋아요·댓글·공유·구독·프사) 위를 누른 건 일시정지·2배속으로 치지 않음
                    onControl = hitsClickable(this, ev.x, ev.y)
                    // 유튜브처럼 화면 어디든 꾹 누르면 2배속
                    if (!onControl) postDelayed(boost, 400L)
                }

                MotionEvent.ACTION_MOVE -> if (boosted && !toggled && ev.y - downY > slop * 4) {
                    toggled = true
                    if (!speedLocked) {
                        // 2배속 중 아래로 당기면 → 2배속 고정
                        speedLocked = true
                        holder?.speedBadge?.apply {
                            text = "2배 ▶▶ 고정"
                            visibility = View.VISIBLE
                        }
                        holder?.boostUi(true, "2배속으로 고정했어요")
                    } else {
                        // 고정 중 꾹 누르고 아래로 당기면 → 보통 속도로
                        speedLocked = false
                        player?.setPlaybackParameters(PlaybackParameters(1f))
                        holder?.speedBadge?.visibility = View.GONE
                        holder?.boostUi(true, "보통 속도로 돌아왔어요")
                    }
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                } else if (!boosted &&
                    (Math.abs(ev.x - downX) > slop || Math.abs(ev.y - downY) > slop)
                ) {
                    moved = true
                    removeCallbacks(boost)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    down = false
                    val wasBoosted = boosted
                    cancelBoost()
                    if (!wasBoosted && !unlockedNow && !onControl && ev.actionMasked == MotionEvent.ACTION_UP && !moved &&
                        ev.eventTime - downAt < 300L
                    ) {
                        val h = holder
                        if (ev.eventTime - lastTapAt < 300L && h != null) {
                            // 두 번 누르기 → 좋아요
                            removeCallbacks(singleTap)
                            lastTapAt = 0L
                            doubleTapLike(h)
                        } else {
                            lastTapAt = ev.eventTime
                            postDelayed(singleTap, 300L)
                        }
                    }
                }
            }
        }
    }
}
