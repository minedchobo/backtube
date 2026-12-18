package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.ytaccount.DeviceLists
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi
import java.util.concurrent.Executors

/**
 * 귤튜브: 지금 재생목록(믹스 등) 통째로 새 재생목록에 저장 (유튜브 뮤직의 '재생목록에 저장'처럼).
 * 사용자 의견: "믹스를 통으로 가지고 와서 새 플리를 만들고 싶은데 어떻게 해야 해?"
 *
 * 내 유튜브 계정 재생목록으로 만듦 (채널 없는 계정은 이 기기 재생목록).
 * 유튜브 API 가 곡을 한 개씩만 넣게 해 줘서 한 번에 최대 [MAX]곡 (하루 쓸 수 있는 양이 정해져 있음).
 */
object BtSaveQueue {
    private const val MAX = 50
    private val io = Executors.newSingleThreadExecutor()

    @JvmStatic
    fun show(a: Activity, queue: PlayQueue?, defaultName: String?) {
        val q = queue ?: return
        // 같은 곡은 한 번만, 순서는 재생목록 그대로
        val seen = HashSet<String>()
        val songs = q.streams.mapNotNull { it ->
            val id = YtApi.videoIdFromUrl(it.url) ?: return@mapNotNull null
            if (!seen.add(id)) return@mapNotNull null
            val thumb = it.thumbnails.maxByOrNull { t -> t.width }?.url ?: it.thumbnails.lastOrNull()?.url
            YtApi.Video(id, BtTitles.shown(it.url, it.title) ?: it.title, it.uploader, thumb)
        }
        if (songs.isEmpty()) return
        if (!YtAccount.isLoggedIn(a)) {
            Toast.makeText(a, "재생목록에 저장하려면 먼저 구글(유튜브) 계정을 연결해 주세요", Toast.LENGTH_LONG).show()
            runCatching { a.startActivity(Intent(a, org.schabi.newpipe.ytaccount.AccountActivity::class.java)) }
            return
        }
        val take = songs.take(MAX)
        var privacy = "private"
        BtSheet.show(a, "새 재생목록으로 저장") { body, d ->
            val dp = { v: Int -> BtUi.dp(a, v) }
            body.addView(BtUi.text(a,
                if (songs.size > MAX) "지금 재생목록의 앞 ${MAX}곡을 새 재생목록에 넣어요 (모두 ${songs.size}곡)"
                else "지금 재생목록의 ${take.size}곡을 모두 새 재생목록에 넣어요", 14f).apply {
                setTextColor(BtSheet.sub(a)); setPadding(dp(22), dp(2), dp(22), dp(4))
            })
            val name = EditText(a).apply {
                imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                hint = "제목"
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine()
                setText(defaultName?.takeIf { it.isNotBlank() && it != "재생목록" }.orEmpty())
                setSelection(text.length)
            }
            body.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(20), dp(6), dp(20), dp(4)) })
            val holder = FrameLayout(a)
            fun privRow() {
                holder.removeAllViews()
                holder.addView(BtSheet.row(a, BtSheet.privacyIcon(privacy), BtSheet.privacyName(privacy), "공개 상태") {
                    BtSheet.choosePrivacy(a, privacy) { privacy = it; privRow() }
                })
            }
            privRow()
            if (!YtAccount.noChannel(a)) body.addView(holder)
            val make = BtUi.text(a, "${take.size}곡 저장", 16f, bold = true).apply {
                gravity = Gravity.CENTER
                setTextColor(android.graphics.Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
                setPadding(0, dp(14), 0, dp(14))
            }
            BtUi.clickable(make) {
                val t = name.text.toString().trim()
                if (t.isEmpty()) { name.error = "제목을 입력해 주세요"; return@clickable }
                d.dismiss()
                save(a, t, privacy, take)
            }
            body.addView(make, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(12), dp(14), 0) })
        }
    }

    private fun save(a: Activity, title: String, privacy: String, songs: List<YtApi.Video>) {
        val app = a.applicationContext
        Toast.makeText(a, "'$title'에 ${songs.size}곡을 저장하는 중이에요…", Toast.LENGTH_SHORT).show()
        io.execute {
            var added = 0
            var stop: Throwable? = null
            val made = runCatching {
                val api = YtApi(YtAccount.tokenBlocking(app) ?: error("로그인이 필요해요"))
                val id = api.createPlaylist(title, privacy)
                for (v in songs) {
                    try {
                        if (DeviceLists.isDevice(id)) DeviceLists.add(id, v) else api.addToPlaylist(id, v.id)
                        added++
                    } catch (e: Exception) {
                        // 하루 쓸 수 있는 양을 다 썼으면 멈춤. 다른 오류(지워진 영상 등)는 그 곡만 건너뜀
                        if (e.message.orEmpty().contains("quota", true)) { stop = e; break }
                    }
                }
            }
            a.runOnUiThread {
                made.onSuccess {
                    val msg = when {
                        stop != null -> "'$title'에 ${added}곡까지 저장했어요. 유튜브가 오늘 넣을 수 있는 양을 다 써서 나머지는 못 넣었어요"
                        added < songs.size -> "'$title'에 ${added}곡 저장했어요 (${songs.size - added}곡은 넣을 수 없는 영상이라 뺐어요)"
                        else -> "'$title'에 ${added}곡 저장했어요. 보관함에서 볼 수 있어요"
                    }
                    Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                }.onFailure { e ->
                    Toast.makeText(app, "재생목록을 만들지 못했어요: ${BtErrors.friendly(e.message)}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
