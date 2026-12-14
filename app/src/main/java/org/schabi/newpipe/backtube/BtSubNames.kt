package org.schabi.newpipe.backtube

import android.content.Context
import android.util.Log
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.local.subscription.SubscriptionManager
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브: 이름이 비어 버린 구독 채널의 이름(과 사진)을 다시 채움.
 * 예전엔 피드 새로 고침이 빈 이름으로 덮어써서 '모든 구독 채널'·구독 줄에 이름이 안 보였음 (태블릿, 2026-12-14).
 *  - 유튜브 계정에 로그인돼 있으면 계정 API 로 50개씩 한 번에
 *  - 아니면 채널 화면 정보를 하나씩 (한 번에 최대 40개)
 * 앱을 켤 때마다 한 번만 확인.
 */
object BtSubNames {
    private const val TAG = "BtSubNames"
    @Volatile private var running = false
    @Volatile private var doneOnce = false

    /** 목록을 받은 화면에서 부름. 빈 이름이 있으면 뒤에서 채움 (화면은 구독 표가 바뀌면 저절로 다시 그려짐) */
    fun repairIfNeeded(c: Context, list: List<SubscriptionEntity>) {
        if (doneOnce || running) return
        val blank = list.filter { it.name.isNullOrBlank() && it.url != null }
        if (blank.isEmpty()) { doneOnce = true; return }
        running = true
        val app = c.applicationContext
        Thread({
            try {
                repair(app, blank)
            } catch (e: Exception) {
                Log.w(TAG, "repair", e)
            } finally {
                running = false
                doneOnce = true
            }
        }, "bt-subnames").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun repair(c: Context, blank: List<SubscriptionEntity>) {
        val table = SubscriptionManager(c).subscriptionTable()
        val left = blank.toMutableList()
        // 1) 계정 API (빠름)
        if (YtAccount.isLoggedIn(c)) {
            runCatching {
                val token = YtAccount.tokenBlocking(c) ?: error("no token")
                val ids = left.mapNotNull { YtApi.channelIdFromUrl(it.url) }
                val got = YtApi(token).channelNames(ids)
                left.removeAll { e ->
                    val g = YtApi.channelIdFromUrl(e.url)?.let { got[it] } ?: return@removeAll false
                    e.name = g.first
                    if (e.avatarUrl.isNullOrBlank() && g.second != null) e.avatarUrl = g.second
                    table.update(e)
                    true
                }
            }.onFailure { Log.w(TAG, "api", it) }
        }
        // 2) 남은 것은 채널 정보를 하나씩
        left.take(40).forEach { e ->
            runCatching {
                val info = org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(
                    org.schabi.newpipe.extractor.NewPipe.getService(e.serviceId), e.url!!
                )
                if (!info.name.isNullOrBlank()) {
                    e.name = info.name
                    table.update(e)
                }
            }
        }
        Log.i(TAG, "repaired ${blank.size - left.size} by api, checked ${minOf(40, left.size)} more")
    }
}
