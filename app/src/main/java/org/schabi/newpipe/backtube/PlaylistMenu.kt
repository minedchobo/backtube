package org.schabi.newpipe.backtube

import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import org.schabi.newpipe.R
import org.schabi.newpipe.util.external_communication.ShareUtils
import org.schabi.newpipe.ytaccount.DeviceLists
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/** 내 유튜브 재생목록 ⋮ 메뉴 (유튜브처럼: 수정 · 삭제). 보관함·재생목록 화면 공용. */
object PlaylistMenu {
    fun show(a: Activity, p: YtApi.Playlist, onChanged: () -> Unit) {
        BtSheet.show(a, null) { body, d ->
            body.addView(BtSheet.row(a, R.drawable.ic_bt_edit, "수정", "제목 · 설명 · 공개 상태") { d.dismiss(); edit(a, p, onChanged) })
            body.addView(BtSheet.row(a, R.drawable.ic_delete, "삭제") { d.dismiss(); delete(a, p, onChanged) })
        }
    }

    private fun delete(a: Activity, p: YtApi.Playlist, onChanged: () -> Unit) {
        android.app.AlertDialog.Builder(a)
            .setTitle("재생목록 삭제")
            .setMessage("'${p.title}' 재생목록을 " + (if (DeviceLists.isDevice(p.id)) "이 기기에서" else "유튜브에서") + " 삭제할까요?\n삭제하면 되돌릴 수 없어요. (영상 자체는 지워지지 않아요)")
            .setNegativeButton("취소", null)
            .setPositiveButton("삭제") { _, _ ->
                call(a, { it.deletePlaylist(p.id) }) { toast(a, "'${p.title}' 삭제했어요"); onChanged() }
            }.show()
    }

    private fun edit(a: Activity, p: YtApi.Playlist, onChanged: () -> Unit) {
        fun dp(v: Int) = BtUi.dp(a, v)
        var privacy = p.privacy.ifEmpty { "private" }
        BtSheet.show(a, "수정") { body, d ->
            body.addView(BtUi.text(a, "제목", 13f, alpha = 0.6f).apply { setPadding(dp(22), dp(12), dp(22), 0) })
            val title = EditText(a).apply { imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI; setText(p.title); setSingleLine() }
            body.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(18), 0, dp(18), 0) })
            body.addView(BtUi.text(a, "설명", 13f, alpha = 0.6f).apply { setPadding(dp(22), dp(10), dp(22), 0) })
            val desc = EditText(a).apply { imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI; hint = "설명 추가"; setText(p.description); minLines = 2 }
            body.addView(desc, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(18), 0, dp(18), 0) })
            val privHolder = FrameLayout(a)
            fun privRow() {
                privHolder.removeAllViews()
                privHolder.addView(BtSheet.row(a, BtSheet.privacyIcon(privacy), BtSheet.privacyName(privacy), "공개 상태") {
                    BtSheet.choosePrivacy(a, privacy) { privacy = it; privRow() }
                })
            }
            privRow()
            if (!DeviceLists.isDevice(p.id)) body.addView(privHolder)
            if (!DeviceLists.isDevice(p.id)) body.addView(BtSheet.row(a, R.drawable.ic_people, "공동작업",
                "유튜브가 다른 앱에 이 설정을 열어 주지 않아요 · 누르면 유튜브에서 열기") {
                ShareUtils.openUrlInBrowser(a, "https://www.youtube.com/playlist?list=" + p.id)
            })
            val save = BtUi.text(a, "저장", 16f, bold = true).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(26).toFloat())
                setPadding(0, dp(14), 0, dp(14))
            }
            BtUi.clickable(save) {
                val t = title.text.toString().trim()
                if (t.isEmpty()) { title.error = "제목을 입력해 주세요"; return@clickable }
                d.dismiss()
                call(a, { it.updatePlaylist(p.id, t, desc.text.toString().trim(), privacy) }) { toast(a, "저장했어요"); onChanged() }
            }
            body.addView(save, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(14), dp(14), dp(14), 0) })
        }
    }

    private fun toast(a: Activity, s: String) = Toast.makeText(a, s, Toast.LENGTH_SHORT).show()

    private fun call(a: Activity, block: (YtApi) -> Unit, onOk: () -> Unit) {
        Thread {
            val r = runCatching { block(YtApi(YtAccount.tokenBlocking(a.applicationContext) ?: error("다시 로그인해 주세요"))) }
            a.runOnUiThread { r.onSuccess { onOk() }.onFailure { e -> toast(a, "하지 못했어요: ${e.message}") } }
        }.start()
    }
}
