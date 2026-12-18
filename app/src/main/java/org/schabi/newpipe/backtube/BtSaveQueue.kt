package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Intent
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.DeviceLists
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi
import java.util.concurrent.Executors

/**
 * 귤튜브: 지금 재생목록(믹스 등)을 통째로 재생목록에 저장 (유튜브 뮤직의 '재생목록에 저장'처럼).
 * 사용자 의견: "믹스를 통으로 가지고 와서 새 플리를 만들고 싶은데" → 2.1.17 새 재생목록,
 * "기존 재생목록에 추가도 (영상 보다가 재생목록 추가 누를 때처럼)" → 2.1.18 내 재생목록 고르기.
 *
 * 영상의 '저장'([SaveToPlaylist])과 같은 모양: 위에 내 재생목록들, 아래 '+ 새 재생목록'.
 * 기존 재생목록엔 이미 들어 있는 곡은 빼고 넣음.
 * 유튜브 API 가 곡을 한 개씩만 넣게 해 줘서 한 번에 최대 [MAX]곡 (하루 쓸 수 있는 양이 정해져 있음).
 */
object BtSaveQueue {
    private const val MAX = 50
    private val io = Executors.newSingleThreadExecutor()
    private val load = Executors.newCachedThreadPool()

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
        val app = a.applicationContext
        BtSheet.show(a, "재생목록에 저장") { body, dialog ->
            val dp = { v: Int -> BtUi.dp(a, v) }
            body.addView(BtUi.text(a,
                if (songs.size > MAX) "지금 재생목록의 앞 ${MAX}곡을 넣어요 (모두 ${songs.size}곡)"
                else "지금 재생목록의 ${take.size}곡을 모두 넣어요", 14f).apply {
                setTextColor(BtSheet.sub(a)); setPadding(dp(22), dp(2), dp(22), dp(6))
            })
            val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            val loading = ProgressBar(a)
            list.addView(loading, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
            val scroll = ScrollView(a).apply { addView(list) }
            val maxH = (a.resources.displayMetrics.heightPixels * 0.5f).toInt()
            body.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            scroll.viewTreeObserver.addOnGlobalLayoutListener {
                if (scroll.height > maxH) scroll.layoutParams = scroll.layoutParams.apply { height = maxH }
            }
            // + 새 재생목록
            val add = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = BtUi.rounded(0x22808080, dp(26).toFloat())
                setPadding(0, dp(14), 0, dp(14))
                addView(BtUi.icon(a, R.drawable.ic_add, 24))
                addView(BtUi.text(a, "새 재생목록", 16f, bold = true).apply { setPadding(dp(10), 0, 0, 0) })
            }
            BtUi.clickable(add) { dialog.dismiss(); newPlaylist(a, take, defaultName) }
            body.addView(add, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(10), dp(14), 0) })

            load.execute {
                val r = runCatching { SaveToPlaylist.playlistsCached(YtApi(YtAccount.tokenBlocking(app) ?: error("로그인이 필요해요"))) }
                a.runOnUiThread {
                    list.removeView(loading)
                    r.onFailure { e ->
                        list.addView(BtUi.text(a, "재생목록을 불러오지 못했어요\n${BtErrors.friendly(e.message)}", 14f).apply {
                            setPadding(dp(22), dp(16), dp(22), dp(16))
                        })
                    }.onSuccess { pls ->
                        if (pls.isEmpty()) list.addView(BtUi.text(a, "아직 재생목록이 없어요. 아래 '새 재생목록'으로 만들어 보세요", 15f).apply {
                            setPadding(dp(22), dp(16), dp(22), dp(16))
                        })
                        pls.forEach { p ->
                            list.addView(row(a, p) { dialog.dismiss(); addAll(a, p.id, p.title, take, existing = true) })
                        }
                    }
                }
            }
        }
    }

    /** 재생목록 한 줄 (그림 · 이름 · 공개 상태 · 곡 수) — 영상의 '저장'과 같은 모양 */
    private fun row(a: Activity, p: YtApi.Playlist, onClick: () -> Unit): LinearLayout {
        val dp = { v: Int -> BtUi.dp(a, v) }
        val r = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(14), dp(8))
        }
        val th = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(8).toFloat()); clipToOutline = true
        }
        p.thumbnail?.let { CoilHelper.loadThumbnail(th, listOf(Image(it, Image.HEIGHT_UNKNOWN, Image.WIDTH_UNKNOWN, Image.ResolutionLevel.UNKNOWN))) }
        r.addView(th, LinearLayout.LayoutParams(dp(72), dp(42)))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(8), 0) }
        col.addView(BtUi.text(a, p.title, 16f, lines = 1).apply { ellipsize = TextUtils.TruncateAt.END })
        col.addView(BtUi.text(a, listOf(if (DeviceLists.isDevice(p.id)) "이 기기" else BtSheet.privacyName(p.privacy), "동영상 ${p.count}개")
            .filter { it.isNotEmpty() }.joinToString(" • "), 13f).apply { setTextColor(BtSheet.sub(a)) })
        r.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        r.addView(BtUi.icon(a, R.drawable.ic_playlist_add, 26), LinearLayout.LayoutParams(dp(28), dp(28)))
        BtUi.clickable(r) { onClick() }
        return r
    }

    /** 새 재생목록: 제목(믹스 이름이 미리 들어감) + 공개 상태 → 만들고 곡 모두 넣기 */
    private fun newPlaylist(a: Activity, take: List<YtApi.Video>, defaultName: String?) {
        var privacy = "private"
        BtSheet.show(a, "새 재생목록") { body, d ->
            val dp = { v: Int -> BtUi.dp(a, v) }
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
            val make = BtUi.text(a, "만들고 ${take.size}곡 저장", 16f, bold = true).apply {
                gravity = Gravity.CENTER
                setTextColor(android.graphics.Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
                setPadding(0, dp(14), 0, dp(14))
            }
            BtUi.clickable(make) {
                val t = name.text.toString().trim()
                if (t.isEmpty()) { name.error = "제목을 입력해 주세요"; return@clickable }
                d.dismiss()
                addAll(a, null, t, take, existing = false, privacy = privacy)
            }
            body.addView(make, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(12), dp(14), 0) })
        }
    }

    /** [playlistId] 가 null 이면 [title] 로 새로 만듦. 기존 재생목록이면 이미 든 곡은 건너뜀 */
    private fun addAll(
        a: Activity, playlistId: String?, title: String, songs: List<YtApi.Video>,
        existing: Boolean, privacy: String = "private"
    ) {
        val app = a.applicationContext
        Toast.makeText(a, "'$title'에 ${songs.size}곡을 저장하는 중이에요…", Toast.LENGTH_SHORT).show()
        io.execute {
            var added = 0
            var already = 0
            var stop: Throwable? = null
            val made = runCatching {
                val api = YtApi(YtAccount.tokenBlocking(app) ?: error("로그인이 필요해요"))
                val id = playlistId ?: api.createPlaylist(title, privacy)
                val have = if (existing) runCatching { api.playlistVideos(id).map { it.id }.toHashSet() }.getOrDefault(HashSet()) else HashSet()
                for (v in songs) {
                    if (v.id in have) { already++; continue }
                    try {
                        if (DeviceLists.isDevice(id)) DeviceLists.add(id, v) else api.addToPlaylist(id, v.id)
                        added++
                    } catch (e: Exception) {
                        // 하루 쓸 수 있는 양을 다 썼으면 멈춤. 다른 오류(지워진 영상 등)는 그 곡만 건너뜀
                        if (e.message.orEmpty().contains("quota", true)) { stop = e; break }
                    }
                }
                SaveToPlaylist.forget()
            }
            a.runOnUiThread {
                made.onSuccess {
                    val skipped = songs.size - added - already
                    val msg = when {
                        stop != null -> "'$title'에 ${added}곡까지 저장했어요. 유튜브가 오늘 넣을 수 있는 양을 다 써서 나머지는 못 넣었어요"
                        added == 0 && already > 0 -> "'$title'에 이미 다 들어 있어요"
                        else -> "'$title'에 ${added}곡 저장했어요" +
                            (if (already > 0) " (이미 있던 ${already}곡은 뺐어요)" else "") +
                            (if (skipped > 0) " (${skipped}곡은 넣을 수 없는 영상이라 뺐어요)" else "")
                    }
                    Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                }.onFailure { e ->
                    Toast.makeText(app, (if (playlistId == null) "재생목록을 만들지 못했어요: " else "저장하지 못했어요: ") + BtErrors.friendly(e.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
