package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.local.feed.FeedFragment
import org.schabi.newpipe.local.subscription.SubscriptionManager
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.util.image.CoilHelper
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.disposables.Disposable

/**
 * 귤튜브 '구독' 탭: 맨 위에 구독 채널 줄(프사 + 실제 채널 이름, 가로로 넘김, 끝에 > 전체 보기),
 * 그 아래 기존 새 영상 피드.
 */
class SubsFragment : BaseFragment() {
    /** 채널 줄 — 화면에 보이는 칸만 만들고, 바뀐 칸만 다시 그림 (예전엔 채널 수백 개를 한꺼번에 만들었음) */
    private val chips = ChipAdapter()
    private lateinit var empty: LinearLayout
    private lateinit var emptyBtn: TextView
    private lateinit var emptyMsg: TextView
    private var importing = false
    private var subCount = -1
    private var sub: Disposable? = null
    // 고정 id: 화면을 다시 만들 때(태블릿 돌리기·앱 복원) 예전 피드 화면이 제자리를 찾게.
    // (매번 새 id 였을 땐 예전 피드가 자리를 못 찾은 채 살아 있고 새 피드가 또 생겨, 눈·물음표 단추가 두 개씩 보였음)
    private val feedId = R.id.bt_subs_feed

    private fun dp(v: Int) = BtUi.dp(requireContext(), v)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        // AppBarLayout 은 MaterialComponents 테마가 필요 → Bridge 테마를 덧씌움
        val dark = org.schabi.newpipe.util.ThemeHelper.isLightThemeSelected(requireContext()).not()
        val c = android.view.ContextThemeWrapper(requireContext(),
            if (dark) com.google.android.material.R.style.Theme_MaterialComponents_Bridge
            else com.google.android.material.R.style.Theme_MaterialComponents_Light_Bridge)
        // 아래로 내리면 채널 줄이 사라지고, 조금 올리면 다시 나타남 (유튜브처럼)
        val root = androidx.coordinatorlayout.widget.CoordinatorLayout(c)
        val appBar = com.google.android.material.appbar.AppBarLayout(c).apply {
            setBackgroundColor(Color.TRANSPARENT)
            elevation = 0f
            stateListAnimator = null
        }
        val header = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val row = androidx.recyclerview.widget.RecyclerView(c).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(c, androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL, false)
            adapter = chips
            itemAnimator = null
            isNestedScrollingEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(dp(8), dp(8), dp(8), dp(6))
        }
        bar.addView(row, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        // > 전체 채널
        val all = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(14), dp(8))
            addView(BtUi.icon(c, R.drawable.ic_chevron_right, 30))
            addView(BtUi.text(c, "전체", 12f, alpha = 0.8f).apply { gravity = Gravity.CENTER })
        }
        BtUi.clickable(all) { startActivity(Intent(c, ChannelListActivity::class.java)) }
        bar.addView(all)
        header.addView(bar)
        header.addView(View(c).apply { setBackgroundColor(0x30808080) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
        appBar.addView(header, com.google.android.material.appbar.AppBarLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            scrollFlags = com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or
                com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS or
                com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
        })
        root.addView(appBar, androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(FrameLayout(c).apply { id = feedId },
            androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
                behavior = com.google.android.material.appbar.AppBarLayout.ScrollingViewBehavior()
            })
        // 구독이 하나도 없을 때: 알 수 없는 기호·'마지막으로 업데이트 된 피드' 대신 한 줄 설명 + 단추 하나
        // 바깥(앱) 테마의 배경색 (덧씌운 Material 테마 배경은 회색이 더 밝았음)
        val bg = android.util.TypedValue().also { requireContext().theme.resolveAttribute(android.R.attr.windowBackground, it, true) }
            .takeIf { it.type >= android.util.TypedValue.TYPE_FIRST_COLOR_INT && it.type <= android.util.TypedValue.TYPE_LAST_COLOR_INT }
            ?: android.util.TypedValue().also { requireContext().theme.resolveAttribute(android.R.attr.colorBackground, it, true) }
        empty = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg.data)
            setPadding(dp(32), 0, dp(32), dp(60))
            isClickable = true
            visibility = View.GONE
        }
        empty.addView(BtUi.icon(c, R.drawable.ic_subscriptions, 56).apply { alpha = 0.7f })
        emptyMsg = BtUi.text(c, "", 18f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(20)) }
        empty.addView(emptyMsg)
        emptyBtn = BtUi.text(c, "", 17f, bold = true).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
            setPadding(dp(28), dp(14), dp(28), dp(14))
        }
        BtUi.clickable(emptyBtn) { onEmptyButton() }
        empty.addView(emptyBtn)
        root.addView(empty, androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        return root
    }

    override fun onViewCreated(rootView: View, savedInstanceState: Bundle?) {
        super.onViewCreated(rootView, savedInstanceState)
        // 예전 버전이 남긴, 자리 없는 피드 화면은 치움
        val stray = childFragmentManager.fragments.filter { it is FeedFragment && it.id != feedId }
        if (stray.isNotEmpty()) {
            childFragmentManager.beginTransaction().apply { stray.forEach { remove(it) } }.commitNowAllowingStateLoss()
        }
        if (childFragmentManager.findFragmentById(feedId) == null) {
            val feed = FeedFragment().also { it.setMenuVisibility(isMenuVisible) }
            childFragmentManager.beginTransaction().replace(feedId, feed).commitAllowingStateLoss()
        }
        // 귤튜브: 피드를 받는 동안 구독 표가 자주 바뀜 → 정렬은 뒤에서, 보이는 내용(이름·사진)이 같으면 다시 그리지 않음,
        // 몰려 오면 잠깐 모았다가 한 번만 (예전엔 매번 채널 칸 수백 개를 지우고 새로 만들어 다른 탭까지 버벅였음)
        sub = SubscriptionManager(requireContext()).subscriptionTable().getAll()
            .debounce(400, java.util.concurrent.TimeUnit.MILLISECONDS)
            .map { l -> l.sortedBy { it.name?.lowercase() ?: "" } }
            .distinctUntilChanged { a, b ->
                a.size == b.size && a.indices.all { i ->
                    a[i].url == b[i].url && a[i].name == b[i].name && a[i].avatarUrl == b[i].avatarUrl
                }
            }
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ fill(it) }, { })
    }

    /**
     * 구독 탭이 안 보일 땐 안쪽 피드 화면의 메뉴(눈·물음표 단추)도 숨김.
     * (안쪽 화면 메뉴는 바깥 탭이 숨겨져도 그대로 남아 음악·홈 탭 위에 겹쳐 보였음)
     */
    override fun setMenuVisibility(menuVisible: Boolean) {
        super.setMenuVisibility(menuVisible)
        if (isAdded) childFragmentManager.fragments.forEach { it.setMenuVisibility(menuVisible && subCount != 0) }
    }

    override fun onDestroyView() {
        sub?.dispose()
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        // 유튜브 앱에서 새로 구독한 채널도 저절로 (6시간에 한 번, 비어 있으면 바로)
        val c = requireContext()
        if (!org.schabi.newpipe.ytaccount.YtAccount.isLoggedIn(c)) return
        val last = c.getSharedPreferences("bt_subs", android.content.Context.MODE_PRIVATE).getLong("import_at", 0)
        if (subCount == 0 || System.currentTimeMillis() - last > 6 * 3600_000L) importNow(quiet = true)
    }

    private fun onEmptyButton() {
        val c = requireContext()
        if (org.schabi.newpipe.ytaccount.YtAccount.isLoggedIn(c)) importNow(quiet = false)
        else org.schabi.newpipe.ytaccount.AccountActivity.open(requireActivity())
    }

    /** 유튜브 계정의 구독 채널을 가져옴 (없는 것만). 새로 생기면 피드도 새로 고침 */
    private fun importNow(quiet: Boolean) {
        if (importing) return
        importing = true
        val app = requireContext().applicationContext
        if (!quiet || subCount == 0) { emptyBtn.text = "가져오는 중…"; emptyBtn.alpha = 0.6f }
        Thread {
            val added = runCatching {
                val token = org.schabi.newpipe.ytaccount.YtAccount.tokenBlocking(app) ?: error("login")
                org.schabi.newpipe.ytaccount.YtAccount.importSubscriptions(app, org.schabi.newpipe.ytaccount.YtApi(token))
            }
            if (added.isSuccess) {
                app.getSharedPreferences("bt_subs", android.content.Context.MODE_PRIVATE).edit()
                    .putLong("import_at", System.currentTimeMillis()).apply()
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                importing = false
                if (!isAdded || view == null) return@post
                val n = added.getOrNull() ?: -1
                // 여러 계정의 구독이 섞여 있으면 한 번 물어봄
                if (added.isSuccess) activity?.let { SubsCleanup.check(it, auto = true) }
                if (n > 0) {
                    (childFragmentManager.findFragmentById(feedId) as? FeedFragment)?.reloadContent()
                    if (!quiet || subCount <= 0) android.widget.Toast.makeText(app, "구독 채널 ${n}개를 가져왔어요", android.widget.Toast.LENGTH_SHORT).show()
                } else if (!quiet) {
                    android.widget.Toast.makeText(
                        app,
                        if (n == 0) "유튜브에 구독한 채널이 없어요" else "가져오지 못했어요. 잠시 뒤 다시 눌러 주세요",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
                updateEmpty()
            }
        }.start()
    }

    private fun updateEmpty() {
        if (!::empty.isInitialized || !isAdded) return
        val loggedIn = org.schabi.newpipe.ytaccount.YtAccount.isLoggedIn(requireContext())
        empty.visibility = if (subCount == 0) View.VISIBLE else View.GONE
        // 비어 있을 땐 피드의 눈·물음표 단추도 숨김 (누를 게 없음)
        childFragmentManager.fragments.forEach { it.setMenuVisibility(isMenuVisible && subCount != 0) }
        emptyMsg.text = if (loggedIn) "구독한 채널이 없어요" else "로그인하면 유튜브 구독이 여기 나와요"
        emptyBtn.text = if (loggedIn) "유튜브 구독 가져오기" else "구글 계정으로 로그인"
        emptyBtn.alpha = 1f
    }

    private fun fill(list: List<SubscriptionEntity>) {
        context?.let { BtSubNames.repairIfNeeded(it, list) }
        if (!isAdded) return
        val c = requireContext()
        val first = subCount < 0
        subCount = list.size
        if (!importing) updateEmpty()
        chips.submitList(list)   // 이미 이름순
        if (list.isEmpty()) {
            // 처음 열었는데 비어 있으면 바로 한 번 가져와 봄
            if (first && org.schabi.newpipe.ytaccount.YtAccount.isLoggedIn(c)) importNow(quiet = true)
        }
    }

    private class ChipHolder(val box: LinearLayout, val img: ImageView, val name: TextView) :
        androidx.recyclerview.widget.RecyclerView.ViewHolder(box) {
        var url: String? = null
    }

    private inner class ChipAdapter : androidx.recyclerview.widget.ListAdapter<SubscriptionEntity, ChipHolder>(
        object : androidx.recyclerview.widget.DiffUtil.ItemCallback<SubscriptionEntity>() {
            override fun areItemsTheSame(a: SubscriptionEntity, b: SubscriptionEntity) = a.serviceId == b.serviceId && a.url == b.url
            override fun areContentsTheSame(a: SubscriptionEntity, b: SubscriptionEntity) = a.name == b.name && a.avatarUrl == b.avatarUrl
        }
    ) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChipHolder {
            val c = parent.context
            val v = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }
            val img = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = BtUi.rounded(0x33808080, dp(28).toFloat())
                clipToOutline = true
            }
            v.addView(img, LinearLayout.LayoutParams(dp(56), dp(56)))
            // 실제 채널 이름, 길면 … (칸이 밀리지 않게 폭 고정)
            val name = BtUi.text(c, "", 12f, lines = 1).apply {
                gravity = Gravity.CENTER
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            }
            v.addView(name, LinearLayout.LayoutParams(dp(68), WRAP_CONTENT))
            val h = ChipHolder(v, img, name)
            BtUi.clickable(v) {
                val s = currentList.getOrNull(h.bindingAdapterPosition) ?: return@clickable
                NavigationHelper.openChannelFragment(requireActivity().supportFragmentManager, s.serviceId, s.url, s.name ?: "")
            }
            return h
        }

        override fun onBindViewHolder(h: ChipHolder, position: Int) {
            val s = getItem(position)
            h.name.text = s.name ?: ""
            if (h.url != s.avatarUrl || h.img.drawable == null) {
                h.url = s.avatarUrl
                CoilHelper.loadAvatar(h.img, s.avatarUrl)
            }
        }
    }
}

