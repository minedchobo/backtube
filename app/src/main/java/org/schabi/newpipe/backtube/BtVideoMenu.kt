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
 * 귤튜브 영상 ⋮ 메뉴: 제목 아래 채널·업로드 날짜, 자주 쓰는 4개는 큰 단추 한 줄, 나머지 5줄,
 * 추천 관리·신고는 접어 둠 (항목이 13줄이라 고르기 부담스럽다는 의견 반영).
 *  다음 순서로 재생 · 마지막으로 재생 · 나중에 볼 동영상 · 재생목록에 저장 · 오프라인 저장 · 공유
 *  · 관심 없음 · 채널 추천 안함 · 신고  (+ 소리만 듣기 · 팝업 · 채널 보기)
 */
object BtVideoMenu {
    private val main = Handler(Looper.getMainLooper())

    /** 업로드 날짜 글자 (정확한 날짜, 대략이면 '약', 없으면 '3년 전' 같은 글자). 없으면 null. */
    @JvmStatic
    fun uploadDateText(item: StreamInfoItem): String? {
        val textual = item.textualUploadDate?.takeIf { it.isNotBlank() }
        val date = item.uploadDate ?: return textual
        return runCatching {
            val odt = date.offsetDateTime()
            if (date.isApproximation) {
                // '4년 전'에서 거꾸로 셈한 날짜는 하루까지 맞지 않음 → 앱 언어의 '…전' + 1년 넘으면 해 (예: 4년 전 · 2022년)
                val rel = org.schabi.newpipe.util.Localization.relativeTime(odt)
                val old = odt.isBefore(java.time.OffsetDateTime.now().minusYears(1))
                if (old) "$rel · ${odt.year}년" else rel
            } else {
                org.schabi.newpipe.util.Localization.formatDate(odt)
            }
        }.getOrNull() ?: textual
    }

