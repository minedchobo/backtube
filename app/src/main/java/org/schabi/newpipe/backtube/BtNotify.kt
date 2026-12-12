package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.feed.model.FeedGroupEntity
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.local.feed.notifications.NotificationWorker
import org.schabi.newpipe.local.feed.service.FeedLoadManager
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.AccountActivity
import org.schabi.newpipe.ytaccount.YtAccount
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 귤튜브 알림: 구독 채널이 올린 새 영상·라이브 목록 (위 줄 종 단추 → 알림 화면).
 * 보여 주는 방법(설정 · 알림 화면 오른쪽 위 톱니):
 *  - off   : 끄기 (종 단추도 숨김)
 *  - tap   : 종을 눌러야만 보기 — 숫자·팝업 없음 (기본)
 *  - badge : 종에 새 알림 수
 *  - popup : 새 알림 수 + 폰 알림(팝업) — 원래 있던 '새 영상 알림' 일꾼을 켜고 모든 구독 채널을 알림 대상으로
 * 목록은 '구독' 탭이 쓰는 새 영상 모음(feed)을 그대로 씀 — 따로 서버에 묻지 않음.
 */
object BtNotify {
    const val KEY = "bt_notify_mode"
    const val OFF = "off"
    const val TAP = "tap"
    const val BADGE = "badge"
    const val POPUP = "popup"
    private const val ID_BELL = 0x6274_0001
    private const val ID_ACCOUNT = 0x6274_0002

    val MODES = listOf(
        TAP to "종을 눌러야만 보기 (숫자·팝업 없음)",
        BADGE to "종에 새 알림 수 표시",
        POPUP to "새 알림 수 + 폰 알림(팝업)",
        OFF to "알림 끄기 (종 단추 숨김)"
    )

    private val main = Handler(Looper.getMainLooper())
    private val badges = CopyOnWriteArrayList<WeakReference<TextView>>()

    @JvmStatic
    fun mode(c: Context): String = PreferenceManager.getDefaultSharedPreferences(c).getString(KEY, TAP) ?: TAP

    fun modeLabel(c: Context) = MODES.firstOrNull { it.first == mode(c) }?.second ?: MODES[0].second

    private fun sp(c: Context) = c.getSharedPreferences("bt_notify", Context.MODE_PRIVATE)

    /** 마지막으로 알림 화면을 본 때 (처음이면 하루 전부터 '새 알림') */
    private fun lastSeen(c: Context): Long {
        val p = sp(c)
        if (!p.contains("seen")) p.edit().putLong("seen", System.currentTimeMillis() - 24 * 3600_000L).apply()
        return p.getLong("seen", 0)
    }

    fun markSeen(c: Context) {
        sp(c).edit().putLong("seen", System.currentTimeMillis()).apply()
        refreshBadges(c)
    }

    private fun time(s: StreamEntity): Long = s.uploadDate?.toInstant()?.toEpochMilli() ?: 0L
    private fun isLive(s: StreamEntity) = s.streamType == StreamType.LIVE_STREAM || s.streamType == StreamType.AUDIO_LIVE_STREAM

    /** 최근 2주 새 영상·라이브 (최신 순, 백그라운드에서 부를 것) */
    fun items(c: Context): List<StreamEntity> = runCatching {
        val since = System.currentTimeMillis() - 14L * 24 * 3600_000
        NewPipeDatabase.getInstance(c).feedDAO()
            .getStreams(FeedGroupEntity.GROUP_ALL_ID, true, true, null)
            .blockingGet().orEmpty().map { it.stream }
            .filter { isLive(it) || time(it) >= since }
            .sortedWith(compareByDescending<StreamEntity> { isLive(it) }.thenByDescending { time(it) })
            .take(150)
    }.getOrDefault(emptyList())

    private fun unread(c: Context): Int {
        val seen = lastSeen(c)
        return items(c).count { !isLive(it) && time(it) > seen }
    }

