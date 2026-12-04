package org.schabi.newpipe.backtube

import android.net.Uri

/**
 * 귤튜브: 유튜브 앱 '공유'로 들어온 주소 다듬기.
 * 재생목록 안의 영상(watch?v=X&list=PL…)을 공유하면 원래는 그 영상 하나만 나옴
 * → 재생목록으로 바꾸고, 공유한 영상부터 재생하도록 v 를 붙여 둠.
 */
object BtShare {
    /** 재생목록으로 바꿀 수 있으면 새 주소, 아니면 null */
    @JvmStatic
    fun playlistFromWatch(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val u = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val list = u.getQueryParameter("list")?.takeIf { it.isNotBlank() } ?: return null
        // 나중에 볼 동영상·좋아요 목록은 로그인해야 보여서 제외
        if (list == "WL" || list == "LL" || list.startsWith("RDMM")) return null
        val v = u.getQueryParameter("v")
            ?: u.host?.takeIf { it.contains("youtu.be") }?.let { u.lastPathSegment }
        return if (list.startsWith("RD")) {
            // 믹스는 영상 주소와 같이 있어야 열림
            if (v == null) null else "https://www.youtube.com/watch?v=$v&list=$list"
        } else {
            "https://www.youtube.com/playlist?list=$list" + (v?.let { "&v=$it" } ?: "")
        }
    }

    /** 재생목록 주소에 붙여 둔 '시작할 영상' */
    @JvmStatic
    fun startVideo(url: String?): String? =
        url?.let { runCatching { Uri.parse(it).getQueryParameter("v") }.getOrNull() }
}
