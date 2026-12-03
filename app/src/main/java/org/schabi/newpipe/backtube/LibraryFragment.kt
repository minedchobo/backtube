package org.schabi.newpipe.backtube

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.ytaccount.AccountActivity
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtListActivity

/** 백튜브 보관함: 기록·저장한 재생목록·다운로드·구독 채널·계정(좋아요·내 재생목록). */
class LibraryFragment : BaseFragment() {

    private lateinit var accountRow: TextView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val fm = { requireActivity().supportFragmentManager }
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(24))
        }

        accountRow = row(list, R.drawable.ic_person, "") { AccountActivity.open(requireActivity()) }
        header(list, "내 보관함")
        row(list, R.drawable.ic_history, "시청 기록") { NavigationHelper.openStatisticFragment(fm()) }
        row(list, R.drawable.ic_bookmark, "저장한 재생목록") { NavigationHelper.openBookmarksFragment(fm()) }
        row(list, R.drawable.ic_file_download, "다운로드") { NavigationHelper.openDownloads(requireActivity()) }
        row(list, R.drawable.ic_tv, "구독 채널") { NavigationHelper.openSubscriptionFragment(fm()) }
        header(list, "유튜브 계정")
        row(list, R.drawable.ic_thumb_up, "좋아요 표시한 동영상") { needLogin { YtListActivity.openLiked(ctx) } }
        row(list, R.drawable.ic_playlist_play, "내 재생목록") { needLogin { YtListActivity.openPlaylists(ctx) } }
        header(list, "")
        row(list, R.drawable.ic_settings, "설정") { NavigationHelper.openSettings(ctx) }

        return ScrollView(ctx).apply { addView(list) }
    }

    override fun onResume() {
        super.onResume()
        val c = requireContext()
        accountRow.text = if (YtAccount.isLoggedIn(c)) {
            "${YtAccount.channelTitle(c)}  (계정 관리)"
        } else {
            "구글 계정으로 로그인"
        }
    }

    private fun needLogin(action: () -> Unit) {
        if (YtAccount.isLoggedIn(requireContext())) action() else AccountActivity.open(requireActivity())
    }

    private fun header(parent: LinearLayout, text: String) {
        parent.addView(TextView(requireContext()).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(18), dp(if (text.isEmpty()) 4 else 18), dp(18), dp(6))
        })
    }

    private fun row(parent: LinearLayout, @DrawableRes icon: Int, label: String, onClick: () -> Unit): TextView {
        val ctx = requireContext()
        val tv = TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(18), dp(6), dp(18), dp(6))
            isClickable = true
            background = ThemeHelper.resolveDrawable(ctx, android.R.attr.selectableItemBackground)
            setOnClickListener { onClick() }
            addView(ImageView(ctx).apply {
                setImageResource(icon)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    ThemeHelper.resolveColorFromAttr(ctx, android.R.attr.textColorPrimary)
                )
            }, LinearLayout.LayoutParams(dp(26), dp(26)))
            addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(22)
            })
        }
        parent.addView(row)
        return tv
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
