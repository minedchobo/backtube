package org.schabi.newpipe.backtube

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.fragment.app.Fragment
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.info_list.dialog.StreamDialogDefaultEntry
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브 영상 ⋮ 메뉴 (유튜브 앱 홈의 ⋮ 와 같은 순서).
 *  다음 순서로 재생 · 마지막으로 재생 · 나중에 볼 동영상 · 재생목록에 저장 · 오프라인 저장 · 공유
 *  · 관심 없음 · 채널 추천 안함 · 신고  (+ 소리만 듣기 · 팝업 · 채널 보기)
 */
object BtVideoMenu {
    private val main = Handler(Looper.getMainLooper())

    /** onHidden = '관심 없음'/'채널 추천 안함' 뒤 목록에서 빼라고 부름 */
    @JvmStatic
    @JvmOverloads
    fun show(f: Fragment, item: StreamInfoItem, onHidden: (() -> Unit)? = null) {
        val a = f.activity ?: return
        BtSheet.show(a, item.name) { body, d ->
            fun row(icon: Int, label: String, sub: String? = null, go: () -> Unit) =
                body.addView(BtSheet.row(a, icon, label, sub) { d.dismiss(); runCatching { go() } })
            row(R.drawable.ic_bt_queue_next, "현재 재생목록에서 다음 순서로 재생") {
                BtQueue.playNext(a, SinglePlayQueue(item))
            }
            row(R.drawable.ic_bt_queue_last, "현재 재생목록의 마지막으로 재생") {
                if (PlayerHolder.getInstance().isPlayQueueReady) BtQueue.addToEnd(a, SinglePlayQueue(item))
                else BtQueue.playNext(a, SinglePlayQueue(item))
            }
            row(R.drawable.ic_bt_watch_later, "나중에 볼 동영상에 저장") { watchLater(a, item) }
            row(R.drawable.ic_bt_bookmark_border, "재생목록에 저장") {
                if (YtAccount.isLoggedIn(a)) SaveToPlaylist.show(a, item.url, item.thumbnails)
                else StreamDialogDefaultEntry.APPEND_PLAYLIST.action.onClick(f, item)
            }
            row(R.drawable.ic_file_download, "오프라인 저장") { StreamDialogDefaultEntry.DOWNLOAD.action.onClick(f, item) }
            row(R.drawable.ic_share, "공유") { StreamDialogDefaultEntry.SHARE.action.onClick(f, item) }
            row(R.drawable.ic_headset, "소리만 듣기", "화면 끄고 들을 때") { StreamDialogDefaultEntry.START_HERE_ON_BACKGROUND.action.onClick(f, item) }
            row(R.drawable.ic_picture_in_picture, "팝업으로 보기") { StreamDialogDefaultEntry.START_HERE_ON_POPUP.action.onClick(f, item) }
            if (!item.uploaderUrl.isNullOrEmpty()) row(R.drawable.ic_person, "채널 보기", item.uploaderName) {
                StreamDialogDefaultEntry.SHOW_CHANNEL_DETAILS.action.onClick(f, item)
            }
            row(R.drawable.ic_bt_block, "관심 없음", "이 영상을 추천에서 뺌") {
                BtHide.hideVideo(a, item.url)
                Toast.makeText(a, "이 영상은 다시 추천하지 않을게요", Toast.LENGTH_SHORT).show()
                onHidden?.invoke()
            }
            if (!item.uploaderName.isNullOrEmpty()) row(R.drawable.ic_bt_block, "채널 추천 안함", item.uploaderName) {
                BtHide.hideChannel(a, item.uploaderUrl, item.uploaderName)
                Toast.makeText(a, "'${item.uploaderName}' 채널은 추천하지 않을게요", Toast.LENGTH_SHORT).show()
                onHidden?.invoke()
            }
            row(R.drawable.ic_bt_flag, "신고", "유튜브 웹에서 신고") {
                Toast.makeText(a, "유튜브 화면에서 ⋮ → 신고 를 눌러 주세요", Toast.LENGTH_LONG).show()
                StreamDialogDefaultEntry.OPEN_IN_BROWSER.action.onClick(f, item)
            }
        }
    }

    /** 유튜브 계정의 '나중에 볼 동영상' 재생목록 (없으면 만듦 — 유튜브 공식 WL 목록은 API 로 못 넣음) */
    private fun watchLater(c: Context, item: StreamInfoItem) {
        val app = c.applicationContext
        if (!YtAccount.isLoggedIn(app)) {
            Toast.makeText(c, "보관함 → 유튜브 계정에서 로그인하면 저장할 수 있어요", Toast.LENGTH_LONG).show(); return
        }
        val vid = YtApi.videoIdFromUrl(item.url) ?: return
        Thread {
            val r = runCatching {
                val api = YtApi(YtAccount.tokenBlocking(app) ?: error("로그인이 풀렸어요"))
                val pl = api.playlists().firstOrNull { it.title == WL_TITLE }?.id ?: api.createPlaylist(WL_TITLE, "private")
                if (api.playlistItemId(pl, vid) == null) api.addToPlaylist(pl, vid)
            }
            main.post {
                Toast.makeText(app, if (r.isSuccess) "'$WL_TITLE'에 저장했어요" else "저장하지 못했어요 (${BtErrors.friendly(r.exceptionOrNull()?.message)})", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    const val WL_TITLE = "나중에 볼 동영상"
}

/** '관심 없음' 영상 · '채널 추천 안함' 채널 (폰에 저장) */
object BtHide {
    private fun p(c: Context) = c.getSharedPreferences("bt_hide", Context.MODE_PRIVATE)
    private var vids: MutableSet<String>? = null
    private var chans: MutableSet<String>? = null

    private fun v(c: Context) = vids ?: HashSet(p(c).getStringSet("v", emptySet())!!).also { vids = it }
    private fun ch(c: Context) = chans ?: HashSet(p(c).getStringSet("c", emptySet())!!).also { chans = it }

    fun hideVideo(c: Context, url: String) {
        val id = YtApi.videoIdFromUrl(url) ?: url
        v(c).add(id); p(c).edit().putStringSet("v", HashSet(v(c))).apply()
    }

    fun hideChannel(c: Context, url: String?, name: String?) {
        listOfNotNull(url?.takeIf { it.isNotEmpty() }, name?.takeIf { it.isNotEmpty() }?.let { "n:$it" }).forEach { ch(c).add(it) }
        p(c).edit().putStringSet("c", HashSet(ch(c))).apply()
    }

    @JvmStatic
    fun isHidden(c: Context, item: StreamInfoItem): Boolean {
        val id = YtApi.videoIdFromUrl(item.url) ?: item.url
        if (v(c).contains(id)) return true
        val cs = ch(c)
        if (cs.isEmpty()) return false
        return (item.uploaderUrl != null && cs.contains(item.uploaderUrl)) || cs.contains("n:" + item.uploaderName)
    }
}
