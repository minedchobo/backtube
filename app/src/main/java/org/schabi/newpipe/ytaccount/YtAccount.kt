package org.schabi.newpipe.ytaccount

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit
import org.schabi.newpipe.backtube.DriveMusicSync
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.local.subscription.SubscriptionManager

/** 귤튜브: 구글(유튜브) 계정 연동 상태와 토큰. */
object YtAccount {
    private const val TAG = "YtAccount"
    private const val SCOPE = "https://www.googleapis.com/auth/youtube"
    private const val PREFS = "yt_account"

    val youtubeServiceId: Int get() = ServiceList.YouTube.serviceId

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isLoggedIn(c: Context) = prefs(c).getBoolean("logged_in", false)
    fun channelTitle(c: Context): String? = prefs(c).getString("channel_title", null)

    fun channelAvatar(c: Context): String? = prefs(c).getString("channel_avatar", null)

    fun saveLogin(c: Context, title: String, avatar: String?) = prefs(c).edit().putBoolean("logged_in", true).putString("channel_title", title)
        .putString("channel_avatar", avatar).apply()

    /** 유튜브 채널이 없는 구글 계정 (재생목록·좋아요는 이 기기에 저장) */
    fun noChannel(c: Context) = isLoggedIn(c) && channelTitle(c) == YtApi.NO_CHANNEL_TITLE

    @Volatile private var checkingChannel = false

    /**
     * 채널 이름·사진·채널 유무를 다시 확인 (로그인 때 한 번만 읽어서, 유튜브에서 채널을 새로 만들어도 '(채널 없음)'이 남았음).
     * 채널 없는 계정은 30초, 그 밖엔 6시간에 한 번. 바뀌었으면 [onChanged] (메인 스레드).
     */
    fun refreshChannel(c: Context, force: Boolean = false, onChanged: (() -> Unit)? = null) {
        val app = c.applicationContext
        if (!isLoggedIn(app) || checkingChannel) return
        val p = prefs(app)
        val gap = if (noChannel(app)) 30_000L else 6 * 3600_000L
        if (!force && System.currentTimeMillis() - p.getLong("channel_checked", 0) < gap) return
        checkingChannel = true
        Thread {
            try {
                val api = YtApi(tokenBlocking(app) ?: return@Thread)
                val (title, pic) = api.myChannel()
                p.edit().putLong("channel_checked", System.currentTimeMillis()).apply()
                if (title != channelTitle(app) || pic != channelAvatar(app) || api.lastChannelId != channelId(app)) {
                    val oldKey = AccountSubs.ownerKey(app)
                    saveLogin(app, title, pic)
                    saveChannelId(app, api.lastChannelId)
                    saveChannelCountry(app, api.lastChannelCountry)
                    // 같은 구글 계정 그대로 (채널만 새로 생김) → 구독 목록은 그대로 이 계정 것
                    AccountSubs.renameOwner(app, oldKey, AccountSubs.ownerKey(app))
                    Log.i(TAG, "channel info changed")
                    Handler(Looper.getMainLooper()).post { onChanged?.invoke() }
                }
            } catch (e: Exception) {
                Log.w(TAG, "refreshChannel", e)
            } finally {
                checkingChannel = false
            }
        }.start()
    }

    fun channelId(c: Context): String? = prefs(c).getString("channel_id", null)
    fun saveChannelId(c: Context, id: String?) = prefs(c).edit().putString("channel_id", id).apply()
    fun channelCountry(c: Context): String? = prefs(c).getString("channel_country", null)
    fun saveChannelCountry(c: Context, country: String?) = prefs(c).edit().putString("channel_country", country?.uppercase()).apply()

