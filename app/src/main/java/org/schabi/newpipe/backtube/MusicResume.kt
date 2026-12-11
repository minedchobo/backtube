package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.player.playqueue.MusicPlayQueue
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브 음악 듣기:
 *  - 재생목록을 일반 플레이어로 재생(뮤비 보임, 앱 나가면 소리만). 곡은 늘 처음부터.
 *  - 마지막으로 듣던 재생목록과 '몇 번째 곡'만 기억 → 이어 듣기 (그 곡도 처음부터).
 */
object MusicResume {
    private const val PREFS = "music_resume"

    data class Saved(val key: String, val title: String, val thumb: String?, val index: Int, val songs: List<YtApi.Video>)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 재생목록을 소리만으로 처음부터(또는 섞어서) 재생하고 이어 듣기용으로 저장. */
    private const val MAX_QUEUE = 200

    fun play(
        c: Context,
        key: String,
        title: String,
        thumb: String?,
        songs: List<YtApi.Video>,
        start: Int = 0,
        background: Boolean = false,
        shuffle: Boolean = false,
        startMs: Long = 0,
        openScreen: Boolean = true
    ) {
        if (songs.isEmpty()) {
            Toast.makeText(c, "재생할 곡이 없어요.", Toast.LENGTH_SHORT).show()
            return
        }
        var order = if (shuffle) songs.shuffled() else songs
        var first = if (shuffle) 0 else start.coerceIn(0, order.size - 1)
        // 아주 긴 목록(좋아요 수천 개 등)은 화면 사이로 넘길 때 너무 커서 앱이 꺼짐 → 고른 곡 주변 200곡만
        if (order.size > MAX_QUEUE) {
            val from = (first - 20).coerceIn(0, order.size - MAX_QUEUE)
            order = order.subList(from, from + MAX_QUEUE)
            first -= from
        }
        // '음악으로 듣기'로 노래가 아닌 영상 하나만 튼 건 이어 듣기에 남기지 않음 (음악 탭에 강의·뉴스가 뜨던 것)
        if (!key.startsWith(SINGLE_PREFIX)) save(c, key, title, thumb, order, first)
        start(c, key, order, first, background, startMs, openScreen)
    }

    /**
     * 지금 듣고 있는 같은 목록 안의 곡이면 그 곡으로 바로 넘김 (목록을 새로 틀지 않고, 화면도 그대로). 넘겼으면 true.
     * (예전엔 목록에서 다른 곡을 누르면 목록을 처음부터 다시 틀며 큰 재생 화면이 떴고, 곡이 안 바뀔 때도 있었음)
     */
    fun jumpInPlaying(key: String, videoId: String): Boolean {
        val p = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull ?: return false
        val q = p.playQueue as? MusicPlayQueue ?: return false
        if (p.isStopped || q.key != key) return false
        val i = q.streams.indexOfFirst { YtApi.videoIdFromUrl(it.url) == videoId }
        if (i < 0) return false
        if (i != q.index) q.setIndex(i)
        if (!p.isPlaying) p.play()
        return true
    }

    /** 마지막으로 듣던 재생목록을 그 곡부터 이어서. 없으면 false. */
    fun resume(c: Context): Boolean {
        val s = load(c) ?: return false
        // 이미 그 목록을 듣는 중이면 다시 시작하지 않고(끊김 없이) 음악 화면만
        val p = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull
        val q = p?.playQueue
        // X 로 닫혀 멈춘 플레이어(isStopped)는 '듣는 중'이 아님 → 새로 시작 (예전엔 화면만 뜨고 소리가 안 났음)
        if (p != null && !p.isStopped && q is MusicPlayQueue && q.key == s.key) {
            if (!p.isPlaying) p.play()
            (c as? android.app.Activity)?.let { MusicNowPlaying.open(it) }
            return true
        }
        start(c, s.key, s.songs, s.index)
        return true
    }

    /** 홈 화면 위젯: 화면은 띄우지 않고 소리만 이어서 (지금 그 목록이 멈춰 있으면 그대로 재생) */
    fun resumeBackground(c: Context): Boolean {
        val s = load(c) ?: return false
        val p = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull
        val q = p?.playQueue
        if (p != null && !p.isStopped && q is MusicPlayQueue && q.key == s.key) {
            if (!p.isPlaying) p.play()
            return true
        }
        start(c, s.key, s.songs, s.index, background = true)
        return true
    }

