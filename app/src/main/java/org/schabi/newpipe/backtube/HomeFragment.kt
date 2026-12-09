package org.schabi.newpipe.backtube

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.fragments.list.kiosk.KioskFragment
import org.schabi.newpipe.util.KioskTranslator
import org.schabi.newpipe.util.ServiceHelper

/** 귤튜브 홈: 위쪽 분류 칩(라이브·음악·게임…) + 아래 목록. */
class HomeFragment : BaseFragment() {

    private var selectedKiosk: String? = null
    // 화면 회전·복원 때도 같은 자식 프래그먼트 자리를 찾도록 고정 id
    private val containerId = R.id.backtube_home_container

    /** 귤튜브 오프라인 모드: 인터넷이 없으면 이 탭 위에 저장해 둔 영상 목록을 덮음 */
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        BtOffline.wrap(requireActivity(), createInner(inflater, container, savedInstanceState), music = false)

    private fun createInner(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        // Chip 은 MaterialComponents 테마가 필요하다 (앱 테마는 AppCompat) → Bridge 테마를 덧씌움
        val ctx = ContextThemeWrapper(
            requireContext(),
            if (ThemeHelper.isLightThemeSelected(requireContext())) {
                com.google.android.material.R.style.Theme_MaterialComponents_Light_Bridge
            } else {
                com.google.android.material.R.style.Theme_MaterialComponents_Bridge
            }
        )
        selectedKiosk = savedInstanceState?.getString(KEY_KIOSK)
        val serviceId = ServiceHelper.getSelectedServiceId(ctx)
        val kioskList = NewPipe.getService(serviceId).kioskList
        // 2026-12 A32 실측: 유튜브가 페이지를 없애서 '인기 급상승'은 오류, '음악'·'영화 및 쇼'는 늘 빈 목록
        // → 되는 것(라이브·게임·팟캐스트)만 보여 준다. 기본 = 원래 기본(라이브).
        // 2026-12 사용자 요청: 그린튜브처럼 [기본 · 음악 · 게임 · 뉴스 · 팟캐스트]
        // 기본·음악·뉴스는 귤튜브 목록(BtFeedFragment), 게임·팟캐스트는 원래 분류(kiosk)
        val all = kioskList.availableKiosks.toList()
        val game = all.firstOrNull { it.lowercase().contains("gaming") }
        val pod = all.firstOrNull { it.lowercase().contains("podcast") }
        // 예전 ≡ 메뉴의 '라이브'도 칩으로
        val live = all.firstOrNull { it.lowercase().contains("live") }
        val kiosks = listOfNotNull(BtFeedFragment.KIND_BASIC, BtFeedFragment.KIND_MUSIC, game, BtFeedFragment.KIND_NEWS, pod, live)
        val names = mapOf(BtFeedFragment.KIND_BASIC to "기본", BtFeedFragment.KIND_MUSIC to "음악",
            BtFeedFragment.KIND_NEWS to "뉴스", game to "게임", pod to "팟캐스트", live to "라이브")
        if (selectedKiosk == null || selectedKiosk !in kiosks) selectedKiosk = kiosks.first()

        val pad = (8 * resources.displayMetrics.density).toInt()
        val chips = ChipGroup(ctx).apply {
            isSingleSelection = true
            isSelectionRequired = true
            isSingleLine = true
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        for (k in kiosks) {
            chips.addView(Chip(ctx).apply {
                id = View.generateViewId()
                // "인기 급상승 게임" → "게임" 처럼 짧게
                text = names[k] ?: KioskTranslator.getTranslatedKioskName(k, ctx).removePrefix("인기 급상승").trim()
                    .ifEmpty { KioskTranslator.getTranslatedKioskName(k, ctx) }
                isCheckable = true
                isCheckedIconVisible = false
                // 그린튜브처럼: 고른 칩은 귤색 바탕 + 검은 글씨, 나머지는 옅은 회색
                val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                chipBackgroundColor = android.content.res.ColorStateList(
                    states, intArrayOf(BtUi.ACCENT, 0x33808080)
                )
                setTextColor(
                    android.content.res.ColorStateList(
                        states, intArrayOf(android.graphics.Color.BLACK, BtUi.textColor(ctx))
                    )
                )
                chipStrokeWidth = 0f
                textSize = 15f
                isChecked = k == selectedKiosk
                tag = k
                setOnClickListener { select(serviceId, k) }
            })
        }

        chipGroup = chips
        instance = java.lang.ref.WeakReference(this)
        // 아래로 내리면 분류 줄이 숨고, 조금 올리면 다시 나타남 (유튜브처럼)
        val root = androidx.coordinatorlayout.widget.CoordinatorLayout(ctx)
        val appBar = com.google.android.material.appbar.AppBarLayout(ctx).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            elevation = 0f
            stateListAnimator = null
        }
        appBar.addView(HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, com.google.android.material.appbar.AppBarLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            scrollFlags = com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or
                com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS or
                com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
        })
        root.addView(appBar, androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(FrameLayout(ctx).apply { id = containerId },
            androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                behavior = com.google.android.material.appbar.AppBarLayout.ScrollingViewBehavior()
            })
        return root
    }

    private var chipGroup: ChipGroup? = null

    /** 메뉴(서랍)에서 고른 분류를 홈 목록에 바로 적용. */
    fun showKiosk(kioskId: String): Boolean {
        val g = chipGroup ?: return false
        val chip = (0 until g.childCount).map { g.getChildAt(it) }.firstOrNull { it.tag == kioskId } as? Chip ?: return false
        chip.isChecked = true
        select(ServiceHelper.getSelectedServiceId(requireContext()), kioskId)
        return true
    }

    override fun onViewCreated(rootView: View, savedInstanceState: Bundle?) {
        super.onViewCreated(rootView, savedInstanceState)
        if (childFragmentManager.findFragmentById(containerId) == null) {
            select(ServiceHelper.getSelectedServiceId(requireContext()), selectedKiosk!!, force = true)
        }
    }

    private fun select(serviceId: Int, kioskId: String, force: Boolean = false) {
        if (!force && kioskId == selectedKiosk && childFragmentManager.findFragmentById(containerId) != null) return
        selectedKiosk = kioskId
        val f: Fragment = if (kioskId.startsWith("bt_")) BtFeedFragment.newInstance(kioskId)
            else KioskFragment.getInstance(serviceId, kioskId).also { it.useAsFrontPage(true) }
        childFragmentManager.beginTransaction().replace(containerId, f).commitAllowingStateLoss()
    }

    override fun onDestroyView() {
        chipGroup = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_KIOSK, selectedKiosk)
    }

    companion object {
        private const val KEY_KIOSK = "kiosk"
        private var instance: java.lang.ref.WeakReference<HomeFragment>? = null

        /** 서랍 메뉴용: 홈 탭이 있으면 그 분류로 바꾸고 true. */
        @JvmStatic
        fun showKioskOnHome(kioskId: String): Boolean = instance?.get()?.takeIf { it.isAdded }?.showKiosk(kioskId) ?: false
    }
}
