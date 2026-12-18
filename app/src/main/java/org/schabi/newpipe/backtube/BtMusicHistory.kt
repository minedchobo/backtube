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
    /** [video] = 음악 탭이 아니라 영상으로 들은 노래 (보관함 '최근 본 동영상'에서는 영상으로 열림) */
    data class Entry(val id: String, val title: String, val artist: String?, val thumb: String?, val at: Long, val video: Boolean = false)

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
                Entry(id, BtLyrics.displayTitle(o.optString("t")), o.optString("a").ifEmpty { null }, o.optString("th").ifEmpty { null }, o.optLong("at"), o.optBoolean("v"))
            }
        }.getOrDefault(emptyList()).toMutableList()
        cache = l
        return l.toList()
    }

    /** 플레이어가 노래 모드로 재생 중일 때 (BtAudio 의 1초 박자). 10초 넘게 들은 곡을 한 번만 남김 */
    fun played(c: Context, item: PlayQueueItem?, posMs: Long, video: Boolean = false) {
        if (item == null || posMs < (if (video) 30_000 else 10_000)) return
        val id = YtApi.videoIdFromUrl(item.url) ?: return
        if (id == lastId) return
        lastId = id
        val url = item.url
        // 이름은 받아 둔 한국어 이름으로 (Somehow → 몇 번의 우연), 'OO | 부제 | 채널' 은 재생 화면처럼 곡 이름만
        val title = BtLyrics.displayTitle(BtTitles.shown(url, item.title) ?: item.title)
        // 가수는 재생 화면처럼 제목에서 ('TAEYEON 태연 '11:11' MV' 는 SMTOWN 대신 TAEYEON 태연), 못 찾으면 채널 이름
        val artist = BtLyrics.shownArtist(url, item.title, item.uploader)
        val thumb = item.thumbnails.maxByOrNull { it.width }?.url ?: item.thumbnails.lastOrNull()?.url
        add(c, Entry(id, title, artist, thumb, System.currentTimeMillis(), video))
    }

    /**
     * 영상으로 보는 중이라도 노래면 '최근 들은 음악'에 남김 (30초 넘게 본 것만).
     * 노래 판단: 유튜브 분류가 '음악' + 길이 75초~20분 (1시간짜리 노래 모음·쇼츠·라이브 방송은 뺌).
     */
    /** 노래 영상 제목 표시: [MV] · M/V · Official Music Video · Official Audio · Lyric Video · 가사 · Visualizer 등 */
    private val songTitleRx = Regex(
        """\[\s*(MV|M/V|Official\s*(MV|Video|Audio)|Lyric\s*Video|가사|Audio)\s*]|\bM/?V\b|Official\s+(Music\s+)?Video|Official\s+Audio|Lyric\s+Video|Visuali[sz]er|뮤직비디오|공식\s*음원""",
        RegexOption.IGNORE_CASE
    )

    /** 음악 분류가 아님이 분명한 것 (영어·한국어 이름 둘 다) */
    private val nonMusicCats = setOf(
        "News & Politics", "Education", "Gaming", "Science & Technology", "Howto & Style", "Sports",
        "Autos & Vehicles", "Travel & Events", "Pets & Animals", "Nonprofits & Activism", "Comedy",
        "뉴스/정치", "교육", "게임", "과학기술", "노하우/스타일", "스포츠", "자동차/교통", "여행/이벤트",
        "애완동물/동물", "비영리/사회운동", "코미디"
    )

    /**
     * 음악 재생(음악 탭·믹스·재생목록·'음악으로 듣기')으로 튼 것 중 노래만 '최근 들은 음악'에.
     * 좋아요 표시한 동영상·내 재생목록·'음악으로 듣기'로는 예능·강의도 음악 재생으로 돌아서
     * '흑백요리사×저스트 메이크업'(예능 29분) 같은 게 남았음.
     *  - 20분 넘으면 노래 아님 (노래 모음·방송)
     *  - 분류가 뉴스·게임·교육 등이고 제목·채널로도 노래 같지 않으면 아님
     *  - 분류가 엔터테인먼트 등 애매하면 8분 넘는 건 아님 (커버 노래는 보통 그보다 짧음)
     */
    fun playedMusic(c: Context, p: org.schabi.newpipe.player.Player, posMs: Long) {
        if (posMs < 10_000) return
        val item = p.playQueue?.item ?: return
        val id = YtApi.videoIdFromUrl(item.url) ?: return
        if (id == lastId) return
        val info = p.currentStreamInfo.orElse(null)?.takeIf { YtApi.videoIdFromUrl(it.url) == id }
        val dur = info?.duration?.takeIf { it > 0 } ?: item.duration
        if (!songLike(info?.category, info?.name ?: item.title, info?.uploaderName ?: item.uploader, dur)) return
        played(c, item, posMs)
    }

    fun songLike(category: String?, title: String?, uploader: String?, durSec: Long): Boolean {
        if (durSec >= 20 * 60) return false
        val cat = category.orEmpty().trim()
        val musicish = cat.equals("Music", true) || cat == "음악" || cat == "音楽" ||
            songTitleRx.containsMatchIn(title.orEmpty()) || uploader.orEmpty().endsWith(" - Topic")
        if (musicish) return true
        if (cat.isNotEmpty() && nonMusicCats.any { it.equals(cat, true) }) return false
        return durSec <= 8 * 60
    }

    fun playedVideo(c: Context, p: org.schabi.newpipe.player.Player, posMs: Long) {
        if (posMs < 30_000) return
        val item = p.playQueue?.item ?: return
        val info = p.currentStreamInfo.orElse(null) ?: return
        val id = YtApi.videoIdFromUrl(item.url) ?: return
        if (id == lastId || YtApi.videoIdFromUrl(info.url) != id) return
        if (info.streamType != org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM) return
        val cat = info.category.orEmpty().trim()
        // 분류를 '엔터테인먼트' 등으로 올린 뮤직비디오도 있어서: 제목·채널로도 노래인지 봄
        val music = cat.equals("Music", true) || cat == "음악" || cat == "音楽" ||
            songTitleRx.containsMatchIn(info.name) || info.uploaderName.orEmpty().endsWith(" - Topic")
        if (!music) return
        if (info.duration !in 75 until 20 * 60) return
        if (info.name.contains("#shorts", true)) return
        played(c, item, posMs, video = true)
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
        if (l.removeAll { it.id == id }) {
            save(c, l.toList())
            listeners.forEach { r -> android.os.Handler(android.os.Looper.getMainLooper()).post(r) }
        }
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
                    a.put(JSONObject().put("id", e.id).put("t", e.title).put("a", e.artist ?: "").put("th", e.thumb ?: "").put("at", e.at).put("v", e.video))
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
