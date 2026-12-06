package org.schabi.newpipe.backtube

import android.app.Activity
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.info_list.InfoListAdapter
import org.schabi.newpipe.util.external_communication.ShareUtils
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/** 귤튜브: 영상 화면 댓글을 길게 누르면 — 내 댓글이면 수정 · 삭제도 */
object BtMyComment {
    private fun isMine(a: Activity, it: CommentsInfoItem): Boolean {
        val myId = YtAccount.channelId(a)
        if (myId != null && it.uploaderUrl?.contains(myId) == true) return true
        val title = YtAccount.channelTitle(a)
        return title != null && it.uploaderName == title && it.textualUploadDate == "방금"
    }

    @JvmStatic
    fun longPress(
        h: RecyclerView.ViewHolder,
        a: Activity,
        item: CommentsInfoItem,
        text: CharSequence?,
        reply: Runnable,
        author: Runnable
    ) {
        val mine = isMine(a, item)
        val labels = if (mine) arrayOf("답글 달기", "복사", "수정", "삭제") else arrayOf("답글 달기", "복사", "작성자 채널")
        androidx.appcompat.app.AlertDialog.Builder(a).setItems(labels) { _, which ->
            when (labels[which]) {
                "답글 달기" -> reply.run()
                "복사" -> text?.let { ShareUtils.copyToClipboard(a, it.toString()) }
                "작성자 채널" -> author.run()
                "수정" -> edit(h, a, item)
                "삭제" -> delete(h, a, item)
            }
        }.show()
    }

    private fun edit(h: RecyclerView.ViewHolder, a: Activity, item: CommentsInfoItem) {
        val id = item.commentId ?: return
        DetailExtras.writeCommentEx(a, item.url, null, null, id, item.commentText?.content()) { _, t ->
            item.commentText = Description(t, Description.Type.PLAIN_TEXT)
            val position = h.bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) {
                h.bindingAdapter?.notifyItemChanged(position)
            }
        }
    }

    private fun delete(h: RecyclerView.ViewHolder, a: Activity, item: CommentsInfoItem) {
        val id = item.commentId ?: return
        androidx.appcompat.app.AlertDialog.Builder(a)
            .setTitle("댓글 삭제")
            .setMessage("이 댓글을 삭제할까요? 되돌릴 수 없어요.")
            .setNegativeButton("취소", null)
            .setPositiveButton("삭제") { _, _ ->
                val app = a.applicationContext
                Thread {
                    val r = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("다시 로그인해 주세요")).deleteComment(id) }
                    a.runOnUiThread {
                        if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                        r.onSuccess {
                            val ad = h.bindingAdapter as? InfoListAdapter
                            val list = ad?.itemsList
                            val i = list?.indexOf(item) ?: -1
                            if (ad != null && i >= 0) {
                                list!!.removeAt(i)
                                ad.notifyDataSetChanged()
                            }
                            Toast.makeText(a, "댓글을 삭제했어요", Toast.LENGTH_SHORT).show()
                        }.onFailure { e -> Toast.makeText(a, "삭제하지 못했어요: ${e.message}", Toast.LENGTH_LONG).show() }
                    }
                }.start()
            }.show()
    }
}
