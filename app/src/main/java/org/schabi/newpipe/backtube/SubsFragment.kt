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
import android.widget.HorizontalScrollView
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
    private lateinit var row: LinearLayout
    private var sub: Disposable? = null
    private val feedId = View.generateViewId()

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
        row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(6))
        }
        bar.addView(HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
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
        return root
    }

    override fun onViewCreated(rootView: View, savedInstanceState: Bundle?) {
        super.onViewCreated(rootView, savedInstanceState)
        if (childFragmentManager.findFragmentById(feedId) == null) {
            val feed = FeedFragment().also { it.setMenuVisibility(isMenuVisible) }
            childFragmentManager.beginTransaction().replace(feedId, feed).commitAllowingStateLoss()
        }
        sub = SubscriptionManager(requireContext()).subscriptionTable().getAll()
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ fill(it) }, { })
    }

    /**
     * 구독 탭이 안 보일 땐 안쪽 피드 화면의 메뉴(눈·물음표 단추)도 숨김.
     * (안쪽 화면 메뉴는 바깥 탭이 숨겨져도 그대로 남아 음악·홈 탭 위에 겹쳐 보였음)
     */
    override fun setMenuVisibility(menuVisible: Boolean) {
        super.setMenuVisibility(menuVisible)
        if (isAdded) childFragmentManager.fragments.forEach { it.setMenuVisibility(menuVisible) }
    }

    override fun onDestroyView() {
        sub?.dispose()
        super.onDestroyView()
    }

    private fun fill(list: List<SubscriptionEntity>) {
        if (!isAdded) return
        val c = requireContext()
        row.removeAllViews()
        if (list.isEmpty()) {
            row.addView(BtUi.text(
                c,
                if (org.schabi.newpipe.ytaccount.YtAccount.isLoggedIn(c)) "아직 구독한 채널이 없어요 · 보관함 → 계정 → '구독 채널 다시 가져오기'로 유튜브 구독을 가져올 수 있어요"
                else "아직 구독한 채널이 없어요 · 보관함 → 로그인하면 유튜브 구독을 가져와요",
                14f, alpha = 0.6f
            ).apply { setPadding(dp(8), dp(16), dp(8), dp(16)) })
            return
        }
        for (s in list.sortedBy { it.name?.lowercase() ?: "" }) row.addView(chip(s))
    }

    private fun chip(s: SubscriptionEntity): View {
        val c = requireContext()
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
        CoilHelper.loadAvatar(img, s.avatarUrl)
        v.addView(img, LinearLayout.LayoutParams(dp(56), dp(56)))
        // 실제 채널 이름, 길면 … (칸이 밀리지 않게 폭 고정)
        v.addView(BtUi.text(c, s.name ?: "", 12f, lines = 1).apply {
            gravity = Gravity.CENTER
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }, LinearLayout.LayoutParams(dp(68), WRAP_CONTENT))
        BtUi.clickable(v) {
            NavigationHelper.openChannelFragment(requireActivity().supportFragmentManager, s.serviceId, s.url, s.name ?: "")
        }
        return v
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
        val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val search = EditText(c).apply {
            hint = "채널 검색"
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = BtUi.rounded(0x22808080, dp(22).toFloat())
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
                    addView(BtUi.text(c, "", 17f, lines = 1), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
                }
                val s = shown[p]
                CoilHelper.loadAvatar(r.getChildAt(0) as ImageView, s.avatarUrl)
                (r.getChildAt(1) as TextView).text = s.name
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
            .subscribe({ l -> all = l.sortedBy { it.name?.lowercase() ?: "" }; filter(search.text.toString()) }, { })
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
