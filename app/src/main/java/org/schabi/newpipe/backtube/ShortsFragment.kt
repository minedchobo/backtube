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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 귤튜브 Shorts 탭: 구독 채널들의 최신 쇼츠를 세로로 넘기며 본다.
 * 화면 왼쪽·오른쪽 가장자리를 꾹 누르고 있으면 2배속, 가운데 짧게 누르면 멈춤/재생.
 */
class ShortsFragment : BaseFragment() {

    private val items = ArrayList<StreamInfoItem>()
    private lateinit var pager: ViewPager2
    private lateinit var status: TextView
    private var player: ExoPlayer? = null
    private val texture by lazy { TextureView(requireContext()) }
    private val urlCache = ConcurrentHashMap<String, StreamInfo>()
    private val pool = Executors.newFixedThreadPool(3)
    private var current = -1
    private var loaded = false

    private fun dp(v: Int) = BtUi.dp(requireContext(), v)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val c = requireContext()
        val root = FrameLayout(c).apply { setBackgroundColor(Color.BLACK) }
        pager = ViewPager2(c).apply {
            orientation = ViewPager2.ORIENTATION_VERTICAL
            adapter = PageAdapter()
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = playAt(position)
            })
        }
        root.addView(pager, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        status = BtUi.text(c, "쇼츠를 모으는 중…", 16f).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        root.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        return root
    }

    override fun onResume() {
        super.onResume()
        if (!loaded) {
            loaded = true
            loadFeed()
        } else {
            player?.play()
        }
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun onDestroyView() {
        view?.removeCallbacks(tick)
        super.onDestroyView()
        player?.release()
        player = null
        current = -1
    }

    override fun onDestroy() {
        super.onDestroy()
        pool.shutdownNow()
    }

    // ---------- 쇼츠 모으기 ----------

    private fun loadFeed() {
        val app = requireContext().applicationContext
        Thread {
            val found = runCatching { collect(app) }
                .onFailure { android.util.Log.w("BtShorts", "collect failed", it) }.getOrDefault(emptyList())
            view?.post {
                if (!isAdded) return@post
                items.clear()
                items.addAll(found)
                pager.adapter?.notifyDataSetChanged()
                status.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                status.text = "쇼츠를 찾지 못했어요. 인터넷 연결을 확인해 주세요."
                if (items.isNotEmpty()) playAt(pager.currentItem)
            }
        }.start()
    }

    /** 구독 채널(최대 15곳)의 쇼츠를 번갈아 섞는다. 구독이 없으면 검색으로. */
    private fun collect(app: android.content.Context): List<StreamInfoItem> {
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

        val perChannel = channelUrls.map { u ->
            pool.submit<List<StreamInfoItem>> {
                runCatching {
                    val ch = ChannelInfo.getInfo(yt, u)
                    val tab = ch.tabs.firstOrNull { it.contentFilters.contains(ChannelTabs.SHORTS) }
                        ?: return@runCatching emptyList<StreamInfoItem>()
                    ChannelTabInfo.getInfo(yt, tab).relatedItems.filterIsInstance<StreamInfoItem>().take(5)
                }.onFailure { android.util.Log.w("BtShorts", "channel $u failed: $it") }.getOrDefault(emptyList())
            }
        }.map { runCatching { it.get() }.getOrDefault(emptyList()) }

        val mixed = ArrayList<StreamInfoItem>()
        val maxLen = perChannel.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) perChannel.forEach { if (i < it.size) mixed += it[i] }

        if (mixed.size < 5) {
            runCatching {
                val q = yt.searchQHFactory.fromQuery("#shorts")
                val all = SearchInfo.getInfo(yt, q).relatedItems.filterIsInstance<StreamInfoItem>()
                android.util.Log.i("BtShorts", "search items=${all.size}")
                all.filter { it.isShortFormContent || it.duration in 1..70 }.ifEmpty { all }
            }.onFailure { android.util.Log.w("BtShorts", "search failed", it) }
                .getOrNull()?.let { mixed += it }
        }
        android.util.Log.i("BtShorts", "subs=${subs.size} channels=${channelUrls.size} total=${mixed.size}")
        return mixed.distinctBy { it.url }
    }

    // ---------- 재생 ----------

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val c = requireContext()
        val p = ExoPlayer.Builder(c).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            setVideoTextureView(texture)
            addListener(object : Player.Listener {
                override fun onPlayerError(error: com.google.android.exoplayer2.PlaybackException) {
                    android.util.Log.w("BtShorts", "player error", error)
                }
                override fun onVideoSizeChanged(size: com.google.android.exoplayer2.video.VideoSize) {
                    fitTexture(size.width, size.height)
                }
                override fun onRenderedFirstFrame() {
                    // 첫 화면이 나오면 썸네일 숨김
                    holderAt(current)?.thumb?.visibility = View.INVISIBLE
                }
            })
        }
        player = p
        return p
    }

    private fun playAt(pos: Int) {
        if (pos !in items.indices || !isAdded) return
        current = pos
        val item = items[pos]
        val p = ensurePlayer()
        p.stop()
        p.setPlaybackParameters(PlaybackParameters(1f))
        attachTexture(pos)
        val url = item.url
        val cached = urlCache[url]
        if (cached != null) {
            start(p, cached)
        } else {
            pool.execute {
                val stream = runCatching { resolve(url) }
                    .onFailure { android.util.Log.w("BtShorts", "resolve failed $url", it) }.getOrNull()

                view?.post {
                    if (current != pos || !isAdded) return@post
                    if (stream == null) {
                        Toast.makeText(requireContext(), "이 쇼츠는 재생할 수 없어요. 넘겨 주세요.", Toast.LENGTH_SHORT).show()
                    } else {
                        urlCache[url] = stream
                        start(p, stream)
                    }
                }
            }
        }
        // 다음 것 미리 주소 받아 두기
        if (pos + 1 in items.indices) {
            val next = items[pos + 1].url
            if (!urlCache.containsKey(next)) pool.execute { runCatching { resolve(next) }.getOrNull()?.let { urlCache[next] = it } }
        }
    }

    /** 영상 정보 (영상·소리가 따로인 요즘 방식도 본 플레이어와 같은 방법으로 재생). */
    private fun resolve(url: String): StreamInfo =
        StreamInfo.getInfo(NewPipe.getService(YtAccount.youtubeServiceId), url)

    private val resolver by lazy {
        val c = requireContext().applicationContext
        org.schabi.newpipe.player.resolver.VideoPlaybackResolver(
            c,
            org.schabi.newpipe.player.helper.PlayerDataSource(
                c, com.google.android.exoplayer2.upstream.DefaultBandwidthMeter.Builder(c).build()
            ),
            object : org.schabi.newpipe.player.resolver.VideoPlaybackResolver.QualityResolver {
                override fun getDefaultResolutionIndex(sortedVideos: List<org.schabi.newpipe.extractor.stream.VideoStream>) =
                    org.schabi.newpipe.util.ListHelper.getDefaultResolutionIndex(c, sortedVideos)
                override fun getOverrideResolutionIndex(
                    sortedVideos: List<org.schabi.newpipe.extractor.stream.VideoStream>, playbackQuality: String?
                ) = org.schabi.newpipe.util.ListHelper.getDefaultResolutionIndex(c, sortedVideos)
            }
        )
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val h = holderAt(current)
            if (h != null && p.duration > 0) h.progress.progress = (p.currentPosition * 1000 / p.duration).toInt()
            view?.postDelayed(this, 200L)
        }
    }

    private fun start(p: ExoPlayer, info: StreamInfo) {
        // 채널 탭 목록의 제목은 유튜브가 영어로 바꿔 줄 때가 있어 → 영상 정보의 제목으로 교체
        if (current in items.indices && items[current].url == info.url) {
            holderAt(current)?.title?.text = info.name
        }
        view?.removeCallbacks(tick)
        view?.post(tick)
        val source = runCatching { resolver.resolve(info) }
            .onFailure { android.util.Log.w("BtShorts", "resolve source failed", it) }.getOrNull()
        if (source == null) {
            Toast.makeText(requireContext(), "이 쇼츠는 재생할 수 없어요. 넘겨 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        p.setMediaSource(source)
        p.prepare()
        if (isResumed) p.play()
    }

    /** 영상 비율 그대로 화면 안에 맞춤 (늘어나지 않게). */
    private fun fitTexture(vw: Int, vh: Int) {
        val box = texture.parent as? View ?: return
        if (vw <= 0 || vh <= 0 || box.width == 0) return
        val scale = minOf(box.width / vw.toFloat(), box.height / vh.toFloat())
        texture.layoutParams = FrameLayout.LayoutParams((vw * scale).toInt(), (vh * scale).toInt(), Gravity.CENTER)
    }

    private fun holderAt(pos: Int) =
        (pager.getChildAt(0) as? RecyclerView)?.findViewHolderForAdapterPosition(pos) as? PageHolder

    private fun attachTexture(pos: Int) {
        val holder = holderAt(pos) ?: return
        if (texture.parent === holder.videoBox) return
        (texture.parent as? ViewGroup)?.removeView(texture)
        // 영상은 썸네일 위에, 글자·버튼 아래에
        holder.videoBox.addView(texture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        holder.thumb.visibility = View.VISIBLE
    }

    // ---------- 한 장(쇼츠 하나) ----------

    private inner class PageHolder(val root: FrameLayout) : RecyclerView.ViewHolder(root) {
        val videoBox = FrameLayout(root.context)
        val thumb = ImageView(root.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val title = BtUi.text(root.context, "", 16f, bold = true, lines = 2).apply { setTextColor(Color.WHITE) }
        val channel = BtUi.text(root.context, "", 14f, lines = 1).apply { setTextColor(Color.WHITE); alpha = 0.85f }
        val speedBadge = BtUi.text(root.context, "2배속 ▶▶", 15f, bold = true).apply {
            setTextColor(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, BtUi.dp(root.context, 16).toFloat())
            setPadding(BtUi.dp(root.context, 14), BtUi.dp(root.context, 6), BtUi.dp(root.context, 14), BtUi.dp(root.context, 6))
            visibility = View.GONE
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
            val root = TouchFrame(c).apply { layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT) }
            val h = PageHolder(root)
            h.videoBox.addView(h.thumb, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            root.addView(h.videoBox, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            // 아래쪽 글자 가독성용 그림자
            root.addView(View(c).apply {
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(0xCC000000.toInt(), 0x00000000)
                )
            }, FrameLayout.LayoutParams(MATCH_PARENT, BtUi.dp(c, 220), Gravity.BOTTOM))
            val info = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(BtUi.dp(c, 16), 0, BtUi.dp(c, 90), BtUi.dp(c, 20))
                addView(h.title)
                addView(h.channel)
            }
            root.addView(info, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
            // 오른쪽 버튼: 구독 · 공유 · 크게 보기(댓글)
            val side = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, 0, BtUi.dp(c, 10), BtUi.dp(c, 24))
            }
            fun sideBtn(icon: Int, label: String, act: () -> Unit) {
                val b = LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(BtUi.dp(c, 6), BtUi.dp(c, 10), BtUi.dp(c, 6), BtUi.dp(c, 10))
                }
                b.addView(BtUi.icon(c, icon, 32, Color.WHITE))
                b.addView(BtUi.text(c, label, 12f).apply { setTextColor(Color.WHITE) })
                BtUi.clickable(b, act)
                side.addView(b)
            }
            sideBtn(R.drawable.ic_add_circle_outline, "구독") { subscribe(h.bindingAdapterPosition) }
            sideBtn(R.drawable.ic_share, "공유") { share(h.bindingAdapterPosition) }
            sideBtn(R.drawable.ic_comment, "댓글") { openFull(h.bindingAdapterPosition) }
            root.addView(side, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM))
            root.side = side
            root.addView(h.progress, FrameLayout.LayoutParams(MATCH_PARENT, BtUi.dp(c, 4), Gravity.BOTTOM))
            root.addView(h.speedBadge, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = BtUi.dp(c, 24)
            })
            root.holder = h
            return h
        }

        override fun onBindViewHolder(h: PageHolder, position: Int) {
            val it = items[position]
            h.title.text = it.name
            h.channel.text = "@" + (it.uploaderName ?: "")
            CoilHelper.loadThumbnail(h.thumb, it.thumbnails)
            if (position == current) h.root.post { attachTexture(position) }
        }
    }

    private fun subscribe(pos: Int) {
        if (pos !in items.indices) return
        val it = items[pos]
        val url = it.uploaderUrl ?: return
        val app = requireContext().applicationContext
        Thread {
            runCatching {
                val m = SubscriptionManager(app)
                val ch = ChannelInfo.getInfo(NewPipe.getService(it.serviceId), url)
                m.insertSubscription(SubscriptionEntity.from(ch))
            }
            view?.post { Toast.makeText(app, "'${it.uploaderName}' 구독했어요", Toast.LENGTH_SHORT).show() }
        }.start()
    }

    private fun share(pos: Int) {
        if (pos !in items.indices) return
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, items[pos].url), "공유"
        ))
    }

    private fun openFull(pos: Int) {
        if (pos !in items.indices) return
        player?.pause()
        val it = items[pos]
        NavigationHelper.openVideoDetailFragment(
            requireContext(), requireActivity().supportFragmentManager,
            it.serviceId, it.url, it.name, null, false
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
        private val boost = Runnable {
            if (!moved) {
                boosted = true
                parent?.requestDisallowInterceptTouchEvent(true) // 2배속 중엔 넘기기 막기
                player?.setPlaybackParameters(PlaybackParameters(2f))
                holder?.speedBadge?.visibility = View.VISIBLE
            }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            watch(ev)
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            watch(ev)
            return true
        }

        private var lastEvent: MotionEvent? = null

        private fun watch(ev: MotionEvent) {
            if (lastEvent === ev) return
            lastEvent = ev
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y; downAt = ev.eventTime; moved = false; boosted = false
                    val edge = ev.x < width * 0.25f || ev.x > width * 0.75f
                    // 오른쪽 아래 버튼(구독·공유·댓글) 위는 제외
                    val onButtons = side?.let { b ->
                        ev.x >= b.left && ev.y >= b.top
                    } ?: false
                    if (edge && !onButtons) postDelayed(boost, 300L)
                }
                MotionEvent.ACTION_MOVE -> if (!boosted &&
                    (Math.abs(ev.x - downX) > slop || Math.abs(ev.y - downY) > slop)
                ) {
                    moved = true
                    removeCallbacks(boost)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(boost)
                    if (boosted) {
                        player?.setPlaybackParameters(PlaybackParameters(1f))
                        holder?.speedBadge?.visibility = View.GONE
                        boosted = false
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP && !moved && ev.eventTime - downAt < 300L) {
                        player?.let { if (it.isPlaying) it.pause() else it.play() }
                    }
                }
            }
        }
    }
}
