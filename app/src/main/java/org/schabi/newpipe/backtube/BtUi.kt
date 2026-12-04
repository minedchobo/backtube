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
        v.setOnClickListener {
            // 화면 열기 실패(데이터가 너무 큼 등)로 앱이 꺼지지 않게
            try {
                onClick()
            } catch (e: RuntimeException) {
                android.util.Log.w("BtUi", "click failed", e)
                android.widget.Toast.makeText(v.context, "열지 못했어요. 다시 눌러 주세요.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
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
            // 유튜브처럼 오른쪽 아래 작은 배지: [≡▶ 동영상 8개]
            val band = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(0xCC000000.toInt(), dp(c, 6).toFloat())
                setPadding(dp(c, 6), dp(c, 2), dp(c, 8), dp(c, 2))
            }
            band.addView(icon(c, R.drawable.ic_playlist_play, 16, Color.WHITE))
            count = text(c, "", 12f, bold = true).apply { setTextColor(Color.WHITE); setPadding(dp(c, 3), 0, 0, 0) }
            band.addView(count)
            box.addView(band, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply {
                setMargins(0, 0, dp(c, 6), dp(c, 6))
            })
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

    /**
     * 안내 카드 (업데이트 창과 같은 모양): 흰 카드 + 굵은 제목 + 번호 붙은 단계 + 귤색 버튼 + 취소.
     */
    fun guideDialog(a: android.app.Activity, title: String, steps: List<String>, ok: String, onOk: () -> Unit) {
        val c: Context = a
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 24), dp(c, 28), dp(c, 24), dp(c, 16))
            background = rounded(Color.WHITE, dp(c, 28).toFloat())
        }
        card.addView(text(c, title, 21f, bold = true).apply {
            setTextColor(0xFF111111.toInt()); gravity = Gravity.CENTER
        })
        steps.forEachIndexed { i, s ->
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(c, 14), 0, 0)
            }
            row.addView(text(c, "${i + 1}", 15f, bold = true).apply {
                setTextColor(Color.BLACK); gravity = Gravity.CENTER
                background = rounded(ACCENT, dp(c, 13).toFloat())
            }, LinearLayout.LayoutParams(dp(c, 26), dp(c, 26)))
            row.addView(text(c, s, 15f).apply { setTextColor(0xFF333333.toInt()) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(c, 12) })
            card.addView(row)
        }
        val dialog = android.app.Dialog(a)
        card.addView(text(c, ok, 18f, bold = true).apply {
            setTextColor(Color.BLACK); gravity = Gravity.CENTER; minHeight = dp(c, 56)
            background = rounded(ACCENT, dp(c, 16).toFloat())
            setOnClickListener { dialog.dismiss(); onOk() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(c, 24) })
        card.addView(text(c, "취소", 16f).apply {
            setTextColor(0xFF777777.toInt()); gravity = Gravity.CENTER; minHeight = dp(c, 44)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(c, 4) })
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(
                minOf(c.resources.displayMetrics.widthPixels - dp(c, 40), dp(c, 460)),
                android.view.WindowManager.LayoutParams.WRAP_CONTENT
            )
            setDimAmount(0.6f)
        }
        dialog.show()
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
