package org.schabi.newpipe.backtube

import android.content.Context
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.local.subscription.SubscriptionManager
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브: 음악 아티스트 구독.
 *  - 아티스트 화면에서 바로 구독 (채널 화면으로 넘어가지 않음). 구독 목록(=채널 구독)에도 넣어 새 영상 알림·피드도 같이.
 *  - 구독한 아티스트는 따로 기억해 두고 믹스·음악 홈에서 그 가수 노래가 더 자주 나오게 ([boost], [seeds]).
 */
object BtArtists {
    private const val KEY = "bt_followed_artists"

    /** 구독한 아티스트. song = 대표곡 (음악 홈 믹스 카드용) */
    data class Artist(val channelId: String, val name: String, val thumb: String?, val song: YtApi.Video?)

    private fun url(channelId: String) = "https://www.youtube.com/channel/$channelId"

    fun list(c: Context): List<Artist> = runCatching {
        val a = JSONArray(PreferenceManager.getDefaultSharedPreferences(c).getString(KEY, "[]"))
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val s = o.optJSONObject("song")?.let { v ->
                YtApi.Video(v.optString("id"), v.optString("title"), o.optString("name"), v.optString("thumb").ifEmpty { null })
            }?.takeIf { it.id.length == 11 }
            Artist(o.optString("id"), o.optString("name"), o.optString("thumb").ifEmpty { null }, s)
        }.filter { it.channelId.isNotEmpty() && it.name.isNotEmpty() }
    }.getOrDefault(emptyList())

    private fun save(c: Context, l: List<Artist>) {
        val a = JSONArray()
        l.forEach { x ->
            a.put(
                JSONObject().put("id", x.channelId).put("name", x.name).put("thumb", x.thumb ?: "").apply {
                    x.song?.let { s -> put("song", JSONObject().put("id", s.id).put("title", s.title).put("thumb", s.thumbnail ?: "")) }
                }
            )
        }
        PreferenceManager.getDefaultSharedPreferences(c).edit().putString(KEY, a.toString()).apply()
    }

    /** 구독 중인지 (구독 목록 기준 — 채널 화면에서 구독한 것도) . 백그라운드에서 */
    fun isSubscribed(c: Context, channelId: String): Boolean = runCatching {
        SubscriptionManager(c).subscriptionTable().getSubscription(YtAccount0, url(channelId)).blockingGet() != null
    }.getOrDefault(false)

    private const val YtAccount0 = 0 // 유튜브 서비스 번호

    /** 구독 / 구독 취소. 백그라운드에서 */
    fun setSubscribed(c: Context, a: Artist, on: Boolean) {
        val sm = SubscriptionManager(c)
        if (on) {
            if (!isSubscribed(c, a.channelId)) {
                sm.insertSubscription(SubscriptionEntity(serviceId = YtAccount0, url = url(a.channelId), name = a.name, avatarUrl = a.thumb))
            }
            synchronized(this) { save(c, list(c).filter { it.channelId != a.channelId } + a) }
        } else {
            runCatching { sm.deleteSubscription(YtAccount0, url(a.channelId)).blockingAwait() }
            synchronized(this) { save(c, list(c).filter { it.channelId != a.channelId }) }
        }
    }

    /** 대표곡만 새로 (인기곡을 늦게 받았을 때) */
    fun updateSong(c: Context, channelId: String, song: YtApi.Video) = synchronized(this) {
        val l = list(c)
        if (l.none { it.channelId == channelId && it.song?.id != song.id }) return@synchronized
        save(c, l.map { if (it.channelId == channelId) it.copy(song = song) else it })
    }

    private fun norm(s: String?) = s.orEmpty().lowercase().replace(Regex("""(?i)\s*-\s*topic$"""), "")
        .replace(Regex("[\\s\\p{Punct}]"), "")

    /** 이 가수(채널 이름)를 구독했나 */
    fun follows(c: Context, artist: String?, names: Set<String> = names(c)): Boolean {
        val n = norm(BtLyrics.cleanArtist(artist) ?: artist)
        return n.length >= 2 && names.any { it == n || (it.length >= 3 && n.contains(it)) }
    }

    fun names(c: Context): Set<String> = list(c).map { norm(it.name) }.filter { it.length >= 2 }.toSet()

    /**
     * 믹스에서 구독한 가수 노래가 더 자주:
     *  1) 구독한 가수 곡을 앞쪽으로 당김 (첫 곡은 그대로)
     *  2) 시작 곡이나 믹스 안에 구독한 가수가 있으면 그 가수의 다른 노래를 4곡마다 하나씩 끼움 (최대 두 명)
     */
    fun boost(c: Context, mix: List<YtApi.Video>): List<YtApi.Video> {
        if (mix.size < 3) return mix
        val followed = list(c)
        if (followed.isEmpty()) return mix
        val names = followed.map { norm(it.name) }.filter { it.length >= 2 }.toSet()
        val head = mix.first()
        // 1) 구독한 가수 곡을 6칸쯤 앞으로
        val rest = mix.drop(1).withIndex().sortedBy { (i, v) -> if (follows(c, v.channel, names)) i - 6.5 else i.toDouble() }.map { it.value }
        // 2) 그 가수의 다른 노래 끼우기
        val present = followed.filter { f ->
            val n = norm(f.name)
            (listOf(head) + mix).any { v -> norm(BtLyrics.cleanArtist(v.channel) ?: v.channel).let { it == n || (n.length >= 3 && it.contains(n)) } }
        }.take(2)
        if (present.isEmpty()) return listOf(head) + rest
        val have = mix.map { it.id }.toHashSet()
        val extra = present.flatMap { f ->
            runCatching {
                YtMusic.search(c, f.name, YtMusic.FILTER_SONGS).firstOrNull()?.items.orEmpty()
                    .filter { it.videoId != null && it.subtitle.contains(f.name, ignoreCase = true) }
                    .map { YtApi.Video(it.videoId!!, it.title, f.name, it.thumb) }
            }.getOrDefault(emptyList()).filter { have.add(it.id) }.shuffled().take(6)
        }.shuffled()
        if (extra.isEmpty()) return listOf(head) + rest
        val out = ArrayList<YtApi.Video>(mix.size + extra.size)
        out += head
        val q = ArrayDeque(extra)
        rest.forEachIndexed { i, v ->
            out += v
            if (i % 4 == 2 && q.isNotEmpty()) out += q.removeFirst()
        }
        return out.take(60)
    }

    /** 음악 홈 믹스 카드: 구독한 아티스트 대표곡 (최근 구독 순, 최대 [max]) */
    fun seeds(c: Context, max: Int = 3): List<YtApi.Video> =
        list(c).asReversed().mapNotNull { it.song?.copy(channel = it.name) }.take(max)
}
