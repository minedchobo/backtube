package org.schabi.newpipe.backtube

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import org.schabi.newpipe.util.ThemeHelper

/** 유튜브처럼 아래에서 올라오는 둥근 창. */
object BtSheet {
    fun isDark(a: Activity) = !ThemeHelper.isLightThemeSelected(a)
    fun bg(a: Activity) = if (isDark(a)) 0xFF212121.toInt() else Color.WHITE
    fun sub(a: Activity) = if (isDark(a)) 0xFFAAAAAA.toInt() else 0xFF606060.toInt()

    /** content 는 세로 LinearLayout 에 붙음. 반환한 Dialog 로 닫기. */
    fun show(a: Activity, title: String?, build: (body: LinearLayout, dialog: Dialog) -> Unit): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = { v: Int -> BtUi.dp(a, v) }
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(bg(a))
                val r = dp(18).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, r, r, r, r)
            }
            setPadding(0, dp(8), 0, dp(10))
        }
        root.addView(View(a).apply { background = BtUi.rounded(0x55808080, dp(3).toFloat()) },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(6) })
        if (title != null) {
            root.addView(BtUi.text(a, title, 20f, bold = true).apply { setPadding(dp(22), dp(10), dp(22), dp(12)) })
            root.addView(View(a).apply { setBackgroundColor(0x22808080) }, LinearLayout.LayoutParams(MATCH_PARENT, 1))
        }
        build(root, d)
        // 가로 화면처럼 높이가 모자라면 창 안에서 위아래로 넘겨 볼 수 있게
        d.setContentView(android.widget.ScrollView(a).apply { addView(root); isVerticalScrollBarEnabled = false })
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            val w = minOf(a.resources.displayMetrics.widthPixels - dp(16), dp(560))
            setLayout(w, WRAP_CONTENT)
            attributes = attributes.apply { y = dp(8) }
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        d.show()
        return d
    }

    /** 메뉴 한 줄: [아이콘] 글자 (+ 작은 설명) (+ 오른쪽 체크) */
    fun row(a: Activity, @DrawableRes icon: Int?, label: String, sub: String? = null, checked: Boolean = false, onClick: () -> Unit): LinearLayout {
        val dp = { v: Int -> BtUi.dp(a, v) }
        val r = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(13), dp(22), dp(13))
        }
        if (icon != null) r.addView(BtUi.icon(a, icon, 26), LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(20) })
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(BtUi.text(a, label, 17f))
        if (sub != null) col.addView(BtUi.text(a, sub, 13f).apply { setTextColor(sub(a)) })
        r.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (checked) r.addView(BtUi.icon(a, org.schabi.newpipe.R.drawable.ic_bt_check, 26))
        BtUi.clickable(r, onClick)
        return r
    }

    /** 유튜브 공개 상태 이름 */
    fun privacyName(p: String) = when (p) {
        "public" -> "공개"
        "unlisted" -> "일부 공개"
        "private" -> "비공개"
        else -> ""
    }

    fun privacyIcon(p: String) = when (p) {
        "public" -> org.schabi.newpipe.R.drawable.ic_public
        "unlisted" -> org.schabi.newpipe.R.drawable.ic_bt_link
        else -> org.schabi.newpipe.R.drawable.ic_bt_lock
    }

    /** 공개 상태 고르기 창 */
    fun choosePrivacy(a: Activity, current: String, onPick: (String) -> Unit) {
        show(a, "공개 상태 설정") { body, d ->
            listOf(
                Triple("public", "공개", "모든 사용자가 검색하고 볼 수 있음"),
                Triple("unlisted", "일부 공개", "링크가 있는 모든 사용자가 볼 수 있음"),
                Triple("private", "비공개", "나만 볼 수 있음"),
            ).forEach { (k, name, desc) ->
                body.addView(row(a, privacyIcon(k), name, desc, checked = k == current) { d.dismiss(); onPick(k) })
            }
        }
    }

    @Suppress("unused")
    private fun unusedKeep(v: ImageView, t: TextView) = Unit
}
