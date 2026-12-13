package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.DownloaderImpl
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.ytaccount.YtApi
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * 귤튜브 오프라인 모드.
 *  - 곡: 내가 '오프라인 저장'한 곡 + 나만의 믹스 곡 + 최근 들은 곡을 폰에 받아 둠 (가사도 같이)
 *  - 영상: 내가 저장한 영상(720p) + 취침 영상 몇 개(360p, 자동)
 *  - 인터넷이 끊기면 '오프라인 모드' — 음악·홈 탭에 저장해 둔 것만 보여 주고 그대로 재생
 * 자동 받기는 와이파이(요금 안 드는 망)에서만. 재생은 [localInfo] 가 저장 파일로 된 영상 정보를 만들어
 * ExtractorHelper.getStreamInfo 가 인터넷 대신 돌려줌 (플레이어·영상 화면은 그대로).
 */
object BtOffline {
    const val USER = "user"      // 내가 저장한 곡
    const val MIX = "mix"        // 나만의 믹스 (자동)
    const val RECENT = "recent"  // 최근 들은 곡 (자동)
    const val VIDEO = "video"    // 내가 저장한 영상
    const val SLEEP = "sleep"    // 취침 영상 (자동)
    private val VIDEO_REASONS = setOf(VIDEO, SLEEP)
    private val CAPS = mapOf(MIX to 40, RECENT to 30, SLEEP to 3)

    class Item(val id: String) {
        var title = ""
        var channel: String? = null
        var durationSec = 0L
        var audio: String? = null   // 파일 이름 (폴더 안)
        var video: String? = null
        var videoHeight = 0
        var thumb: String? = null
        val reasons = LinkedHashSet<String>()
        var savedAt = 0L
        var usedAt = 0L
        var lyricsTry = 0L
        fun video(): YtApi.Video {
            val t = thumb?.let { app?.let { c -> File(dir(c), it) } }?.takeIf { it.isFile }?.let { Uri.fromFile(it).toString() }
            return YtApi.Video(id, title, channel, t)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var app: Context? = null
    private var items: LinkedHashMap<String, Item>? = null
    // 내가 누른 것·지금 듣는 곡이 자동 믹스 받기보다 먼저 (번호가 작을수록 먼저)
    private class Job(val prio: Int, val seq: Long, val r: Runnable) : Runnable, Comparable<Job> {
        override fun run() = r.run()
        override fun compareTo(other: Job) = compareValuesBy(this, other, { it.prio }, { it.seq })
    }
    private var seq = 0L
    private val pool = java.util.concurrent.ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
        java.util.concurrent.PriorityBlockingQueue<Runnable>()) { r -> Thread(r, "bt-offline").apply { priority = Thread.MIN_PRIORITY } }
    private fun run(prio: Int, r: Runnable) = pool.execute(Job(prio, synchronized(pool) { seq++ }, r))
    private val queued = HashSet<String>()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    @Volatile var offline = false
        private set
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val frames = CopyOnWriteArrayList<View>()

    private fun dir(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, "offline").apply { mkdirs() }
    private fun lyricsDir(c: Context) = File(dir(c), "lyrics").apply { mkdirs() }

    // ───────────── 인터넷 상태 ─────────────

