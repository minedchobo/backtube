package org.schabi.newpipe.ytaccount

import android.content.Context
import android.util.Log
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.local.subscription.SubscriptionManager

/**
 * 귤튜브: 계정마다 따로인 구독 목록.
 * 예전엔 로그인한 계정의 구독을 앱 구독 목록에 '더하기'만 해서, 계정을 여러 개 돌려 쓰면 모든 계정 구독이 한데 모였다(1000개 넘게).
 * 이제 다른 계정으로 로그인하면 지금 목록을 그 전 계정 몫으로 보관(파일)하고, 새 계정 목록으로 바꾼다.
 * 그 계정으로 다시 로그인하면 보관한 목록 + 유튜브 구독이 돌아온다. (백그라운드 스레드에서 부를 것)
 */
object AccountSubs {
    private const val TAG = "AccountSubs"
    private const val PREFS = "bt_subs_owner"
    private const val NO_CHANNEL_KEY = "nochannel"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 지금 로그인한 계정을 가리키는 값 (채널 ID, 채널 없는 계정은 하나로 묶음) */
    fun ownerKey(c: Context): String? = when {
        !YtAccount.isLoggedIn(c) -> null
        YtAccount.noChannel(c) -> NO_CHANNEL_KEY
        else -> YtAccount.channelId(c) ?: YtAccount.channelTitle(c)
    }

    /** 이 구독 목록의 주인 (처음 쓰는 기기·옛 버전이면 null) */
    fun owner(c: Context): String? = prefs(c).getString("owner", null)

    /** 같은 구글 계정인데 채널이 새로 생긴 경우 등: 목록은 그대로 두고 주인 이름만 바꿈 */
    fun renameOwner(c: Context, from: String?, to: String?) {
        if (to != null && owner(c) == from) prefs(c).edit().putString("owner", to).apply()
    }

    private fun file(c: Context, key: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
        return File(File(c.filesDir, "bt_account_subs").apply { mkdirs() }, "$h.json")
    }

    private fun toJson(list: List<SubscriptionEntity>) = JSONArray().apply {
        list.forEach {
            put(
                JSONObject().put("s", it.serviceId).put("u", it.url).put("n", it.name ?: JSONObject.NULL)
                    .put("a", it.avatarUrl ?: JSONObject.NULL).put("d", it.description ?: JSONObject.NULL)
                    .put("c", it.subscriberCount ?: JSONObject.NULL).put("m", it.notificationMode)
            )
        }
    }

    private fun fromJson(a: JSONArray) = (0 until a.length()).mapNotNull { i ->
        val o = a.getJSONObject(i)
        val url = o.optString("u").ifEmpty { return@mapNotNull null }
        SubscriptionEntity(
            serviceId = o.optInt("s"),
            url = url,
            name = o.optString("n").takeIf { !o.isNull("n") },
            avatarUrl = o.optString("a").takeIf { !o.isNull("a") },
            subscriberCount = if (o.isNull("c")) null else o.optLong("c"),
            description = o.optString("d").takeIf { !o.isNull("d") }
        ).apply { notificationMode = o.optInt("m") }
    }

    private fun save(c: Context, key: String, list: List<SubscriptionEntity>) {
        val f = file(c, key)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(toJson(list).toString())
        if (!tmp.renameTo(f)) {
            f.writeText(toJson(list).toString())
            tmp.delete()
        }
    }

    private fun load(c: Context, key: String): List<SubscriptionEntity> =
        runCatching { fromJson(JSONArray(file(c, key).readText())) }.getOrDefault(emptyList())

    /**
     * 로그인 직후 부름. 다른 계정으로 바뀌었으면 지금 목록을 전 계정 몫으로 보관하고 새 계정 목록으로 바꿈.
     * → 바꿨으면 true. 처음 로그인(주인 없음)이면 지금 목록을 이 계정 것으로 삼음.
     */
    fun switchToCurrent(c: Context): Boolean {
        val now = ownerKey(c) ?: return false
        val prev = owner(c)
        prefs(c).edit().putString("owner", now).apply()
        // 같은 계정 (옛 버전은 채널 이름으로 기억했을 수 있음)
        if (prev == null || prev == now || prev == YtAccount.channelTitle(c)) return false
        val table = SubscriptionManager(c).subscriptionTable()
        val all = table.getAll().blockingFirst()
        save(c, prev, all)
        table.deleteAll()
        val mine = load(c, now)
        if (mine.isNotEmpty()) runCatching { table.upsertAll(mine) }.onFailure { Log.w(TAG, "restore", it) }
        Log.i(TAG, "switched subscriptions ${all.size} → ${mine.size}")
        return true
    }

    // ---- 이미 섞인 목록 정리 ----

    data class Foreign(val accountTitle: String, val accountCount: Int, val urls: List<String>, val total: Int)

    /** 지금 계정(채널 있음)이 유튜브에서 구독하지 않은 앱 구독(유튜브 채널만). 채널 없는 계정은 null */
    fun foreign(c: Context, api: YtApi): Foreign? {
        if (YtAccount.noChannel(c)) return null
        val ids = api.subscriptions().map { it.channelId }.toHashSet()
        val all = SubscriptionManager(c).subscriptionTable().getAll().blockingFirst()
        val urls = all.filter { it.serviceId == YtAccount.youtubeServiceId }
            .filter { val id = YtApi.channelIdFromUrl(it.url); id != null && id !in ids }
            .mapNotNull { it.url }
        return Foreign(YtAccount.channelTitle(c) ?: "", ids.size, urls, all.size)
    }

    /** 이 계정에서 한 번만 물어봄 */
    fun askedCleanup(c: Context) = prefs(c).getBoolean("asked_" + (ownerKey(c) ?: ""), false)

    fun markAsked(c: Context) = prefs(c).edit().putBoolean("asked_" + (ownerKey(c) ?: ""), true).apply()

    /** 지정한 구독을 빼고, 되돌릴 수 있게 빼기 전 목록을 보관 → 뺀 개수 */
    fun remove(c: Context, urls: Collection<String>): Int {
        val table = SubscriptionManager(c).subscriptionTable()
        val all = table.getAll().blockingFirst()
        save(c, "backup", all)
        val set = urls.toHashSet()
        var n = 0
        all.filter { it.url in set }.forEach { n += table.deleteSubscription(it.serviceId, it.url!!) }
        return n
    }

    /** 방금 정리한 것 되돌리기 (빠진 것만 다시 넣음) → 넣은 개수 */
    fun undoRemove(c: Context): Int {
        val table = SubscriptionManager(c).subscriptionTable()
        val have = table.getAll().blockingFirst().mapNotNull { it.url }.toHashSet()
        val back = load(c, "backup").filter { it.url !in have }
        if (back.isNotEmpty()) table.upsertAll(back)
        return back.size
    }
}
