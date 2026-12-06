package org.schabi.newpipe.backtube

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.text.HtmlCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.YtAccount

/**
 * 쇼츠 댓글 창: 유튜브처럼 아래에서 올라오고, 위쪽에는 영상이 계속 재생된다.
 * 아래로 끌거나 X·뒤로 가기로 닫음.
 */
class ShortsComments(
    private val activity: Activity,
    private val host: FrameLayout,
    /** 열림/닫힘 + 창 높이 (영상 줄이기용) */
    private val onState: (open: Boolean, sheetHeight: Int) -> Unit
) {
    private val c = activity
    private fun dp(v: Int) = BtUi.dp(c, v)
    private val io = Executors.newSingleThreadExecutor()

    private var sheet: LinearLayout? = null
    private var scrim: View? = null
    private var url: String = ""
    private var serviceId = 0
    private var nextPage: Page? = null
    private var loadingMore = false
    private val rows = ArrayList<Row>()
    private lateinit var adapter: Adapter
    private lateinit var countText: TextView
    private lateinit var status: TextView
    private var listView: RecyclerView? = null
    private var halfH = 0

    private sealed class Row {
        class Comment(val item: CommentsInfoItem, val reply: Boolean) : Row()

        /** '답글 N개' / '답글 더 보기' 버튼 */
        class Replies(val parent: CommentsInfoItem, val page: Page, val label: String, var busy: Boolean = false) : Row()
        object More : Row()
    }

    val isOpen get() = sheet != null

    /** 가로 화면: 오른쪽 패널 */
    private var side = false

    fun open(serviceId: Int, url: String) {
        if (isOpen) close(animate = false)
        this.serviceId = serviceId
        this.url = url
        side = host.width > host.height
        // 세로는 처음부터 댓글을 넉넉히 보여 주고, 손잡이를 올리면 거의 전체 화면까지 확장한다.
        val maxPortraitHeight = (host.height - dp(16)).coerceAtLeast(dp(240))
        val h = if (side) host.height else minOf((host.height * 0.82f).toInt(), maxPortraitHeight)
        val w = if (side) (host.width * 0.45f).toInt() else host.width
        halfH = h

        // 영상 부분을 누르면 닫기
        scrim = View(c).apply {
            setOnClickListener { close() }
        }
        host.addView(
            scrim,
            if (side) {
                FrameLayout.LayoutParams(host.width - w, MATCH_PARENT, Gravity.START)
            } else {
                FrameLayout.LayoutParams(MATCH_PARENT, host.height - h, Gravity.TOP)
            }
        )

        val s = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF1F1F1F.toInt())
                val r = dp(18).toFloat()
                cornerRadii = if (side) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            isClickable = true // 뒤의 쇼츠로 터치가 새지 않게
            elevation = dp(12).toFloat()
        }
        // 손잡이 + 제목줄 (여기를 끌어 내리면 닫힘)
        val top = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        top.addView(
            View(c).apply { background = BtUi.rounded(0x66FFFFFF, dp(3).toFloat()) },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10)
            }
        )
        val head = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(8), dp(10))
        }
        head.addView(BtUi.text(c, "댓글", 19f, bold = true).apply { setTextColor(Color.WHITE) })
        countText = BtUi.text(c, "", 16f).apply {
            setTextColor(0xFFAAAAAA.toInt())
            setPadding(dp(10), 0, 0, 0)
        }
        head.addView(countText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val x = FrameLayout(c).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            addView(BtUi.icon(c, R.drawable.ic_close, 28, Color.WHITE))
        }
        BtUi.clickable(x) { close() }
        head.addView(x)
        top.addView(head)
        if (host.width <= host.height) enableDrag(top, s)
        s.addView(top)
        s.addView(View(c).apply { setBackgroundColor(0x33FFFFFF) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))

        val body = FrameLayout(c)
        adapter = Adapter()
        val list = RecyclerView(c).also { listView = it }.apply {
            layoutManager = LinearLayoutManager(c)
            adapter = this@ShortsComments.adapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val lm = rv.layoutManager as LinearLayoutManager
                    if (lm.findLastVisibleItemPosition() >= rows.size - 3) loadMore()
                }
            })
        }
        body.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        status = BtUi.text(c, "댓글 불러오는 중…", 15f).apply {
            setTextColor(0xFFAAAAAA.toInt())
            gravity = Gravity.CENTER
        }
        body.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        s.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // 맨 아래: 댓글 추가
        s.addView(View(c).apply { setBackgroundColor(0x33FFFFFF) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
        val comp = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val me = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33FFFFFF, dp(17).toFloat())
            clipToOutline = true
        }
        if (YtAccount.isLoggedIn(c)) CoilHelper.loadAvatar(me, YtAccount.channelAvatar(c))
        comp.addView(me, LinearLayout.LayoutParams(dp(34), dp(34)))
        val pill = BtUi.text(c, "댓글 추가…", 15f).apply {
            setTextColor(0xFFAAAAAA.toInt())
            background = BtUi.rounded(0x22FFFFFF, dp(20).toFloat())
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        BtUi.clickable(pill) {
            DetailExtras.writeCommentEx(activity, url, null, null, null, null) { id, text -> addMine(id, text, null) }
        }
        comp.addView(pill, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        s.addView(comp)

        host.addView(
            s,
            if (side) {
                FrameLayout.LayoutParams(w, MATCH_PARENT, Gravity.END)
            } else {
                FrameLayout.LayoutParams(MATCH_PARENT, h, Gravity.BOTTOM)
            }
        )
        sheet = s
        openRef = WeakReference(this)
        if (side) {
            s.translationX = w.toFloat()
            s.animate().translationX(0f).setDuration(220).start()
            onState(true, -w) // 음수 = 오른쪽 패널 폭
        } else {
            s.translationY = h.toFloat()
            s.animate().translationY(0f).setDuration(220).start()
            onState(true, h)
        }
        reload()
    }

    fun close(animate: Boolean = true) {
        val s = sheet ?: return
        sheet = null
        scrim?.let { host.removeView(it) }
        scrim = null
        if (openRef?.get() === this) openRef = null
        onState(false, 0)
        if (animate) {
            val a = s.animate().setDuration(200).withEndAction { host.removeView(s) }
            if (side) a.translationX(s.width.toFloat()) else a.translationY(s.height.toFloat())
            a.start()
        } else {
            host.removeView(s)
        }
    }

    fun release() {
        close(animate = false)
        io.shutdownNow()
    }

    /** 세로 화면: 손잡이를 위로 끌면 댓글 창이 커지고(영상은 위에서 더 작게), 아래로 끌면 닫힘. */
    @SuppressLint("ClickableViewAccessibility")
    private fun enableDrag(handle: View, s: View) {
        var startY = 0f
        var startH = 0

        // 150dp를 남기면 댓글을 최대로 키워도 영상이 화면을 많이 차지한다.
        // 상태 표시줄은 host 바깥에 있으므로 댓글 창은 host 상단 가까이까지 확장해도 가리지 않는다.
        fun maxH() = (host.height - dp(16)).coerceAtLeast(dp(240))
        fun setH(h: Int) {
            if (s.layoutParams.height != h) s.layoutParams = s.layoutParams.apply { height = h }
            scrim?.let { sc -> sc.layoutParams = sc.layoutParams.apply { height = host.height - h } }
        }
        handle.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = ev.rawY
                    startH = s.height
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val want = (startH - (ev.rawY - startY)).toInt()
                    if (want >= halfH) {
                        setH(minOf(want, maxH()))
                        s.translationY = 0f
                    } else {
                        setH(halfH)
                        s.translationY = (halfH - want).toFloat()
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    when {
                        s.translationY > halfH * 0.25f -> close()

                        s.height > halfH -> {
                            // 반쯤 / 거의 전체 중 가까운 쪽으로 붙음
                            val target = if (s.height > (halfH + maxH()) / 2) maxH() else halfH
                            android.animation.ValueAnimator.ofInt(s.height, target).apply {
                                duration = 180
                                addUpdateListener { va -> setH(va.animatedValue as Int) }
                                start()
                            }
                            onState(true, target)
                        }

                        else -> {
                            s.animate().translationY(0f).setDuration(150).start()
                            onState(true, halfH)
                        }
                    }
                    true
                }

                else -> false
            }
        }
    }
    // ---------- 불러오기 ----------

    private fun reload() {
        rows.clear()
        adapter.notifyDataSetChanged()
        status.visibility = View.VISIBLE
        status.text = "댓글 불러오는 중…"
        nextPage = null
        val forUrl = url
        io.execute {
            val r = runCatching { CommentsInfo.getInfo(NewPipe.getService(serviceId), forUrl) }
            activity.runOnUiThread {
                if (sheet == null || forUrl != url) return@runOnUiThread
                r.onSuccess { info ->
                    if (info.isCommentsDisabled) {
                        status.text = "댓글을 쓸 수 없는 영상이에요"
                        return@onSuccess
                    }
                    countText.text = if (info.commentsCount >= 0) shortCount(info.commentsCount.toLong()) else ""
                    addComments(info.relatedItems)
                    nextPage = info.nextPage
                    status.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
                    if (rows.isEmpty()) status.text = "아직 댓글이 없어요. 첫 댓글을 남겨 보세요!"
                }.onFailure {
                    status.text = "댓글을 불러오지 못했어요"
                }
            }
        }
    }

    private fun addComments(items: List<CommentsInfoItem>) {
        rows.remove(Row.More)
        val start = rows.size
        for (it in items) {
            rows += Row.Comment(it, false)
            it.replies?.let { p ->
                val n = it.replyCount
                rows += Row.Replies(it, p, if (n > 0) "답글 ${n}개" else "답글 보기")
            }
        }
        adapter.notifyItemRangeInserted(start, rows.size - start)
    }

    private fun loadMore() {
        val p = nextPage ?: return
        if (loadingMore || !org.schabi.newpipe.extractor.Page.isValid(p)) return
        loadingMore = true
        val forUrl = url
        io.execute {
            val r = runCatching { CommentsInfo.getMoreItems(NewPipe.getService(serviceId), forUrl, p) }
            activity.runOnUiThread {
                loadingMore = false
                if (sheet == null || forUrl != url) return@runOnUiThread
                r.onSuccess { page ->
                    addComments(page.items)
                    nextPage = page.nextPage
                }
            }
        }
    }

    private fun loadReplies(row: Row.Replies) {
        if (row.busy) return
        row.busy = true
        adapter.notifyItemChanged(rows.indexOf(row))
        val forUrl = url
        io.execute {
            val r = runCatching { CommentsInfo.getMoreItems(NewPipe.getService(serviceId), forUrl, row.page) }
            activity.runOnUiThread {
                if (sheet == null || forUrl != url) return@runOnUiThread
                val at = rows.indexOf(row)
                if (at < 0) return@runOnUiThread
                r.onSuccess { page ->
                    rows.removeAt(at)
                    val add = ArrayList<Row>()
                    page.items.forEach { add += Row.Comment(it, true) }
                    val np = page.nextPage
                    if (np != null && Page.isValid(np)) add += Row.Replies(row.parent, np, "답글 더 보기")
                    rows.addAll(at, add)
                    adapter.notifyItemRemoved(at)
                    adapter.notifyItemRangeInserted(at, add.size)
                }.onFailure {
                    row.busy = false
                    adapter.notifyItemChanged(at)
                    Toast.makeText(c, "답글을 불러오지 못했어요", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun shortCount(n: Long) = org.schabi.newpipe.util.Localization.shortCount(c, n)

    private fun text(d: Description?): CharSequence {
        val s = d?.content() ?: return ""
        return if (d.type() == Description.Type.HTML) HtmlCompat.fromHtml(s, HtmlCompat.FROM_HTML_MODE_LEGACY).trim() else s
    }

    // ---------- 목록 ----------

    private class VH(v: View) : RecyclerView.ViewHolder(v)

    private inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Comment -> 0
            is Row.Replies -> 1
            Row.More -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH = when (viewType) {
            0 -> VH(commentView())

            1 -> VH(
                BtUi.text(c, "", 14f, bold = true).apply {
                    setTextColor(BtUi.ACCENT)
                    setPadding(dp(70), dp(2), dp(16), dp(12))
                    layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                }
            )

            else -> VH(ProgressBar(c).apply { layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, dp(48)) })
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            when (val r = rows[position]) {
                is Row.Comment -> bindComment(h.itemView as LinearLayout, r)

                is Row.Replies -> (h.itemView as TextView).apply {
                    text = if (r.busy) "불러오는 중…" else "▾  ${r.label}"
                    setPadding(dp(70), dp(2), dp(16), dp(12))
                    setOnClickListener { loadReplies(r) }
                }

                Row.More -> {}
            }
        }
    }

    private fun commentView(): LinearLayout {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        val av = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33FFFFFF, dp(20).toFloat())
            clipToOutline = true
            id = android.R.id.icon
        }
        row.addView(av, LinearLayout.LayoutParams(dp(40), dp(40)))
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        col.addView(
            BtUi.text(c, "", 13f, lines = 1).apply {
                setTextColor(0xFFAAAAAA.toInt())
                ellipsize = TextUtils.TruncateAt.END
                id = android.R.id.text1
            }
        )
        col.addView(
            BtUi.text(c, "", 15f).apply {
                setTextColor(Color.WHITE)
                maxLines = 6
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
                id = android.R.id.text2
            }
        )
        // 한국어가 아닌 댓글 번역
        col.addView(
            BtUi.text(c, "번역하기", 13f, bold = true).apply {
                setTextColor(BtUi.ACCENT)
                setPadding(0, dp(4), 0, 0)
                id = android.R.id.button3
                visibility = View.GONE
            }
        )
        val acts = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        acts.addView(
            BtUi.icon(c, R.drawable.ic_thumb_up, 18, 0xFFCCCCCC.toInt()).apply {
                setOnClickListener {
                    Toast.makeText(c, "댓글 좋아요는 유튜브가 다른 앱에 열어 주지 않아 누를 수 없어요", Toast.LENGTH_SHORT).show()
                }
            }
        )
        acts.addView(
            BtUi.text(c, "", 13f).apply {
                setTextColor(0xFFCCCCCC.toInt())
                setPadding(dp(6), 0, dp(22), 0)
                id = android.R.id.summary
            }
        )
        acts.addView(
            BtUi.text(c, "답글", 13f, bold = true).apply {
                setTextColor(0xFFCCCCCC.toInt())
                setPadding(dp(4), dp(4), dp(12), dp(4))
                id = android.R.id.button1
            }
        )
        col.addView(acts)
        row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(
            BtUi.icon(c, R.drawable.ic_more_vert, 22, 0xFFCCCCCC.toInt()).apply {
                id = android.R.id.button2
                setPadding(dp(6), dp(2), 0, dp(6))
            },
            LinearLayout.LayoutParams(dp(30), dp(30))
        )
        return row
    }

    private fun bindComment(v: LinearLayout, r: Row.Comment) {
        val it = r.item
        val reply = r.reply
        v.setPadding(dp(if (reply) 70 else 16), dp(if (reply) 6 else 14), dp(16), dp(8))
        val av = v.findViewById<ImageView>(android.R.id.icon)
        av.layoutParams = LinearLayout.LayoutParams(dp(if (reply) 28 else 40), dp(if (reply) 28 else 40))
        av.setImageDrawable(null)
        CoilHelper.loadAvatar(av, it.uploaderAvatars)
        av.setOnClickListener { _ ->
            val u = it.uploaderUrl ?: return@setOnClickListener
            NavigationHelper.openChannelFragmentUsingIntent(activity, serviceId, u, it.uploaderName ?: "")
        }
        val date = org.schabi.newpipe.util.Localization.relativeTimeOrTextual(c, it.uploadDate, it.textualUploadDate) ?: ""
        v.findViewById<TextView>(android.R.id.text1).text =
            listOf(it.uploaderName ?: "", date).filter { s -> s.isNotBlank() }.joinToString(" · ")
        val body = v.findViewById<TextView>(android.R.id.text2)
        body.text = edited[it.commentId] ?: text(it.commentText)
        val orig = body.text.toString()
        BtTranslate.bind(v.findViewById(android.R.id.button3), orig) { t -> body.text = t }
        body.maxLines = 6
        body.setOnClickListener { body.maxLines = if (body.maxLines == 6) Int.MAX_VALUE else 6 }
        v.findViewById<TextView>(android.R.id.summary).text = if (it.likeCount > 0) shortCount(it.likeCount.toLong()) else ""
        v.findViewById<TextView>(android.R.id.button1).setOnClickListener { _ ->
            val parentId = it.commentId?.split(".")?.get(0) ?: return@setOnClickListener
            DetailExtras.writeCommentEx(activity, url, parentId, it.uploaderName, null, null) { id, text -> addMine(id, text, it) }
        }
        // 내 댓글이면 ⋮ (수정 · 삭제)
        val more = v.findViewById<View>(android.R.id.button2)
        val mine = isMine(it)
        more.visibility = if (mine) View.VISIBLE else View.GONE
        more.setOnClickListener { _ -> if (mine) myMenu(r) }
    }

    // ---------- 내 댓글: 맨 위에 고정 · 수정 · 삭제 ----------

    private val edited = HashMap<String?, CharSequence>()
    private var myId: String? = YtAccount.channelId(activity)

    init {
        // 예전에 로그인해서 내 채널 ID 가 저장 안 된 경우 한 번 받아 둠
        if (myId == null && YtAccount.isLoggedIn(activity)) {
            io.execute {
                runCatching {
                    val api = org.schabi.newpipe.ytaccount.YtApi(YtAccount.tokenBlocking(activity) ?: return@execute)
                    api.myChannel()
                    api.lastChannelId?.let {
                        YtAccount.saveChannelId(activity, it)
                        myId = it
                    }
                }
            }
        }
    }

    private fun isMine(it: CommentsInfoItem): Boolean {
        val me = myId ?: return false
        return org.schabi.newpipe.ytaccount.YtApi.channelIdFromUrl(it.uploaderUrl) == me
    }

    /** 방금 쓴 댓글: 댓글이면 맨 위, 답글이면 그 댓글 바로 아래에 (확실히 보이게). */
    private fun addMine(id: String, text: String, parent: CommentsInfoItem?) {
        val item = CommentsInfoItem(serviceId, url, YtAccount.channelTitle(activity) ?: "나").apply {
            commentId = id
            commentText = Description.of(text, Description.Type.PLAIN_TEXT)
            uploaderName = YtAccount.channelTitle(activity) ?: "나"
            uploaderUrl = myId?.let { org.schabi.newpipe.ytaccount.YtApi.channelUrl(it) }
            YtAccount.channelAvatar(activity)?.let {
                uploaderAvatars = listOf(org.schabi.newpipe.extractor.Image(it, -1, -1, org.schabi.newpipe.extractor.Image.ResolutionLevel.UNKNOWN))
            }
            textualUploadDate = "방금"
        }
        if (myId == null) myId = YtAccount.channelId(activity)
        val at = if (parent == null) 0 else rows.indexOfFirst { r -> r is Row.Comment && r.item === parent }.let { if (it < 0) 0 else it + 1 }
        rows.add(at, Row.Comment(item, parent != null))
        adapter.notifyItemInserted(at)
        status.visibility = View.GONE
        if (parent == null) listView?.scrollToPosition(0)
    }

    private fun myMenu(r: Row.Comment) {
        val it = r.item
        val id = it.commentId ?: return
        BtSheet.show(activity, null) { body, d ->
            body.addView(
                BtSheet.row(activity, R.drawable.ic_bt_edit, "수정") {
                    d.dismiss()
                    val cur = (edited[id] ?: text(it.commentText)).toString()
                    DetailExtras.writeCommentEx(activity, url, null, null, id, cur) { _, t ->
                        edited[id] = t
                        rows.indexOf(r).takeIf { i -> i >= 0 }?.let { i -> adapter.notifyItemChanged(i) }
                    }
                }
            )
            body.addView(
                BtSheet.row(activity, R.drawable.ic_delete, "삭제") {
                    d.dismiss()
                    android.app.AlertDialog.Builder(activity)
                        .setTitle("댓글 삭제")
                        .setMessage("이 댓글을 삭제할까요? 되돌릴 수 없어요.")
                        .setNegativeButton("취소", null)
                        .setPositiveButton("삭제") { _, _ ->
                            io.execute {
                                val res = runCatching {
                                    org.schabi.newpipe.ytaccount.YtApi(YtAccount.tokenBlocking(activity) ?: error("다시 로그인해 주세요")).deleteComment(id)
                                }
                                activity.runOnUiThread {
                                    res.onSuccess {
                                        val i = rows.indexOf(r)
                                        if (i >= 0) {
                                            rows.removeAt(i)
                                            adapter.notifyItemRemoved(i)
                                            // 그 댓글의 '답글 N개' 줄도 같이 치움
                                            (rows.getOrNull(i) as? Row.Replies)?.takeIf { x -> x.parent === r.item }?.let {
                                                rows.removeAt(i)
                                                adapter.notifyItemRemoved(i)
                                            }
                                        }
                                        Toast.makeText(activity, "댓글을 삭제했어요", Toast.LENGTH_SHORT).show()
                                    }.onFailure { e -> Toast.makeText(activity, "삭제하지 못했어요: ${e.message}", Toast.LENGTH_LONG).show() }
                                }
                            }
                        }.show()
                }
            )
        }
    }

    companion object {
        private var openRef: WeakReference<ShortsComments>? = null

        /** 뒤로 가기: 열려 있는 댓글 창이 있으면 닫고 true. */
        @JvmStatic
        fun closeOpen(): Boolean {
            val o = openRef?.get() ?: return false
            if (!o.isOpen) return false
            o.close()
            return true
        }
    }
}
