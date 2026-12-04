package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.R
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.image.CoilHelper

/**
 * 재생목록으로 틀었을 때 (유튜브처럼):
 *  - 영상 화면 아래쪽에 [다음: 곡 이름 ^] 막대
 *  - 누르면 영상 바로 아래부터 목록 창: 반복(전체 → 한 곡 → 끔)·섞기 버튼, 지금 곡 표시, 누르면 그 곡으로
 */
class QueuePanel(
    private val a: Activity,
    private val root: FrameLayout,
    /** 목록 창이 시작할 높이 (영상 아래) */
    private val topOf: () -> Int,
    /** 막대를 올려 둘 아래 여백 (아래 탭 줄 높이) */
    private val bottomOf: () -> Int,
    private val playerOf: () -> Player?,
) {
    private fun dp(v: Int) = BtUi.dp(a, v)
    private val dark = BtSheet.isDark(a)
    private val bg = if (dark) 0xFF1F1F1F.toInt() else 0xFFF2F2F2.toInt()
    private var bar: LinearLayout? = null
    private var barNext: TextView? = null
    private var barSub: TextView? = null
    private var panel: LinearLayout? = null
    private var panelTitle: TextView? = null
    private var panelSub: TextView? = null
    private var repeatBtn: ImageView? = null
    private var shuffleBtn: ImageView? = null
    private var list: RecyclerView? = null
    private var fullscreen = false
    private var queue: PlayQueue? = null

    private fun titleOf(q: PlayQueue?): String =
        if (q is org.schabi.newpipe.player.playqueue.MusicPlayQueue) MusicResume.load(a)?.title?.ifEmpty { null } ?: "재생목록" else "재생목록"

    fun setFullscreen(f: Boolean) {
        fullscreen = f
        refresh()
    }

    /** 큐가 바뀌거나 곡이 넘어갈 때마다 부름. */
    fun update(q: PlayQueue?) {
        queue = q
        refresh()
    }

    private fun refresh() {
        val q = queue
        val show = q != null && q.size() > 1 && !fullscreen
        if (!show) {
            bar?.visibility = View.GONE
            closePanel()
            return
        }
        ensureBar()
        val idx = q!!.index
        val loop = playerOf()?.repeatMode == com.google.android.exoplayer2.Player.REPEAT_MODE_ALL
        val next = q.getItem(idx + 1) ?: if (loop) q.getItem(0) else null
        barNext?.text = if (next != null) "다음: ${next.title}" else "마지막 영상이에요"
        barSub?.text = "${titleOf(queue)} · ${idx + 1}/${q.size()}"
        bar?.visibility = if (panel == null) View.VISIBLE else View.GONE
        panel?.let {
            panelSub?.text = "${idx + 1}/${q.size()}"
            paintModes()
            list?.adapter?.notifyDataSetChanged()
        }
        (bar?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val want = bottomOf()
            if (lp.bottomMargin != want) { lp.bottomMargin = want; bar?.layoutParams = lp }
        }
    }

    private fun ensureBar() {
        if (bar != null) return
        val b = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 아래 탭 줄에 딱 붙게 (위쪽만 둥글게)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(bg)
                val r = dp(14).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            elevation = dp(6).toFloat()
            setPadding(dp(16), dp(10), dp(12), dp(10))
        }
        b.addView(BtUi.icon(a, R.drawable.ic_playlist_play, 26, BtUi.ACCENT))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        barNext = BtUi.text(a, "", 15f, bold = true, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END }
        barSub = BtUi.text(a, "", 13f, alpha = 0.65f, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END }
        col.addView(barNext); col.addView(barSub)
        b.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        b.addView(BtUi.icon(a, R.drawable.ic_bt_expand_less, 28))
        BtUi.clickable(b) { openPanel() }
        root.addView(b, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(0, 0, 0, bottomOf())
        })
        bar = b
    }

    private fun openPanel() {
        if (panel != null) return
        val q = queue ?: return
        val p = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (dark) 0xFF141414.toInt() else 0xFFFFFFFF.toInt())
            isClickable = true
            elevation = dp(8).toFloat()
        }
        // 손잡이
        p.addView(View(a).apply { background = BtUi.rounded(0x55808080, dp(3).toFloat()) },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8) })
        val head = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), 0)
        }
        val titles = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        panelTitle = BtUi.text(a, titleOf(queue), 19f, bold = true, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END }
        panelSub = BtUi.text(a, "${q.index + 1}/${q.size()}", 13f, alpha = 0.65f)
        titles.addView(panelTitle); titles.addView(panelSub)
        head.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val close = FrameLayout(a).apply { setPadding(dp(10), dp(10), dp(10), dp(10)); addView(BtUi.icon(a, R.drawable.ic_close, 26)) }
        BtUi.clickable(close) { closePanel(); refresh() }
        head.addView(close)
        p.addView(head)
        // 반복 · 섞기 (왼쪽 위, 유튜브처럼)
        val modes = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(6))
        }
        repeatBtn = ImageView(a).apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
        shuffleBtn = ImageView(a).apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
        BtUi.clickable(repeatBtn!!) {
            val pl = playerOf() ?: return@clickable
            // 유튜브처럼: 끔 → 재생목록 전체 반복 → 한 개 반복 → 끔
            val want = when (pl.repeatMode) {
                com.google.android.exoplayer2.Player.REPEAT_MODE_OFF -> com.google.android.exoplayer2.Player.REPEAT_MODE_ALL
                com.google.android.exoplayer2.Player.REPEAT_MODE_ALL -> com.google.android.exoplayer2.Player.REPEAT_MODE_ONE
                else -> com.google.android.exoplayer2.Player.REPEAT_MODE_OFF
            }
            repeat(3) { if (pl.repeatMode != want) pl.cycleNextRepeatMode() }
            android.widget.Toast.makeText(a, when (pl.repeatMode) {
                com.google.android.exoplayer2.Player.REPEAT_MODE_ALL -> "재생목록 전체 반복"
                com.google.android.exoplayer2.Player.REPEAT_MODE_ONE -> "지금 영상 한 개 반복"
                else -> "반복 끔"
            }, android.widget.Toast.LENGTH_SHORT).show()
            paintModes()
        }
        BtUi.clickable(shuffleBtn!!) {
            val pl = playerOf() ?: return@clickable
            pl.toggleShuffleModeEnabled()
            root.postDelayed({ paintModes(); list?.adapter?.notifyDataSetChanged() }, 150)
        }
        modes.addView(repeatBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        modes.addView(shuffleBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        p.addView(modes)
        p.addView(View(a).apply { setBackgroundColor(0x22808080) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
        val rv = RecyclerView(a).apply {
            layoutManager = LinearLayoutManager(a)
            adapter = Adapter()
        }
        p.addView(rv, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        list = rv
        root.addView(p, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { topMargin = topOf() })
        panel = p
        bar?.visibility = View.GONE
        paintModes()
        rv.scrollToPosition(maxOf(0, q.index - 1))
        p.translationY = dp(400).toFloat(); p.alpha = 0f
        p.animate().translationY(0f).alpha(1f).setDuration(200).start()
        openRef = java.lang.ref.WeakReference(this)
    }

    fun closePanel(): Boolean {
        val p = panel ?: return false
        panel = null; list = null
        root.removeView(p)
        if (openRef?.get() === this) openRef = null
        return true
    }

    private fun paintModes() {
        val pl = playerOf()
        val rep = pl?.repeatMode ?: com.google.android.exoplayer2.Player.REPEAT_MODE_OFF
        repeatBtn?.apply {
            setImageResource(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_ONE) R.drawable.ic_bt_repeat_one else R.drawable.ic_repeat)
            imageTintList = ColorStateList.valueOf(if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_OFF) BtUi.textColor(a) else BtUi.ACCENT)
            alpha = if (rep == com.google.android.exoplayer2.Player.REPEAT_MODE_OFF) 0.6f else 1f
        }
        val sh = queue?.isShuffled == true
        shuffleBtn?.apply {
            setImageResource(R.drawable.ic_shuffle)
            imageTintList = ColorStateList.valueOf(if (sh) BtUi.ACCENT else BtUi.textColor(a))
            alpha = if (sh) 1f else 0.6f
        }
    }

    private class VH(val v: LinearLayout, val thumb: ImageView, val title: TextView, val sub: TextView, val dur: TextView) : RecyclerView.ViewHolder(v)

    private inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = queue?.size() ?: 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            val box = FrameLayout(a).apply { background = BtUi.rounded(0x33808080, dp(8).toFloat()); clipToOutline = true }
            val th = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            box.addView(th, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            val dur = BtUi.text(a, "", 11f, bold = true).apply {
                setTextColor(android.graphics.Color.WHITE)
                background = BtUi.rounded(0xCC000000.toInt(), dp(4).toFloat())
                setPadding(dp(4), dp(1), dp(4), dp(1))
            }
            box.addView(dur, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(4), dp(4)) })
            row.addView(box, LinearLayout.LayoutParams(dp(150), dp(84)))
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
            val t = BtUi.text(a, "", 15f, lines = 2).apply { ellipsize = TextUtils.TruncateAt.END }
            val s = BtUi.text(a, "", 13f, alpha = 0.65f, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0) }
            col.addView(t); col.addView(s)
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            return VH(row, th, t, s, dur)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val q = queue ?: return
            val it = q.getItem(position) ?: return
            h.title.text = it.title
            h.sub.text = it.uploader
            h.dur.text = if (it.duration > 0) Localization.getDurationString(it.duration) else ""
            h.dur.visibility = if (it.duration > 0) View.VISIBLE else View.GONE
            CoilHelper.loadThumbnail(h.thumb, it.thumbnails)
            val cur = position == q.index
            h.v.setBackgroundColor(if (cur) (if (dark) 0xFF2A2A2A.toInt() else 0xFFEDEDED.toInt()) else 0)
            h.title.setTextColor(if (cur) BtUi.ACCENT else BtUi.textColor(a))
            h.v.setOnClickListener { q.setIndex(position) }
        }
    }

    companion object {
        private var openRef: java.lang.ref.WeakReference<QueuePanel>? = null

        /** 뒤로 가기: 열린 목록 창 닫기. */
        @JvmStatic
        fun closeOpen(): Boolean = openRef?.get()?.let { val r = it.closePanel(); it.refresh(); r } ?: false
    }
}
