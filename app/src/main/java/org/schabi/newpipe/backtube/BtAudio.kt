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
 *  1) 곡 사이 쉬기 — 곡을 끝까지 다 들려준 뒤 잠깐(1.2초) 조용히 쉬었다가 다음 곡을 첫 소리부터 (음악 재생목록일 때).
 *     예전엔 끝 2.5초를 줄이고 새 곡 첫 0.7초를 키워서 곡 앞뒤가 씹혔음 — 이제 곡 소리는 건드리지 않음.
 *     직접 곡을 바꿀 때(다음·이전·목록에서 고르기)는 지금 곡만 0.25초 작아졌다가 넘어가고, 새 곡은 처음부터 제 소리로
 *  2) 수면 타이머 — 정한 시간이 되기 30초 전부터 아주 조금씩 작아지다가 사아악 멈춤.
 *     '트랙의 끝' 은 지금 곡의 마지막 20초 동안 작아지다 멈춤.
 *  3) 끊긴 뒤 이어서 재생 (설정, 기본 켜짐) — 전화(벨·통화·보이스톡)가 오면 멈추고, 끝나면 다시 재생.
 *     단 그사이 소리 나는 기기(이어폰·블루투스)가 바뀌었으면 멈춘 채로. 쇼츠 탭에서 다른 탭으로 와도 이어서.
 * 플레이어 소리 크기(exoPlayer.volume)만 바꾸고, 휴대폰 볼륨은 건드리지 않음.
 */
object BtAudio {
    private const val GAP_MS = 1200L
    private const val SLEEP_FADE_MS = 30_000f
    private const val TRACK_END_FADE_MS = 20_000f
    private const val SKIP_FADE_MS = 250L

    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var applied = false
    private var app: Context? = null
    /** 곡을 직접 바꾸기 전 작아지는 중 (그동안 tick 은 소리 크기를 건드리지 않음) */
    private var skipFading = false

    // ---- 멈춤·재생 페이드 ----
    private const val PAUSE_FADE_MS = 200L
    private const val PLAY_FADE_MS = 350f
    private var pausing: Runnable? = null
    private var playAt = 0L

    private fun musicFadeOk(p: org.schabi.newpipe.player.Player): Boolean {
        val c = app ?: return false
        return p.playQueue is MusicPlayQueue && !p.isMuted && crossfadeOn(c)
    }

    /** 멈춤: 음악이 나오는 중이면 짧게 작아진 뒤 [pauseNow]. 이 함수가 맡았으면 true */
    @JvmStatic
    fun fadePause(p: org.schabi.newpipe.player.Player, pauseNow: Runnable): Boolean {
        if (pausing != null) return true
        val exo = p.exoPlayer ?: return false
        if (!p.isPlaying || !musicFadeOk(p)) return false
        playAt = 0L
        val from = exo.volume
        val t0 = System.currentTimeMillis()
        val step = object : Runnable {
            override fun run() {
                if (pausing !== this) return
                val x = (System.currentTimeMillis() - t0) / PAUSE_FADE_MS.toFloat()
                if (x < 1f) {
                    runCatching { exo.volume = from * (1f - ease(x)) }
                    main.postDelayed(this, 16L)
                    return
                }
                pausing = null
                runCatching { exo.volume = 0f }
                applied = true
                runCatching { pauseNow.run() }
            }
        }
        pausing = step
        main.post(step)
        return true
    }

    /** 재생 직전: 멈추던 중이면 취소, 음악 중간에서 다시 틀면 조용히 시작해 서서히 커짐 (곡 첫머리는 제 소리로) */
    @JvmStatic
    fun onPlay(p: org.schabi.newpipe.player.Player) {
        val wasPausing = pausing != null
        pausing?.let { main.removeCallbacks(it) }
        pausing = null
        cancelGap()
        val exo = p.exoPlayer ?: return
        if (!musicFadeOk(p)) return
        // 이미 소리가 나는 중에 또 불린 경우 (영상을 대기열에 넣을 때 플레이어가 play() 를 한 번 더 부름) —
        // 소리를 0으로 내렸다 키우면 노래가 잠깐 끊긴 것처럼 들림 → 그대로 둠. 멈추던 중이었으면 그 자리에서 다시 커짐
        if (exo.isPlaying) {
            if (wasPausing) playAt = System.currentTimeMillis() - (PLAY_FADE_MS * exo.volume.coerceIn(0f, 1f)).toLong()
            return
        }
        if (exo.currentPosition < 1500) { runCatching { exo.volume = 1f }; applied = false; return }
        playAt = System.currentTimeMillis()
        runCatching { exo.volume = 0f }
        applied = true
    }

