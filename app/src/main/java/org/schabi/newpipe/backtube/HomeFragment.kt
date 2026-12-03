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

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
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
        val all = kioskList.availableKiosks.toList()
        val broken = setOf("trending", "trending_music", "trending_movies_and_shows")
        val usable = all.filter { it.lowercase() !in broken }.ifEmpty { all }
        val first = kioskList.defaultKioskId.takeIf { it in usable } ?: usable.first()
        val kiosks = listOf(first) + usable.filter { it != first }
        if (selectedKiosk == null || selectedKiosk !in kiosks) selectedKiosk = first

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
                text = KioskTranslator.getTranslatedKioskName(k, ctx).removePrefix("인기 급상승").trim()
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

        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(chips)
            })
            addView(
                FrameLayout(ctx).apply { id = containerId },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )
        }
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
        val f: Fragment = KioskFragment.getInstance(serviceId, kioskId).also { it.useAsFrontPage(true) }
        childFragmentManager.beginTransaction().replace(containerId, f).commitAllowingStateLoss()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_KIOSK, selectedKiosk)
    }

    companion object {
        private const val KEY_KIOSK = "kiosk"
    }
}