    private fun start(
        c: Context,
        key: String,
        songs: List<YtApi.Video>,
        index: Int,
        background: Boolean = false,
        startMs: Long = 0,
        openScreen: Boolean = true
    ) {
        val queue = MusicPlayQueue(songs.map { it.toStreamInfoItem() }, index, key)
        // '음악으로 듣기': 영상에서 듣던 곳부터 이어서 (첫 곡만)
        if (startMs > 1000) queue.setRecovery(index, startMs)
        // 영상이 '백그라운드(소리만)'·팝업으로 돌고 있으면 영상 화면이 새 목록을 자동 재생하지 않아
        // 음악 대신 그 영상이 계속 나왔음 → 먼저 그 플레이어를 정리
        val holder = org.schabi.newpipe.player.helper.PlayerHolder.getInstance()
        val cur = holder.playerOrNull
        if (!background && cur != null && (!cur.videoPlayerSelected() || cur.isStopped)) {
            holder.stopService()
        }
        if (background) {
            NavigationHelper.playOnBackgroundPlayer(c, queue, false)
            return
        }
        // 뮤비도 보이게 일반 플레이어로. 앱을 나가거나 화면을 끄면 소리만 계속(기본 설정).
        // 곡은 늘 처음부터 (Player 가 MusicPlayQueue 는 이어보기 안 함)
        val act = c as? android.app.Activity
        val sidePanel = act != null && act.resources.configuration.screenWidthDp >= 840 && NowPlayingPanel.isSidePanelShowing()
        // 음악 재생 화면을 먼저 띄우고(스포티파이처럼 아래에서 올라옴) 그 뒤에서 플레이어를 켬
        if (act != null && !sidePanel && openScreen) {
            songs.getOrNull(index)?.let { s ->
                MusicNowPlaying.openPending(act, s.title, s.channel, s.thumbnail, s.id)
            }
        }
        if (act != null && !sidePanel && !openScreen) {
            NavigationHelper.btOpenCollapsedUntil = android.os.SystemClock.uptimeMillis() + 3000
        }
        NavigationHelper.playOnMainPlayer(c, queue, false)
        // 태블릿: 음악 탭 오른쪽 칸이 보이면 거기서 재생, 다른 화면이면 음악 재생 화면을 띄움
        if (act != null) {
            if (act.resources.configuration.screenWidthDp >= 840 && NowPlayingPanel.isSidePanelShowing()) {
                NowPlayingPanel.collapsePlayerIfWide(act)
            } else if (openScreen) {
                MusicNowPlaying.openWhenReady(act)
            } else {
                // 목록 화면에서 곡을 누름: 큰 화면으로 바꾸지 않고 아래 작은 플레이어로만
                collapseWhenReady(act)
            }
        }
    }

