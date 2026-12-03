package org.schabi.newpipe.backtube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import org.schabi.newpipe.R
import org.schabi.newpipe.util.ThemeHelper

/** 귤튜브 화면 공통 모양 (귤색 강조, 큰 글씨, 둥근 모서리). */
object BtUi {
    /** 귤색 강조 (로고가 귤로 바뀜, 2026-12-03) */
    const val ACCENT = 0xFFFF9500.toInt()

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun textColor(c: Context) = ThemeHelper.resolveColorFromAttr(c, android.R.attr.textColorPrimary)

    fun text(c: Context, s: CharSequence, sp: Float, bold: Boolean = false, alpha: Float = 1f, lines: Int = 0) =
        TextView(c).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            this.alpha = alpha
            if (lines > 0) {
                maxLines = lines
                ellipsize = TextUtils.TruncateAt.END
            }
        }

    fun icon(c: Context, @DrawableRes res: Int, sizeDp: Int, tint: Int = textColor(c)) =
        ImageView(c).apply {
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(tint)
            layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
        }

    fun rounded(color: Int, radiusPx: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx
    }

    fun clickable(v: View, onClick: () -> Unit) {
        v.isClickable = true
        v.isFocusable = true
        v.foreground = ThemeHelper.resolveDrawable(v.context, android.R.attr.selectableItemBackground)
        v.setOnClickListener { onClick() }
    }

    /** 굵은 섹션 제목. */
    fun section(c: Context, title: String) = text(c, title, 19f, bold = true).apply {
        setPadding(dp(c, 18), dp(c, 22), dp(c, 18), dp(c, 8))
    }

    /** [아이콘] 제목/부제목 ............ [>] 한 줄. */
    fun navRow(c: Context, @DrawableRes ic: Int, title: String, sub: String?, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(c, 64)
            setPadding(dp(c, 18), dp(c, 8), dp(c, 12), dp(c, 8))
        }
        row.addView(icon(c, ic, 28))
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(c, title, 18f, bold = true, lines = 1))
        if (!sub.isNullOrEmpty()) texts.addView(text(c, sub, 14f, alpha = 0.65f, lines = 1))
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(c, 20) })
        row.addView(icon(c, R.drawable.ic_chevron_right, 26).apply { alpha = 0.6f })
        clickable(row, onClick)
        return row
    }

    /**
     * 16:9 썸네일 칸. 재생목록이면 오른쪽에 반투명 띠 + 개수(그린튜브처럼).
     * 반환: (전체 칸, 썸네일 ImageView, 개수 TextView 또는 null)
     */
    fun thumbBox(c: Context, widthDp: Int, playlist: Boolean): Triple<FrameLayout, ImageView, TextView?> {
        val w = dp(c, widthDp)
        val box = FrameLayout(c).apply {
            layoutParams = LinearLayout.LayoutParams(w, w * 9 / 16)
            background = rounded(0x33808080, dp(c, 8).toFloat())
            clipToOutline = true
        }
        val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        box.addView(img, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        var count: TextView? = null
        if (playlist) {
            val band = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(0xB3000000.toInt())
            }
            band.addView(icon(c, R.drawable.ic_playlist_play, 22, Color.WHITE))
            count = text(c, "", 13f, bold = true).apply { setTextColor(Color.WHITE) }
            band.addView(count)
            box.addView(band, FrameLayout.LayoutParams(w * 3 / 10, MATCH_PARENT, Gravity.END))
        }
        return Triple(box, img, count)
    }

    /** 재생목록 위 [배경 | 모두 재생 | 섞기] 같은 큰 버튼 한 칸. */
    fun actionButton(c: Context, @DrawableRes ic: Int?, label: String, onClick: () -> Unit): LinearLayout {
        val b = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = dp(c, 56)
        }
        if (ic != null) b.addView(icon(c, ic, 26).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(c, 8)
        })
        b.addView(text(c, label, 17f, lines = 1))
        clickable(b, onClick)
        return b
    }

    /** 앱 테마에 액션바가 없어서 직접 그리는 위쪽 줄: [←] 제목. */
    fun topBar(a: android.app.Activity, title: String): LinearLayout {
        val c: Context = a
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(c, 60)
            setPadding(dp(c, 4), 0, dp(c, 16), 0)
        }
        val back = icon(c, R.drawable.ic_arrow_back, 28).apply {
            layoutParams = LinearLayout.LayoutParams(dp(c, 52), dp(c, 52))
            setPadding(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12))
            contentDescription = "뒤로"
        }
        clickable(back) { a.finish() }
        bar.addView(back)
        bar.addView(text(c, title, 21f, bold = true, lines = 1),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(c, 8) })
        return bar
    }

    /** 위쪽 줄 + 내용을 세로로 붙인 화면. */
    fun withTopBar(a: android.app.Activity, title: String, content: View): LinearLayout =
        LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar(a, title))
            addView(View(a).apply { setBackgroundColor(0x30808080) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(a, 1)))
            addView(centered(a, content), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }

    /**
     * 태블릿·가로 화면에서 내용이 양 끝까지 늘어나지 않게 가운데 최대 720dp 로.
     * (화면을 돌리면 액티비티가 다시 만들어지므로 그때 다시 계산됨)
     */
    fun centered(c: Context, content: View, maxDp: Int = 720, wrapHeight: Boolean = false): View {
        if (c.resources.configuration.screenWidthDp <= maxDp + 40) return content
        return FrameLayout(c).apply {
            addView(content, FrameLayout.LayoutParams(dp(c, maxDp), if (wrapHeight) WRAP_CONTENT else MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
        }
    }

    fun divider(c: Context, vertical: Boolean) = View(c).apply {
        setBackgroundColor(0x40808080)
        layoutParams = if (vertical) {
            LinearLayout.LayoutParams(dp(c, 1), dp(c, 32)).apply { gravity = Gravity.CENTER_VERTICAL }
        } else {
            LinearLayout.LayoutParams(MATCH_PARENT, dp(c, 1)).apply {
                setMargins(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 8))
            }
        }
    }
}
