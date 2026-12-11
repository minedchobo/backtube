package org.schabi.newpipe.backtube

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.schabi.newpipe.App
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * 귤튜브: 유튜브가 '여기서 볼 수 없음'이라고 할 때 바로 넘기지 않고 살려 봄.
 *  1) 잠깐 뒤 한 번 더 (유튜브가 잠깐 막는 'This content isn't available, try again later' 가 흔함)
 *  2) 그래도 안 되면 같은 곡의 다른 영상 (가수·곡 이름이 같고 길이가 비슷한 것 — 'Topic' 곡이 이 나라·이 앱에서 막힌 경우 등)
 * 비공개·유료·멤버십·나이 제한은 다른 영상으로 바꾸지 않음.
 */
object BtStreamRescue {
    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    /** 다른 영상으로 바꿔도 되는 '볼 수 없음' */
    private fun rescuable(e: Throwable) = e.javaClass == ContentNotAvailableException::class.java ||
        e is GeographicRestrictionException || e is YoutubeMusicPremiumContentException

    @JvmStatic
    fun load(serviceId: Int, url: String): StreamInfo = load0(serviceId, url).also {
        runCatching { BtTitles.fixStream(it) }.onFailure { e -> android.util.Log.w("BtTitles", "fixStream", e) }
    }

    private fun load0(serviceId: Int, url: String): StreamInfo {
        val service = NewPipe.getService(serviceId)
        try {
            return StreamInfo.getInfo(service, url)
        } catch (e: ContentNotAvailableException) {
            if (serviceId != ServiceList.YouTube.serviceId || !rescuable(e)) throw e
            Thread.sleep(1500)
            try {
                return StreamInfo.getInfo(service, url)
            } catch (e2: ContentNotAvailableException) {
                if (!rescuable(e2)) throw e2
                val sub = runCatching { substitute(url) }.getOrNull() ?: throw e2
                Handler(Looper.getMainLooper()).post {
                    runCatching {
                        Toast.makeText(App.instance, "'${sub.first}' 원래 영상이 막혀 있어 같은 내용의 다른 영상으로 틀어 드려요", Toast.LENGTH_SHORT).show()
                    }
                }
                return sub.second
            }
        }
    }

    private val badRx = Regex("""(?i)\blive\b|라이브|cover|커버|remix|리믹스|sped|slowed|nightcore|karaoke|노래방|instrumental|\binst\b|1\s*hour|1\s*시간|반복|piano|피아노|reverb|8d|acoustic|어쿠스틱|mashup|shorts""")

    private fun norm(s: String) = s.lowercase().replace(Regex("[\\s\\p{Punct}「」『』（）・]"), "")

    /** (곡 이름, 바꿔 들을 영상 정보) */
    private fun substitute(url: String): Pair<String, StreamInfo>? {
        val id = Regex("""(?:v=|youtu\.be/|/shorts/|/embed/)([\w-]{11})""").find(url)?.groupValues?.get(1) ?: return null
        // 영상을 못 봐도 제목·채널 이름은 나옴
        val o = "https://www.youtube.com/oembed".toHttpUrl().newBuilder()
            .addQueryParameter("url", "https://www.youtube.com/watch?v=$id").addQueryParameter("format", "json").build()
        val meta = http.newCall(Request.Builder().url(o).build()).execute().use { if (it.isSuccessful) JSONObject(it.body.string()) else null } ?: return null
        val rawTitle = meta.optString("title")
        val author = meta.optString("author_name").replace(Regex("""(?i)\s*-\s*topic$"""), "").trim()
        val song = BtLyrics.displayTitle(rawTitle).ifBlank { rawTitle }
        val artist = BtLyrics.cleanArtist(author)
        val ns = norm(song)
        val na = norm(artist.orEmpty())
        if (ns.length < 2) return null
        val yt = ServiceList.YouTube
        val q = listOfNotNull(artist, song).joinToString(" ")
        val items = SearchInfo.getInfo(yt, yt.searchQHFactory.fromQuery(q, listOf("videos"), ""))
            .relatedItems.filterIsInstance<StreamInfoItem>()
        // 원래 영상이 검색에 나오면 그 길이를 기준으로
        val ref = items.firstOrNull { it.url.contains(id) }?.duration?.takeIf { it > 0 }
        val origBad = badRx.containsMatchIn(rawTitle)
        val cands = items.filter { it ->
            val n = norm(it.name)
            val who = norm(it.uploaderName.orEmpty())
            !it.url.contains(id) && n.contains(ns) &&
                (na.length < 2 || n.contains(na) || who.contains(na) || na.contains(who.ifEmpty { "\u0000" })) &&
                (origBad || !badRx.containsMatchIn(it.name)) &&
                (if (ref != null) kotlin.math.abs(it.duration - ref) <= 8 else it.duration in 60..900)
        }.sortedByDescending { na.length >= 2 && norm(it.uploaderName.orEmpty()).contains(na) } // 가수 본인 채널 먼저
        for (c in cands.take(4)) {
            runCatching { StreamInfo.getInfo(yt, c.url) }.getOrNull()?.let { return song to it }
        }
        return null
    }
}
