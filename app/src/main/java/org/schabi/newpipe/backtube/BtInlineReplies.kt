package org.schabi.newpipe.backtube

import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.info_list.InfoListAdapter
import java.util.Collections
import java.util.WeakHashMap

/**
 * 귤튜브: '답글 N개' 를 누르면 다른 화면으로 가지 않고 그 댓글 바로 밑에 펼쳐 보여 줌 (유튜브처럼).
 * 다시 누르면 접힘. 답글이 더 있으면 맨 끝에 '답글 더보기'.
 */
object BtInlineReplies {
    private val main = Handler(Looper.getMainLooper())
    private val replies: MutableSet<CommentsInfoItem> = Collections.newSetFromMap(WeakHashMap())
    private val opened = WeakHashMap<CommentsInfoItem, List<CommentsInfoItem>>()
    private val loading: MutableSet<CommentsInfoItem> = Collections.newSetFromMap(WeakHashMap())

    @JvmStatic
    fun isReply(item: CommentsInfoItem) = replies.contains(item)

    @JvmStatic
    fun isOpen(item: CommentsInfoItem) = opened.containsKey(item)

    @JvmStatic
    fun toggle(holder: RecyclerView.ViewHolder, button: Button, item: CommentsInfoItem, label: String) {
        val ad = holder.bindingAdapter as? InfoListAdapter ?: return
        val list = ad.itemsList
        val off = (holder.bindingAdapterPosition - list.indexOf(item)).coerceAtLeast(0)
        opened.remove(item)?.let { kids ->
            val start = list.indexOf(item) + 1
            val n = kids.count { list.contains(it) }
            list.removeAll(kids.toSet())
            if (start > 0 && n > 0) ad.notifyItemRangeRemoved(start + off, n)
            button.text = label
            return
        }
        val page = item.replies ?: return
        if (!loading.add(item)) return
        button.text = "불러오는 중…"
        Thread {
            val r = runCatching { CommentsInfo.getMoreItems(NewPipe.getService(item.serviceId), item.url, page) }
            main.post {
                loading.remove(item)
                r.onFailure {
                    button.text = label
                    Toast.makeText(button.context, "답글을 불러오지 못했어요", Toast.LENGTH_SHORT).show()
                }.onSuccess { p ->
                    val kids = p.items.toMutableList()
                    replies.addAll(kids)
                    val at = list.indexOf(item)
                    if (at < 0) return@onSuccess
                    list.addAll(at + 1, kids)
                    opened[item] = kids
                    ad.notifyItemRangeInserted(at + 1 + off, kids.size)
                    button.text = "▲ 답글 숨기기"
                    if (p.hasNextPage()) Toast.makeText(button.context, "답글이 더 있어요. '답글 숨기기'를 꾹 누르면 모두 볼 수 있어요", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
