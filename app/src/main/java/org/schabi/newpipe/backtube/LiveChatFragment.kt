package org.schabi.newpipe.backtube

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.util.image.CoilHelper
import java.util.concurrent.Executors

/**
 * 귤튜브: 생방송·최초 공개 실시간 채팅 탭 (읽기 전용).
 * 영상 아래 칸은 화면보다 길어서 맨 아래가 가려짐 → 새 메시지를 맨 위에 붙임 (맨 위를 보고 있을 때만 따라감).
 */
class LiveChatFragment : Fragment() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val msgs = ArrayList<LiveChat.Msg>()
    private val seen = HashSet<String>()
    private var start: LiveChat.Start? = null
    private var next: String? = null
    private var running = false
    private var list: RecyclerView? = null
    private var status: TextView? = null
    private var jumpBtn: TextView? = null
    private var follow = true

    private val videoId get() = requireArguments().getString(ARG_ID).orEmpty()
    private val premiere get() = requireArguments().getBoolean(ARG_PREMIERE)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val c = requireContext()
        fun dp(v: Int) = BtUi.dp(c, v)
        // 채팅이 화면을 넓게 쓰도록 머리글은 따로 줄을 차지하지 않고 위에 떠 있음 (검정 그라데이션)
        val head = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(18))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xF0000000.toInt(), 0xA0000000.toInt(), 0x00000000)
            )
        }
        head.addView(View(c).apply { background = BtUi.rounded(0xFFFF3B30.toInt(), dp(5).toFloat()) },
            LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) })
        head.addView(BtUi.text(c, if (premiere) "최초 공개 채팅" else "실시간 채팅", 14f, bold = true).apply {
            setTextColor(android.graphics.Color.WHITE)
        })
        status = BtUi.text(c, "  불러오는 중…", 12f).apply { setTextColor(0xAAFFFFFF.toInt()) }
        head.addView(status)

        val frame = FrameLayout(c)
        val rv = RecyclerView(c).apply {
            layoutManager = LinearLayoutManager(c)
            // 머리글 밑으로도 글이 지나가게
            setPadding(0, dp(34), 0, dp(8))
            clipToPadding = false
            adapter = Adapter()
            itemAnimator = null
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) {
                    follow = !r.canScrollVertically(-1)
                    jumpBtn?.visibility = if (follow) View.GONE else View.VISIBLE
                }
            })
        }
        frame.addView(rv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        jumpBtn = BtUi.text(c, "↑ 최신 채팅으로", 14f, bold = true).apply {
            setTextColor(android.graphics.Color.WHITE)
            background = BtUi.rounded(BtUi.ACCENT, dp(18).toFloat())
            setPadding(dp(16), dp(8), dp(16), dp(8))
            visibility = View.GONE
            setOnClickListener { follow = true; list?.scrollToPosition(0); visibility = View.GONE }
        }
        frame.addView(head, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        frame.addView(jumpBtn, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = dp(40) })
        list = rv
        return frame
    }

    override fun onResume() {
        super.onResume()
        if (!running) { running = true; poll(0) }
    }

    override fun onPause() {
        super.onPause()
        running = false
        main.removeCallbacksAndMessages(null)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        list = null; status = null; jumpBtn = null
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    private fun poll(delayMs: Long) {
        main.postDelayed({
            if (!running || io.isShutdown) return@postDelayed
            val id = videoId
            io.execute {
                val r = runCatching {
                    val s = start ?: LiveChat.start(id)?.also { st ->
                        start = st; next = st.continuation
                    } ?: return@runCatching null
                    val token = next ?: return@runCatching LiveChat.Page(emptyList(), null, 0)
                    if (msgs.isEmpty() && s.first.isNotEmpty() && token == s.continuation) {
                        // 첫 화면: 페이지에 같이 온 메시지 + 첫 받기
                        val p = LiveChat.fetch(s, token)
                        LiveChat.Page(s.first + p.msgs, p.next, p.waitMs)
                    } else LiveChat.fetch(s, token)
                }
                main.post { onPage(r) }
            }
        }, delayMs)
    }

    private fun onPage(r: Result<LiveChat.Page?>) {
        if (!running) return
        val page = r.getOrNull()
        if (r.isFailure) {
            status?.text = "  연결이 불안정해요, 다시 시도 중…"
            poll(5000); return
        }
        if (page == null) {
            status?.text = "  이 방송은 채팅을 볼 수 없어요"
            return
        }
        // 안내 문구는 id 가 없어 같은 글이 두 번 오기도 함 → 글 내용으로 거름
        val fresh = page.msgs.filter { seen.add(if (it.notice || it.id.isEmpty()) "notice:" + it.text else it.id) }
        if (fresh.isNotEmpty()) {
            // 맨 위가 가장 새 것
            msgs.addAll(0, fresh.reversed())
            var cut = 0
            if (msgs.size > MAX) { cut = msgs.size - MAX; repeat(cut) { msgs.removeAt(msgs.size - 1) } }
            val ad = list?.adapter
            if (cut > 0) ad?.notifyDataSetChanged()
            else ad?.notifyItemRangeInserted(0, fresh.size)
            if (follow) list?.scrollToPosition(0)
        }
        if (page.next == null) {
            status?.text = "  채팅이 끝났어요"
            return
        }
        next = page.next
        status?.text = ""
        poll(page.waitMs.coerceIn(1500, 8000))
    }

    private class VH(v: View, val photo: ImageView, val body: TextView) : RecyclerView.ViewHolder(v)

    private inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = msgs.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val c = parent.context
            fun dp(v: Int) = BtUi.dp(c, v)
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12), dp(4), dp(12), dp(4))
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            val img = ImageView(c).apply { clipToOutline = true; background = BtUi.rounded(0x33808080, dp(12).toFloat()) }
            row.addView(img, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8); topMargin = dp(1) })
            val body = BtUi.text(c, "", 14f)
            row.addView(body, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            return VH(row, img, body)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val m = msgs[position]
            val c = h.itemView.context
            val sb = SpannableStringBuilder()
            if (m.author.isNotEmpty()) {
                sb.append(m.author)
                sb.setSpan(ForegroundColorSpan(0x99808080.toInt() or (BtUi.textColor(c) and 0x00FFFFFF) and 0x99FFFFFF.toInt()),
                    0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(android.graphics.Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append("  ")
            }
            if (m.paid != null) {
                val s0 = sb.length
                sb.append(m.paid).append("  ")
                sb.setSpan(StyleSpan(android.graphics.Typeface.BOLD), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            sb.append(m.text)
            h.body.text = sb
            h.body.alpha = if (m.notice) 0.7f else 1f
            h.itemView.background = when {
                m.paid != null -> BtUi.rounded((m.paidColor and 0x00FFFFFF) or 0x55000000, BtUi.dp(c, 10).toFloat())
                m.notice -> BtUi.rounded(0x1A808080, BtUi.dp(c, 10).toFloat())
                else -> null
            }
            h.photo.visibility = if (m.photo == null) View.GONE else View.VISIBLE
            if (m.photo != null) CoilHelper.loadAvatar(h.photo, m.photo)
        }
    }

    companion object {
        private const val ARG_ID = "videoId"
        private const val ARG_PREMIERE = "premiere"
        private const val MAX = 400

        @JvmStatic
        fun newInstance(videoId: String, premiere: Boolean) = LiveChatFragment().apply {
            arguments = Bundle().apply { putString(ARG_ID, videoId); putBoolean(ARG_PREMIERE, premiere) }
        }
    }
}