    /**
     * 음악 재생목록에서 곡을 직접 바꿀 때: 지금 소리를 짧게 줄인 다음 [action] (새 곡은 서서히 커짐).
     * 음악이 아니거나 멈춰 있거나 페이드를 꺼 두었으면 바로 [action].
     */
    @JvmStatic
    fun fadeThen(action: Runnable) {
        val p = PlayerHolder.getInstance().playerOrNull
        val exo = p?.exoPlayer
        val c = app
        if (p == null || exo == null || skipFading || c == null || p.playQueue !is MusicPlayQueue
            || !p.isPlaying || p.isMuted || !crossfadeOn(c)) {
            action.run()
            return
        }
        skipFading = true
        val from = exo.volume
        val t0 = System.currentTimeMillis()
        val step = object : Runnable {
            override fun run() {
                val x = (System.currentTimeMillis() - t0) / SKIP_FADE_MS.toFloat()
                if (x < 1f) {
                    runCatching { exo.volume = from * (1f - ease(x)) }
                    main.postDelayed(this, 16L)
                    return
                }
                skipFading = false
                runCatching { action.run() }
                // 새 곡은 첫 소리부터 제 크기로 (예전처럼 첫머리를 서서히 키우며 씹지 않게)
                runCatching { exo.volume = 1f }
                applied = false
            }
        }
        main.post(step)
    }

    // ---- 재생 단추 모양 ----
    /**
     * 재생하려는 중인지 — 받는 중이라 아직 소리가 안 나도 true.
     * (예전엔 '소리가 나는지'로 단추를 그려, 받는 동안 ▶ 가 보였고 그걸 누르면 오히려 멈춰서 먹통처럼 보였음)
     */
    @JvmStatic
    fun wantsPlay(p: org.schabi.newpipe.player.Player): Boolean =
        p.isPlaying || gapPending() || (p.exoPlayer?.playWhenReady == true && !p.isStopped &&
            p.exoPlayer?.playbackState != com.google.android.exoplayer2.Player.STATE_ENDED)

    private var loadingSince = 0L

    /** 틀려는데 아직 받는 중인 시간 (ms, 아니면 0) — 0.6초 넘으면 단추에 도는 표시 */
    @JvmStatic
    fun loadingMs(p: org.schabi.newpipe.player.Player?): Long {
        val exo = p?.exoPlayer
        val loading = p != null && exo != null && !p.isPlaying && BtOffline.rescueId != null ||
            p != null && exo != null && !p.isPlaying && !gapPending() && exo.playWhenReady &&
            (exo.playbackState == com.google.android.exoplayer2.Player.STATE_BUFFERING || exo.playbackState == com.google.android.exoplayer2.Player.STATE_IDLE)
        if (!loading) { loadingSince = 0L; return 0L }
        val now = System.currentTimeMillis()
        if (loadingSince == 0L) loadingSince = now
        return now - loadingSince
    }

    /** 오래 받는 중일 때 보일 말 (모바일 데이터면 '데이터 받는 중…') */
    @JvmStatic
    fun loadingText(c: Context): String {
        BtOffline.rescueText()?.let { return it }
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        return if (cm?.isActiveNetworkMetered == true) "데이터 받는 중…" else "불러오는 중…"
    }

    // ---- 곡 사이 쉬기 ----
    private var gapRun: Runnable? = null
    private var gapIndex = -1

    /** 곡 끝에서 쉬는 중 (화면은 '재생 중' 그대로) */
    @JvmStatic
    fun gapPending() = gapRun != null

    @JvmStatic
    fun cancelGap() {
        gapRun?.let { main.removeCallbacks(it) }
        gapRun = null
    }

    /**
     * 곡을 끝까지 듣고 멈춤(pauseAtEndOfMediaItems) → 잠깐 쉬었다가 다음 곡. 이 함수가 맡았으면 true
     * (그동안 플레이어 상태를 '멈춤'으로 바꾸지 않아 화면·알림이 깜빡이지 않음)
     */
    @JvmStatic
    fun onEndOfItem(p: org.schabi.newpipe.player.Player): Boolean {
        val exo = p.exoPlayer ?: return false
        // '다음 영상 자동 재생' 꺼짐: 자동으로 붙은 관련 영상은 빼고 이 영상에서 끝냄 (다시 보기 화면)
        if (stopBeforeAutoNext(p)) {
            val pq = p.playQueue ?: return false
            runCatching { pq.remove(pq.index + 1) }
            main.post { runCatching { exo.play() } }
            return true
        }
        val q = p.playQueue as? MusicPlayQueue ?: return false
        cancelGap()
        gapIndex = q.index
        val r = object : Runnable {
            override fun run() {
                if (gapRun !== this) return
                gapRun = null
                runCatching { exo.volume = 1f; applied = false; exo.play() }
            }
        }
        gapRun = r
        main.postDelayed(r, GAP_MS)
        return true
    }

