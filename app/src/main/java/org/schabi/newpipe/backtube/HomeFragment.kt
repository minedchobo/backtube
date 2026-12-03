package org.schabi.newpipe.backtube

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.fragments.list.kiosk.KioskFragment
import org.schabi.newpipe.util.KioskTranslator
import org.schabi.newpipe.util.ServiceHelper

/** 백튜브 홈: 위쪽 분류 칩(라이브·음악·게임…) + 아래 목록. */
class HomeFragment : BaseFragment() {

    private var selectedKiosk: String? = null
    private val containerId = View.generateViewId()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        selectedKiosk = savedInstanceState?.getString(KEY_KIOSK)
        val serviceId = ServiceHelper.getSelectedServiceId(ctx)
        val kioskList = NewPipe.getService(serviceId).kioskList
        val kiosks = kioskList.availableKiosks.toList()
        if (selectedKiosk == null || selectedKiosk !in kiosks) selectedKiosk = kioskList.defaultKioskId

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
                text = KioskTranslator.getTranslatedKioskName(k, ctx)
                isCheckable = true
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