    /** 내 유튜브 채널 화면 열기 (유튜브 '내 페이지'처럼). */
    fun openMyChannel(a: android.app.Activity) {
        val id = channelId(a)
        if (id == null) {
            android.widget.Toast.makeText(a, "채널 정보를 다시 불러오려면 로그아웃 후 다시 로그인해 주세요", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        org.schabi.newpipe.util.NavigationHelper.openChannelFragmentUsingIntent(
            a,
            youtubeServiceId,
            YtApi.channelUrl(id),
            channelTitle(a) ?: ""
        )
    }

    fun logout(c: Context) = prefs(c).edit().clear().apply()

    /**
     * 기본 로그인 권한은 유튜브만. Drive 권한을 여기 섞으면 예전에 유튜브만 허락한 사용자는
     * 업데이트 뒤 화면 없이 토큰을 못 받아(hasResolution) 계정 기능이 모두 끊긴다.
     */
    fun request(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(SCOPE), Scope("https://www.googleapis.com/auth/youtube.force-ssl")))
        .build()

    /** 로그인할 때 묻는 권한 = 유튜브만 (Drive 는 동기화를 켤 때 따로). */
    fun loginRequest(): AuthorizationRequest = request()

    fun driveRequest(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(
            listOf(
                Scope(SCOPE),
                Scope("https://www.googleapis.com/auth/youtube.force-ssl"),
                Scope(DriveMusicSync.SCOPE)
            )
        )
        .build()

    /**
     * Drive(앱 전용 저장 공간) 권한이 있는 토큰. 허락받지 않았으면 null (화면을 띄우지 않음). 백그라운드 스레드에서만.
     */
    fun driveTokenBlocking(c: Context): String? {
        if (!isLoggedIn(c)) return null
        // Drive 만 따로 받은 토큰 (본인 구글 계정) — 유튜브 채널이 브랜드 계정이어도 됨
        WebLogin.driveAccessTokenBlocking(c)?.let { return it }
        if (WebLogin.hasLogin(c)) {
            return if (WebLogin.hasScopeBlocking(c, DriveMusicSync.SCOPE)) WebLogin.accessTokenBlocking(c) else null
        }
        val r = runCatching {
            Tasks.await(
                Identity.getAuthorizationClient(c.applicationContext).authorize(driveRequest()),
                20,
                TimeUnit.SECONDS
            )
        }.getOrNull() ?: return null
        return if (r.hasResolution()) null else r.accessToken
    }

    @Volatile private var appCtx: Context? = null
    @Volatile private var lastToken: String? = null

    /** 401 을 받았을 때: 저장해 둔 access token 을 버리고 새로 받음. (백그라운드 스레드) */
    fun refreshTokenBlocking(): String? {
        val c = appCtx ?: return null
        if (WebLogin.hasLogin(c)) WebLogin.invalidateAccess(c)
        else lastToken?.let { t -> runCatching { com.google.android.gms.auth.GoogleAuthUtil.clearToken(c, t) } }
        return tokenBlocking(c)
    }

    /** 백그라운드 스레드에서만 호출. 이미 허락받은 경우 화면 없이 새 토큰을 받는다. */
    fun tokenBlocking(c: Context): String? = tokenBlockingInner(c).also { lastToken = it }

    private fun tokenBlockingInner(c: Context): String? {
        appCtx = c.applicationContext
        if (!isLoggedIn(c)) return null
        // 웹 로그인(채널 선택 가능)으로 들어왔으면 그 토큰
        if (WebLogin.hasLogin(c)) {
            try {
                return WebLogin.accessTokenBlocking(c)
            } catch (e: WebLogin.Expired) {
                // 유튜브 앱처럼 휴대폰에 등록된 구글 계정으로 조용히 다시 이어 붙임 (같은 채널일 때만)
                val t = silentDeviceToken(c) ?: throw e
                Log.i(TAG, "web login expired → switched to device account (same channel)")
                WebLogin.clear(c)
                return t
            }
        }
        val r = Tasks.await(
            Identity.getAuthorizationClient(c.applicationContext).authorize(request()),
            20,
            TimeUnit.SECONDS
        )
        return if (r.hasResolution()) null else r.accessToken
    }

    /** 휴대폰 계정으로 화면 없이 받은 토큰. 지금 연결된 채널과 같을 때만 (브랜드 채널이면 다르니 안 씀). */
    @Volatile private var inSilent = false

    private fun silentDeviceToken(c: Context): String? = if (inSilent) null else runCatching {
        inSilent = true
        val r = Tasks.await(
            Identity.getAuthorizationClient(c.applicationContext).authorize(request()),
            20, TimeUnit.SECONDS
        )
        val t = if (r.hasResolution()) null else r.accessToken
        if (t == null) return@runCatching null
        val api = YtApi(t)
        api.myChannel()
        val want = channelId(c)
        if (want != null && api.lastChannelId != want) null else t
    }.getOrNull().also { inSilent = false }

    /** 계정 구독 → 앱 구독 목록에 없는 것만 추가. 추가한 개수 반환. (백그라운드 스레드) */
    fun importSubscriptions(c: Context, api: YtApi): Int {
        val manager = SubscriptionManager(c)
        val existing = manager.subscriptionTable().getAll().blockingFirst()
            .filter { it.serviceId == youtubeServiceId }
            .mapNotNull { YtApi.channelIdFromUrl(it.url) }
            .toHashSet()
        val existingUrls = manager.subscriptionTable().getAll().blockingFirst()
            .mapNotNull { it.url?.trimEnd('/') }.toHashSet()
        var added = 0
        for (s in api.subscriptions()) {
            val url = YtApi.channelUrl(s.channelId)
            // 같은 채널이 두 번 오거나(페이지 겹침) 주소 모양만 다른 경우도 건너뜀
            if (!existing.add(s.channelId) || !existingUrls.add(url)) continue
            val e = SubscriptionEntity(
                serviceId = youtubeServiceId,
                url = url,
                name = s.title,
                avatarUrl = s.thumbnail,
                description = s.description
            )
            // 하나가 겹쳐도 나머지는 계속 가져오기
            runCatching { manager.subscriptionTable().insert(e) }
                .onSuccess { added++ }
                .onFailure { Log.w(TAG, "skip duplicate subscription $url", it) }
        }
        return added
    }

    /** 앱에서 구독/구독취소를 누르면 계정에도 반영 (로그인했을 때만, 조용히 백그라운드). */
    fun pushSubscription(context: Context, serviceId: Int, url: String?, subscribe: Boolean) {
        val c = context.applicationContext
        if (!isLoggedIn(c) || serviceId != youtubeServiceId) return
        val channelId = YtApi.channelIdFromUrl(url) ?: return
        Thread {
            try {
                val token = tokenBlocking(c) ?: return@Thread
                val api = YtApi(token)
                if (subscribe) api.subscribe(channelId) else api.unsubscribe(channelId)
            } catch (e: Exception) {
                Log.w(TAG, "pushSubscription failed", e)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(c, "유튜브 계정에 구독 반영 실패: ${e.message}", Toast.LENGTH_LONG)
                        .show()
                }
            }
        }.start()
    }
}