    /**
     * 영상(음악 아님)에서 '다음 영상 자동 재생'을 껐고, 바로 다음 영상이 자동으로 붙인 관련 영상이면 true.
     * (내가 직접 대기열에 넣은 영상·재생목록은 그대로 이어서 — 유튜브 자동재생과 같음)
     */
    private fun stopBeforeAutoNext(p: org.schabi.newpipe.player.Player): Boolean {
        val c = app ?: return false
        val q = p.playQueue ?: return false
        if (q is MusicPlayQueue || p.repeatMode != com.google.android.exoplayer2.Player.REPEAT_MODE_OFF) return false
        if (org.schabi.newpipe.player.helper.PlayerHelper.isAutoQueueEnabled(c)) return false
        val auto = p.btAutoQueuedItem ?: return false
        val next = q.getItem(q.index + 1) ?: return false
        return next === auto
    }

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

    const val RESUME_KEY = "bt_resume_after_interrupt"
    @JvmStatic
    fun resumeAfterOn(c: Context) = PreferenceManager.getDefaultSharedPreferences(c).getBoolean(RESUME_KEY, true)

    // ---- 전화 ----
    private var lastPlayingAt = 0L
    private var callPaused = false
    private var callDevices: Set<String> = emptySet()
    private var callEndedAt = 0L

