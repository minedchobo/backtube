package org.schabi.newpipe.backtube

import org.schabi.newpipe.ytaccount.YtApi

/** 목록에서 본 제목(폰 언어로 번역된 제목)을 기억해 두었다가 영상 화면에서도 같은 제목으로 */
object BtTitles {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun put(url: String, title: String) { YtApi.videoIdFromUrl(url)?.let { map[it] = title } }
    @JvmStatic
    fun display(url: String?, fallback: String?): String? = YtApi.videoIdFromUrl(url)?.let { map[it] } ?: fallback
}