    /** 종 숫자 다시 세기 (숫자 표시 방식일 때만 보임) */
    @JvmStatic
    fun refreshBadges(c: Context) {
        val app = c.applicationContext
        val show = mode(app) == BADGE || mode(app) == POPUP
        Thread({
            val n = if (show) unread(app) else 0
            main.post {
                badges.removeAll { it.get() == null }
                badges.forEach { r ->
                    r.get()?.apply {
                        text = if (n > 99) "99+" else n.toString()
                        visibility = if (n > 0) View.VISIBLE else View.GONE
                    }
                }
            }
        }, "bt-notify-count").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    @Volatile private var loading = false

    /** 구독 채널 새 영상 다시 모으기 (오래됐을 때만 실제로 받음) */
    fun refreshFeed(c: Context, done: () -> Unit) {
        if (loading) { main.postDelayed(done, 500); return }
        loading = true
        val app = c.applicationContext
        FeedLoadManager(app).startLoading()
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ loading = false; done(); refreshBadges(app) }, { loading = false; done() })
    }

    /** 앱이 켜질 때: 숫자 표시 방식이면 뒤에서 한 번 모아 숫자 갱신 */
    @JvmStatic
    fun onAppStart(c: Context) {
        val app = c.applicationContext
        val m = mode(app)
        if (m == BADGE || m == POPUP) main.postDelayed({ refreshFeed(app) {} }, 20_000)
        if (m == POPUP) Thread({ enableAllChannels(app) }, "bt-notify-subs").start()
    }

    /** 보여 주는 방법을 바꿈 → 폰 알림 일꾼 켜고/끄기 */
    @JvmStatic
    fun applyMode(c: Context) {
        val app = c.applicationContext
        val popup = mode(app) == POPUP
        val key = app.getString(R.string.enable_streams_notifications)
        val prefs = PreferenceManager.getDefaultSharedPreferences(app)
        if (prefs.getBoolean(key, false) != popup) prefs.edit().putBoolean(key, popup).apply()
        if (popup) Thread({ enableAllChannels(app) }, "bt-notify-subs").start()
        runCatching { NotificationWorker.initialize(app) }
        refreshBadges(app)
    }

    /** 폰 알림은 '알림 켠 채널'만 확인함 → 모든 구독 채널을 알림 켬으로 */
    private fun enableAllChannels(c: Context) = runCatching {
        val dao = NewPipeDatabase.getInstance(c).subscriptionDAO()
        val off = dao.getAll().blockingFirst().filter { it.notificationMode == 0 }
        if (off.isNotEmpty()) { off.forEach { it.notificationMode = 1 }; dao.update(off) }
    }

    fun setMode(a: Activity, m: String) {
        PreferenceManager.getDefaultSharedPreferences(a).edit().putString(KEY, m).apply()
        if (m == POPUP && android.os.Build.VERSION.SDK_INT >= 33) {
            runCatching {
                org.schabi.newpipe.util.PermissionHelper.checkPostNotificationsPermission(
                    a, org.schabi.newpipe.util.PermissionHelper.POST_NOTIFICATIONS_REQUEST_CODE)
            }
        }
        applyMode(a)
        a.invalidateOptionsMenu()
    }

    fun chooseMode(a: Activity, after: (() -> Unit)? = null) {
        val now = mode(a)
        BtSheet.show(a, "알림 보여 주기") { body, d ->
            MODES.forEach { (k, label) ->
                body.addView(BtSheet.row(a, null, label, null, checked = k == now) {
                    d.dismiss()
                    setMode(a, k)
                    after?.invoke()
                })
            }
        }
    }

    // ───────── 위 줄 단추 ─────────

    /** 종 단추 (숫자 딱지 포함) */
    @JvmStatic
    fun bellView(a: FragmentActivity, tint: Int): View {
        val c: Context = a
        val box = FrameLayout(c)
        val icon = ImageView(c).apply {
            setImageResource(R.drawable.ic_notifications)
            imageTintList = ColorStateList.valueOf(tint)
            val p = BtUi.dp(c, 12)
            setPadding(p, p, p, p)
        }
        box.addView(icon, FrameLayout.LayoutParams(BtUi.dp(c, 48), BtUi.dp(c, 48), Gravity.CENTER))
        val badge = BtUi.text(c, "", 10f, bold = true).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = BtUi.rounded(0xFFE53945.toInt(), BtUi.dp(c, 9).toFloat())
            minWidth = BtUi.dp(c, 18)
            setPadding(BtUi.dp(c, 4), 0, BtUi.dp(c, 4), 0)
            visibility = View.GONE
        }
        box.addView(badge, FrameLayout.LayoutParams(WRAP_CONTENT, BtUi.dp(c, 18), Gravity.TOP or Gravity.END).apply {
            topMargin = BtUi.dp(c, 6); marginEnd = BtUi.dp(c, 4)
        })
        badges.add(WeakReference(badge))
        box.contentDescription = "알림"
        borderless(box)
        box.setOnClickListener { open(a) }
        refreshBadges(c)
        return box
    }

    /** 계정 단추 (내 채널 사진, 없으면 사람 모양) → 계정 설정 */
    @JvmStatic
    fun accountView(a: Activity, tint: Int): View {
        val c: Context = a
        val box = FrameLayout(c)
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = BtUi.rounded(0x33FFFFFF, BtUi.dp(c, 14).toFloat())
        }
        val url = YtAccount.channelAvatar(c)
        if (YtAccount.isLoggedIn(c) && !url.isNullOrBlank()) {
            CoilHelper.loadAvatar(img, url)
        } else {
            img.setImageResource(R.drawable.ic_person)
            img.imageTintList = ColorStateList.valueOf(tint)
            img.background = null
        }
        box.addView(img, FrameLayout.LayoutParams(BtUi.dp(c, 28), BtUi.dp(c, 28), Gravity.CENTER))
        box.contentDescription = "계정"
        borderless(box)
        box.setOnClickListener { AccountActivity.open(a) }
        return box
    }

    private fun borderless(v: View) {
        val tv = android.util.TypedValue()
        v.context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        v.setBackgroundResource(tv.resourceId)
        v.isClickable = true
        v.isFocusable = true
    }

    /** 위 줄 메뉴: 검색 왼쪽에 종, 오른쪽에 계정 (검색 단추 순서 = 1) */
    @JvmStatic
    fun setupMenu(a: FragmentActivity, menu: Menu, tint: Int) {
        if (mode(a) != OFF && menu.findItem(ID_BELL) == null) {
            menu.add(Menu.NONE, ID_BELL, 0, "알림").apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                actionView = bellView(a, tint).apply { layoutParams = ViewGroup.LayoutParams(BtUi.dp(a, 48), BtUi.dp(a, 48)) }
            }
        }
        if (menu.findItem(ID_ACCOUNT) == null) {
            menu.add(Menu.NONE, ID_ACCOUNT, 2, "계정").apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                actionView = accountView(a, tint).apply { layoutParams = ViewGroup.LayoutParams(BtUi.dp(a, 48), BtUi.dp(a, 48)) }
            }
        }
    }

    @JvmStatic
    fun open(a: FragmentActivity) {
        runCatching {
            a.supportFragmentManager.beginTransaction()
                .setCustomAnimations(R.animator.custom_fade_in, R.animator.custom_fade_out,
                    R.animator.custom_fade_in, R.animator.custom_fade_out)
                .replace(R.id.fragment_holder, BtNotifyFragment())
                .addToBackStack("bt_notify")
                .commit()
        }
    }
}

