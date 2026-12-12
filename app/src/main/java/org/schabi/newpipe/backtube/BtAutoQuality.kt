package org.schabi.newpipe.backtube

import android.content.Context
import android.widget.Toast
import com.google.android.exoplayer2.upstream.DefaultBandwidthMeter
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.player.Player

/**
 * 귤튜브: 인터넷 속도에 맞춘 자동 화질 (유튜브처럼).
 * 와이파이에선 '가장 좋은 화질'을 골라서, 8Mbps 같은 느린 와이파이에 태블릿(1440p·4K)이면 계속 멈칫했음.
 *  1) 처음 고를 때: 지금까지 잰 속도로 끊김 없이 받을 수 있는 화질까지만 (속도는 영상끼리 이어서 잼)
 *  2) 보는 중에 1분 안에 두 번 멈추면 한 단계 낮춰 다시 (보던 자리 그대로)
 *  3) 10분 지나면 낮춘 것을 풀고 다시 속도대로
 * 사용자가 화질을 직접 고른 영상은 건드리지 않음.
 */
object BtAutoQuality {
    @JvmStatic
    fun meter(c: Context): DefaultBandwidthMeter = DefaultBandwidthMeter.getSingletonInstance(c.applicationContext)

    /** 멈춰서 낮춘 최대 높이 (0 = 없음) */
    @Volatile private var capHeight = 0
    private var capAt = 0L
    private val stalls = ArrayList<Long>()
    private var playingAt = 0L
    private var playingPos = 0L
    private var lastDownAt = 0L
    private var playingUrl: String? = null

    private fun height(v: VideoStream): Int = v.height.takeIf { it > 0 }
        ?: Regex("""(\d{3,4})p""").find(v.getResolution())?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** 화질별 대략 필요한 속도 (bps) — 스트림이 알려 주는 값이 없을 때 */
    private fun need(v: VideoStream): Long {
        if (v.bitrate > 0) return v.bitrate.toLong()
        val h = height(v)
        val fps60 = v.fps > 30
        val base = when {
            h >= 2160 -> 20_000_000L
            h >= 1440 -> 10_000_000L
            h >= 1080 -> 5_000_000L
            h >= 720 -> 2_500_000L
            h >= 480 -> 1_200_000L
            else -> 700_000L
        }
        return if (fps60) base * 3 / 2 else base
    }

    /**
     * 원래 고른 화질([chosen]) 이 지금 속도로 벅차면 감당되는 화질로 낮춘 번호.
     * 목록은 화질마다 하나씩.
     */
    @JvmStatic
    fun pick(c: Context, sorted: List<VideoStream>, chosen: Int): Int {
        if (chosen !in sorted.indices) return chosen
        if (capHeight > 0 && System.currentTimeMillis() - capAt > 10 * 60_000) capHeight = 0
        val bw = runCatching { meter(c).bitrateEstimate }.getOrDefault(0L)
        // 받는 속도의 65% 안쪽만 (소리·흔들림 여유)
        val budget = if (bw > 0) bw * 65 / 100 else Long.MAX_VALUE
        val cur = sorted[chosen]
        val fits = { v: VideoStream -> need(v) <= budget && (capHeight == 0 || height(v) <= capHeight) }
        if (fits(cur)) return chosen
        val h0 = height(cur)
        val best = sorted.indices.filter { height(sorted[it]) <= h0 && fits(sorted[it]) }
            .maxByOrNull { height(sorted[it]) }
            ?: sorted.indices.minByOrNull { height(sorted[it]) } // 다 벅차면 가장 낮은 것
            ?: return chosen
        android.util.Log.i("BtAutoQuality", "bw=${bw / 1000}kbps cap=$capHeight ${cur.getResolution()} -> ${sorted[best].getResolution()}")
        return best
    }

    /** Player.changeState 에서: 보는 중 멈춤(버퍼링)을 세어 너무 잦으면 한 단계 낮춤 */
    @JvmStatic
    fun onState(p: Player, prev: Int, state: Int) {
        val now = System.currentTimeMillis()
        val exo = p.exoPlayer ?: return
        when (state) {
            Player.STATE_PLAYING -> { playingAt = now; playingPos = exo.currentPosition; playingUrl = p.playQueue?.item?.url }
            Player.STATE_BUFFERING -> {
                if (prev != Player.STATE_PLAYING || playingAt == 0L) return
                // 다음 곡으로 넘기면서 받는 건 끊김이 아님 (노래를 넘길 때마다 '인터넷이 느려서' 가 떴음)
                if (p.playQueue?.item?.url != playingUrl) return
                // 음악 목록(노래 듣기)은 화질과 상관없음
                if (p.playQueue is org.schabi.newpipe.player.playqueue.MusicPlayQueue) return
                // 넘겨 보기(탐색) 때문에 멈춘 건 빼기: 재생 위치가 흘러간 시간만큼만 움직였을 때만 '끊김'
                val pos = exo.currentPosition
                val expect = playingPos + (now - playingAt) * exo.playbackParameters.speed
                if (pos < playingPos - 1000 || pos > expect + 2500) return
                if (now - playingAt < 1500 && stalls.isEmpty()) return
                stalls.add(now)
                stalls.removeAll { now - it > 60_000 }
                if (stalls.size >= 2 && now - lastDownAt > 20_000) {
                    stalls.clear()
                    stepDown(p)
                }
            }
        }
    }

    private fun stepDown(p: Player) {
        if (p.isAudioOnly || !p.videoPlayerSelected()) return
        // 직접 고른 화질은 그대로
        if (p.playbackQuality != null) return
        val info = p.currentStreamInfo.orElse(null) ?: return
        val cur = p.selectedVideoStream.orElse(null) ?: return
        // 잰 속도가 지금 화질에 넉넉하면(720Mbps 와이파이 등) 인터넷 탓이 아님 → 안 낮춤
        val bw = runCatching { meter(p.context).bitrateEstimate }.getOrDefault(0L)
        if (bw > need(cur) * 3) { android.util.Log.i("BtAutoQuality", "stall but bw=${bw / 1000}kbps is plenty — keep"); return }
        val h = height(cur)
        val lower = (info.videoStreams + info.videoOnlyStreams).map { height(it) }.filter { it in 1 until h }.maxOrNull() ?: return
        capHeight = lower
        capAt = System.currentTimeMillis()
        lastDownAt = capAt
        android.util.Log.i("BtAutoQuality", "stalls -> cap ${lower}p")
        runCatching {
            Toast.makeText(p.context, "인터넷이 느려서 화질을 ${lower}p로 낮췄어요", Toast.LENGTH_SHORT).show()
        }
        p.setPlaybackQuality(null)
    }
}