    /** onHidden = '관심 없음'/'채널 추천 안함' 뒤 목록에서 빼라고 부름 */
    @JvmStatic
    @JvmOverloads
    fun show(f: Fragment, item: StreamInfoItem, onHidden: (() -> Unit)? = null) {
        val a = f.activity ?: return
        val dp = { v: Int -> BtUi.dp(a, v) }
        // 제목은 직접 그림: 제목 아래 '채널 · 업로드 날짜' 한 줄 (따로 줄을 차지하지 않게)
        BtSheet.show(a, null) { body, d ->
            fun act(go: () -> Unit): () -> Unit = {
                d.dismiss()
                runCatching { go() }
            }
            fun row(icon: Int, label: String, sub: String? = null, go: () -> Unit) =
                body.addView(BtSheet.row(a, icon, label, sub, onClick = act(go)))

            body.addView(
                BtUi.text(a, item.name, 18f, bold = true, lines = 2).apply {
                    setPadding(dp(22), dp(8), dp(22), 0)
                }
            )
            val meta = listOfNotNull(item.uploaderName?.takeIf { it.isNotBlank() }, uploadDateText(item))
                .joinToString(" · ")
            if (meta.isNotEmpty()) {
                body.addView(
                    BtUi.text(a, meta, 13f).apply {
                        setTextColor(BtSheet.sub(a))
                        setPadding(dp(22), dp(4), dp(22), 0)
                    }
                )
            }

            // 자주 쓰는 4가지는 큰 단추 한 줄로 (유튜브 앱 공유 시트처럼 한눈에)
            val strip = android.widget.LinearLayout(a).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                setPadding(dp(10), dp(14), dp(10), dp(10))
            }
            fun quick(icon: Int, label: String, go: () -> Unit) {
                val cell = android.widget.LinearLayout(a).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    setPadding(dp(2), dp(10), dp(2), dp(8))
                }
                cell.addView(
                    android.widget.FrameLayout(a).apply {
                        background = BtUi.rounded(0x22808080, dp(24).toFloat())
                        addView(
                            BtUi.icon(a, icon, 24),
                            android.widget.FrameLayout.LayoutParams(dp(24), dp(24), android.view.Gravity.CENTER)
                        )
                    },
                    android.widget.LinearLayout.LayoutParams(dp(48), dp(48))
                )
                cell.addView(
                    BtUi.text(a, label, 12f, lines = 2).apply {
                        gravity = android.view.Gravity.CENTER
                        setPadding(0, dp(6), 0, 0)
                    }
                )
                BtUi.clickable(cell, act(go))
                strip.addView(cell, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            quick(R.drawable.ic_bt_queue_next, "다음에 재생") { BtQueue.playNext(a, SinglePlayQueue(item)) }
            quick(R.drawable.ic_bt_watch_later, "나중에 볼\n동영상") { watchLater(a, item) }
            quick(R.drawable.ic_bt_bookmark_border, "재생목록에\n저장") {
                if (YtAccount.isLoggedIn(a)) {
                    SaveToPlaylist.show(a, item.url, item.thumbnails)
                } else {
                    StreamDialogDefaultEntry.APPEND_PLAYLIST.action.onClick(f, item)
                }
            }
            quick(R.drawable.ic_share, "공유") { StreamDialogDefaultEntry.SHARE.action.onClick(f, item) }
            body.addView(strip)
            body.addView(
                android.view.View(a).apply { setBackgroundColor(0x22808080) },
                android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1)
            )

            row(R.drawable.ic_bt_queue_last, "맨 끝에 추가") {
                if (PlayerHolder.getInstance().isPlayQueueReady) {
                    BtQueue.addToEnd(a, SinglePlayQueue(item))
                } else {
                    BtQueue.playNext(a, SinglePlayQueue(item))
                }
            }
            row(R.drawable.ic_headset, "소리만 듣기", "화면 끄고 들을 때") {
                StreamDialogDefaultEntry.START_HERE_ON_BACKGROUND.action.onClick(f, item)
            }
            row(R.drawable.ic_picture_in_picture, "작은 창으로 보기") {
                StreamDialogDefaultEntry.START_HERE_ON_POPUP.action.onClick(f, item)
            }
            val vSaved = BtOffline.isSaved(f.requireContext(), org.schabi.newpipe.ytaccount.YtApi.videoIdFromUrl(item.url), BtOffline.VIDEO)
            row(R.drawable.ic_file_download, if (vSaved) "오프라인 저장됨 · 지우기" else "오프라인 저장", "인터넷 없이 귤튜브에서 보기") { BtOffline.saveVideo(f.requireActivity(), item) }
            row(R.drawable.ic_file_download, "파일로 내려받기", "화질을 골라 폰 저장소에") { StreamDialogDefaultEntry.DOWNLOAD.action.onClick(f, item) }
            if (!item.uploaderUrl.isNullOrEmpty()) {
                row(R.drawable.ic_person, "채널 보기", item.uploaderName) {
                    StreamDialogDefaultEntry.SHOW_CHANNEL_DETAILS.action.onClick(f, item)
                }
            }

            // 자주 안 쓰는 '관심 없음·채널 추천 안함·신고'는 한 줄에 접어 둠 (누르면 펼침)
            val more = android.widget.LinearLayout(a).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                visibility = android.view.View.GONE
            }
            lateinit var moreRow: android.view.View
            moreRow = BtSheet.row(a, R.drawable.ic_bt_block, "추천 관리 · 신고", "관심 없음, 채널 추천 안함, 신고") {
                more.visibility = android.view.View.VISIBLE
                moreRow.visibility = android.view.View.GONE
            }
            body.addView(moreRow)
            body.addView(more)
            more.addView(
                BtSheet.row(
                    a, R.drawable.ic_bt_block, "관심 없음", "이 영상을 추천에서 뺌",
                    onClick = act {
                        BtHide.hideVideo(a, item.url)
                        onHidden?.invoke()
                        BtUi.undoBar(a, "이 영상은 안 보여 드릴게요") {
                            BtHide.unhideVideo(a, item.url)
                            onHidden?.invoke()
                        }
                    }
                )
            )
            if (!item.uploaderName.isNullOrEmpty()) {
                more.addView(
                    BtSheet.row(
                        a, R.drawable.ic_bt_block, "채널 추천 안함", item.uploaderName,
                        onClick = act {
                            BtHide.hideChannel(a, item.uploaderUrl, item.uploaderName)
                            onHidden?.invoke()
                            BtUi.undoBar(a, "'${item.uploaderName}' 채널은 안 보여 드릴게요") {
                                BtHide.unhideChannel(a, item.uploaderUrl, item.uploaderName)
                                onHidden?.invoke()
                            }
                        }
                    )
                )
            }
            more.addView(
                BtSheet.row(
                    a, R.drawable.ic_bt_flag, "신고", "유튜브 웹에서 신고",
                    onClick = act {
                        Toast.makeText(a, "유튜브 화면에서 ⋮ → 신고 를 눌러 주세요", Toast.LENGTH_LONG).show()
                        StreamDialogDefaultEntry.OPEN_IN_BROWSER.action.onClick(f, item)
                    }
                )
            )
        }
    }

    /** 유튜브 계정의 '나중에 볼 동영상' 재생목록 (없으면 만듦 — 유튜브 공식 WL 목록은 API 로 못 넣음) */
    private fun watchLater(c: Context, item: StreamInfoItem) {
        val app = c.applicationContext
        if (!YtAccount.isLoggedIn(app)) {
            Toast.makeText(c, "보관함 → 유튜브 계정에서 로그인하면 저장할 수 있어요", Toast.LENGTH_LONG).show()
            return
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
        v(c).add(id)
        p(c).edit().putStringSet("v", HashSet(v(c))).apply()
    }

    fun hideChannel(c: Context, url: String?, name: String?) {
        listOfNotNull(url?.takeIf { it.isNotEmpty() }, name?.takeIf { it.isNotEmpty() }?.let { "n:$it" }).forEach { ch(c).add(it) }
        p(c).edit().putStringSet("c", HashSet(ch(c))).apply()
    }

    fun unhideVideo(c: Context, url: String) {
        v(c).remove(YtApi.videoIdFromUrl(url) ?: url)
        p(c).edit().putStringSet("v", HashSet(v(c))).apply()
    }

    fun unhideChannel(c: Context, url: String?, name: String?) {
        listOfNotNull(url?.takeIf { it.isNotEmpty() }, name?.takeIf { it.isNotEmpty() }?.let { "n:$it" }).forEach { ch(c).remove(it) }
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
