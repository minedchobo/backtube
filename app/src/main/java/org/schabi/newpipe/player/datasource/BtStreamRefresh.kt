package org.schabi.newpipe.player.datasource

import android.util.Log
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * 귤튜브: 재생 도중 유튜브가 영상/소리 조각 요청을 403 으로 막으면(주소 만료·네트워크/VPN 변경 등)
 * 예전엔 받아 둔 만큼 다 듣고 나서야 플레이어가 곡을 통째로 다시 불러와
 * '불러오는 중' + 몇 초 뒤로 돌아가는 끊김이 생겼음 (매번 50초 근처 — 처음 받아 둔 버퍼 끝).
 * 이제는 403 을 받자마자 뒤에서 같은 곡 정보를 새로 받아 같은 화질(itag)·같은 파일(lmt·clen)의 새 주소를 마련하고,
 * 플레이어가 그 조각을 다시 요청할 때(1~5초 간격으로 계속 다시 시도함) 새 주소로 받음.
 * 버퍼가 남아 있는 동안 처리되므로 듣는 사람은 끊김을 못 느낌.
 */
object BtStreamRefresh {
    private const val TAG = "BtStreamRefresh"
    private const val MIN_GAP_MS = 15_000L

    private class Entry(val serviceId: Int, val pageUrl: String, val itag: Int, val length: Long)

    /** 원래 주소(정규화) → 곡 정보 */
    private val entries = ConcurrentHashMap<String, Entry>()

    /** 원래 주소(정규화) → 새 주소 */
    private val fresh = ConcurrentHashMap<String, String>()

    /** 곡 페이지 주소 → 마지막으로 새로 받은 시각 */
    private val lastRefresh = ConcurrentHashMap<String, Long>()

    private val volatileParams = Regex("&(rn|range)=[^&]*")

    private fun key(url: String) = url.replace(volatileParams, "")

    private fun param(url: String, name: String): String? =
        Regex("[?&]" + name + "=([^&]*)").find(url)?.groupValues?.get(1)

    /** lmt(파일 버전)·clen(크기)가 양쪽에 있으면 둘 다 같아야 같은 파일 */
    private fun sameFile(a: String, b: String): Boolean {
        for (n in listOf("lmt", "clen")) {
            val x = param(a, n) ?: return false
            val y = param(b, n) ?: return false
            if (x != y) return false
        }
        return true
    }

    @JvmStatic
    fun register(url: String?, serviceId: Int, pageUrl: String?, itag: Int, length: Long) {
        if (url.isNullOrEmpty() || pageUrl.isNullOrEmpty() || itag <= 0) return
        if (!url.contains("/videoplayback")) return
        if (entries.size > 300) {
            entries.clear(); fresh.clear()
        }
        entries[key(url)] = Entry(serviceId, pageUrl, itag, length)
    }

    /** 이미 새 주소로 바뀐 적 있으면 그 주소, 아니면 null */
    @JvmStatic
    fun replacementFor(url: String): String? = fresh[key(url)]

    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 403 을 받으면 부름: 뒤에서 새 주소를 받아 둠 (곧바로 돌아옴) */
    @JvmStatic
    fun refreshAsync(url: String) {
        val k = key(url)
        val origKey = if (entries.containsKey(k)) k
            else fresh.entries.firstOrNull { key(it.value) == k }?.key ?: return
        val e = entries[origKey] ?: return
        if (!inFlight.add(e.pageUrl)) return
        Thread({
            try {
                refresh(url)
            } finally {
                inFlight.remove(e.pageUrl)
            }
        }, "bt-refresh").apply { isDaemon = true }.start()
    }

    /**
     * 403 을 받은 주소의 새 주소를 구함 (네트워크 — refreshAsync 의 뒤 스레드에서 부름).
     * 새로 받을 수 없거나 같은 화질이 없으면 null.
     */
    @JvmStatic
    fun refresh(url: String): String? {
        val k = key(url)
        // 처음 주소로 왔든, 이미 한 번 바꾼 새 주소로 왔든 원래 주소를 찾음
        val origKey = if (entries.containsKey(k)) k
            else fresh.entries.firstOrNull { key(it.value) == k }?.key ?: return null
        val e = entries[origKey] ?: return null
        synchronized(e.pageUrl.intern()) {
            // 다른 조각(소리/영상)이 방금 새로 받아 둔 주소가 있으면 그것을 씀
            fresh[origKey]?.let { if (key(it) != k) return it }
            val last = lastRefresh[e.pageUrl] ?: 0L
            if (System.currentTimeMillis() - last < MIN_GAP_MS) return null
            lastRefresh[e.pageUrl] = System.currentTimeMillis()
            return try {
                val info = StreamInfo.getInfo(NewPipe.getService(e.serviceId), e.pageUrl)
                val streams = info.audioStreams + info.videoOnlyStreams + info.videoStreams
                // 같은 곡의 등록된 모든 화질을 한 번에 바꿔 둠
                entries.forEach { (ok, en) ->
                    if (en.pageUrl != e.pageUrl) return@forEach
                    val s = streams.firstOrNull { it.itagItem?.id == en.itag && it.isUrl } ?: return@forEach
                    val newLen = s.itagItem?.contentLength ?: -1L
                    if (en.length > 0 && newLen > 0 && en.length != newLen) return@forEach
                    // 같은 파일인지 (버전·크기) — 다른 파일이면 바이트 위치가 달라 화면/소리가 깨져 멈춤
                    if (!sameFile(ok, s.content)) {
                        Log.w(TAG, "different file itag=${en.itag} old=${param(ok, "lmt")}/${param(ok, "clen")} new=${param(s.content, "lmt")}/${param(s.content, "clen")}")
                        return@forEach
                    }
                    fresh[ok] = s.content
                }
                val out = fresh[origKey]?.takeIf { key(it) != k }
                Log.i(TAG, "refreshed ${e.pageUrl} itag=${e.itag} ok=${out != null}")
                out
            } catch (ex: Exception) {
                Log.w(TAG, "refresh failed ${e.pageUrl}", ex)
                null
            }
        }
    }
}