    private fun collapseWhenReady(a: android.app.Activity, tries: Int = 0) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (a.isFinishing) return@postDelayed
            if (org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull?.playQueue != null) {
                NowPlayingPanel.collapsePlayer(a)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ NowPlayingPanel.collapsePlayer(a) }, 800)
            } else if (tries < 16) collapseWhenReady(a, tries + 1)
        }, 300)
    }

    /** Player 가 곡이 바뀔 때 부른다. */
    fun onSongChanged(c: Context, queue: MusicPlayQueue, index: Int) {
        val p = prefs(c)
        if (p.getString("key", null) == queue.key && index >= 0) {
            // 곡을 빼거나 옮기거나 더했으면 목록째 저장 (번호만 저장하면 '이어 듣기'가 다른 곡에서 시작했음)
            if (!syncSongs(c, queue, index)) p.edit().putInt("index", index).apply()
            DriveMusicSync.markDirty(c)
        }
    }

    /** 뒤에서 다 만들어진 곡들을 지금 재생 중인 같은 목록 뒤에 붙임 (믹스). 붙였으면 true */
    fun appendToPlaying(c: Context, key: String, more: List<YtApi.Video>): Boolean {
        val q = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull?.playQueue as? MusicPlayQueue ?: return false
        if (q.key != key) return false
        val have = q.streams.mapNotNull { YtApi.videoIdFromUrl(it.url) }.toHashSet()
        val add = more.filter { have.add(it.id) }.take((MAX_QUEUE - q.size()).coerceAtLeast(0))
        if (add.isEmpty()) return false
        q.append(org.schabi.newpipe.player.playqueue.SinglePlayQueue(add.map { it.toStreamInfoItem() }, 0).streams)
        onQueueEdited(c, q)
        return true
    }

    /** 믹스가 안 만들어져 한 곡뿐이면 이어 듣기에서 뺌 (강의·뉴스가 음악 탭에 남지 않게) */
    fun forgetIfOnly(c: Context, key: String) {
        val p = prefs(c)
        if (p.getString("key", null) != key) return
        val n = runCatching { JSONArray(p.getString("songs", "[]")).length() }.getOrDefault(0)
        if (n <= 1) p.edit().putString("key", SINGLE_PREFIX + key).apply()
    }

    /**
     * 영상 화면의 '음악으로 듣기': 이미 음악 재생목록에서 이 곡을 듣는 중이면 새로 만들지 않고 음악 화면으로 돌아감.
     * 돌아갔으면 true
     */
    @JvmStatic
    fun backToMusic(a: Activity, videoId: String): Boolean {
        val p = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull ?: return false
        val q = p.playQueue as? MusicPlayQueue ?: return false
        if (p.isStopped || q.item?.url?.let { YtApi.videoIdFromUrl(it) } != videoId) return false
        if (!p.isPlaying) p.play()
        if (a.resources.configuration.screenWidthDp >= 840 && NowPlayingPanel.isSidePanelShowing()) {
            NowPlayingPanel.collapsePlayer(a)
        } else {
            MusicNowPlaying.open(a)
            NowPlayingPanel.collapsePlayer(a)
        }
        return true
    }

    /** 재생목록을 고친 뒤 (빼기·옮기기·다음에 재생·되돌리기) 부른다. */
    fun onQueueEdited(c: Context, queue: MusicPlayQueue) {
        if (prefs(c).getString("key", null) != queue.key) return
        syncSongs(c, queue, queue.index)
    }

    /** 저장된 곡 목록이 지금 재생목록과 다르면 새로 저장. 저장했으면 true */
    private fun syncSongs(c: Context, queue: MusicPlayQueue, index: Int): Boolean {
        val items = queue.streams
        val songs = items.mapNotNull { s ->
            YtApi.videoIdFromUrl(s.url)?.let { YtApi.Video(it, s.title, s.uploader.ifEmpty { null }, s.thumbnails.lastOrNull()?.url) }
        }
        if (songs.size != items.size || songs.isEmpty() || index !in songs.indices) return false
        val saved = runCatching { JSONArray(prefs(c).getString("songs", "[]")) }.getOrNull() ?: return false
        val same = saved.length() == songs.size && songs.indices.all { saved.getJSONObject(it).optString("id") == songs[it].id }
        if (same) return false
        val p = prefs(c)
        save(c, queue.key, p.getString("title", "") ?: "", p.getString("thumb", null), songs, index)
        return true
    }

    const val SINGLE_PREFIX = "single:"

    fun load(c: Context): Saved? {
        val p = prefs(c)
        val key = p.getString("key", null)?.takeUnless { it.startsWith(SINGLE_PREFIX) } ?: return null
        val arr = runCatching { JSONArray(p.getString("songs", "[]")) }.getOrNull() ?: return null
        val songs = (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            YtApi.Video(o.getString("id"), o.getString("t"), o.optString("c").ifEmpty { null }, o.optString("p").ifEmpty { null })
        }
        if (songs.isEmpty()) return null
        return Saved(
            key,
            p.getString("title", "") ?: "",
            p.getString("thumb", null),
            p.getInt("index", 0).coerceIn(0, songs.size - 1),
            songs
        )
    }

    private fun save(c: Context, key: String, title: String, thumb: String?, songs: List<YtApi.Video>, index: Int) {
        val arr = JSONArray()
        songs.forEach {
            arr.put(JSONObject().put("id", it.id).put("t", it.title).put("c", it.channel ?: "").put("p", it.thumbnail ?: ""))
        }
        prefs(c).edit()
            .putString("key", key).putString("title", title).putString("thumb", thumb)
            .putInt("index", index).putString("songs", arr.toString())
            .apply()
        DriveMusicSync.markDirty(c)
    }

    /** Queue snapshot used by account cloud sync. */
    internal fun exportCloudState(c: Context): org.json.JSONObject {
        val out = org.json.JSONObject()
        prefs(c).all.forEach { (key, value) ->
            when (value) {
                is String -> out.put(key, value)
                is Int -> out.put(key, value)
                is Long -> out.put(key, value)
                is Boolean -> out.put(key, value)
            }
        }
        return out
    }

    /** Restore queue data without marking it as a local edit. */
    internal fun importCloudState(c: Context, state: org.json.JSONObject) {
        val edit = prefs(c).edit().clear()
        state.keys().forEach { key ->
            when (val value = state.opt(key)) {
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Boolean -> edit.putBoolean(key, value)
            }
        }
        edit.apply()
    }
}

/** 앱 아이콘 꾹 누르기 → '이어 듣기' 바로가기. 화면 없이 재생만 시작하고 닫힌다. */
class MusicResumeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ok = if (intent?.getBooleanExtra(EXTRA_BACKGROUND, false) == true) MusicResume.resumeBackground(this) else MusicResume.resume(this)
        if (!ok) {
            Toast.makeText(this, "아직 들은 재생목록이 없어요. '음악' 탭에서 골라 주세요.", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object {
        const val EXTRA_BACKGROUND = "bt_background"
    }
}
