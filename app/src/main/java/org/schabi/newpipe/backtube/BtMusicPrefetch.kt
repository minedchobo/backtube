package org.schabi.newpipe.backtube

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.util.ExtractorHelper

/**
 * 귤튜브 음악: 누르기 전에 곡 정보(재생 주소)를 미리 받아 두기.
 * 곡을 누르면 받는 데 1~2초 걸리던 게 대부분 없어짐 (소리 데이터는 받지 않음 — 곡 정보만, 몇백 KB).
 *  - 듣는 곡 다음 3곡
 *  - 목록에 보이는 곡들 (스크롤이 멈추면, '데이터 아끼기'를 켜고 모바일 데이터일 땐 빼고)
 *  - 손가락을 대는 순간 그 곡 (데이터여도 — 곧 누를 곡)
 */
object BtMusicPrefetch {
    private val main = Handler(Looper.getMainLooper())
    private val recent = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 400
    }

    /** 곡 하나 미리 받기. force = 데이터 요금 설정과 관계없이 (곧 누를 곡) */
    @JvmStatic
    fun video(c: Context, videoId: String?, force: Boolean = false) {
        if (videoId.isNullOrEmpty()) return
        if (!force && !BtPrefetch.allowed(c)) return
        val now = System.currentTimeMillis()
        synchronized(recent) {
            val at = recent[videoId]
            // 받아 둔 정보는 앱 캐시에 한동안 남음 → 20분 안엔 다시 부르지 않음
            if (at != null && now - at < 20 * 60_000L) return
            recent[videoId] = now
        }
        ExtractorHelper.prefetchStreamInfo(0, "https://www.youtube.com/watch?v=$videoId")
    }

    private var aheadKey = ""

    /** 듣는 곡 다음 몇 곡 (곡이 바뀔 때마다 부름) */
    @JvmStatic
    fun ahead(c: Context, queue: org.schabi.newpipe.player.playqueue.PlayQueue) {
        val k = "${System.identityHashCode(queue)}:${queue.index}"
        if (k == aheadKey) return
        aheadKey = k
        // 자동 믹스가 거의 끝나 가면 더 붙임
        if (queue is org.schabi.newpipe.player.playqueue.MusicPlayQueue) runCatching { BtMix.extendIfNeeded(c, queue) }
        for (i in queue.index + 1..queue.index + 3) {
            val it = queue.getItem(i) ?: break
            video(c, org.schabi.newpipe.ytaccount.YtApi.videoIdFromUrl(it.url), force = i == queue.index + 1)
        }
    }

    /** 목록(RecyclerView): 보이는 곡 미리 받기 + 손가락 대는 곡 바로 받기. idAt = 그 줄의 영상 id */
    fun watch(rv: RecyclerView, idAt: (Int) -> String?) {
        val c = rv.context.applicationContext
        val visible = Runnable {
            val lm = rv.layoutManager as? LinearLayoutManager ?: return@Runnable
            val a = lm.findFirstVisibleItemPosition()
            val b = lm.findLastVisibleItemPosition()
            if (a < 0 || b < a) return@Runnable
            for (i in a..minOf(b, a + maxRows(c) - 1)) runCatching { video(c, idAt(i)) }
        }
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                rv.removeCallbacks(visible)
                if (newState == RecyclerView.SCROLL_STATE_IDLE) rv.postDelayed(visible, 400)
            }
        })
        rv.postDelayed(visible, 1200)
        rv.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    val child = rv.findChildViewUnder(e.x, e.y)
                    val pos = child?.let { rv.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
                    if (pos != RecyclerView.NO_POSITION) runCatching { video(c, idAt(pos), force = true) }
                }
                return false
            }
        })
    }

    /** 스크롤 화면의 곡 줄들: 보이는 곡 미리 받기 */
    fun visibleRows(c: Context, rows: List<Pair<View, String>>, max: Int = 10) {
        val max = minOf(max, maxRows(c))
        val r = Rect()
        var n = 0
        for ((v, id) in rows) {
            if (n >= max) break
            if (v.isAttachedToWindow && v.getGlobalVisibleRect(r) && r.height() > v.height / 3) { video(c, id); n++ }
        }
    }

    /** 스크롤 화면에서 손가락 대는 곳의 곡 */
    fun touchRows(c: Context, rows: List<Pair<View, String>>, rawX: Float, rawY: Float) {
        val r = Rect()
        for ((v, id) in rows) {
            if (v.isAttachedToWindow && v.getGlobalVisibleRect(r) && r.contains(rawX.toInt(), rawY.toInt())) {
                video(c, id, force = true); return
            }
        }
    }

    /** 모바일 데이터에선 보이는 곡 중 위쪽 3곡만 (곡 정보 하나가 수백 KB) */
    private fun maxRows(c: Context) = if (runCatching {
            (c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered
        }.getOrDefault(true)) 3 else 10

    fun later(r: Runnable, ms: Long) { main.removeCallbacks(r); main.postDelayed(r, ms) }
}
