package org.schabi.newpipe.backtube

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 귤튜브: 생방송·최초 공개의 실시간 채팅 읽기.
 * 유튜브 웹의 채팅 창(youtube.com/live_chat)과 같은 공개 요청 — 로그인 없음, 읽기만.
 *  1) live_chat 페이지에서 '실시간 채팅'(전체) 이어받기 값을 얻고
 *  2) get_live_chat 으로 새 메시지를 몇 초마다 받아 온다.
 * 모든 함수는 백그라운드 스레드에서 부를 것.
 */
object LiveChat {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0 Safari/537.36"
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    class Msg(
        val id: String,
        val author: String,
        val photo: String?,
        val text: String,
        /** 슈퍼챗 금액 (없으면 null) */
        val paid: String? = null,
        val paidColor: Int = 0,
        /** 안내 줄 (가입·환영 메시지 등) */
        val notice: Boolean = false,
    )

    class Start(val continuation: String, val clientVersion: String, val isReplay: Boolean, val first: List<Msg>)

    class Page(val msgs: List<Msg>, val next: String?, val waitMs: Long)

    /** 이 영상에 실시간 채팅이 있으면 시작 정보, 없으면(채팅 꺼짐·일반 영상) null. */
    fun start(videoId: String): Start? {
        val req = Request.Builder()
            .url("https://www.youtube.com/live_chat?v=$videoId&is_popout=1")
            .header("User-Agent", UA)
            .header("Accept-Language", "ko-KR,ko;q=0.9")
            .build()
        val html = http.newCall(req).execute().use { if (!it.isSuccessful) return null; it.body.string() }
        val data = Regex("""(?:window\["ytInitialData"]|var ytInitialData)\s*=\s*(\{.+?\});\s*</script>""")
            .find(html)?.groupValues?.get(1) ?: return null
        val lcr = JSONObject(data).optJSONObject("contents")?.optJSONObject("liveChatRenderer") ?: return null
        val ver = Regex(""""INNERTUBE_CLIENT_VERSION":"([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: "2.20261202.10.00"
        // 위쪽 메뉴: [주요 채팅, 실시간 채팅] → 모든 메시지가 나오는 '실시간 채팅'(마지막)
        val items = lcr.optJSONObject("header")?.optJSONObject("liveChatHeaderRenderer")
            ?.optJSONObject("viewSelector")?.optJSONObject("sortFilterSubMenuRenderer")
            ?.optJSONArray("subMenuItems")
        var cont: String? = null
        if (items != null && items.length() > 0) {
            cont = items.optJSONObject(items.length() - 1)?.optJSONObject("continuation")
                ?.optJSONObject("reloadContinuationData")?.optString("continuation")?.ifEmpty { null }
        }
        if (cont == null) cont = nextOf(lcr.optJSONArray("continuations")).first ?: return null
        return Start(cont, ver, lcr.optBoolean("isReplay"), parse(lcr.optJSONArray("actions")))
    }

    fun fetch(s: Start, continuation: String): Page {
        val body = JSONObject()
            .put("context", JSONObject().put("client", JSONObject()
                .put("clientName", "WEB").put("clientVersion", s.clientVersion)
                .put("hl", "ko").put("gl", "KR")))
            .put("continuation", continuation)
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/live_chat/get_live_chat?prettyPrint=false")
            .header("User-Agent", UA)
            .header("Origin", "https://www.youtube.com")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val json = http.newCall(req).execute().use {
            if (!it.isSuccessful) throw IllegalStateException("채팅 응답 오류 (${it.code})")
            JSONObject(it.body.string())
        }
        val lcc = json.optJSONObject("continuationContents")?.optJSONObject("liveChatContinuation")
            ?: return Page(emptyList(), null, 0)
        val (next, wait) = nextOf(lcc.optJSONArray("continuations"))
        return Page(parse(lcc.optJSONArray("actions")), next, wait)
    }

    private fun nextOf(arr: JSONArray?): Pair<String?, Long> {
        val c = arr?.optJSONObject(0) ?: return null to 0L
        for (k in c.keys()) {
            val o = c.optJSONObject(k) ?: continue
            val token = o.optString("continuation").ifEmpty { null } ?: continue
            return token to o.optLong("timeoutMs", 5000)
        }
        return null to 0L
    }

    private fun parse(actions: JSONArray?): List<Msg> {
        val out = ArrayList<Msg>()
        if (actions == null) return out
        for (i in 0 until actions.length()) {
            val a = actions.optJSONObject(i) ?: continue
            // 다시보기 형식이면 한 겹 더 싸여 있음
            val item = (a.optJSONObject("addChatItemAction")
                ?: a.optJSONObject("replayChatItemAction")?.optJSONArray("actions")?.optJSONObject(0)
                    ?.optJSONObject("addChatItemAction"))?.optJSONObject("item") ?: continue
            for (kind in item.keys()) {
                val r = item.optJSONObject(kind) ?: continue
                val id = r.optString("id")
                val author = r.optJSONObject("authorName")?.optString("simpleText").orEmpty()
                val photo = r.optJSONObject("authorPhoto")?.optJSONArray("thumbnails")?.let { t ->
                    t.optJSONObject(t.length() - 1)?.optString("url")
                }
                when (kind) {
                    "liveChatTextMessageRenderer" ->
                        out.add(Msg(id, author, photo, runs(r.optJSONObject("message"))))
                    "liveChatPaidMessageRenderer" -> out.add(Msg(
                        id, author, photo, runs(r.optJSONObject("message")),
                        paid = r.optJSONObject("purchaseAmountText")?.optString("simpleText").orEmpty(),
                        paidColor = r.optLong("bodyBackgroundColor", 0xFFFFCA28).toInt(),
                    ))
                    "liveChatPaidStickerRenderer" -> out.add(Msg(
                        id, author, photo, "스티커",
                        paid = r.optJSONObject("purchaseAmountText")?.optString("simpleText").orEmpty(),
                        paidColor = r.optLong("backgroundColor", 0xFFFFCA28).toInt(),
                    ))
                    "liveChatMembershipItemRenderer" -> out.add(Msg(
                        id, author, photo,
                        runs(r.optJSONObject("headerSubtext")).ifEmpty { "새 멤버" } +
                            runs(r.optJSONObject("message")).let { if (it.isEmpty()) "" else "\n$it" },
                        notice = true,
                    ))
                    "liveChatViewerEngagementMessageRenderer" ->
                        out.add(Msg(id, "", null, runs(r.optJSONObject("message")), notice = true))
                }
            }
        }
        return out
    }

    /** 글·이모지 조각 이어 붙이기. 유튜브 전용 그림 이모지는 :이름: 으로 */
    private fun runs(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText").ifEmpty { null }?.let { return it }
        val arr = o.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            if (r.has("text")) { sb.append(r.optString("text")); continue }
            val e = r.optJSONObject("emoji") ?: continue
            if (e.optBoolean("isCustomEmoji")) sb.append(e.optJSONArray("shortcuts")?.optString(0).orEmpty())
            else sb.append(e.optString("emojiId"))
        }
        return sb.toString()
    }
}
