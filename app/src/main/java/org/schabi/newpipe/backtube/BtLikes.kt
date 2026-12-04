package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브 '좋아요 표시한 곡' (스포티파이의 + 버튼처럼).
 *  - + 를 누르면 폰에 저장 (로그인했으면 유튜브 좋아요도 같이 눌림)
 *  - 앨범·목록에서 좋아요한 곡엔 ✓ 표시 (유튜브에서 좋아요한 영상도 포함)
 *  - 음악 탭의 '좋아요 표시한 곡' 에서 모아 듣기
 */
object BtLikes {
    private const val PREF = "bt_likes"
    private val main = Handler(Looper.getMainLooper())
    private var list: MutableList<YtApi.Video>? = null
    /** 유튜브에서 좋아요한 영상 id (✓ 표시용) */
    private val ytIds = HashSet<String>()
    private var syncedAt = 0L
    private val listeners = ArrayList<() -> Unit>()

    private fun load(c: Context): MutableList<YtApi.Video> {
        list?.let { return it }
        val out = ArrayList<YtApi.Video>()
        runCatching {
            val arr = JSONArray(c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("songs", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out += YtApi.Video(o.getString("id"), o.optString("t"), o.optString("c").ifEmpty { null }, o.optString("th").ifEmpty { null })
            }
        }
        list = out
        return out
    }

    private fun save(c: Context) {
        val arr = JSONArray()
        load(c).forEach { arr.put(JSONObject().put("id", it.id).put("t", it.title).put("c", it.channel ?: "").put("th", it.thumbnail ?: "")) }
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("songs", arr.toString()).apply()
    }

    /** 최근에 넣은 곡이 먼저 */
    fun songs(c: Context): List<YtApi.Video> = load(c.applicationContext).toList()

    fun isLiked(c: Context, id: String?): Boolean {
        if (id == null) return false
        sync(c)
        return ytIds.contains(id) || load(c.applicationContext).any { it.id == id }
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { runCatching { it() } }

    /** + / ✓ 누름. 바뀐 뒤 상태(좋아요면 true)를 돌려줌 */
    fun toggle(a: Activity, v: YtApi.Video): Boolean {
        val app = a.applicationContext
        val l = load(app)
        val want = !isLiked(app, v.id)
        if (want) { l.removeAll { it.id == v.id }; l.add(0, v) } else { l.removeAll { it.id == v.id }; ytIds.remove(v.id) }
        save(app)
        changed()
        Toast.makeText(a, if (want) "좋아요 표시한 곡에 추가했어요" else "좋아요 표시한 곡에서 뺐어요", Toast.LENGTH_SHORT).show()
        if (YtAccount.isLoggedIn(app)) Thread {
            runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("x")).rate(v.id, if (want) "like" else "none") }
            if (want) synchronized(ytIds) { ytIds.add(v.id) }
        }.start()
        return want
    }

    /** 유튜브 좋아요 목록을 30분에 한 번 읽어 ✓ 표시에 씀 */
    fun sync(c: Context) {
        val now = System.currentTimeMillis()
        if (now - syncedAt < 30 * 60_000) return
        syncedAt = now
        val app = c.applicationContext
        if (!YtAccount.isLoggedIn(app)) return
        Thread {
            val ids = runCatching { YtApi(YtAccount.tokenBlocking(app) ?: error("x")).likedVideos().map { it.id } }.getOrNull() ?: return@Thread
            synchronized(ytIds) { ytIds.clear(); ytIds.addAll(ids) }
            main.post { changed() }
        }.start()
    }
}
