package org.schabi.newpipe.backtube

import android.app.Activity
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
import android.widget.TextView
import android.widget.Toast
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** '저장 위치': 내 유튜브 재생목록에 영상 넣기/빼기 (유튜브 앱처럼). */
object SaveToPlaylist {
    private val io = Executors.newFixedThreadPool(8)
    /** 재생목록 목록은 10분 기억 (두 번째부터 바로 뜸) */
    @Volatile private var cached: Pair<Long, List<YtApi.Playlist>>? = null

    /** 내 재생목록 (10분 기억) — 재생목록 통째로 저장([BtSaveQueue])에서도 씀 */
    internal fun playlistsCached(api: YtApi): List<YtApi.Playlist> =
        cached?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.second
            ?: api.playlists().also { cached = System.currentTimeMillis() to it }

    /** 재생목록이 바뀌었음 (곡 수·새 재생목록이 다음에 바로 보이게) */
    internal fun forget() { cached = null }

    @JvmStatic
    fun show(a: Activity, videoUrl: String, thumbs: List<Image>?) {
        val videoId = YtApi.videoIdFromUrl(videoUrl) ?: return
        val app = a.applicationContext
        BtSheet.show(a, "저장 위치") { body, dialog ->
            val dp = { v: Int -> BtUi.dp(a, v) }
            val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            val loading = ProgressBar(a)
            list.addView(loading, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
            val scroll = ScrollView(a).apply { addView(list) }
            val maxH = (a.resources.displayMetrics.heightPixels * 0.55f).toInt()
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
            BtUi.clickable(add) { dialog.dismiss(); newPlaylist(a, videoId) }
            body.addView(add, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(10), dp(14), 0) })

            io.execute {
                // 1) 재생목록 이름부터 바로 보여 줌 (기억해 둔 게 있으면 즉시)
                val r = runCatching {
                    val api = YtApi(YtAccount.tokenBlocking(app) ?: error("로그인이 필요해요"))
                    val pls = cached?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.second
                        ?: api.playlists().also { cached = System.currentTimeMillis() to it }
                    api to pls
                }
                val inMap = ConcurrentHashMap<String, String>()
                fun render(api: YtApi, pls: List<YtApi.Playlist>) {
                    list.removeAllViews()
                    if (pls.isEmpty()) list.addView(BtUi.text(a, "아직 재생목록이 없어요", 15f).apply { setPadding(dp(22), dp(16), dp(22), dp(16)) })
                    pls.forEach { p -> list.addView(row(a, api, p, videoId, inMap)) }
                }
                a.runOnUiThread {
                    list.removeView(loading)
                    r.onFailure { e ->
                        list.addView(BtUi.text(a, "재생목록을 불러오지 못했어요\n${e.message ?: ""}", 14f).apply {
                            setPadding(dp(22), dp(16), dp(22), dp(16))
                        })
                    }.onSuccess { (api, pls) -> render(api, pls) }
                }
                // 2) 이 영상이 어디에 들었는지는 동시에 확인해서 체크 표시만 다시 그림
                r.onSuccess { (api, pls) ->
                    pls.map { p -> io.submit { runCatching { api.playlistItemId(p.id, videoId) }.getOrNull()?.let { inMap[p.id] = it } } }
                        .forEach { runCatching { it.get() } }
                    if (inMap.isNotEmpty()) a.runOnUiThread { if (dialog.isShowing) render(api, pls) }
                }
            }
        }
    }

    private fun row(a: Activity, api: YtApi, p: YtApi.Playlist, videoId: String, inMap: MutableMap<String, String>): LinearLayout {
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
        col.addView(BtUi.text(a, listOf(if (org.schabi.newpipe.ytaccount.DeviceLists.isDevice(p.id)) "이 기기" else BtSheet.privacyName(p.privacy), "동영상 ${p.count}개").filter { it.isNotEmpty() }.joinToString(" • "), 13f)
            .apply { setTextColor(BtSheet.sub(a)) })
        r.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val mark = ImageView(a)
        fun paint() {
            val on = inMap.containsKey(p.id)
            mark.setImageResource(if (on) R.drawable.ic_bt_bookmark else R.drawable.ic_bt_bookmark_border)
            mark.imageTintList = android.content.res.ColorStateList.valueOf(if (on) BtUi.ACCENT else BtUi.textColor(a))
        }
        paint()
        r.addView(mark, LinearLayout.LayoutParams(dp(28), dp(28)))
        var busy = false
        BtUi.clickable(r) {
            if (busy) return@clickable
            busy = true
            val itemId = inMap[p.id]
            // 바로 바뀐 모양을 보여 주고, 실패하면 되돌림
            if (itemId != null) inMap.remove(p.id) else inMap[p.id] = "pending"
            paint()
            io.execute {
                val res = runCatching {
                    if (itemId != null) {
                        if (itemId != "pending") api.removePlaylistItem(itemId)
                        null
                    } else {
                        api.addToPlaylist(p.id, videoId)
                        api.playlistItemId(p.id, videoId)
                    }
                }
                a.runOnUiThread {
                    busy = false
                    res.onSuccess { newId ->
                        if (newId != null) inMap[p.id] = newId
                        Toast.makeText(a, if (itemId != null) "'${p.title}'에서 뺐어요" else "'${p.title}'에 저장했어요", Toast.LENGTH_SHORT).show()
                    }.onFailure { e ->
                        if (itemId != null) inMap[p.id] = itemId else inMap.remove(p.id)
                        Toast.makeText(a, "바꾸지 못했어요: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                    paint()
                }
            }
        }
        return r
    }

    /** 새 재생목록: 이름 + 공개 상태 → 만들고 이 영상 넣기 */
    @JvmStatic
    fun newPlaylist(a: Activity, videoId: String?, onDone: (() -> Unit)? = null) {
        val app = a.applicationContext
        var privacy = "private"
        BtSheet.show(a, "새 재생목록") { body, d ->
            val dp = { v: Int -> BtUi.dp(a, v) }
            val name = EditText(a).apply { imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI;
                hint = "제목"
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine()
            }
            body.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(20), dp(10), dp(20), dp(4)) })
            val holder = FrameLayout(a)
            fun privRow() {
                holder.removeAllViews()
                holder.addView(BtSheet.row(a, BtSheet.privacyIcon(privacy), BtSheet.privacyName(privacy), "공개 상태") {
                    BtSheet.choosePrivacy(a, privacy) { privacy = it; privRow() }
                })
            }
            privRow()
            // 채널 없는 계정은 이 기기에 저장 → 공개 상태가 의미 없음
            if (!YtAccount.noChannel(a)) body.addView(holder)
            val make = BtUi.text(a, "만들기", 16f, bold = true).apply {
                gravity = Gravity.CENTER
                setTextColor(android.graphics.Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
                setPadding(0, dp(14), 0, dp(14))
            }
            BtUi.clickable(make) {
                val t = name.text.toString().trim()
                if (t.isEmpty()) { name.error = "제목을 입력해 주세요"; return@clickable }
                d.dismiss()
                io.execute {
                    val r = runCatching {
                        val api = YtApi(YtAccount.tokenBlocking(app) ?: error("로그인이 필요해요"))
                        cached = null   // 새 재생목록이 다음에 바로 보이게
                        val id = api.createPlaylist(t, privacy)
                        if (videoId != null) api.addToPlaylist(id, videoId)
                    }
                    a.runOnUiThread {
                        r.onSuccess {
                            Toast.makeText(a, if (videoId != null) "'$t' 만들고 저장했어요" else "'$t' 만들었어요", Toast.LENGTH_SHORT).show()
                            onDone?.invoke()
                        }.onFailure { e -> Toast.makeText(a, "만들지 못했어요: ${e.message}", Toast.LENGTH_LONG).show() }
                    }
                }
            }
            body.addView(make, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(12), dp(14), 0) })
            d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            name.requestFocus()
        }
    }

    @Suppress("unused")
    private fun keep(t: TextView) = Unit
}
