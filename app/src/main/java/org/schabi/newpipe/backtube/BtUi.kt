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

    /** 홈 맨 위 왼쪽 로고: [주황 막대 ▶] 귤튜브 (유튜브 로고처럼) */
    @JvmStatic
    fun logoTitle(c: android.content.Context): CharSequence {
        val d = androidx.core.content.ContextCompat.getDrawable(c, org.schabi.newpipe.R.drawable.bt_logo_pill)!!.mutate()
        val h = (c.resources.displayMetrics.density * 25).toInt()
        d.setBounds(0, 0, h * 34 / 25, h)
        val s = android.text.SpannableStringBuilder("  귤튜브")
        val align = if (android.os.Build.VERSION.SDK_INT >= 29) android.text.style.DynamicDrawableSpan.ALIGN_CENTER
            else android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM
        s.setSpan(android.text.style.ImageSpan(d, align), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 2, s.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(android.text.style.RelativeSizeSpan(1.08f), 2, s.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    /** 두 색 사이 (t = 0 → a, 1 → b) */
    fun blend(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        fun ch(sh: Int) = (((a shr sh) and 0xFF) * (1 - u) + ((b shr sh) and 0xFF) * u).toInt().coerceIn(0, 255)
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * 앨범 그림의 대표 색 (스포티파이 배경처럼): 작게 줄여 색 덩어리별로 세고, 칙칙한 회색·검정·하양보다 색이 있는 쪽을 고름.
     * 너무 밝거나 진하면 글자가 안 보이므로 어둡고 차분하게 맞춤.
     */
    fun albumColor(d: android.graphics.drawable.Drawable): Int {
        var bmp = (d as? android.graphics.drawable.BitmapDrawable)?.bitmap
        if (bmp != null && android.os.Build.VERSION.SDK_INT >= 26 && bmp.config == android.graphics.Bitmap.Config.HARDWARE) {
            bmp = bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        }
        val small = if (bmp != null) android.graphics.Bitmap.createScaledBitmap(bmp, 32, 32, true) else {
            android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                val cv = android.graphics.Canvas(b)
                d.setBounds(0, 0, 32, 32); d.draw(cv)
            }
        }
        // 색상(hue) 24칸 × 채도 가중 투표
        val votes = FloatArray(24)
        val sumH = FloatArray(24); val sumS = FloatArray(24); val sumV = FloatArray(24)
        val hsv = FloatArray(3)
        var grayV = 0f; var grayN = 0
        for (y in 0 until 32) for (x in 0 until 32) {
            val px = small.getPixel(x, y)
            if (Color.alpha(px) < 128) continue
            Color.colorToHSV(px, hsv)
            if (hsv[1] < 0.18f || hsv[2] < 0.12f) { grayV += hsv[2]; grayN++; continue }
            val k = ((hsv[0] / 15f).toInt()).coerceIn(0, 23)
            // 가운데 쪽 + 채도 높은 칸에 가중 (테두리 글자·배경보다 그림 주인공 색)
            val center = 1f - (kotlin.math.abs(x - 15.5f) + kotlin.math.abs(y - 15.5f)) / 62f
            val w = hsv[1] * (0.4f + hsv[2]) * (0.6f + center)
            votes[k] += w; sumH[k] += hsv[0] * w; sumS[k] += hsv[1] * w; sumV[k] += hsv[2] * w
        }
        val best = votes.indices.maxByOrNull { i -> votes[i] + (votes[(i + 23) % 24] + votes[(i + 1) % 24]) * 0.5f } ?: -1
        val colored = best >= 0 && votes[best] > 6f
        val out = if (colored) {
            val w = votes[best]
            floatArrayOf(sumH[best] / w, (sumS[best] / w).coerceIn(0.32f, 0.62f), (sumV[best] / w).coerceIn(0.30f, 0.46f))
        } else {
            // 흑백 그림: 살짝 밝은 회색 (완전 검정이면 그라데이션이 안 보임)
            floatArrayOf(220f, 0.08f, if (grayN > 0) (grayV / grayN).coerceIn(0.20f, 0.34f) else 0.25f)
        }
        return Color.HSVToColor(out)
    }

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun textColor(c: Context) = ThemeHelper.resolveColorFromAttr(c, android.R.attr.textColorPrimary)

    fun text(c: Context, s: CharSequence, sp: Float, bold: Boolean = false, alpha: Float = 1f, lines: Int = 0) = TextView(c).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        this.alpha = alpha
        if (lines > 0) {
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    fun icon(c: Context, @DrawableRes res: Int, sizeDp: Int, tint: Int = textColor(c)) = ImageView(c).apply {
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
        pressEffect(v)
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

    /**
     * 아이폰처럼 누르는 동안 살짝 작아졌다가 부드럽게 돌아오는 반응 (카드·타일·단추).
     * 화면 폭을 거의 다 쓰는 줄은 물결 표시만 (줄 전체가 움찔하면 어색함).
     * 눌림 상태만 보고 움직이므로 다른 터치 처리(끌기·밀기)와 부딪히지 않는다.
     */
    fun pressEffect(v: View) {
        v.post {
            val parentW = (v.parent as? View)?.width ?: 0
            if (v.width <= 0 || (parentW > 0 && v.width > parentW * 0.8f)) return@post
            val down = android.animation.AnimatorSet().apply {
                playTogether(
                    android.animation.ObjectAnimator.ofFloat(v, View.SCALE_X, 0.96f),
                    android.animation.ObjectAnimator.ofFloat(v, View.SCALE_Y, 0.96f)
                )
                duration = 90
                interpolator = android.view.animation.DecelerateInterpolator()
            }
            val up = android.animation.AnimatorSet().apply {
                playTogether(
                    android.animation.ObjectAnimator.ofFloat(v, View.SCALE_X, 1f),
                    android.animation.ObjectAnimator.ofFloat(v, View.SCALE_Y, 1f)
                )
                duration = 220
                interpolator = android.view.animation.OvershootInterpolator(1.6f)
            }
            v.stateListAnimator = android.animation.StateListAnimator().apply {
                addState(intArrayOf(android.R.attr.state_pressed), down)
                addState(intArrayOf(), up)
            }
        }
    }

    /**
     * 불러오는 동안 보여 줄 회색 카드 틀 (글자 대신 모양으로 '곧 나온다'를 알림, 은은하게 깜빡임).
     * columns = 한 줄 카드 수.
     */
    fun skeleton(c: Context, columns: Int, rows: Int = 4): View {
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c, 8), dp(c, 8), dp(c, 8), 0) }
        val shade = 0x22808080
        repeat(rows) {
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
            repeat(columns) {
                val card = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c, 6), dp(c, 6), dp(c, 6), dp(c, 14)) }
                card.addView(object : View(c) {
                    override fun onMeasure(w: Int, h: Int) {
                        val width = MeasureSpec.getSize(w)
                        setMeasuredDimension(width, width * 9 / 16)
                    }
                }.apply { background = rounded(shade, dp(c, 12).toFloat()) })
                card.addView(View(c).apply { background = rounded(shade, dp(c, 6).toFloat()) },
                    LinearLayout.LayoutParams(MATCH_PARENT, dp(c, 14)).apply { topMargin = dp(c, 10); marginEnd = dp(c, 30) })
                card.addView(View(c).apply { background = rounded(shade, dp(c, 6).toFloat()) },
                    LinearLayout.LayoutParams(MATCH_PARENT, dp(c, 12)).apply { topMargin = dp(c, 8); marginEnd = dp(c, 90) })
                row.addView(card, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            col.addView(row)
        }
        android.animation.ObjectAnimator.ofFloat(col, View.ALPHA, 1f, 0.45f).apply {
            duration = 800; repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            col.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { start() }
                override fun onViewDetachedFromWindow(v: View) { cancel() }
            })
        }
        return col
    }

    private var undoView: View? = null

    /**
     * 화면 아래에 잠깐 뜨는 '되돌리기' 막대 (아이폰·유튜브처럼 실수로 누른 걸 바로 되돌림). 4초 뒤 저절로 사라짐.
     */
    fun undoBar(a: android.app.Activity, text: String, onUndo: () -> Unit) {
        val content = a.findViewById<android.view.ViewGroup>(android.R.id.content) ?: return
        undoView?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        val c: Context = a
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xF0323232.toInt(), dp(c, 14).toFloat())
            setPadding(dp(c, 18), dp(c, 6), dp(c, 6), dp(c, 6))
            elevation = dp(c, 12).toFloat()
        }
        bar.addView(text(c, text, 15f).apply { setTextColor(Color.WHITE) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val hide = Runnable {
            bar.animate().alpha(0f).translationY(dp(c, 20).toFloat()).setDuration(180)
                .withEndAction { (bar.parent as? android.view.ViewGroup)?.removeView(bar) }.start()
        }
        bar.addView(text(c, "되돌리기", 15f, bold = true).apply {
            setTextColor(ACCENT); setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
            setOnClickListener { bar.removeCallbacks(hide); onUndo(); haptic(this); hide.run() }
        })
        val w = minOf(a.resources.displayMetrics.widthPixels - dp(c, 24), dp(c, 520))
        content.addView(bar, FrameLayout.LayoutParams(w, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(c, 140)
        })
        bar.alpha = 0f; bar.translationY = dp(c, 20).toFloat()
        bar.animate().alpha(1f).translationY(0f).setDuration(200).start()
        bar.postDelayed(hide, 6000)
        undoView = bar
    }

    /** 짧은 진동 (아이폰처럼 꼭 필요한 순간에만: 넘김·좋아요·위치 이동). strong = 확정 느낌 */
    fun haptic(v: View, strong: Boolean = false) {
        val k = if (strong) {
            if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM
            else android.view.HapticFeedbackConstants.VIRTUAL_KEY
        } else android.view.HapticFeedbackConstants.CLOCK_TICK
        v.performHapticFeedback(k)
    }

    /**
     * 화면 안에서 보이는 첫 세로 목록을 맨 위로 부드럽게 올림. 멀리 내려가 있으면 가까이 순간 이동한 뒤 부드럽게.
     * 올릴 게 있었으면 true.
     */
    fun scrollToTop(root: View): Boolean {
        fun find(v: View): View? {
            if (!v.isShown) return null
            if ((v is androidx.recyclerview.widget.RecyclerView || v is android.widget.ScrollView ||
                    v is androidx.core.widget.NestedScrollView) && v.canScrollVertically(-1)) return v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        val target = find(root) ?: return false
        when (target) {
            is androidx.recyclerview.widget.RecyclerView -> {
                val lm = target.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
                if (lm != null && lm.findFirstVisibleItemPosition() > 12) lm.scrollToPosition(8)
                target.smoothScrollToPosition(0)
            }
            is android.widget.ScrollView -> target.smoothScrollTo(0, 0)
            is androidx.core.widget.NestedScrollView -> target.smoothScrollTo(0, 0)
        }
        // 접혀 있던 위쪽 막대(칩 줄 등)도 다시 보이게
        (root as? android.view.ViewGroup)?.let { g ->
            fun expand(v: View) {
                if (v is com.google.android.material.appbar.AppBarLayout) v.setExpanded(true, true)
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) expand(v.getChildAt(i))
            }
            expand(g)
        }
        return true
    }

    /** 굵은 섹션 제목. */
    fun section(c: Context, title: String) = text(c, title, 19f, bold = true).apply {
        setPadding(dp(c, 18), dp(c, 22), dp(c, 18), dp(c, 8))
    }

    /** 굵은 섹션 제목 ........ 더보기 (오른쪽 주황 글자, 누르면 [onMore]) */
    fun sectionWithMore(c: Context, title: String, onMore: () -> Unit): LinearLayout {
        val head = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(section(c, title), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val more = text(c, "더보기", 15f, bold = true).apply {
            setTextColor(ACCENT)
            setPadding(dp(c, 14), dp(c, 22), dp(c, 18), dp(c, 8))
        }
        clickable(more, onMore)
        head.addView(more)
        return head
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
            count = text(c, "", 12f, bold = true).apply {
                setTextColor(Color.WHITE)
                setPadding(dp(c, 3), 0, 0, 0)
            }
            band.addView(count)
            box.addView(
                band,
                FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply {
                    setMargins(0, 0, dp(c, 6), dp(c, 6))
                }
            )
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
        if (ic != null) {
            b.addView(
                icon(c, ic, 26).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(c, 8)
                }
            )
        }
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
        bar.addView(
            text(c, title, 21f, bold = true, lines = 1),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(c, 8) }
        )
        return bar
    }

    /** 위쪽 줄 + 내용을 세로로 붙인 화면. */
    fun withTopBar(a: android.app.Activity, title: String, content: View): LinearLayout = LinearLayout(a).apply {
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
        return MaxWidthFrame(c, dp(c, maxDp)).apply {
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, if (wrapHeight) WRAP_CONTENT else MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
        }
    }

    /**
     * 내용 폭 = min(최대 폭, 실제로 받은 폭). 예전엔 화면 폭 기준으로 고정해서, 태블릿에서
     * 오른쪽 '재생 중' 칸이 열려 자리가 좁아지면 왼쪽 목록 앞부분이 잘렸다.
     */
    private class MaxWidthFrame(c: Context, private val maxPx: Int) : FrameLayout(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val avail = MeasureSpec.getSize(widthMeasureSpec)
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) maxPx else minOf(avail, maxPx)
            for (i in 0 until childCount) {
                // 넓어졌다 좁아졌다 해도 늘 맞게 (패널이 닫히면 다시 넓게)
                getChildAt(i).layoutParams.width = w
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /**
     * 안내 카드 (업데이트 창과 같은 모양): 흰 카드 + 굵은 제목 + 번호 붙은 단계 + 귤색 버튼 + 취소.
     */
    fun guideDialog(a: android.app.Activity, title: String, steps: List<String>, ok: String, onOk: () -> Unit) {
        val c: Context = a
        val primary = textColor(c)
        val secondary = ThemeHelper.resolveColorFromAttr(c, android.R.attr.textColorSecondary)
        val surface = ThemeHelper.resolveColorFromAttr(c, android.R.attr.colorBackground)
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 24), dp(c, 28), dp(c, 24), dp(c, 16))
            background = rounded(surface, dp(c, 28).toFloat())
        }
        card.addView(
            text(c, title, 21f, bold = true).apply {
                setTextColor(primary)
                gravity = Gravity.CENTER
            }
        )
        steps.forEachIndexed { i, s ->
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(c, 14), 0, 0)
            }
            row.addView(
                text(c, "${i + 1}", 15f, bold = true).apply {
                    setTextColor(Color.BLACK)
                    gravity = Gravity.CENTER
                    background = rounded(ACCENT, dp(c, 13).toFloat())
                },
                LinearLayout.LayoutParams(dp(c, 26), dp(c, 26))
            )
            row.addView(
                text(c, s, 15f).apply { setTextColor(primary) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(c, 12) }
            )
            card.addView(row)
        }
        val dialog = android.app.Dialog(a)
        card.addView(
            text(c, ok, 18f, bold = true).apply {
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                minHeight = dp(c, 56)
                background = rounded(ACCENT, dp(c, 16).toFloat())
                setOnClickListener {
                    dialog.dismiss()
                    onOk()
                }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(c, 24) }
        )
        card.addView(
            text(c, "취소", 16f).apply {
                setTextColor(secondary)
                gravity = Gravity.CENTER
                minHeight = dp(c, 44)
                setOnClickListener { dialog.dismiss() }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(c, 4) }
        )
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
