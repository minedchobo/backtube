package org.schabi.newpipe.backtube

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.preference.PreferenceManager
import com.google.android.exoplayer2.Player.REPEAT_MODE_OFF
import com.google.android.exoplayer2.Player.REPEAT_MODE_ONE
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.PlayerBinding
import org.schabi.newpipe.player.Player

/**
 * 귤튜브: 영상 플레이어 오른쪽 위 ⚙ — 유튜브 앱의 '설정'처럼 한곳에 모음.
 *  화질 · 재생 속도 · 자막 (원래 위쪽 글자 단추로 열던 것)
 *  반복 재생 (이 영상을 끝나면 다시) · 이어보기 (예전에 본 곳부터 시작 — 끌 수 있음) · 수면 타이머
 */
object BtPlayerSettings {

    /** 이어보기: 영상을 다시 열면 예전에 보던 곳부터 (NewPipe 의 '재생 위치 기억' 설정) */
    fun resumeOn(a: Activity): Boolean =
        PreferenceManager.getDefaultSharedPreferences(a).getBoolean(a.getString(R.string.enable_playback_resume_key), true)

    private fun setResume(a: Activity, on: Boolean) {
        val p = PreferenceManager.getDefaultSharedPreferences(a)
        val e = p.edit().putBoolean(a.getString(R.string.enable_playback_resume_key), on)
        // 이어보기는 시청 기록이 켜져 있어야 동작함 → 켤 때는 같이 켬
        if (on) e.putBoolean(a.getString(R.string.enable_watch_history_key), true)
        e.apply()
    }

    @JvmStatic
    fun show(a: Activity, player: Player, b: PlayerBinding) {
        BtSheet.show(a, null) { body, d ->
            val dp = { v: Int -> BtUi.dp(a, v) }
            // 화질
            val q = b.qualityTextView.text?.toString().orEmpty()
            if (b.qualityTextView.visibility == View.VISIBLE && q.isNotBlank()) {
                body.addView(BtSheet.row(a, R.drawable.ic_bt_tune, "화질", q) {
                    d.dismiss(); b.qualityTextView.post { b.qualityTextView.performClick() }
                })
            }
            // 재생 속도
            val sp = player.playbackSpeed
            body.addView(BtSheet.row(a, R.drawable.ic_bt_speed, "재생 속도",
                if (sp == 1f) "보통" else b.playbackSpeed.text?.toString().orEmpty().ifBlank { "${sp}x" }) {
                d.dismiss(); b.playbackSpeed.post { b.playbackSpeed.performClick() }
            })
            // 자막 (자막이 있는 영상만)
            if (b.captionTextView.visibility == View.VISIBLE) {
                body.addView(BtSheet.row(a, R.drawable.ic_subtitles, "자막", b.captionTextView.text?.toString()) {
                    d.dismiss(); b.captionTextView.post { b.captionTextView.performClick() }
                })
            }
            // 수면 타이머
            body.addView(BtSheet.row(a, R.drawable.ic_bt_timer, "수면 타이머",
                if (BtAudio.sleepActive()) "남은 시간 ${BtAudio.sleepLabel()}" else "꺼짐") {
                d.dismiss(); BtAudio.showSleepSheet(a)
            })
            body.addView(View(a).apply { setBackgroundColor(0x22808080) },
                LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    topMargin = dp(4); bottomMargin = dp(4)
                })
            // 다음 영상 자동 재생 (유튜브 '자동재생'): 끄면 이 영상이 끝나면 멈춤 (직접 넣은 대기열은 그대로)
            body.addView(toggle(a, R.drawable.ic_bt_queue_next, "다음 영상 자동 재생", "영상이 끝나면 관련 영상을 이어서 재생",
                org.schabi.newpipe.player.helper.PlayerHelper.isAutoQueueEnabled(a)) { on ->
                PreferenceManager.getDefaultSharedPreferences(a).edit()
                    .putBoolean(a.getString(R.string.auto_queue_key), on).apply()
                if (on) runCatching { player.autoQueueNextStreamIfNeeded() }
                else runCatching { player.btRemoveAutoQueued() } // 이미 붙은 자동 영상은 바로 빼기
                Toast.makeText(a, if (on) "영상이 끝나면 다음 영상을 이어서 재생해요" else "영상이 끝나면 멈춰요",
                    Toast.LENGTH_SHORT).show()
            })
            // 반복 재생: 이 영상을 끝나면 처음부터 다시
            body.addView(toggle(a, R.drawable.ic_bt_repeat_one, "반복 재생", "이 영상이 끝나면 처음부터 다시",
                player.repeatMode == REPEAT_MODE_ONE) { on ->
                runCatching { player.exoPlayer?.repeatMode = if (on) REPEAT_MODE_ONE else REPEAT_MODE_OFF }
                Toast.makeText(a, if (on) "이 영상을 반복 재생해요" else "반복 재생을 껐어요", Toast.LENGTH_SHORT).show()
            })
            // 이어보기: 예전에 보던 곳부터
            body.addView(toggle(a, R.drawable.ic_history, "이어보기", "영상을 다시 열면 보던 곳부터 재생",
                resumeOn(a)) { on ->
                setResume(a, on)
                Toast.makeText(a, if (on) "다음부터 보던 곳에서 이어서 재생해요" else "이제 영상을 늘 처음부터 재생해요",
                    Toast.LENGTH_SHORT).show()
            })
        }
    }

    /** 오른쪽에 켜고 끄는 스위치가 있는 줄 (줄 아무 데나 눌러도 바뀜, 창은 그대로) */
    private fun toggle(a: Activity, icon: Int, label: String, sub: String, initial: Boolean,
                       onChange: (Boolean) -> Unit): LinearLayout {
        val dp = { v: Int -> BtUi.dp(a, v) }
        val r = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(11), dp(16), dp(11))
        }
        r.addView(BtUi.icon(a, icon, 26), LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(20) })
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(BtUi.text(a, label, 17f))
        col.addView(BtUi.text(a, sub, 13f).apply { setTextColor(BtSheet.sub(a)) })
        r.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val sw = SwitchCompat(a).apply {
            isChecked = initial
            isClickable = false
            isFocusable = false
        }
        r.addView(sw, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        BtUi.clickable(r) {
            sw.isChecked = !sw.isChecked
            onChange(sw.isChecked)
        }
        return r
    }
}
