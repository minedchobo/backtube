package org.schabi.newpipe.backtube

import android.app.Activity
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi
import java.util.concurrent.ConcurrentHashMap

/** 채널 정보(구독자 수·핸들·가입일 등)를 유튜브 계정 API 로 채움 (로그인했을 때). */
object BtChannel {
    private val cache = ConcurrentHashMap<String, YtApi.ChannelAbout>()

    @JvmStatic
    fun load(a: Activity, channelUrl: String?, done: (YtApi.ChannelAbout) -> Unit) {
        val id = YtApi.channelIdFromUrl(channelUrl) ?: return
        cache[id]?.let { done(it); return }
        val app = a.applicationContext
        if (!YtAccount.isLoggedIn(app)) return
        Thread {
            val r = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: return@Thread).channelAbout(id) }.getOrNull()
                ?: return@Thread
            cache[id] = r
            a.runOnUiThread { if (!a.isFinishing) done(r) }
        }.start()
    }

    @JvmStatic
    fun joinedKo(iso: String?): String? = iso?.split("-")?.takeIf { it.size == 3 }
        ?.let { "${it[0]}. ${it[1].toInt()}. ${it[2].toInt()}." }
}