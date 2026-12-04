package org.schabi.newpipe.backtube

import android.content.Context
import android.widget.Toast
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브 '다음에 재생':
 *  - 지금 재생 중인 목록이 있으면 → 보고 있는 영상 바로 다음에 끼워 넣음
 *  - 없으면 → 그 영상으로 새 재생목록을 만들어 바로 재생
 */
object BtQueue {
    @JvmStatic
    fun playNext(c: Context, q: PlayQueue) {
        if (PlayerHolder.getInstance().isPlayQueueReady) {
            NavigationHelper.enqueueNextOnPlayer(c, q)   // '다음 곡으로 넣었어요' 알림은 여기서 뜸
        } else {
            Toast.makeText(c, "새 재생목록을 만들어 재생해요", Toast.LENGTH_SHORT).show()
            NavigationHelper.playOnMainPlayer(c, q, false)
        }
    }

    /** 재생 중인 목록 맨 끝에 추가 (없으면 새로 재생) */
    @JvmStatic
    fun addToEnd(c: Context, q: PlayQueue) {
        if (PlayerHolder.getInstance().isPlayQueueReady) NavigationHelper.enqueueOnPlayer(c, q)
        else playNext(c, q)
    }

    fun playNext(c: Context, v: YtApi.Video) = playNext(c, SinglePlayQueue(listOf(v.toStreamInfoItem()), 0))
    fun addToEnd(c: Context, v: YtApi.Video) = addToEnd(c, SinglePlayQueue(listOf(v.toStreamInfoItem()), 0))
}
