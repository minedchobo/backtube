package org.schabi.newpipe.backtube

import android.view.View
import android.view.ViewGroup
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.schabi.newpipe.R
import java.lang.ref.WeakReference

/**
 * 귤튜브: 넓은 화면(태블릿 가로, 840dp 이상)에서 음악이 나오는 동안 어느 탭에 있든 오른쪽에 '지금 재생 중' 칸 (스포티파이처럼).
 * 예전엔 음악 탭 안에만 있었음. 메인 화면(fragment_holder) 오른쪽을 칸 폭만큼 비우고 그 자리에 칸을 둠.
 * 영상 화면(플레이어)은 이 칸보다 위에 그려지므로 영상을 크게 볼 땐 가려짐.
 */
object BtSidePanel {
    private var cur: WeakReference<NowPlayingPanel>? = null
    private var curAct: WeakReference<FragmentActivity>? = null

    fun wide(a: android.app.Activity) = a.resources.configuration.screenWidthDp >= 840

    /** 지금 이 화면에 붙은 오른쪽 칸 (없으면 null) */
    fun panel(a: android.app.Activity): NowPlayingPanel? = if (curAct?.get() === a) cur?.get() else null

    /** MainActivity 가 만들어질 때 한 번 (화면을 돌리면 다시 만들어지므로 그때마다) */
    @JvmStatic
    fun attach(a: FragmentActivity) {
        if (!wide(a) || panel(a) != null) return
        val fh = a.findViewById<View>(R.id.fragment_holder) ?: return
        val parent = fh.parent as? ViewGroup ?: return
        val dp = { v: Int -> BtUi.dp(a, v) }
        val np = NowPlayingPanel(a)
        val lp = CoordinatorLayout.LayoutParams(dp(400), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            gravity = android.view.Gravity.END
            setMargins(dp(4), dp(10), dp(14), dp(14))
        }
        // 영상 플레이어보다 아래(먼저) 그려지게 메인 화면 바로 다음 자리에
        parent.addView(np.view, parent.indexOfChild(fh) + 1, lp)
        val space = dp(400 + 4 + 14)
        fun fit() {
            val shown = np.view.visibility == View.VISIBLE
            (fh.layoutParams as? ViewGroup.MarginLayoutParams)?.let { m ->
                val want = if (shown) space else 0
                if (m.rightMargin != want) { m.rightMargin = want; fh.layoutParams = m }
            }
            // 칸 위쪽은 메인 화면(탭 줄)과 같은 높이에서 시작
            val top = (fh.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
            if (lp.topMargin != top + dp(10)) { lp.topMargin = top + dp(10); np.view.layoutParams = lp }
        }
        np.onShownChanged = { fit() }
        // 위 제목 줄이 숨거나 나타나면(탭 ↔ 채널 화면 등) 메인 화면 위 여백이 바뀜 → 칸 위쪽도 맞춤
        fh.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fh.post { fit() } }
        fit()
        cur = WeakReference(np); curAct = WeakReference(a)
        a.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) = np.start()
            override fun onPause(owner: LifecycleOwner) = np.stop()
        })
    }
}
