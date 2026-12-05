package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.playqueue.MusicPlayQueue

/**
 * 귤튜브 소리 다듬기.
 *  1) 노래 넘어갈 때 페이드 — 끝 2.5초는 서서히 작아지고, 새 곡 첫 1.5초는 서서히 커짐 (음악 재생목록일 때)
 *  2) 수면 타이머 — 정한 시간이 되기 30초 전부터 아주 조금씩 작아지다가 사아악 멈춤.
 *     '트랙의 끝' 은 지금 곡의 마지막 20초 동안 작아지다 멈춤.
 * 플레이어 소리 크기(exoPlayer.volume)만 바꾸고, 휴대폰 볼륨은 건드리지 않음.
 */
object BtAudio {
    private const val FADE_IN_MS = 1500f
    private const val FADE_OUT_MS = 2500f
    private const val SLEEP_FADE_MS = 30_000f
    private const val TRACK_END_FADE_MS = 20_000f

    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var applied = false
    private var app: Context? = null

    /** 수면 타이머: 멈출 시각 (0 = 꺼짐) */
    var sleepAt = 0L; private set
    /** 수면 타이머: 지금 곡 끝에서 멈춤 */
    var sleepEndOfTrack = false; private set
    private var sleepIndex = -1

    @JvmStatic
    fun ensure(c: Context) {
        app = c.applicationContext
        if (started) return
        started = true
        loop()
    }

    fun crossfadeOn(c: Context) = PreferenceManager.getDefaultSharedPreferences(c).getBoolean("bt_crossfade", true)
    fun setCrossfade(c: Context, on: Boolean) = PreferenceManager.getDefaultSharedPreferences(c).edit().putBoolean("bt_crossfade", on).apply()

    private fun loop() {
        val playing = runCatching { tick() }.getOrDefault(false)
        main.postDelayed({ loop() }, if (playing) 80L else 600L)
    }

    /** 부드러운 곡선 (0~1) */
    private fun ease(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

    /** 재생 중이면 true */
    private fun tick(): Boolean {
        val p = PlayerHolder.getInstance().playerOrNull ?: return false
        val exo = p.exoPlayer ?: return false
        if (p.isMuted) return false
        val q = p.playQueue
        val dur = exo.duration.takeIf { it > 0 } ?: 0L
        val pos = exo.currentPosition
        var g = 1f
        val c = app
        // 노래는 배속 없이 (영상에서 쓰던 배속·꾹 2배속이 음악에 남지 않게)
        if (q is MusicPlayQueue && (p.playbackSpeed != 1f)) runCatching { p.setPlaybackSpeed(1f) }
        if (c != null && q is MusicPlayQueue && dur > 8000 && crossfadeOn(c)) {
            val rep = p.repeatMode
            val hasNext = q.index < q.size() - 1 || rep == com.google.android.exoplayer2.Player.REPEAT_MODE_ALL
            val fin = ease(pos / FADE_IN_MS)
            val fout = if (hasNext && rep != com.google.android.exoplayer2.Player.REPEAT_MODE_ONE) ease((dur - pos) / FADE_OUT_MS) else 1f
            g = minOf(fin, fout)
        }
        // 수면 타이머
        if (sleepAt > 0) {
            val left = sleepAt - System.currentTimeMillis()
            if (left <= 0) { finishSleep(); return false }
            if (left < SLEEP_FADE_MS) g *= ease(left / SLEEP_FADE_MS)
        }
        if (sleepEndOfTrack) {
            if (q == null || q.index != sleepIndex) { finishSleep(); return false }
            if (dur > 0) {
                val left = dur - pos
                if (left < 350) { finishSleep(); return false }
                if (left < TRACK_END_FADE_MS) g *= ease(left / TRACK_END_FADE_MS)
            }
        }
        if (g < 0.999f || applied) {
            exo.volume = g
            applied = g < 0.999f
        }
        return p.isPlaying
    }

    private fun finishSleep() {
        val p = PlayerHolder.getInstance().playerOrNull
        runCatching { p?.pause() }
        sleepAt = 0L; sleepEndOfTrack = false; sleepIndex = -1
        // 멈춘 뒤 다음에 틀 땐 원래 크기로
        main.postDelayed({ runCatching { PlayerHolder.getInstance().playerOrNull?.exoPlayer?.volume = 1f }; applied = false }, 300)
        app?.let { Toast.makeText(it, "수면 타이머: 재생을 멈췄어요. 잘 자요 🌙", Toast.LENGTH_SHORT).show() }
    }

    fun cancelSleep() { sleepAt = 0L; sleepEndOfTrack = false; sleepIndex = -1 }

    fun sleepActive() = sleepAt > 0 || sleepEndOfTrack

    /** '타이머' 버튼에 보일 글자 */
    fun sleepLabel(): String = when {
        sleepEndOfTrack -> "곡 끝"
        sleepAt > 0 -> {
            val s = ((sleepAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
        else -> "타이머"
    }

    /** 수면 타이머 고르기 (스포티파이처럼) */
    @JvmStatic
    fun showSleepSheet(a: Activity, after: (() -> Unit)? = null) {
        ensure(a)
        BtSheet.show(a, "수면 타이머") { body, d ->
            if (sleepActive()) {
                body.addView(BtSheet.row(a, R.drawable.ic_close, "타이머 끄기", "남은 시간 ${sleepLabel()}") {
                    d.dismiss(); cancelSleep()
                    Toast.makeText(a, "수면 타이머를 껐어요", Toast.LENGTH_SHORT).show(); after?.invoke()
                })
            }
            listOf(5, 10, 15, 30, 45, 60).forEach { m ->
                body.addView(BtSheet.row(a, R.drawable.ic_bt_timer, if (m == 60) "1시간" else "${m}분", null) {
                    d.dismiss()
                    sleepEndOfTrack = false
                    sleepAt = System.currentTimeMillis() + m * 60_000L
                    Toast.makeText(a, "${if (m == 60) "1시간" else "${m}분"} 뒤에 서서히 꺼져요", Toast.LENGTH_SHORT).show()
                    after?.invoke()
                })
            }
            body.addView(BtSheet.row(a, R.drawable.ic_bt_timer, "트랙의 끝", "지금 곡이 끝날 때 서서히 꺼짐") {
                d.dismiss()
                val q = PlayerHolder.getInstance().playerOrNull?.playQueue
                if (q == null) { Toast.makeText(a, "재생 중인 곡이 없어요", Toast.LENGTH_SHORT).show(); return@row }
                sleepAt = 0L; sleepEndOfTrack = true; sleepIndex = q.index
                Toast.makeText(a, "이 곡이 끝나면 꺼져요", Toast.LENGTH_SHORT).show()
                after?.invoke()
            })
            body.addView(BtSheet.row(a, R.drawable.ic_shuffle, "곡 넘어갈 때 페이드", if (crossfadeOn(a)) "켜짐 — 누르면 끔" else "꺼짐 — 누르면 켬", checked = crossfadeOn(a)) {
                d.dismiss(); setCrossfade(a, !crossfadeOn(a))
                Toast.makeText(a, if (crossfadeOn(a)) "페이드를 켰어요" else "페이드를 껐어요", Toast.LENGTH_SHORT).show()
            })
        }
    }
}
