package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.local.subscription.SubscriptionManager
import org.schabi.newpipe.ytaccount.AccountActivity
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브: 영상 화면을 유튜브처럼 — 굵은 제목, 채널 옆 [구독]/[구독중] 버튼, 누르면 되는 좋아요,
 * 그리고 댓글 쓰기·답글 쓰기 창.
 */
object DetailExtras {
    private const val SUB_TAG = "gyul_sub_btn"

    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    /** VideoDetailFragment.handleResult 에서 부른다. */
    @JvmStatic
    fun bind(a: Activity, title: TextView, uploaderRoot: ViewGroup, likeIcon: ImageView, likeCount: TextView, info: StreamInfo) {
        title.setTypeface(title.typeface, Typeface.BOLD)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        bindSubscribe(a, uploaderRoot, info)
        bindLike(a, likeIcon, likeCount, info)
    }

    // ---------- 구독 ----------

    private fun bindSubscribe(a: Activity, root: ViewGroup, info: StreamInfo) {
        val url = info.uploaderUrl ?: return
        var btn = root.findViewWithTag<TextView>(SUB_TAG)
        if (btn == null) {
            // 채널 이름 칸이 match_parent 라 버튼이 밀려 안 보임 → 남는 폭만 쓰게
            for (i in 0 until root.childCount) {
                val ch = root.getChildAt(i)
                if (ch is LinearLayout) ch.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = dp(a, 8)
                }
            }
            btn = TextView(a).apply {
                tag = SUB_TAG
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(a, 16), dp(a, 8), dp(a, 16), dp(a, 8))
            }
            root.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = dp(a, 8); marginEnd = dp(a, 8)
            })
        }
        val app = a.applicationContext
        val b = btn
        fun show(sub: Boolean) {
            b.text = if (sub) "구독중" else "구독"
            b.setTextColor(if (sub) BtUi.textColor(a) else Color.BLACK)
            b.background = BtUi.rounded(if (sub) 0x33808080 else BtUi.ACCENT, dp(a, 18).toFloat())
            b.tag = SUB_TAG
            b.setTag(SUB_TAG.hashCode(), sub)
        }
        b.visibility = View.VISIBLE
        Thread {
            val sub = runCatching {
                SubscriptionManager(app).subscriptionTable().getSubscription(info.serviceId, url).blockingGet() != null
            }.getOrDefault(false)
            a.runOnUiThread { show(sub) }
        }.start()
        b.setOnClickListener {
            val was = b.getTag(SUB_TAG.hashCode()) as? Boolean ?: false
            show(!was)
            Thread {
                runCatching {
                    val m = SubscriptionManager(app)
                    if (was) m.deleteSubscription(info.serviceId, url).blockingAwait()
                    else m.insertSubscription(SubscriptionEntity.from(ChannelInfo.getInfo(NewPipe.getService(info.serviceId), url)))
                }.onFailure {
                    a.runOnUiThread { show(was); Toast.makeText(app, "구독을 바꾸지 못했어요", Toast.LENGTH_SHORT).show() }
                }
            }.start()
        }
    }

    // ---------- 좋아요 ----------

    private fun bindLike(a: Activity, icon: ImageView, count: TextView, info: StreamInfo) {
        val app = a.applicationContext
        var liked = false
        var n = info.likeCount
        fun show() {
            icon.imageTintList = ColorStateList.valueOf(if (liked) BtUi.ACCENT else BtUi.textColor(a))
            if (n >= 0) count.text = org.schabi.newpipe.util.Localization.shortCount(a, n)
        }
        show()
        if (YtAccount.isLoggedIn(app)) {
            Thread {
                val r = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: return@Thread).getRating(info.id) }.getOrNull()
                if (r == "like") a.runOnUiThread { liked = true; show() }
            }.start()
        }
        val click = View.OnClickListener {
            if (!YtAccount.isLoggedIn(app)) {
                Toast.makeText(app, "좋아요는 로그인하면 누를 수 있어요", Toast.LENGTH_SHORT).show()
                AccountActivity.open(a)
                return@OnClickListener
            }
            liked = !liked
            if (n >= 0) n += if (liked) 1 else -1
            show()
            val now = liked
            Thread {
                runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("로그인 필요")).rate(info.id, if (now) "like" else "none") }
                    .onFailure { a.runOnUiThread { liked = !now; if (n >= 0) n += if (now) -1 else 1; show(); Toast.makeText(app, "좋아요를 보내지 못했어요", Toast.LENGTH_SHORT).show() } }
            }.start()
        }
        icon.isClickable = true
        icon.setOnClickListener(click)
        count.setOnClickListener(click)
    }

    // ---------- 댓글 쓰기 ----------

    /**
     * 댓글(parentId=null) 또는 답글 쓰기 창. 올리면 onDone() (목록 새로고침용).
     */
    @JvmStatic
    fun writeComment(a: Activity, videoUrl: String, parentId: String?, replyTo: String?, onDone: Runnable?) =
        writeCommentEx(a, videoUrl, parentId, replyTo, null, null) { _, _ -> onDone?.run() }

    /** editId 가 있으면 내 댓글 고치기 (initial = 원래 글). onResult(댓글 ID, 글) */
    fun writeCommentEx(
        a: Activity, videoUrl: String, parentId: String?, replyTo: String?,
        editId: String?, initial: String?, onResult: (String, String) -> Unit
    ) {
        val app = a.applicationContext
        if (!YtAccount.isLoggedIn(app)) {
            Toast.makeText(app, "댓글은 로그인하면 쓸 수 있어요", Toast.LENGTH_SHORT).show()
            AccountActivity.open(a)
            return
        }
        val input = EditText(a).apply {
            hint = if (replyTo != null) "$replyTo 님에게 답글…" else "댓글 추가…"
            minLines = 2
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            if (initial != null) { setText(initial); setSelection(initial.length) }
            setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12))
        }
        val box = LinearLayout(a).apply { setPadding(dp(a, 20), dp(a, 8), dp(a, 20), 0); addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(a)
            .setTitle(if (editId != null) "댓글 수정" else if (parentId != null) "답글 달기" else "댓글 쓰기")
            .setView(box)
            .setPositiveButton(if (editId != null) "저장" else "올리기") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) return@setPositiveButton
                Thread {
                    runCatching {
                        val api = YtApi(YtAccount.tokenBlocking(app) ?: error("다시 로그인해 주세요"))
                        when {
                            editId != null -> { api.updateComment(editId, text); editId }
                            parentId != null -> api.reply(parentId, text)
                            else -> api.postComment(YtApi.videoIdFromUrl(videoUrl) ?: error("영상 주소를 몰라요"), text)
                        }
                    }.onSuccess { id ->
                        a.runOnUiThread {
                            Toast.makeText(app, when {
                                editId != null -> "댓글을 고쳤어요"
                                parentId != null -> "답글을 올렸어요"
                                else -> "댓글을 올렸어요"
                            }, Toast.LENGTH_SHORT).show()
                            onResult(id, text)
                            // 새 댓글은 목록 맨 위에 바로 보이게
                            if (editId == null && parentId == null) addToVisibleComments(a, id, text)
                        }
                    }.onFailure { e ->
                        val msg = e.message ?: ""
                        a.runOnUiThread {
                            Toast.makeText(
                                app,
                                if (e is YtApi.NoChannel) msg
                                else if (msg.contains("403") || msg.contains("insufficient", true))
                                    "댓글을 쓰려면 다시 로그인해야 해요 (보관함 → 계정 → 로그아웃 후 로그인)"
                                else "올리지 못했어요: $msg",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton("취소", null)
            .create()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dlg.show()
        input.requestFocus()
    }

    /** 댓글 목록 맨 위 '댓글 추가…' 줄. */
    @JvmStatic
    fun composerBar(a: Activity, videoUrl: String, onDone: Runnable): View {
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(a, 14), dp(a, 10), dp(a, 14), dp(a, 10))
        }
        val av = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(a, 18).toFloat())
            clipToOutline = true
        }
        org.schabi.newpipe.util.image.CoilHelper.loadAvatar(av, YtAccount.channelAvatar(a))
        bar.addView(av, LinearLayout.LayoutParams(dp(a, 36), dp(a, 36)))
        bar.addView(BtUi.text(a, "댓글 추가…", 15f, alpha = 0.7f).apply {
            setPadding(dp(a, 16), dp(a, 10), dp(a, 16), dp(a, 10))
            background = BtUi.rounded(0x22808080, dp(a, 20).toFloat())
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(a, 12) })
        bar.setOnClickListener { writeComment(a, videoUrl, null, null, onDone) }
        return bar
    }

    private fun addToVisibleComments(a: android.app.Activity, id: String?, text: String) {
        val fa = a as? androidx.fragment.app.FragmentActivity ?: return
        fun find(fm: androidx.fragment.app.FragmentManager): org.schabi.newpipe.fragments.list.comments.CommentsFragment? {
            for (f in fm.fragments) {
                if (f is org.schabi.newpipe.fragments.list.comments.CommentsFragment && f.isAdded) return f
                if (f.isAdded) find(f.childFragmentManager)?.let { return it }
            }
            return null
        }
        val cf = find(fa.supportFragmentManager) ?: return
        val app = a.applicationContext
        runCatching {
            cf.btAddMyComment(id ?: "", text, org.schabi.newpipe.ytaccount.YtAccount.channelTitle(app) ?: "나",
                org.schabi.newpipe.ytaccount.YtAccount.channelAvatar(app))
        }
    }
}