    @JvmStatic
    fun init(c: Context) {
        if (app != null) return
        val ctx = c.applicationContext
        app = ctx
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        // 켜질 때는 '연결됨'으로 보고 실제로 닿는지만 확인 (백그라운드로 켜졌을 땐 activeNetwork 가 잠깐 null 이라
        // 그걸 믿으면 와이파이가 멀쩡한데 오프라인 모드로 굳어 버림)
        probe(force = true)
        // 망이 바뀌는 순간(와이파이 → 데이터)에 잠깐 깜빡이지 않게 0.8초 뒤 실제로 닿는지 확인
        // (신호 세기만 바뀌어도 불리므로, 망이 사라졌거나 오프라인일 때만 바로 · 그 외엔 20초에 한 번)
        val check = Runnable { probe(force = offline || cm.activeNetwork == null) }
        fun later() { main.removeCallbacks(check); main.postDelayed(check, 800) }
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = later()
                override fun onLost(network: Network) = later()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = later()
                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = later()
            })
        }
        // (따로 주기적으로 확인하지 않음 — 받기 실패(netError)·재생 끊김 때만 확인해서 배터리·데이터 아낌)
        // 켜질 때 한 번: 취침 영상 채우기 등
        main.postDelayed({ autoSync(ctx) }, 20_000)
    }

    // 와이파이는 붙어 있는데 인터넷이 안 되는 때(공유기 고장·로그인 필요한 와이파이·앱만 막힘)도 있어서
    // 유튜브에 직접 닿는지 확인. 오프라인인 동안엔 15초마다 다시 확인 → 돌아오면 원래 화면
    private val probeHttp = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
    @Volatile private var probing = false
    @Volatile private var lastProbe = 0L
    private val reprobe = Runnable { probe(force = true) }
    private fun shown() = frames.any { it.isShown }

    private fun reach(url: String) = runCatching {
        probeHttp.newCall(Request.Builder().url(url).header("User-Agent", DownloaderImpl.USER_AGENT).build())
            .execute().use { it.code in 200..399 }
    }.onFailure { android.util.Log.i("BtOffline", "probe $url: ${it.javaClass.simpleName}") }.getOrDefault(false)

    private fun playingNow() = runCatching {
        org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull?.let { !it.isStopped && it.isPlaying } == true
    }.getOrDefault(false)

    /** 인터넷이 실제로 되는지 확인 (백그라운드). force 가 아니면 20초 안에 다시 하지 않음 */
    @JvmStatic
    fun probe(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (probing || (!force && now - lastProbe < 20_000)) return
        // 앱을 나갔고 아무것도 안 틀고 있으면 확인하지 않음 (절전 중엔 인터넷이 막혀 있어 '오프라인'으로 잘못 봄)
        // → 다시 앱을 열면 화면이 뜰 때 확인함
        if (!BtAutoUpdate.foreground && !playingNow()) return
        probing = true
        lastProbe = now
        Thread({
            // 한 번 늦었다고 오프라인으로 바꾸지 않음: 유튜브 → 구글 연결 확인 → 2초 뒤 유튜브 다시, 셋 다 안 될 때만
            // (망이 아예 없으면 셋 다 바로 실패해서 2초 남짓이면 판단)
            val ok = reach(YT_204) || reach(GOOGLE_204) || run { Thread.sleep(2000); reach(YT_204) }
            probing = false
            set(!ok)
            main.removeCallbacks(reprobe)
            // 오프라인인 동안 화면이 떠 있으면 10초마다 다시 (안 보이면 쉬었다가 화면이 다시 뜰 때 확인)
            if (!ok && shown()) main.postDelayed(reprobe, 10_000)
        }, "bt-offline-probe").start()
    }

    /** 앱 어디서든 서버 응답을 받았으면 인터넷은 되는 것 → 오프라인 모드를 바로 풂 (DownloaderImpl) */
    @JvmStatic
    fun sawResponse() {
        if (offline) set(false)
    }

    private var retryN = 0
    private var retryLast = 0L
    private var retryTask: Runnable? = null

    /** 재생이 인터넷 문제로 끊겼을 때: 1초 → 2초 → 4초 … (최대 30초) 뒤 다시. 1분 넘게 조용했으면 처음부터 */
    @JvmStatic
    fun retryPlayback(r: Runnable) {
        val now = System.currentTimeMillis()
        if (now - retryLast > 60_000) retryN = 0
        retryLast = now
        val wait = minOf(30_000L, 1000L shl minOf(retryN, 5))
        retryN++
        retryTask?.let { main.removeCallbacks(it) }
        probe()
        val t = Runnable { retryTask = null; runCatching { r.run() } }
        retryTask = t
        main.postDelayed(t, wait)
    }

    /** 영상 정보 받기가 인터넷 문제로 실패했을 때 (ExtractorHelper) */
    @JvmStatic
    fun netError(e: Throwable?) {
        var t = e
        while (t != null) {
            if (t is java.io.IOException) { probe(); return }
            t = t.cause
        }
    }

    private fun set(off: Boolean) {
        if (offline == off) return
        offline = off
        main.post {
            // 앱을 보고 있을 때만 알려 줌 — 앱을 나간 뒤(폰이 절전으로 인터넷을 막을 때)에도 '오프라인 모드'가 떴었음
            if (BtAutoUpdate.foreground) {
                app?.let { Toast.makeText(it, if (off) "오프라인 모드: 저장해 둔 곡·영상만 볼 수 있어요" else "다시 연결됐어요", Toast.LENGTH_SHORT).show() }
            }
            listeners.forEach { runCatching { it() } }
            if (!off) app?.let { autoSync(it) }
        }
    }

    private fun changed() = main.post { listeners.forEach { runCatching { it() } } }

    private fun metered(c: Context) = runCatching {
        c.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true
    }.getOrDefault(true)

    // ───────────── 목록 (index.json) ─────────────

    private fun load(c: Context): LinkedHashMap<String, Item> = synchronized(lock) {
        items?.let { return it }
        val m = LinkedHashMap<String, Item>()
        runCatching {
            val arr = JSONArray(File(dir(c), "index.json").readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val it = Item(o.getString("id"))
                it.title = o.optString("title")
                it.channel = o.optString("channel").ifBlank { null }
                it.durationSec = o.optLong("dur")
                it.audio = o.optString("audio").ifBlank { null }
                it.video = o.optString("video").ifBlank { null }
                it.videoHeight = o.optInt("vh")
                it.thumb = o.optString("thumb").ifBlank { null }
                o.optJSONArray("reasons")?.let { r -> for (k in 0 until r.length()) it.reasons.add(r.getString(k)) }
                it.savedAt = o.optLong("saved")
                it.usedAt = o.optLong("used")
                m[it.id] = it
            }
        }
        items = m
        m
    }

    private fun save(c: Context) = synchronized(lock) {
        val arr = JSONArray()
        load(c).values.forEach { it ->
            arr.put(JSONObject().put("id", it.id).put("title", it.title).put("channel", it.channel ?: "")
                .put("dur", it.durationSec).put("audio", it.audio ?: "").put("video", it.video ?: "")
                .put("vh", it.videoHeight).put("thumb", it.thumb ?: "")
                .put("reasons", JSONArray(it.reasons.toList())).put("saved", it.savedAt).put("used", it.usedAt))
        }
        val tmp = File(dir(c), "index.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(File(dir(c), "index.json"))
    }

    private fun ready(c: Context, it: Item) = it.audio?.let { a -> File(dir(c), a).isFile } == true
    private fun videoReady(c: Context, it: Item) = ready(c, it) && it.video?.let { v -> File(dir(c), v).isFile } == true

    /** 탭에 보일 목록 (받기 끝난 것만) */
    fun list(c: Context, reason: String): List<Item> = synchronized(lock) {
        load(c).values.filter { reason in it.reasons && (if (reason in VIDEO_REASONS) videoReady(c, it) else ready(c, it)) }
            .sortedByDescending { if (reason == RECENT) it.usedAt else it.savedAt }
    }

    fun isSaved(c: Context, id: String?, reason: String) = id != null && synchronized(lock) { load(c)[id]?.reasons?.contains(reason) == true }

    // ───────────── 재생: 저장 파일로 된 영상 정보 ─────────────

    /** 저장해 둔 곡·영상이면 그 파일로 된 StreamInfo, 아니면 null */
    @JvmStatic
    fun localInfo(url: String?): StreamInfo? {
        val c = app ?: return null
        val id = YtApi.videoIdFromUrl(url) ?: return null
        val it = synchronized(lock) { load(c)[id] } ?: return null
        if (!ready(c, it)) return null
        return runCatching {
            val d = dir(c)
            val info = StreamInfo(0, url, url, StreamType.VIDEO_STREAM, id, it.title, 0)
            info.uploaderName = it.channel ?: ""
            info.uploaderUrl = ""
            info.duration = it.durationSec
            info.description = Description.EMPTY_DESCRIPTION
            it.thumb?.let { t -> File(d, t) }?.takeIf { f -> f.isFile }?.let { f ->
                info.thumbnails = listOf(Image(Uri.fromFile(f).toString(), Image.HEIGHT_UNKNOWN, Image.WIDTH_UNKNOWN, Image.ResolutionLevel.MEDIUM))
            }
            val af = File(d, it.audio!!)
            info.audioStreams = listOf(AudioStream.Builder().setId("bt-offline-a")
                .setContent(Uri.fromFile(af).toString(), true)
                .setMediaFormat(if (af.name.endsWith(".webm")) MediaFormat.WEBMA_OPUS else MediaFormat.M4A)
                .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP).setAverageBitrate(128).build())
            info.videoStreams = emptyList()
            if (videoReady(c, it)) {
                info.videoOnlyStreams = listOf(VideoStream.Builder().setId("bt-offline-v")
                    .setContent(Uri.fromFile(File(d, it.video!!)).toString(), true)
                    .setIsVideoOnly(true).setResolution("${it.videoHeight.takeIf { h -> h > 0 } ?: 360}p")
                    .setMediaFormat(MediaFormat.MPEG_4).setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP).build())
            } else info.videoOnlyStreams = emptyList()
            info
        }.getOrNull()
    }

    /** 인터넷이 없으면 저장 파일로 바로 (ExtractorHelper 가 부름) */
    @JvmStatic
    fun useLocalNow(): Boolean = offline

    // ───────────── 재생이 막힌 곡: 파일로 받아서 자동 재생 ─────────────

    /** 받아서 살린 곡 (이 곡은 인터넷이 돼도 저장 파일로 재생) */
    private val rescued = java.util.Collections.synchronizedSet(HashSet<String>())

    @JvmStatic
    fun preferLocal(url: String?): Boolean = YtApi.videoIdFromUrl(url)?.let { it in rescued } == true

    /** 지금 받는 곡 id 와 진행(0..100, 모르면 -1). 화면이 '재생을 기다리는 중… N%' 로 보여 줌 */
    @Volatile @JvmStatic var rescueId: String? = null
        private set
    @Volatile @JvmStatic var rescuePct = -1
        private set
    private val rescueListeners = CopyOnWriteArrayList<Runnable>()
    @JvmStatic fun onRescue(r: Runnable) { rescueListeners.add(r) }
    @JvmStatic fun offRescue(r: Runnable) { rescueListeners.remove(r) }
    private fun rescueChanged() = main.post { rescueListeners.forEach { runCatching { it.run() } } }
    @JvmStatic fun rescueText(): String? = rescueId?.let { if (rescuePct >= 0) "재생을 기다리는 중… $rescuePct%" else "재생을 기다리는 중…" }

    private val tried = HashMap<String, Long>()
    private const val RESCUE_NOTIF = 0x6274

    /**
     * 재생 중 스트림이 막힘(403·형식 오류 등) → 소리 파일을 조각으로 받아 두고 다 받으면 [done] (그 자리에서 다시 재생).
     * 같은 곡은 10분에 한 번만. 시작했으면 true (호출한 쪽은 넘기지 말고 기다림).
     */
    @JvmStatic
    fun rescuePlayback(c: Context, url: String, title: String?, done: Runnable, fail: Runnable): Boolean {
        val ctx = c.applicationContext
        init(ctx)
        if (offline) return false
        val id = YtApi.videoIdFromUrl(url) ?: return false
        val now = System.currentTimeMillis()
        synchronized(tried) {
            if (rescueId != null) return rescueId == id
            if (now - (tried[id] ?: 0L) < 10 * 60_000) return false
            tried[id] = now
        }
        rescueId = id
        rescuePct = -1
        val name = title?.takeIf { it.isNotBlank() } ?: "곡"
        val nm = androidx.core.app.NotificationManagerCompat.from(ctx)
        val nb = androidx.core.app.NotificationCompat.Builder(ctx, ctx.getString(R.string.notification_channel_id))
            .setSmallIcon(R.drawable.ic_newpipe_triangle_white)
            .setContentTitle("'$name' 받는 중")
            .setContentText("바로 재생이 안 돼서 받아서 틀어 드려요")
            .setOnlyAlertOnce(true).setOngoing(true).setSilent(true)
            .setProgress(100, 0, true)
        fun notify(b: androidx.core.app.NotificationCompat.Builder) = runCatching {
            @Suppress("MissingPermission") nm.notify(RESCUE_NOTIF, b.build())
        }
        notify(nb)
        rescueChanged()
        Toast.makeText(ctx, "'$name' 받아서 곧 자동으로 재생돼요", Toast.LENGTH_SHORT).show()
        Thread({
            var ok = false
            runCatching {
                val info = BtStreamRescue.load(0, url)
                val d = dir(ctx)
                val auds = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                val orig = auds.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }.ifEmpty { auds }
                val a = orig.maxByOrNull { it.averageBitrate } ?: return@runCatching // 가장 좋은 음질
                val audioName = "$id.${if (a.format == MediaFormat.M4A) "m4a" else "webm"}"
                var lastPct = -1
                var lastAt = 0L
                if (!download(a.content, File(d, audioName)) { pos, total ->
                        val p = if (total > 0) (pos * 100 / total).toInt().coerceIn(0, 100) else -1
                        val t = System.currentTimeMillis()
                        if (p != lastPct && (t - lastAt > 300 || p == 100)) {
                            lastPct = p; lastAt = t
                            rescuePct = p
                            rescueChanged()
                            notify(nb.setProgress(100, p.coerceAtLeast(0), p < 0).setContentText("재생을 기다리는 중… ${p.coerceAtLeast(0)}%"))
                        }
                    }) return@runCatching
                var thumbName: String? = "$id.jpg"
                val th = info.thumbnails.filter { it.height in 1..480 }.maxByOrNull { it.height } ?: info.thumbnails.firstOrNull()
                if (th == null || !runCatching { download(th.url, File(d, thumbName!!), chunked = false) }.getOrDefault(false)) thumbName = null
                val t = System.currentTimeMillis()
                synchronized(lock) {
                    val m = load(ctx)
                    val it = m.getOrPut(id) { Item(id).apply { savedAt = t } }
                    if (it.title.isBlank()) it.title = title?.takeIf { s -> s.isNotBlank() } ?: info.name
                    if (it.channel == null) it.channel = info.uploaderName
                    it.durationSec = info.duration
                    it.audio = audioName
                    if (thumbName != null) it.thumb = thumbName
                    it.reasons.add(RECENT)
                    it.usedAt = t
                    save(ctx)
                }
                rescued.add(id)
                changed()
                ok = true
            }
            main.post {
                rescueId = null
                rescuePct = -1
                rescueListeners.forEach { runCatching { it.run() } }
                runCatching { nm.cancel(RESCUE_NOTIF) }
                if (ok) runCatching { done.run() } else {
                    Toast.makeText(ctx, "'$name' 받기에도 실패해서 다음 곡으로 넘겨요", Toast.LENGTH_SHORT).show()
                    runCatching { fail.run() }
                }
            }
        }, "bt-rescue").apply { priority = Thread.NORM_PRIORITY }.start()
        return true
    }

    // ───────────── 가사 (곡과 함께 저장 — 오프라인에서도 똑같이) ─────────────

    /** 저장 형식·찾는 방식이 바뀌면 올림 → 예전에 찾아 둔 가사(엉뚱한 곡·어긋난 시간일 수 있음)는 인터넷이 되면 다시 찾음 */
    private const val LYRICS_V = 3

    fun loadLyrics(id: String): BtLyrics.Lyrics? {
        val c = app ?: return null
        return runCatching {
            val f = File(lyricsDir(c), "$id.json")
            if (!f.isFile) return null
            val o = JSONObject(f.readText())
            if (o.optInt("v") < LYRICS_V && !offline) return null
            val arr = o.getJSONArray("lines")
            val lines = (0 until arr.length()).map { i -> arr.getJSONArray(i).let { BtLyrics.Line(it.getLong(0), it.getString(1)) } }
            BtLyrics.Lyrics(lines, o.optBoolean("synced"), o.optString("source"))
        }.getOrNull()
    }

    fun saveLyrics(id: String, l: BtLyrics.Lyrics) {
        val c = app ?: return
        runCatching {
            val arr = JSONArray()
            l.lines.forEach { arr.put(JSONArray().put(it.ms).put(it.text)) }
            File(lyricsDir(c), "$id.json").writeText(JSONObject().put("v", LYRICS_V).put("synced", l.synced).put("source", l.source).put("lines", arr).toString())
            // 가사는 작지만 끝없이 쌓이지 않게 (저장한 곡 가사는 남김)
            val files = lyricsDir(c).listFiles() ?: return
            if (files.size > 800) {
                val keep = synchronized(lock) { load(c).keys.toSet() }
                files.filter { it.nameWithoutExtension !in keep }.sortedBy { it.lastModified() }.take(files.size - 600).forEach { it.delete() }
            }
        }
    }

    fun dropLyrics(id: String) { app?.let { runCatching { File(lyricsDir(it), "$id.json").delete() } } }

    // ───────────── 받기 ─────────────

    /** 곡·영상을 받아 두라고 맡김. manual = 내가 누른 것 (데이터여도 받음, 다 되면 알려 줌) */
    fun want(c: Context, v: YtApi.Video, reason: String, durationSec: Long = 0, manual: Boolean = false) {
        val ctx = c.applicationContext
        init(ctx)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val m = load(ctx)
            val it = m[v.id]
            if (it != null) {
                val had = reason in it.reasons
                it.reasons.add(reason)
                if (reason == RECENT) it.usedAt = now
                if (!had && reason != RECENT) it.savedAt = now
                val done = if (reason in VIDEO_REASONS) videoReady(ctx, it) else ready(ctx, it)
                if (done && had && reason != RECENT) {
                    if (manual) toast(ctx, "이미 저장돼 있어요")
                    return
                }
                if (done) {
                    save(ctx); prune(ctx); changed()
                    if (manual) toast(ctx, "이미 저장돼 있어요")
                    return
                }
            }
        }
        if (!manual && (offline || metered(ctx) || lowSpace(ctx))) return
        val key = v.id + ":" + (reason in VIDEO_REASONS)
        synchronized(queued) { if (!queued.add(key)) { if (manual) toast(ctx, "받는 중이에요"); return } }
        if (manual) toast(ctx, "오프라인 저장을 시작했어요")
        val prio = when { manual -> 0; reason == RECENT -> 1; reason == MIX -> 3; else -> 2 }
        run(prio) {
            try {
                val ok = runCatching { fetch(ctx, v, reason, durationSec) }.onFailure { android.util.Log.w("BtOffline", "fetch ${v.id}", it) }.getOrDefault(false)
                if (manual) toast(ctx, if (ok) "오프라인 저장 완료: ${v.title.take(24)}" else "저장하지 못했어요. 인터넷을 확인해 주세요")
            } finally {
                synchronized(queued) { queued.remove(key) }
            }
        }
    }

    private fun lowSpace(c: Context) = runCatching { dir(c).usableSpace < 1_500L * 1024 * 1024 }.getOrDefault(true)

    private fun toast(c: Context, s: String) = main.post { Toast.makeText(c, s, Toast.LENGTH_SHORT).show() }

    private fun fetch(c: Context, v: YtApi.Video, reason: String, durationHint: Long): Boolean {
        if (offline) return false
        val url = v.url
        val info = StreamInfo.getInfo(NewPipe.getService(0), url)
        if (reason == SLEEP && info.duration > 3 * 3600) return false
        val d = dir(c)
        val wantVideo = reason in VIDEO_REASONS
        val existing = synchronized(lock) { load(c)[v.id] }
        // 소리 (원래 언어 트랙, 가장 좋은 음질 — 취침 영상만 작은 m4a)
        var audioName = existing?.audio?.takeIf { File(d, it).isFile }
        if (audioName == null) {
            val auds = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            val orig = auds.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }.ifEmpty { auds }
            // 취침 영상은 길어서 낮은 음질로 (3시간에 60MB → 약 20MB)
            val m4a = orig.filter { it.format == MediaFormat.M4A }
            val a = (if (reason == SLEEP) m4a.minByOrNull { it.averageBitrate } else orig.maxByOrNull { it.averageBitrate })
                ?: orig.maxByOrNull { it.averageBitrate } ?: return false
            val ext = if (a.format == MediaFormat.M4A) "m4a" else "webm"
            audioName = "${v.id}.$ext"
            if (!download(a.content, File(d, audioName))) return false
        }
        // 영상 (소리 없는 화면만 — 위 소리와 같이 재생됨). 내가 저장 = 720p, 취침 = 360p
        var videoName = existing?.video?.takeIf { File(d, it).isFile }
        var vh = existing?.videoHeight ?: 0
        if (wantVideo && videoName == null) {
            val target = if (reason == VIDEO) 720 else 360
            val vids = info.videoOnlyStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format == MediaFormat.MPEG_4 && res(it) in 1..target }
            val avc = vids.filter { it.codec?.startsWith("avc") == true }.ifEmpty { vids }
            val vs = avc.maxByOrNull { res(it) } ?: return false
            videoName = "${v.id}.v.mp4"
            vh = res(vs)
            if (!download(vs.content, File(d, videoName))) return false
        }
        // 썸네일
        var thumbName = existing?.thumb?.takeIf { File(d, it).isFile }
        if (thumbName == null) {
            val t = info.thumbnails.filter { it.height in 1..480 }.maxByOrNull { it.height } ?: info.thumbnails.firstOrNull()
            if (t != null) { thumbName = "${v.id}.jpg"; if (!download(t.url, File(d, thumbName), chunked = false)) thumbName = null }
        }
        // 가사 (곡이면) — 온라인 때와 같은 방법으로 찾아 저장해 둠
        if (!wantVideo && loadLyrics(v.id) == null) {
            runCatching { BtLyrics.get(c, v.id, v.title, v.channel ?: info.uploaderName, info.duration.takeIf { it > 0 } ?: durationHint, info.name) }
        }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val m = load(c)
            val it = m.getOrPut(v.id) { Item(v.id).apply { savedAt = now } }
            it.title = v.title.ifBlank { info.name }
            it.channel = v.channel ?: info.uploaderName
            it.durationSec = info.duration
            it.audio = audioName
            if (videoName != null) { it.video = videoName; it.videoHeight = vh }
            it.thumb = thumbName
            it.reasons.add(reason)
            if (reason == RECENT) it.usedAt = now
            save(c)
            prune(c)
        }
        changed()
        return true
    }

    /** 화질 이름의 숫자 ('720p60' → 720). 와이드 영상은 실제 높이가 534 처럼 작음 */
    private fun res(v: VideoStream) = Regex("[0-9]+").find(v.resolution ?: "")?.value?.toIntOrNull() ?: v.height

    /** 다른 곳(알람음 만들기 등)에서 쓰는 받기 */
    internal fun downloadTo(url: String, out: File): Boolean = download(url, out)

    /** 유튜브 주소를 조각(8MB)씩 받기 — 한 번에 받으면 아주 느려짐 */
    private fun download(url: String, out: File, chunked: Boolean = true, progress: ((Long, Long) -> Unit)? = null): Boolean {
        val tmp = File(out.path + ".part")
        tmp.delete()
        FileOutputStream(tmp).use { os ->
            if (!chunked) {
                http.newCall(Request.Builder().url(url).header("User-Agent", DownloaderImpl.USER_AGENT).build()).execute().use { r ->
                    if (!r.isSuccessful) return false
                    r.body.byteStream().copyTo(os)
                }
            } else {
                var pos = 0L
                var total = -1L
                val chunk = 8L * 1024 * 1024
                while (total < 0 || pos < total) {
                    if (offline) return false
                    val req = Request.Builder().url(url)
                        .header("User-Agent", DownloaderImpl.USER_AGENT)
                        .header("Range", "bytes=$pos-${pos + chunk - 1}").build()
                    http.newCall(req).execute().use { r ->
                        if (r.code != 206 && r.code != 200) return false
                        if (total < 0) total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                            ?: r.body.contentLength().takeIf { it > 0 } ?: return false
                        var n = 0L
                        val buf = ByteArray(64 * 1024)
                        r.body.byteStream().use { ins ->
                            while (true) {
                                val k = ins.read(buf)
                                if (k < 0) break
                                os.write(buf, 0, k)
                                n += k
                                progress?.invoke(pos + n, total)
                            }
                        }
                        if (n <= 0) return false
                        pos += n
                        if (r.code == 200) total = pos
                    }
                }
            }
        }
        out.delete()
        return tmp.renameTo(out)
    }

    /** 자동으로 받은 것은 개수를 넘으면 오래된 것부터 지움 (내가 저장한 건 그대로) */
    private fun prune(c: Context) = synchronized(lock) {
        val m = load(c)
        for ((reason, cap) in CAPS) {
            val list = m.values.filter { reason in it.reasons }.sortedByDescending { if (reason == RECENT) it.usedAt else it.savedAt }
            list.drop(cap).forEach { it.reasons.remove(reason) }
        }
        val d = dir(c)
        for (it in m.values.toList()) {
            if (it.reasons.none { r -> r in VIDEO_REASONS } && it.video != null) { File(d, it.video!!).delete(); it.video = null }
            if (it.reasons.isEmpty()) {
                listOfNotNull(it.audio, it.thumb).forEach { f -> File(d, f).delete() }
                m.remove(it.id)
            }
        }
        save(c)
    }

    /** 저장 지우기 (그 이유만) */
    fun remove(c: Context, id: String, reason: String) {
        synchronized(lock) { load(c)[id]?.reasons?.remove(reason); prune(c) }
        changed()
    }

    // ───────────── 자동 받기 ─────────────

    /** 나만의 믹스가 만들어지면 앞쪽 곡들 */
    fun mix(c: Context, songs: List<YtApi.Video>) {
        if (!enabled(c)) return
        songs.take(12).forEach { want(c, it, MIX) }
    }

    private val playedOnce = HashSet<String>()

    /** 듣는 중 (BtAudio 가 0.1초마다): 20초 넘게 들은 곡 = 최근 곡, 수면 타이머·취침 영상 = 취침 영상 */
    @JvmStatic
    fun played(c: Context, q: org.schabi.newpipe.player.playqueue.PlayQueue, posMs: Long, music: Boolean, sleep: Boolean) {
        if (offline || posMs < 20_000) return
        val item = q.item ?: return
        val id = YtApi.videoIdFromUrl(item.url) ?: return
        val reason = when {
            music -> RECENT
            posMs >= 60_000 && (sleep || sleepTitle(item.title)) -> SLEEP
            else -> return
        }
        if (!playedOnce.add("$id:$reason")) return
        if (!enabled(c)) return
        want(c, YtApi.Video(id, item.title, item.uploader, item.thumbnails.lastOrNull()?.url), reason, item.duration)
    }

    private val sleepRx = Regex("(?i)수면|취침|잠이 ?오는|잠잘|숙면|자장가|빗소리|백색 ?소음|asmr|sleep|rain sounds?|white noise|lullaby|睡眠")
    fun sleepTitle(t: String?) = t != null && sleepRx.containsMatchIn(t)

    private var lastSleepFill = 0L

    /** 와이파이일 때: 취침 영상이 2개보다 적으면 몇 개 채움 */
    fun autoSync(c: Context) {
        if (offline || !enabled(c) || metered(c)) return
        val now = System.currentTimeMillis()
        // 인터넷이 끊겨 가사를 못 받은 곡: 다시 찾아 둠 (12시간에 한 번)
        val noLyrics = synchronized(lock) {
            load(c).values.filter { it.audio != null && it.reasons.any { r -> r !in VIDEO_REASONS } && now - it.lyricsTry > 12 * 3600_000L }
                .filter { !File(lyricsDir(c), it.id + ".json").isFile }
                .onEach { it.lyricsTry = now }
        }
        noLyrics.forEach { it -> run(4) { if (!offline) runCatching { BtLyrics.get(c, it.id, it.title, it.channel, it.durationSec) } } }
        if (now - lastSleepFill < 6 * 3600_000L) return
        if (list(c, SLEEP).size >= 2) return
        lastSleepFill = now
        run(2) {
            runCatching {
                val s = NewPipe.getService(0)
                val res = SearchInfo.getInfo(s, s.searchQHFactory.fromQuery("수면 빗소리 잠 잘오는", listOf("videos"), ""))
                res.relatedItems.filterIsInstance<StreamInfoItem>()
                    .filter { it.duration in 1200..3 * 3600 }
                    .take(2)
                    .forEach { want(c, YtApi.Video(YtApi.videoIdFromUrl(it.url) ?: return@forEach, it.name, it.uploaderName, null), SLEEP, it.duration) }
            }
        }
    }

    const val KEY_AUTO = "bt_offline_auto"
    private const val YT_204 = "https://www.youtube.com/generate_204"
    private const val GOOGLE_204 = "https://connectivitycheck.gstatic.com/generate_204"
    fun enabled(c: Context) = androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).getBoolean(KEY_AUTO, true)

    // ───────────── 화면: 오프라인일 때 음악·홈 탭 위에 덮는 목록 ─────────────

    /** 탭 화면을 감싸서, 오프라인이면 저장 목록을 위에 덮음 */
    fun wrap(a: Activity, inner: View, music: Boolean): View {
        init(a)
        val frame = FrameLayout(a)
        frame.addView(inner, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        var panel: View? = null
        val refresh: () -> Unit = {
            panel?.let { frame.removeView(it) }
            panel = null
            if (offline) {
                panel = buildPanel(a, music).also { frame.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
            }
        }
        frame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { listeners.add(refresh); frames.add(frame); refresh(); probe(force = offline) }
            override fun onViewDetachedFromWindow(v: View) { listeners.remove(refresh); frames.remove(frame) }
        })
        // 다른 앱에 갔다가 돌아왔을 때 오프라인으로 남아 있으면 바로 다시 확인
        frame.viewTreeObserver.addOnWindowFocusChangeListener { has -> if (has && offline) probe(force = true) }
        return frame
    }

    private fun dp(c: Context, v: Int) = BtUi.dp(c, v)

    private fun buildPanel(a: Activity, music: Boolean): View {
        val c: Context = a
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 120)) }
        val bg = c.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground)).let { t -> t.getDrawable(0).also { t.recycle() } }
        val scroll = ScrollView(c).apply {
            if (bg != null) background = bg else setBackgroundColor(ThemeHelper.resolveColorFromAttr(c, android.R.attr.colorBackground))
            isClickable = true // 뒤 화면을 못 누르게
            addView(BtUi.centered(c, col, maxDp = 900, wrapHeight = true))
        }
        val badge = BtUi.text(c, "오프라인 모드", 13f, bold = true).apply {
            setTextColor(0xFF1A1A1A.toInt())
            background = BtUi.rounded(0xFFFFB74D.toInt(), dp(c, 12).toFloat())
            setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4))
        }
        col.addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        col.addView(BtUi.text(c, if (music) "저장해 둔 곡" else "저장해 둔 영상", 24f, bold = true).apply { setPadding(0, dp(c, 10), 0, 0) })
        col.addView(BtUi.text(c, "인터넷이 없어서 폰에 받아 둔 것만 보여요. 연결되면 원래 화면으로 돌아가요.", 14f, alpha = 0.7f).apply { setPadding(0, dp(c, 4), 0, dp(c, 8)) })

        val sections = if (music) listOf(USER to "내가 저장한 곡", MIX to "나만의 믹스", RECENT to "최근 들은 곡")
        else listOf(VIDEO to "내가 저장한 영상", SLEEP to "취침 영상")
        var any = false
        if (music) {
            val all = sections.flatMap { list(c, it.first) }.distinctBy { it.id }
            if (all.isNotEmpty()) {
                val btns = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(c, 6), 0, dp(c, 6)) }
                btns.addView(BtUi.actionButton(c, R.drawable.ic_play_arrow, "전체 재생") { playMusic(a, all, 0, false) })
                btns.addView(View(c), LinearLayout.LayoutParams(dp(c, 10), 1))
                btns.addView(BtUi.actionButton(c, R.drawable.ic_shuffle, "섞어 재생") { playMusic(a, all, 0, true) })
                col.addView(btns)
            }
        }
        for ((reason, title) in sections) {
            val l = list(c, reason)
            if (l.isEmpty()) continue
            any = true
            col.addView(BtUi.section(c, "$title · ${l.size}").apply { setPadding(0, dp(c, 20), 0, dp(c, 6)) })
            l.forEachIndexed { i, it ->
                col.addView(row(c, it, music) {
                    if (music) playMusic(a, l, i, false) else playVideo(a, it)
                })
            }
        }
        if (!any) {
            col.addView(BtUi.text(c, if (music) "아직 저장한 곡이 없어요.\n인터넷이 될 때 곡 화면의 ⋯ → '오프라인 저장'을 누르거나, 와이파이에서 들은 곡·나만의 믹스가 자동으로 저장돼요."
            else "아직 저장한 영상이 없어요.\n인터넷이 될 때 영상 ⋮ → '오프라인 저장'을 누르세요. 와이파이에서는 취침 영상 몇 개가 자동으로 저장돼요.", 15f, alpha = 0.75f).apply {
                setPadding(0, dp(c, 24), 0, 0); gravity = Gravity.START
            })
        }
        return scroll
    }

    private fun row(c: Context, it: Item, music: Boolean, onClick: () -> Unit): View {
        val r = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(c, 6), 0, dp(c, 6))
        }
        val w = if (music) 56 else 120
        val h = if (music) 56 else 68
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x22808080, dp(c, 6).toFloat())
            clipToOutline = true
        }
        r.addView(img, LinearLayout.LayoutParams(dp(c, w), dp(c, h)))
        it.thumb?.let { t ->
            val f = File(dir(c), t)
            Thread {
                val bm = runCatching { BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = 2 }) }.getOrNull()
                if (bm != null) main.post { img.setImageBitmap(bm) }
            }.start()
        }
        val tx = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c, 12), 0, dp(c, 4), 0) }
        val dur = if (it.durationSec > 0) "%d:%02d".format(it.durationSec / 60, it.durationSec % 60) else ""
        val sub = listOfNotNull(it.channel, dur.ifEmpty { null }).joinToString(" · ")
        val tv = BtUi.text(c, it.title, 15f, lines = 2)
        val sv = BtUi.text(c, sub, 13f, alpha = 0.65f, lines = 1)
        BtTitles.bindSong(tv, sv, it.id, it.title, sub) // 영어 음원 제목·'X - Topic' 도 내 언어로
        tx.addView(tv); tx.addView(sv)
        r.addView(tx, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        BtUi.clickable(r, onClick)
        return r
    }

    private fun playMusic(a: Activity, list: List<Item>, start: Int, shuffle: Boolean) {
        val songs = list.map { it.video() }
        MusicResume.play(a, "offline", "오프라인 곡", null, songs, start = start, shuffle = shuffle)
    }

    private fun playVideo(a: Activity, it: Item) {
        val fa = a as? FragmentActivity ?: return
        runCatching {
            org.schabi.newpipe.util.NavigationHelper.openVideoDetailFragment(
                a, fa.supportFragmentManager, 0, it.video().url, it.title, null, false)
        }
    }

    // ───────────── 저장 버튼 (곡 화면 ⋯ · 영상 ⋮) ─────────────

    fun saveSong(a: Activity, id: String, title: String, channel: String?, thumb: String?, durationSec: Long) {
        if (isSaved(a, id, USER)) {
            remove(a, id, USER)
            Toast.makeText(a, "오프라인 저장을 지웠어요", Toast.LENGTH_SHORT).show()
            return
        }
        if (offline) { Toast.makeText(a, "인터넷이 없어서 지금은 받을 수 없어요", Toast.LENGTH_SHORT).show(); return }
        want(a, YtApi.Video(id, title, channel, thumb), USER, durationSec, manual = true)
    }

    fun saveVideo(a: Activity, item: StreamInfoItem) {
        val id = YtApi.videoIdFromUrl(item.url) ?: return
        if (isSaved(a, id, VIDEO)) {
            remove(a, id, VIDEO)
            Toast.makeText(a, "오프라인 저장을 지웠어요", Toast.LENGTH_SHORT).show()
            return
        }
        if (offline) { Toast.makeText(a, "인터넷이 없어서 지금은 받을 수 없어요", Toast.LENGTH_SHORT).show(); return }
        want(a, YtApi.Video(id, item.name, item.uploaderName, null), VIDEO, item.duration, manual = true)
    }
}