    /** 지금 연결된 '내 귀에 대는' 출력 기기들 (유선·블루투스·USB 이어폰). 스피커뿐이면 빈 모음 */
    private fun personalOutputs(c: Context): Set<String> = runCatching {
        val am = c.getSystemService(android.media.AudioManager::class.java)
        val types = setOf(
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
            26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */
        )
        am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in types }
            .map { "${it.type}|${it.productName}|${it.address}" }.toSet()
    }.getOrDefault(emptySet())

    private fun checkCall() {
        val c = app ?: return
        val am = c.getSystemService(android.media.AudioManager::class.java) ?: return
        val mode = am.mode
        val inCall = mode == android.media.AudioManager.MODE_RINGTONE || mode == android.media.AudioManager.MODE_IN_CALL ||
            mode == android.media.AudioManager.MODE_IN_COMMUNICATION || mode == 4 /* CALL_SCREENING */
        val p = PlayerHolder.getInstance().playerOrNull
        val now = System.currentTimeMillis()
        if (p != null && p.isPlaying) lastPlayingAt = now
        if (inCall) {
            callEndedAt = 0L
            if (!callPaused && p != null && !p.isStopped &&
                (p.isPlaying || p.exoPlayer?.playWhenReady == true || now - lastPlayingAt < 1500)) {
                callPaused = true
                callDevices = personalOutputs(c)
                runCatching { p.pause() }
            }
            return
        }
        if (!callPaused) return
        if (callEndedAt == 0L) { callEndedAt = now; return }
        // 통화가 끝나고 소리 길이 제자리로 돌아올 때까지 잠깐 기다림
        if (now - callEndedAt < 1500) return
        callPaused = false
        callEndedAt = 0L
        if (!resumeAfterOn(c) || p == null || p.isStopped || p.isPlaying) return
        if (personalOutputs(c) != callDevices) return  // 이어폰을 빼거나 블루투스가 끊겼으면 멈춘 채로
        runCatching { p.play() }
    }

    // ---- 쇼츠 ----
    private var resumeAfterShorts = false

    /** 쇼츠 탭이 재생을 시작하기 직전 (쇼츠가 소리를 가져가 듣던 게 멈춤) */
    @JvmStatic
    fun shortsTakingOver() {
        val p = PlayerHolder.getInstance().playerOrNull
        if (p != null && !p.isStopped && (p.isPlaying || p.exoPlayer?.playWhenReady == true)) {
            resumeAfterShorts = true
            // 직접 멈춤: 예전엔 쇼츠가 소리 차례(오디오 포커스)를 가져가면 저절로 멈추는 것에 기댔는데
            // 태블릿에선 그게 안 일어나 음악과 쇼츠 소리가 겹쳤음
            runCatching { p.pause() }
        }
    }

    /** 쇼츠 탭에서 다른 탭(음악·홈 등)으로 옴 → 듣던 것 이어서 */
    @JvmStatic
    fun shortsLeft(c: Context) {
        if (!resumeAfterShorts) return
        resumeAfterShorts = false
        if (!resumeAfterOn(c)) return
        main.postDelayed({
            val p = PlayerHolder.getInstance().playerOrNull ?: return@postDelayed
            if (!p.isStopped && !p.isPlaying) runCatching { p.play() }
        }, 250)
    }

    private fun loop() {
        runCatching { checkCall() }
        val playing = runCatching { tick() }.getOrDefault(false)
        main.postDelayed({ loop() }, if (playing) 80L else 600L)
    }

    /** 부드러운 곡선 (0~1) */
    private fun ease(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

    /** 재생 중이면 true */
    private fun tick(): Boolean {
        val p = PlayerHolder.getInstance().playerOrNull ?: return false
        val exo = p.exoPlayer ?: return false
        if (p.isMuted) {
            // 음소거여도 '다음 영상 자동 재생' 끄기는 지킴
            val stop = stopBeforeAutoNext(p)
            if (exo.pauseAtEndOfMediaItems != stop) runCatching { exo.pauseAtEndOfMediaItems = stop }
            return false
        }
        if (skipFading || pausing != null) return true
        val q = p.playQueue
        val dur = exo.duration.takeIf { it > 0 } ?: 0L
        val pos = exo.currentPosition
        var g = 1f
        val c = app
        // 노래는 배속 없이 (영상에서 쓰던 배속·꾹 2배속이 음악에 남지 않게)
        if (q is MusicPlayQueue && (p.playbackSpeed != 1f)) runCatching { p.setPlaybackSpeed(1f) }
        // 곡 사이 쉬기: 음악 목록에서 다음 곡이 있으면 곡 끝에서 멈추게 해 두고([onEndOfItem] 이 잠깐 뒤 다음 곡)
        val rep = p.repeatMode
        val gapOn = c != null && q is MusicPlayQueue && crossfadeOn(c) && !sleepEndOfTrack &&
            rep != com.google.android.exoplayer2.Player.REPEAT_MODE_ONE &&
            (q.index < q.size() - 1 || rep == com.google.android.exoplayer2.Player.REPEAT_MODE_ALL)
        val wantPause = gapOn || stopBeforeAutoNext(p)
        if (exo.pauseAtEndOfMediaItems != wantPause) runCatching { exo.pauseAtEndOfMediaItems = wantPause }
        // 다음 곡들 정보를 미리 받아 둠 (넘어가자마자 나오게)
        if (c != null && q is MusicPlayQueue) runCatching { BtMusicPrefetch.ahead(c, q) }
        // 음악 재생 기록 (10초 넘게 들은 곡) → 음악 탭 '최근 들은 음악'
        if (c != null && q is MusicPlayQueue && p.isPlaying) runCatching { BtMusicHistory.played(c, q.item, pos) }
        // 영상으로 보는 노래(뮤직비디오 등)도 '최근 들은 음악'에
        else if (c != null && q != null && p.isPlaying) runCatching { BtMusicHistory.playedVideo(c, p, pos) }
        // 홈 화면 위젯 진행 막대 (플레이어 화면이 없을 땐 플레이어의 진행 박자가 멈춰 있어서 여기서도 챙김, 1초에 한 번)
        if (c != null && p.isPlaying) runCatching { BtWidgets.onProgress(c) }
        // 오프라인용: 들은 곡·취침 영상을 와이파이에서 받아 둠
        if (c != null && q != null && p.isPlaying) runCatching { BtOffline.played(c, q, pos, q is MusicPlayQueue, sleepActive()) }
        // 쉬는 사이에 다른 곡으로 옮겼으면 바로 재생
        if (gapRun != null && (q == null || q.index != gapIndex)) { cancelGap(); runCatching { exo.play() } }
        // 다시 재생: 서서히 커짐
        if (playAt > 0) {
            val f = ease((System.currentTimeMillis() - playAt) / PLAY_FADE_MS)
            if (f >= 1f && p.isPlaying) playAt = 0 else g = minOf(g, if (p.isPlaying) f else 0f)
            if (System.currentTimeMillis() - playAt > 5000) playAt = 0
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
            body.addView(BtSheet.row(a, R.drawable.ic_shuffle, "곡 사이 잠깐 쉬기", if (crossfadeOn(a)) "켜짐 — 곡을 끝까지 듣고 1초 쉬어요" else "꺼짐 — 바로 다음 곡", checked = crossfadeOn(a)) {
                d.dismiss(); setCrossfade(a, !crossfadeOn(a))
                Toast.makeText(a, if (crossfadeOn(a)) "곡 사이에 잠깐 쉬어요" else "곡이 끝나면 바로 다음 곡이 나와요", Toast.LENGTH_SHORT).show()
            })
        }
    }
}
