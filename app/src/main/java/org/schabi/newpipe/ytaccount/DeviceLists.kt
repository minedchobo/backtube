package org.schabi.newpipe.ytaccount

import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * 귤튜브: 유튜브 채널이 없는 계정용 '이 기기' 재생목록·좋아요.
 * 유튜브는 채널이 없으면 재생목록을 만들거나 볼 수 없음 → 같은 기능을 기기 안에 저장해서 똑같이 쓰게 함.
 * [YtApi] 가 채널 없음 오류를 받으면 여기로 넘김. 재생목록 ID 는 [PREFIX] 로 시작.
 *
 * 파일: filesDir/bt_device_lists.json
 *   {"lists":[{"id","title","description","privacy","items":[{"id","title","channel","thumb"}]}],
 *    "liked":[{"id","title","channel","thumb"}]}
 */
object DeviceLists {
    const val PREFIX = "dev:"
    private const val ITEM_SEP = "|"
    private val lock = Any()

    @JvmStatic
    fun isDevice(id: String?) = id?.startsWith(PREFIX) == true

    private fun file() = File(org.schabi.newpipe.App.instance.filesDir, "bt_device_lists.json")

    private fun load(): JSONObject = runCatching { JSONObject(file().readText()) }.getOrElse { JSONObject() }

    private fun save(o: JSONObject) {
        val f = file()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) {
            f.writeText(o.toString())
            tmp.delete()
        }
    }

    private fun <T> edit(block: (JSONObject) -> T): T = synchronized(lock) {
        val o = load()
        val r = block(o)
        save(o)
        r
    }

    private fun <T> read(block: (JSONObject) -> T): T = synchronized(lock) { block(load()) }

    private fun lists(o: JSONObject): JSONArray = o.optJSONArray("lists") ?: JSONArray().also { o.put("lists", it) }

    private fun find(o: JSONObject, id: String): JSONObject? {
        val a = lists(o)
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == id) return a.getJSONObject(i)
        return null
    }

    private fun items(l: JSONObject): JSONArray = l.optJSONArray("items") ?: JSONArray().also { l.put("items", it) }

    private fun videoJson(v: YtApi.Video) = JSONObject().put("id", v.id).put("title", v.title)
        .put("channel", v.channel ?: JSONObject.NULL).put("thumb", v.thumbnail ?: JSONObject.NULL)

    private fun video(j: JSONObject) = YtApi.Video(
        j.optString("id"),
        j.optString("title"),
        j.optString("channel").takeIf { !j.isNull("channel") && it.isNotEmpty() },
        j.optString("thumb").takeIf { !j.isNull("thumb") && it.isNotEmpty() }
            ?: "https://i.ytimg.com/vi/${j.optString("id")}/hqdefault.jpg"
    )

    private fun videos(a: JSONArray) = (0 until a.length()).map { video(a.getJSONObject(it)) }

    fun playlists(): List<YtApi.Playlist> = read { o ->
        val a = lists(o)
        (0 until a.length()).map { i ->
            val l = a.getJSONObject(i)
            val its = items(l)
            YtApi.Playlist(
                l.getString("id"), l.optString("title"), its.length(),
                if (its.length() > 0) video(its.getJSONObject(0)).thumbnail else null,
                l.optString("privacy", "private"), l.optString("description")
            )
        }
    }

    fun create(title: String, privacy: String, description: String): String = edit { o ->
        val id = PREFIX + UUID.randomUUID().toString().take(12)
        lists(o).put(
            JSONObject().put("id", id).put("title", title).put("description", description)
                .put("privacy", privacy).put("items", JSONArray())
        )
        id
    }

    fun update(id: String, title: String, description: String, privacy: String) = edit { o ->
        find(o, id)?.put("title", title)?.put("description", description)?.put("privacy", privacy)
        Unit
    }

    fun delete(id: String) = edit { o ->
        val a = lists(o)
        for (i in a.length() - 1 downTo 0) if (a.getJSONObject(i).optString("id") == id) a.remove(i)
        Unit
    }

    fun videos(id: String, limit: Int = Int.MAX_VALUE): List<YtApi.Video> = read { o ->
        find(o, id)?.let { videos(items(it)).take(limit) }.orEmpty()
    }

    /** 이 목록에 이 영상이 있으면 항목 ID ('목록ID|영상ID'), 없으면 null */
    fun itemId(id: String, videoId: String): String? = read { o ->
        val l = find(o, id) ?: return@read null
        val a = items(l)
        if ((0 until a.length()).any { a.getJSONObject(it).optString("id") == videoId }) id + ITEM_SEP + videoId else null
    }

    fun add(id: String, v: YtApi.Video) = edit { o ->
        val l = find(o, id) ?: return@edit Unit
        val a = items(l)
        if ((0 until a.length()).none { a.getJSONObject(it).optString("id") == v.id }) a.put(videoJson(v))
        Unit
    }

    fun removeItem(itemId: String) = edit { o ->
        val listId = itemId.substringBeforeLast(ITEM_SEP)
        val videoId = itemId.substringAfterLast(ITEM_SEP)
        val l = find(o, listId) ?: return@edit Unit
        val a = items(l)
        for (i in a.length() - 1 downTo 0) if (a.getJSONObject(i).optString("id") == videoId) a.remove(i)
        Unit
    }

    // ── 좋아요 (최근 것이 앞) ──

    fun liked(limit: Int = Int.MAX_VALUE): List<YtApi.Video> = read { o ->
        videos(o.optJSONArray("liked") ?: JSONArray()).take(limit)
    }

    fun isLiked(videoId: String): Boolean = read { o ->
        val a = o.optJSONArray("liked") ?: return@read false
        (0 until a.length()).any { a.getJSONObject(it).optString("id") == videoId }
    }

    fun setLiked(videoId: String, like: Boolean, meta: () -> YtApi.Video?) {
        val v = if (like) (meta() ?: YtApi.Video(videoId, "", null, null)) else null
        edit { o ->
            val old = o.optJSONArray("liked") ?: JSONArray()
            val out = JSONArray()
            if (v != null) out.put(videoJson(v))
            for (i in 0 until old.length()) {
                val j = old.getJSONObject(i)
                if (j.optString("id") != videoId) out.put(j)
            }
            o.put("liked", out)
            Unit
        }
    }
}
