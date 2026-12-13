package org.schabi.newpipe.backtube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.player.playqueue.PlayQueueItem
import org.schabi.newpipe.ytaccount.YtApi
import java.io.File

/**
 * 귤튜브: 음악 재생 기록 (영상 기록과 따로).
 * 음악 화면(노래 모드)에서 10초 넘게 들은 곡만 남김 → 음악 탭 '최근 들은 음악' 줄과 '더보기' 목록.
 * 같은 곡을 다시 들으면 맨 앞으로 옮김 (최대 300곡). filesDir/bt_music_history.json
 */
object BtMusicHistory {
    data class Entry(val id: String, val title: String, val artist: String?, val thumb: String?, val at: Long)

    private const val MAX = 300
    private var cache: MutableList<Entry>? = null
    private var lastId: String? = null
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<Runnable>()

    private fun file(c: Context) = File(c.filesDir, "bt_music_history.json")

    @Synchronized
    fun list(c: Context): List<Entry> {
        cache?.let { return it.toList() }
        val l = runCatching {
            val a = JSONArray(file(c).readText())
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.length == 11 } ?: return@mapNotNull null
                Entry(id, BtLyrics.displayTitle(o.optString("t")), o.optString("a").ifEmpty { null }, o.optString("th").ifEmpty { null }, o.optLong("at"))
            }
        }.getOrDefault(emptyList()).toMutableList()
        cache = l
        return l.toList()
    }

    /** 플레이어가 노래 모드로 재생 중일 때 (BtAudio 의 1초 박자). 10초 넘게 들은 곡을 한 번만 남김 */
    fun played(c: Context, item: PlayQueueItem?, posMs: Long) {
        if (item == null || posMs < 10_000) return
        val id = YtApi.videoIdFromUrl(item.url) ?: return
        if (id == lastId) return
        lastId = id
        val url = item.url
        // 이름은 받아 둔 한국어 이름으로 (Somehow → 몇 번의 우연), 'OO | 부제 | 채널' 은 재생 화면처럼 곡 이름만
        val title = BtLyrics.displayTitle(BtTitles.shown(url, item.title) ?: item.title)
        // 가수는 재생 화면처럼 제목에서 ('TAEYEON 태연 '11:11' MV' 는 SMTOWN 대신 TAEYEON 태연), 못 찾으면 채널 이름
        val artist = BtLyrics.shownArtist(url, item.title, item.uploader)
        val thumb = item.thumbnails.maxByOrNull { it.width }?.url ?: item.thumbnails.lastOrNull()?.url
        add(c, Entry(id, title, artist, thumb, System.currentTimeMillis()))
    }

    @Synchronized
    private fun add(c: Context, e: Entry) {
        val l = (cache ?: list(c).toMutableList()).also { cache = it }
        l.removeAll { it.id == e.id }
        l.add(0, e)
        while (l.size > MAX) l.removeAt(l.size - 1)
        save(c, l.toList())
        listeners.forEach { r -> android.os.Handler(android.os.Looper.getMainLooper()).post(r) }
    }

    @Synchronized
    fun remove(c: Context, id: String) {
        val l = (cache ?: list(c).toMutableList()).also { cache = it }
        if (l.removeAll { it.id == id }) save(c, l.toList())
    }

    @Synchronized
    fun clear(c: Context) {
        cache = mutableListOf(); lastId = null
        save(c, emptyList())
    }

    private fun save(c: Context, l: List<Entry>) {
        val f = file(c)
        Thread {
            runCatching {
                val a = JSONArray()
                l.forEach { e ->
                    a.put(JSONObject().put("id", e.id).put("t", e.title).put("a", e.artist ?: "").put("th", e.thumb ?: "").put("at", e.at))
                }
                val tmp = File(f.path + ".tmp")
                tmp.writeText(a.toString())
                tmp.renameTo(f)
            }
        }.start()
    }

    fun addListener(r: Runnable) { listeners.add(r) }
    fun removeListener(r: Runnable) { listeners.remove(r) }

    /** '오늘' · '어제' · '12월 8일' · '2025년 12월 8일' */
    fun dateText(at: Long): String {
        val now = java.util.Calendar.getInstance()
        val d = java.util.Calendar.getInstance().apply { timeInMillis = at }
        val days = ((startOfDay(now) - startOfDay(d)) / 86_400_000L).toInt()
        return when {
            days <= 0 -> "오늘"
            days == 1 -> "어제"
            d.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) ->
                "${d.get(java.util.Calendar.MONTH) + 1}월 ${d.get(java.util.Calendar.DAY_OF_MONTH)}일"
            else -> "${d.get(java.util.Calendar.YEAR)}년 ${d.get(java.util.Calendar.MONTH) + 1}월 ${d.get(java.util.Calendar.DAY_OF_MONTH)}일"
        }
    }

    private fun startOfDay(c: java.util.Calendar): Long = (c.clone() as java.util.Calendar).apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
}
