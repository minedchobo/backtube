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

    fun shuffleOn(c: Context) = prefs(c).getBoolean("shuffle", false)
    fun setShuffle(c: Context, on: Boolean) = prefs(c).edit().putBoolean("shuffle", on).apply()

    /** 재생목록을 소리만으로 처음부터(또는 섞어서) 재생하고 이어 듣기용으로 저장. */
    fun play(
        c: Context, key: String, title: String, thumb: String?, songs: List<YtApi.Video>,
        start: Int = 0, background: Boolean = false, shuffle: Boolean = shuffleOn(c)
    ) {
        if (songs.isEmpty()) {
            Toast.makeText(c, "재생할 곡이 없어요.", Toast.LENGTH_SHORT).show()
            return
        }
        val order = if (shuffle) songs.shuffled() else songs
        val first = if (shuffle) 0 else start.coerceIn(0, order.size - 1)
        save(c, key, title, thumb, order, first)
        start(c, key, order, first, background)
    }

    /** 마지막으로 듣던 재생목록을 그 곡부터 이어서. 없으면 false. */
    fun resume(c: Context): Boolean {
        val s = load(c) ?: return false
        start(c, s.key, s.songs, s.index)
        return true
    }

    private fun start(c: Context, key: String, songs: List<YtApi.Video>, index: Int, background: Boolean = false) {
        val queue = MusicPlayQueue(songs.map { it.toStreamInfoItem() }, index, key)
        if (background) {
            NavigationHelper.playOnBackgroundPlayer(c, queue, false)
            return
        }
        // 뮤비도 보이게 일반 플레이어로. 앱을 나가거나 화면을 끄면 소리만 계속(기본 설정).
        // 곡은 늘 처음부터 (Player 가 MusicPlayQueue 는 이어보기 안 함)
        NavigationHelper.playOnMainPlayer(c, queue, false)
        // 폰에서는 유튜브 뮤직처럼 음악 재생 화면을 띄움 (영상은 작게 접어 둠, '동영상'을 누르면 크게)
        val act = c as? android.app.Activity
        if (act != null && act.resources.configuration.screenWidthDp < 840) {
            val h = android.os.Handler(android.os.Looper.getMainLooper())
            MusicNowPlaying.openWhenReady(act)
        }
    }

    /** Player 가 곡이 바뀔 때 부른다. */
    fun onSongChanged(c: Context, queue: MusicPlayQueue, index: Int) {
        val p = prefs(c)
        if (p.getString("key", null) == queue.key && index >= 0) {
            p.edit().putInt("index", index).apply()
        }
    }

    fun load(c: Context): Saved? {
        val p = prefs(c)
        val key = p.getString("key", null) ?: return null
        val arr = runCatching { JSONArray(p.getString("songs", "[]")) }.getOrNull() ?: return null
        val songs = (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            YtApi.Video(o.getString("id"), o.getString("t"), o.optString("c").ifEmpty { null }, o.optString("p").ifEmpty { null })
        }
        if (songs.isEmpty()) return null
        return Saved(
            key, p.getString("title", "") ?: "", p.getString("thumb", null),
            p.getInt("index", 0).coerceIn(0, songs.size - 1), songs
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
    }
}

/** 앱 아이콘 꾹 누르기 → '이어 듣기' 바로가기. 화면 없이 재생만 시작하고 닫힌다. */
class MusicResumeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!MusicResume.resume(this)) {
            Toast.makeText(this, "아직 들은 재생목록이 없어요. '음악' 탭에서 골라 주세요.", Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