/** 전체 구독 채널 + 검색. */
class ChannelListActivity : Activity() {
    private var all: List<SubscriptionEntity> = emptyList()
    private var shown: List<SubscriptionEntity> = emptyList()
    private lateinit var adapter: BaseAdapter
    private var sub: Disposable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        val c = this
        fun dp(v: Int) = BtUi.dp(c, v)
        // 글자색·배경을 직접 정함: 이 화면은 일반 Activity 라 기기(태블릿 One UI)에 따라 기본 글자색이
        // 배경과 거의 같아져 채널 이름이 안 보였음
        val light = ThemeHelper.isLightThemeSelected(c)
        val fg = if (light) 0xFF111111.toInt() else 0xFFF1F1F1.toInt()
        val body = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (light) 0xFFFFFFFF.toInt() else 0xFF141414.toInt())
        }
        val search = EditText(c).apply {
            hint = "채널 검색"
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = BtUi.rounded(0x22808080, dp(22).toFloat())
            setTextColor(fg)
            setHintTextColor(fg and 0x99FFFFFF.toInt())
        }
        body.addView(search, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(10), dp(14), dp(6)) })
        adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(p: Int) = shown[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
                val r = (convert as? LinearLayout) ?: LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    addView(ImageView(c).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        background = BtUi.rounded(0x33808080, dp(24).toFloat())
                        clipToOutline = true
                    }, LinearLayout.LayoutParams(dp(48), dp(48)))
                    // 채널 이름: 글자색을 직접 (이 화면은 일반 Activity 라 기본 글자색이 테마를 못 따라가
                    // 태블릿에서 이름이 안 보였음) + 폭도 남은 자리 전부로
                    addView(BtUi.text(c, "", 17f, lines = 1).apply {
                        setTextColor(fg)
                        minHeight = dp(24)
                    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { marginStart = dp(16) })
                }
                val s = shown[p]
                CoilHelper.loadAvatar(r.getChildAt(0) as ImageView, s.avatarUrl)
                // 이름이 비어 있으면 주소 끝부분(@핸들 등)이라도
                (r.getChildAt(1) as TextView).text = s.name?.takeIf { it.isNotBlank() }
                    ?: s.url?.trimEnd('/')?.substringAfterLast('/').orEmpty()
                return r
            }
        }
        val list = ListView(c).apply {
            divider = null
            this.adapter = this@ChannelListActivity.adapter
            setOnItemClickListener { _, _, p, _ ->
                val s = shown[p]
                NavigationHelper.openChannelFragmentUsingIntent(c, s.serviceId, s.url, s.name ?: "")
            }
        }
        body.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(BtUi.withTopBar(c, "모든 구독 채널", body))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun afterTextChanged(e: Editable?) { filter(e?.toString() ?: "") }
        })
        sub = SubscriptionManager(c).subscriptionTable().getAll()
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ l ->
                all = l.sortedBy { it.name?.lowercase() ?: "" }; filter(search.text.toString())
                BtSubNames.repairIfNeeded(c, l) // 이름이 비어 버린 채널은 뒤에서 다시 채움
            }, { })
    }

    private fun filter(q: String) {
        val t = q.trim().lowercase()
        shown = if (t.isEmpty()) all else all.filter { (it.name ?: "").lowercase().contains(t) }
        adapter.notifyDataSetChanged()
    }

    override fun onDestroy() {
        sub?.dispose()
        super.onDestroy()
    }
}