/** 알림 화면: 위에 '보여 주기' 설정 줄, 아래 새 영상·라이브 목록 (새 것은 귤색 점) */
class BtNotifyFragment : BaseFragment() {
    private var list: RecyclerView? = null
    private var swipe: SwipeRefreshLayout? = null
    private var empty: TextView? = null
    private var modeSub: TextView? = null
    private var items: List<StreamEntity> = emptyList()
    private var seenBefore = 0L

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val c = requireContext()
        fun dp(v: Int) = BtUi.dp(c, v)
        seenBefore = c.getSharedPreferences("bt_notify", Context.MODE_PRIVATE).getLong("seen", 0)
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        // 설정 줄
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(10))
        }
        val names = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        names.addView(BtUi.text(c, "알림 보여 주기", 15f, bold = true))
        modeSub = BtUi.text(c, BtNotify.modeLabel(c), 13f, alpha = 0.7f)
        names.addView(modeSub)
        row.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(BtUi.icon(c, R.drawable.ic_settings, 22).apply { alpha = 0.8f })
        BtUi.clickable(row) {
            BtNotify.chooseMode(requireActivity()) { modeSub?.text = BtNotify.modeLabel(requireContext()) }
        }
        col.addView(row)
        col.addView(View(c).apply { setBackgroundColor(0x30808080) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))

        val rv = RecyclerView(c).apply {
            layoutManager = LinearLayoutManager(c)
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(120))
            adapter = Adapter()
        }
        list = rv
        val frame = FrameLayout(c)
        frame.addView(rv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        empty = BtUi.text(c, "불러오는 중…", 15f, alpha = 0.7f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), 0)
        }
        frame.addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        val sw = SwipeRefreshLayout(c).apply {
            setColorSchemeColors(BtUi.ACCENT)
            addView(frame)
            setOnRefreshListener { reload(fetch = true) }
        }
        swipe = sw
        col.addView(sw, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return BtUi.centered(c, col, maxDp = 820)
    }

    override fun onViewCreated(rootView: View, savedInstanceState: Bundle?) {
        super.onViewCreated(rootView, savedInstanceState)
        reload(fetch = false)
        // 오래된 목록이면 새로 모음 (끝나면 다시 그림)
        reload(fetch = true, quiet = true)
    }

    override fun onResume() {
        super.onResume()
        setTitle("알림")
    }

    override fun onPause() {
        super.onPause()
        context?.let { BtNotify.markSeen(it) }
    }

    private fun reload(fetch: Boolean, quiet: Boolean = false) {
        val c = context?.applicationContext ?: return
        if (fetch) {
            if (!quiet) swipe?.isRefreshing = true
            BtNotify.refreshFeed(c) { swipe?.isRefreshing = false; reload(fetch = false) }
            return
        }
        Thread({
            val got = BtNotify.items(c)
            val noSubs = got.isEmpty() && runCatching {
                NewPipeDatabase.getInstance(c).subscriptionDAO().getAll().blockingFirst().isEmpty()
            }.getOrDefault(false)
            list?.post {
                if (!isAdded) return@post
                items = got
                list?.adapter?.notifyDataSetChanged()
                empty?.visibility = if (got.isEmpty()) View.VISIBLE else View.GONE
                empty?.text = if (noSubs)
                    "구독한 채널이 없어요.\n채널을 구독하면 새 영상·라이브가 여기에 떠요."
                else "최근 2주 동안 새 영상이 없어요.\n아래로 당겨 새로 확인해 보세요."
            }
        }, "bt-notify-list").start()
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val c = parent.context
            fun dp(v: Int) = BtUi.dp(c, v)
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(14), dp(8))
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            row.addView(View(c).apply { id = android.R.id.background; background = BtUi.rounded(BtUi.ACCENT, dp(4).toFloat()) },
                LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
            val img = ImageView(c).apply {
                id = android.R.id.icon; scaleType = ImageView.ScaleType.CENTER_CROP
                background = BtUi.rounded(0x33808080, dp(8).toFloat()); clipToOutline = true
            }
            val imgBox = FrameLayout(c)
            imgBox.addView(img, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            imgBox.addView(BtUi.text(c, "LIVE", 11f, bold = true).apply {
                id = android.R.id.hint; setTextColor(Color.WHITE)
                background = BtUi.rounded(0xFFE53945.toInt(), dp(4).toFloat()); setPadding(dp(5), dp(1), dp(5), dp(1))
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(4), dp(4)) })
            row.addView(imgBox, LinearLayout.LayoutParams(dp(128), dp(72)))
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
            col.addView(BtUi.text(c, "", 13f, alpha = 0.75f, lines = 1).apply { id = android.R.id.text1; ellipsize = TextUtils.TruncateAt.END })
            col.addView(BtUi.text(c, "", 15f, bold = true, lines = 2).apply { id = android.R.id.text2 })
            col.addView(BtUi.text(c, "", 12f, alpha = 0.6f, lines = 1).apply { id = android.R.id.summary })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val s = items.getOrNull(position) ?: return
            val v = h.itemView
            val live = s.streamType == StreamType.LIVE_STREAM || s.streamType == StreamType.AUDIO_LIVE_STREAM
            val t = s.uploadDate?.toInstant()?.toEpochMilli() ?: 0L
            v.findViewById<View>(android.R.id.background).visibility = if (!live && t > seenBefore) View.VISIBLE else View.INVISIBLE
            CoilHelper.loadThumbnail(v.findViewById(android.R.id.icon), s.thumbnailUrl)
            v.findViewById<View>(android.R.id.hint).visibility = if (live) View.VISIBLE else View.GONE
            v.findViewById<TextView>(android.R.id.text1).text =
                if (live) "${s.uploader} 님이 라이브 중이에요" else "${s.uploader} 님이 새 영상을 올렸어요"
            v.findViewById<TextView>(android.R.id.text2).text = BtTitles.display(s.url, s.title)
            v.findViewById<TextView>(android.R.id.summary).text = when {
                s.uploadDate != null -> runCatching { Localization.relativeTime(s.uploadDate!!) }.getOrDefault("")
                else -> s.textualUploadDate.orEmpty()
            }
            BtUi.clickable(v) {
                val a = activity ?: return@clickable
                NavigationHelper.openVideoDetailFragment(
                    a, a.supportFragmentManager, s.serviceId, s.url, s.title, null, false
                )
            }
        }
    }
}
