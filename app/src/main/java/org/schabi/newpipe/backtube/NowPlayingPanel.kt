package org.schabi.newpipe.backtube

import android.app.Activity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.schabi.newpipe.R

/**
 * 귤튜브: 음악 탭 오른쪽 '지금 재생 중' 칸 (태블릿 가로).
 * 전체 화면 음악 플레이어(MusicNowPlaying)를 그대로 끼워 넣음 — 모양이 똑같고, 아래에 재생목록 전체
 * (지우기·수정, 지금 곡 표시, 믹스·셔플·반복·타이머)가 붙음.
 * 재생 중인 게 없으면 숨김. 화면에 보일 때만 플레이어 상태를 읽어 옴.
 */
class NowPlayingPanel(private val a: Activity) {
    private val np = MusicNowPlaying.embedded(a as FragmentActivity)
    private var running = false

    /** 곡이 바뀌면 부름 (음악 탭의 '이어 듣기' 카드 새로 그리기) */
    var onSongChanged: (() -> Unit)? = null

    /** 칸이 보이게/숨게 바뀌면 (메인 화면 폭 맞추기) */
    var onShownChanged: (() -> Unit)? = null

    val view: FrameLayout = FrameLayout(a).apply {
        visibility = View.GONE
        addView(np.root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    init {
        np.onEmpty = { empty ->
            val want = if (empty) View.GONE else View.VISIBLE
            if (view.visibility != want) { view.visibility = want; onShownChanged?.invoke() }
        }
        np.onItemChanged = { onSongChanged?.invoke() }
    }

    fun start() {
        active = java.lang.ref.WeakReference(this)
        running = true
        np.start()
    }

    fun stop() {
        if (active?.get() === this) active = null
        running = false
        np.stop()
    }

    companion object {
        private var active: java.lang.ref.WeakReference<NowPlayingPanel>? = null

        /** 음악 탭의 오른쪽 '재생 중' 칸이 지금 화면에 보이는지 */
        @JvmStatic
        fun isSidePanelShowing(): Boolean {
            val p = active?.get() ?: return false
            return p.running && (p.view.parent as? View)?.isShown == true
        }

        /** 오른쪽 칸이 화면에 실제로 보이면 그 왼쪽 끝 x (창 기준), 아니면 null */
        @JvmStatic
        fun sidePanelLeft(): Int? {
            val p = active?.get() ?: return null
            val v = p.view
            if (!p.running || v.visibility != View.VISIBLE || !v.isShown || v.width <= 0) return null
            val r = android.graphics.Rect()
            if (!v.getGlobalVisibleRect(r) || r.width() < v.width / 2) return null
            val loc = IntArray(2)
            v.getLocationInWindow(loc)
            return loc[0]
        }

        /** 넓은 화면(오른쪽 '재생 중' 칸이 있는 곳)이면 영상 플레이어를 접음 */
        @JvmStatic
        fun collapsePlayerIfWide(a: Activity) {
            if (a.resources.configuration.screenWidthDp < 840) return
            val root = a.window.decorView
            listOf(700L, 1500L).forEach { d -> root.postDelayed({ collapsePlayer(a) }, d) }
        }

        /** 플레이어를 작게 접기 (음악 탭에서 틀면 오른쪽 칸으로 보게) */
        @JvmStatic
        fun collapsePlayer(a: Activity) {
            val holder = a.findViewById<View>(R.id.fragment_player_holder) ?: return
            runCatching { BottomSheetBehavior.from(holder).state = BottomSheetBehavior.STATE_COLLAPSED }
        }
    }
}
