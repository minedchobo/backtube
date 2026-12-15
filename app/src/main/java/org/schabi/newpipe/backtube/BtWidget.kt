package org.schabi.newpipe.backtube

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.RemoteViews
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.ui.PlayerUi
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.util.image.ImageStrategy
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브 홈 화면 위젯 (스포티파이처럼 앨범 그림 색을 배경으로).
 *  - 큰 위젯(4×2) · 컨트롤(4×1): 같은 위젯이 크기에 맞춰 모양을 바꿈 (2026-12-12)
 *      키워서 높이가 넉넉하면 → 큰 모양(그림 · 곡/가수 · 진행 막대 · 이전/재생/다음/셔플 · 최근 들은 곡)
 *      낮으면 → 한 줄 컨트롤(그림 · 곡/가수 · 이전/재생/다음), 좁아지면 이전 곡 단추가 빠짐
 *  - 턴테이블(2×2): 동그란 그림 + 재생
 *  (예전 '작게' 위젯은 컨트롤 위젯이 좁을 때 모양과 같아 뺌)
 * 버튼은 모두 이 앱의 수신기로 와서 플레이어를 바로 움직임 (꺼져 있으면 마지막 재생목록을 소리만 이어서).
 */
open class BtWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = BtWidgets.refresh(c, now = true)
    override fun onEnabled(c: Context) = BtWidgets.refresh(c, now = true)
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle?) = BtWidgets.refresh(c, now = true)
    override fun onReceive(c: Context, i: Intent) {
        if (i.action?.startsWith(BtWidgets.ACT) == true) BtWidgets.handle(c, i) else super.onReceive(c, i)
    }
}

/** 예전 '작게' 위젯 — 목록에서 뺐지만 이미 놓인 것은 컨트롤처럼 그림 */
class BtWidgetSmall : BtWidget()
class BtWidgetBar : BtWidget()
class BtWidgetSquare : BtWidget()

object BtWidgets {
    const val ACT = "com.mabu.backtube.widget."
    private const val PLAY = ACT + "PLAY"
    private const val NEXT = ACT + "NEXT"
    private const val PREV = ACT + "PREV"
    private const val SHUFFLE = ACT + "SHUFFLE"
    private const val RECENT = ACT + "RECENT"
    private const val SEEK = ACT + "SEEK"

    /** 진행 막대 위 보이지 않는 칸 (누르면 그 자리로) */
    private val SEEK_CELLS = intArrayOf(
        R.id.bt_w_sk0, R.id.bt_w_sk1, R.id.bt_w_sk2, R.id.bt_w_sk3, R.id.bt_w_sk4,
        R.id.bt_w_sk5, R.id.bt_w_sk6, R.id.bt_w_sk7, R.id.bt_w_sk8, R.id.bt_w_sk9,
        R.id.bt_w_sk10, R.id.bt_w_sk11, R.id.bt_w_sk12, R.id.bt_w_sk13, R.id.bt_w_sk14,
        R.id.bt_w_sk15, R.id.bt_w_sk16, R.id.bt_w_sk17, R.id.bt_w_sk18, R.id.bt_w_sk19
    )

    private class Kind(val cls: Class<*>, val layout: Int, val big: Boolean = false, val round: Boolean = false)
    private val kinds = listOf(
        Kind(BtWidget::class.java, R.layout.bt_widget_big, big = true),
        Kind(BtWidgetSmall::class.java, R.layout.bt_widget_bar),
        Kind(BtWidgetBar::class.java, R.layout.bt_widget_bar),
        Kind(BtWidgetSquare::class.java, R.layout.bt_widget_square, round = true)
    )

    private class Recent(val v: YtApi.Video, var bmp: Bitmap? = null)

    private val main = Handler(Looper.getMainLooper())
    private const val DEFAULT_BG = 0xFF2A2F3D.toInt()

    // 지금 보여 줄 것
    private var artUrl: String? = null
    private var art: Bitmap? = null
    private var artRound: Bitmap? = null
    private var bg = DEFAULT_BG
    private var recent: List<Recent> = emptyList()
    private var recentFor: String? = null
    private var pending = false
    private var lastProgressAt = 0L

    private fun ids(c: Context, k: Kind): IntArray = runCatching {
        AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, k.cls))
    }.getOrDefault(IntArray(0))

    private fun any(c: Context) = kinds.any { ids(c, it).isNotEmpty() }

    /** 화면 없이(위젯·소리만) 켠 플레이어는 PlayerHolder 에 안 잡혀서 직접 기억해 둠 */
    @Volatile internal var live: java.lang.ref.WeakReference<Player>? = null
    private fun player(): Player? = (PlayerHolder.getInstance().playerOrNull ?: live?.get())?.takeIf { !it.isStopped }

    // ───────── 버튼 ─────────

    fun handle(c: Context, i: Intent) {
        val app = c.applicationContext
        val p = player()
        when (i.action) {
            PLAY -> if (p != null) p.playPause() else MusicResume.resumeBackground(app)
            NEXT -> if (p != null) p.playNext() else MusicResume.resumeBackground(app)
            PREV -> if (p != null) p.playPrevious() else MusicResume.resumeBackground(app)
            SHUFFLE -> p?.toggleShuffleModeEnabled()
            SEEK -> {
                // 막대의 그 칸 가운데 자리로 (0~1000)
                val e = p?.exoPlayer
                val d = e?.duration ?: 0L
                if (p != null && d > 0) p.seekTo(d * i.getIntExtra("f", 0) / 1000)
            }
            RECENT -> {
                val id = i.getStringExtra("id") ?: return
                BtMix.start(app, id, i.getStringExtra("title") ?: "", i.getStringExtra("channel"), i.getStringExtra("thumb"),
                    openScreen = false, background = true)
            }
        }
        main.postDelayed({ refresh(app, now = true) }, 250)
        main.postDelayed({ refresh(app, now = true) }, 1500)
    }

    private fun cmd(c: Context, action: String, code: Int, extra: (Intent) -> Unit = {}): PendingIntent {
        val i = Intent(c, BtWidget::class.java).setAction(action)
        extra(i)
        return PendingIntent.getBroadcast(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    // ───────── 그리기 ─────────

    /** 여러 신호가 한꺼번에 와도 한 번만 그림 */
    fun refresh(c: Context, now: Boolean = false) {
        val app = c.applicationContext
        if (now) { render(app); return }
        if (pending) return
        pending = true
        main.postDelayed({ pending = false; render(app) }, 150)
    }

    private data class Now(val title: String, val artist: String, val thumb: String?, val id: String?, val alive: Boolean,
                           val playing: Boolean, val shuffle: Boolean, val pos: Long, val dur: Long)

    private fun now(c: Context): Now {
        val p = player()
        val item = p?.playQueue?.item
        if (p != null && item != null) {
            val exo = p.exoPlayer
            val ko = BtTitles.songCached(YtApi.videoIdFromUrl(item.url))?.takeIf { it.title != item.title }
            return Now(BtLyrics.displayTitle(ko?.title ?: item.title).ifBlank { item.title }, ko?.artist ?: BtLyrics.displayArtist(item.title, item.uploader),
                ImageStrategy.choosePreferredImage(item.thumbnails), YtApi.videoIdFromUrl(item.url), true,
                p.isPlaying, p.playQueue?.isShuffled == true,
                exo?.currentPosition ?: 0L, exo?.duration?.takeIf { it > 0 } ?: item.duration * 1000)
        }
        val s = runCatching { MusicResume.load(c) }.getOrNull()
        val song = s?.songs?.getOrNull(s.index)
        val ko = song?.let { BtTitles.songCached(it.id) }?.takeIf { it.title != song.title }
        return if (song != null) Now(BtLyrics.displayTitle(ko?.title ?: song.title).ifBlank { song.title }, ko?.artist ?: BtLyrics.displayArtist(song.title, song.channel), song.thumbnail ?: s.thumb,
            song.id, false, false, false, 0, 0)
        else Now("귤튜브", "눌러서 이어 듣기", null, null, false, false, false, 0, 0)
    }

    private fun time(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    /** 마지막으로 그린 곡·재생 상태 (1초 박자에서 달라졌으면 전체를 다시 그림) */
    private var drawnId: String? = null
    private var drawnPlaying = false

    private fun render(c: Context) {
        if (!any(c)) return
        val n = now(c)
        drawnId = n.id; drawnPlaying = n.playing
        if (n.thumb != artUrl) loadArt(c, n.thumb)
        if (n.id != recentFor) loadRecent(c, n.id)
        // 누르면 앱 첫 화면이 아니라 음악 재생 화면을 바로 (재생 중인 곡이 없으면 그냥 앱)
        val open = android.content.Intent(c, org.schabi.newpipe.MainActivity::class.java)
            .putExtra(org.schabi.newpipe.MainActivity.KEY_BT_OPEN_MUSIC, true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            .let { PendingIntent.getActivity(c, 10, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        val m = AppWidgetManager.getInstance(c)
        for (k in kinds) {
            for (id in ids(c, k)) {
                val layout = layoutFor(m, id, k)
                shown[id] = layout
                val v = build(c, n, k, layout, room(m, id, layout), open)
                if (layout == R.layout.bt_widget_big) {
                    val (w, h) = sizeOf(m, id)
                    if (w > 0) {
                        val aw = artWidth(w, 0)
                        if (android.os.Build.VERSION.SDK_INT >= 31) {
                            if (!scaleBig(c, v, w, h) && aw < 120)
                                v.setViewLayoutWidth(R.id.bt_w_art, aw.toFloat(), android.util.TypedValue.COMPLEX_UNIT_DIP)
                        }
                    }
                }
                runCatching { m.updateAppWidget(id, v) }
            }
        }
    }

    /**
     * 태블릿처럼 큰 위젯을 크게 늘리면 그림·글자·단추가 작은 채로 가운데 떠 있어 휑했음 →
     * 위젯 크기에 맞춰 함께 키움 (폰의 보통 크기는 그대로). 키웠으면 true.
     */
    @androidx.annotation.RequiresApi(31)
    private fun scaleBig(c: Context, v: RemoteViews, w: Int, h: Int): Boolean {
        if (h <= 0) return false
        val dip = android.util.TypedValue.COMPLEX_UNIT_DIP
        // 아래 최근 곡 줄도 조금 키움
        val rs = ((h - 200) / 260f + 1f).coerceIn(1f, 1.7f)
        val top = h - 68 * rs - 20 // 윗칸 높이
        val art = minOf(top - 8, w * 0.36f).coerceAtMost(340f)
        // 글자·단추 배율: 윗칸 높이와 남은 너비 둘 다에 맞게 (◀ ‖ ▶ ⤨ 한 줄 ≈ 190dp)
        val sc = minOf(top / 118f, (w - 26 - art - 14) / 220f, art / 110f).coerceIn(1f, 2.2f)
        // 넓으면 최근 곡을 5개 → 6~7개 (칸 너비에 맞춰)
        val count = ((w - 20) / (52f * rs + 18f)).toInt().coerceIn(5, CELLS.size)
        CELLS.forEachIndexed { i, id -> if (i >= 5) v.setViewVisibility(id, if (i < count && recent.getOrNull(i)?.bmp != null) android.view.View.VISIBLE else android.view.View.GONE) }
        // 재생 막대 아래 자리가 넉넉하면 ◀ ‖ ▶ ⤨ 를 막대 너비에 고르게 벌림 (붙어 있어 좁아 보이던 것)
        val col = w - 26 - art - 14
        if (col > 176f * sc + 90f)
            for (sp in listOf(R.id.bt_w_s0, R.id.bt_w_s1, R.id.bt_w_s2, R.id.bt_w_s3, R.id.bt_w_s4)) v.setViewVisibility(sp, android.view.View.VISIBLE)
        if (sc < 1.08f && rs < 1.05f) return false
        v.setViewLayoutWidth(R.id.bt_w_art, art, dip)
        v.setViewLayoutHeight(R.id.bt_w_art, art, dip)
        v.setTextViewTextSize(R.id.bt_w_title, dip, 16f * sc)
        v.setTextViewTextSize(R.id.bt_w_artist, dip, 13f * sc)
        v.setTextViewTextSize(R.id.bt_w_pos, dip, 10f * minOf(sc, 1.6f))
        v.setTextViewTextSize(R.id.bt_w_dur, dip, 10f * minOf(sc, 1.6f))
        v.setViewLayoutHeight(R.id.bt_w_progress, 4f * minOf(sc, 1.5f), dip)
        v.setViewLayoutMargin(R.id.bt_w_progress, RemoteViews.MARGIN_TOP, 8f * sc, dip)
        for (b in listOf(R.id.bt_w_prev, R.id.bt_w_next, R.id.bt_w_shuffle)) {
            v.setViewLayoutWidth(b, 40f * sc, dip); v.setViewLayoutHeight(b, 40f * sc, dip)
        }
        v.setViewLayoutWidth(R.id.bt_w_play, 44f * sc, dip); v.setViewLayoutHeight(R.id.bt_w_play, 44f * sc, dip)
        val px = c.resources.displayMetrics.density
        val pad = (10 * sc * px).toInt()
        v.setViewPadding(R.id.bt_w_play, pad, pad, pad, pad)
        v.setViewLayoutMargin(R.id.bt_w_play, RemoteViews.MARGIN_START, 6f * sc, dip)
        v.setViewLayoutMargin(R.id.bt_w_play, RemoteViews.MARGIN_END, 6f * sc, dip)
        v.setViewLayoutWidth(R.id.bt_w_logo, 34f * minOf(sc, 1.6f), dip)
        v.setViewLayoutHeight(R.id.bt_w_logo, 34f * minOf(sc, 1.6f), dip)
        v.setViewLayoutHeight(R.id.bt_w_recent, 68f * rs, dip)
        for (r in CELLS) v.setViewLayoutHeight(r, 52f * rs, dip)
        return true
    }

    private val CELLS = listOf(R.id.bt_w_r0, R.id.bt_w_r1, R.id.bt_w_r2, R.id.bt_w_r3, R.id.bt_w_r4, R.id.bt_w_r5, R.id.bt_w_r6)

    /** 위젯마다 지금 그린 모양 (진행 막대를 1초마다 고칠 때 크기를 다시 묻지 않게) */
    private val shown = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    /** 이 위젯 칸 크기 (dp) — 가로·세로 화면 중 작은 쪽 기준 */
    private fun sizeOf(m: AppWidgetManager, id: Int): Pair<Int, Int> {
        val o = runCatching { m.getAppWidgetOptions(id) }.getOrNull() ?: return 0 to 0
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            @Suppress("DEPRECATION")
            val sizes = o.getParcelableArrayList<android.util.SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
            if (!sizes.isNullOrEmpty()) return sizes.minOf { it.width }.toInt() to sizes.minOf { it.height }.toInt()
        }
        return o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) to o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
    }

    /** 키워서 높이가 넉넉하면 큰 모양, 낮으면 한 줄 컨트롤 */
    private fun layoutFor(m: AppWidgetManager, id: Int, k: Kind): Int {
        if (k.round) return k.layout
        val (w, h) = sizeOf(m, id)
        if (w <= 0 || h <= 0) return k.layout
        return if (h >= 170 && w >= 200) R.layout.bt_widget_big else R.layout.bt_widget_bar
    }

    /**
     * 단추 자리 (dp). 큰 모양은 앨범 그림(최대 120dp)을 뺀 나머지 — 3칸 너비처럼 좁으면 단추가 잘리던 것.
     * 한 줄 모양은 좁으면 이전 곡 단추만 뺌 (< ‖ > → ‖ >).
     */
    private fun room(m: AppWidgetManager, id: Int, layout: Int): Int {
        val (w, _) = sizeOf(m, id)
        if (w <= 0) return 999
        if (layout != R.layout.bt_widget_big) return if (w < 235) 0 else 999
        // 그림 높이 = 위젯 높이 - 최근 곡 줄(68) - 여백(20), 너비는 최대 120 → 세로 화면(가장 높은 쪽) 기준
        val hMax = runCatching {
            val o = m.getAppWidgetOptions(id)
            maxOf(o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT), o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT))
        }.getOrDefault(0)
        val artW = artWidth(w, hMax)
        return w - 26 - artW - 14
    }

    /** 큰 모양의 앨범 그림 너비 (dp): 좁으면 줄여서 ◀ ‖ ▶ 자리를 먼저 (최소 70) */
    private fun artWidth(w: Int, hMax: Int): Int {
        val byH = if (hMax <= 0) 120 else (hMax - 88).coerceIn(0, 120)
        return minOf(byH, (w - 40 - 136).coerceIn(70, 120))
    }

    private fun build(c: Context, n: Now, k: Kind, layout: Int, room: Int, open: PendingIntent?): RemoteViews {
        val v = RemoteViews(c.packageName, layout)
        val big = layout == R.layout.bt_widget_big
        if (!k.round) {
            v.setInt(R.id.bt_w_bg, "setColorFilter", bg)
            v.setTextViewText(R.id.bt_w_title, n.title)
            v.setTextViewText(R.id.bt_w_artist, n.artist)
            v.setOnClickPendingIntent(R.id.bt_w_next, cmd(c, NEXT, 3))
        }
        val a = if (k.round) artRound else art
        if (a != null) v.setImageViewBitmap(R.id.bt_w_art, a) else v.setImageViewResource(R.id.bt_w_art, R.drawable.bt_w_note)
        v.setImageViewResource(R.id.bt_w_play, if (n.playing) R.drawable.bt_w_pause_dark else R.drawable.bt_w_play_dark)
        v.setOnClickPendingIntent(R.id.bt_w_play, cmd(c, PLAY, 2))
        if (open != null) {
            v.setOnClickPendingIntent(R.id.bt_w_root, open)
            v.setOnClickPendingIntent(R.id.bt_w_art, open)
        }
        if (!k.round) {
            v.setOnClickPendingIntent(R.id.bt_w_prev, cmd(c, PREV, 1))
            if (big) {
                // 자리가 모자라면 셔플 → 이전 곡 → 다음 곡 순으로 뺌 (재생 단추는 항상)
                var left = room - 56
                val vis = { ok: Boolean -> if (ok) android.view.View.VISIBLE else android.view.View.GONE }
                val next = left >= 40; if (next) left -= 40
                val prev = left >= 40; if (prev) left -= 40
                val shuf = left >= 40
                v.setViewVisibility(R.id.bt_w_next, vis(next))
                v.setViewVisibility(R.id.bt_w_prev, vis(prev))
                v.setViewVisibility(R.id.bt_w_shuffle, vis(shuf))
            } else {
                v.setViewVisibility(R.id.bt_w_prev, if (room < 40) android.view.View.GONE else android.view.View.VISIBLE)
            }
        }
        if (big) {
            v.setInt(R.id.bt_w_shuffle, "setImageAlpha", if (n.shuffle) 255 else 140)
            v.setInt(R.id.bt_w_shuffle, "setColorFilter", if (n.shuffle) 0xFFFFB74D.toInt() else Color.WHITE)
            v.setOnClickPendingIntent(R.id.bt_w_shuffle, cmd(c, SHUFFLE, 4))
            progress(v, n)
            SEEK_CELLS.forEachIndexed { i, id ->
                val f = (i * 2 + 1) * 1000 / (SEEK_CELLS.size * 2)
                v.setOnClickPendingIntent(id, cmd(c, SEEK, 40 + i) { it.putExtra("f", f) })
            }
            CELLS.forEachIndexed { i, id ->
                val r = recent.getOrNull(i)
                if (r?.bmp != null) {
                    v.setImageViewBitmap(id, r.bmp)
                    v.setOnClickPendingIntent(id, cmd(c, RECENT, 20 + i) { it.putExtra("id", r.v.id).putExtra("title", r.v.title)
                        .putExtra("channel", r.v.channel).putExtra("thumb", r.v.thumbnail) })
                } else v.setImageViewResource(id, 0)
                // 곡이 없는 칸은 빼서 있는 곡들이 고르게 퍼지게 (가로에서 4개만 왼쪽에 몰려 있던 것)
                if (recent.isNotEmpty() && i < 5) v.setViewVisibility(id, if (r?.bmp != null) android.view.View.VISIBLE else android.view.View.GONE)
            }
        }
        return v
    }

    private fun progress(v: RemoteViews, n: Now) {
        val p = if (n.dur > 0) (n.pos * 1000 / n.dur).toInt().coerceIn(0, 1000) else 0
        v.setProgressBar(R.id.bt_w_progress, 1000, p, false)
        v.setTextViewText(R.id.bt_w_pos, if (n.dur > 0) time(n.pos) else "")
        v.setTextViewText(R.id.bt_w_dur, if (n.dur > 0) time(n.dur) else "")
    }

    /** 재생 중 진행 막대만 1초마다 (화면이 켜져 있고 귤튜브 밖일 때만 — 배터리) */
    fun onProgress(c: Context) {
        val t = System.currentTimeMillis()
        if (t - lastProgressAt < 1000) return
        lastProgressAt = t
        // 귤튜브 화면을 보고 있는 동안엔 위젯이 안 보이니 건너뜀 (나갈 때 한 번 맞춰 줌 — UpdateChecker.onAppHidden)
        if (BtAutoUpdate.foreground) return
        val app = c.applicationContext
        if (app.getSystemService(PowerManager::class.java)?.isInteractive != true) return
        if (!any(app)) return
        val n = now(app)
        // 앱 안에서 곡을 틀었거나 재생/멈춤이 바뀌었는데 위젯이 옛 모습이면 → 전체를 다시 (▶ 모양·곡 이름까지, 한 줄 위젯도)
        if (n.id != drawnId || n.playing != drawnPlaying) { render(app); return }
        val m = AppWidgetManager.getInstance(app)
        val ids = kinds.filter { !it.round }.flatMap { k -> ids(app, k).filter { shown[it] == R.layout.bt_widget_big } }
        if (ids.isEmpty()) return
        val v = RemoteViews(app.packageName, R.layout.bt_widget_big)
        progress(v, n)
        runCatching { m.partiallyUpdateAppWidget(ids.toIntArray(), v) }
    }

    // ───────── 그림·색 ─────────

    private fun loadArt(c: Context, url: String?) {
        artUrl = url
        if (url == null) { art = null; artRound = null; bg = DEFAULT_BG; return }
        Thread {
            val b = runCatching { CoilHelper.loadBitmapBlocking(c, url) }.getOrNull()
            val sq = b?.let { runCatching { square(soft(it), 220) }.getOrNull() }
            val rounded = sq?.let { rounded(it, 22f) }
            val circle = sq?.let { circle(it) }
            val color = sq?.let { runCatching { mood(it) }.getOrNull() } ?: DEFAULT_BG
            main.post {
                if (artUrl != url) return@post
                art = rounded; artRound = circle; bg = color
                render(c)
            }
        }.start()
    }

    private fun loadRecent(c: Context, current: String?) {
        recentFor = current
        Thread {
            // 음악 재생 기록(노래만)에서 — 예전엔 영상 시청 기록이라 예능·강의 영상도 섞였음
            val music = runCatching {
                BtMusicHistory.list(c).asSequence().filter { it.id != current }
                    .map { YtApi.Video(it.id, it.title, it.artist, it.thumb) }.take(CELLS.size).toList()
            }.getOrDefault(emptyList())
            // 음악 기록이 아직 적으면(새로 생긴 기능) 시청 기록에서 '노래로 알려진 것'만 더 채움 (예능 등 영상은 빼고)
            val more = if (music.size >= CELLS.size) emptyList() else runCatching {
                NewPipeDatabase.getInstance(c).streamHistoryDAO().history.blockingFirst()
                    .asSequence()
                    .map { it.streamEntity }
                    .mapNotNull { e -> YtApi.videoIdFromUrl(e.url)?.let { YtApi.Video(it, e.title, e.uploader, e.thumbnailUrl) } }
                    .filter { v -> v.id != current && music.none { it.id == v.id } &&
                        (BtTitles.songCached(v.id) != null || v.channel?.endsWith(" - Topic") == true) }
                    .distinctBy { it.id }
                    .take(CELLS.size - music.size).toList()
            }.getOrDefault(emptyList())
            val list = (music + more).ifEmpty { runCatching {
                NewPipeDatabase.getInstance(c).streamHistoryDAO().history.blockingFirst()
                    .asSequence()
                    .map { it.streamEntity }
                    .mapNotNull { e -> YtApi.videoIdFromUrl(e.url)?.let { YtApi.Video(it, e.title, e.uploader, e.thumbnailUrl) } }
                    .filter { it.id != current }
                    .distinctBy { it.id }
                    .take(5).toList()
            }.getOrDefault(emptyList()) }
            val out = list.map { v ->
                Recent(v, v.thumbnail?.let { u ->
                    runCatching { CoilHelper.loadBitmapBlocking(c, u)?.let { rounded(square(soft(it), 104), 16f) } }.getOrNull()
                })
            }
            main.post { if (recentFor == current) { recent = out; render(c) } }
        }.start()
    }

    /** Coil 이 주는 '하드웨어 그림'은 그대로 못 그림 → 보통 그림으로 */
    private fun soft(b: Bitmap): Bitmap =
        if (android.os.Build.VERSION.SDK_INT >= 26 && b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b

    /** 가운데 정사각형 (유튜브 썸네일은 16:9 라 위아래 검은 띠가 있으면 그것도 잘라 냄) */
    private fun square(src: Bitmap, size: Int): Bitmap {
        val side = minOf(src.width, src.height)
        val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        return Bitmap.createScaledBitmap(sq, size, size, true)
    }

    private fun rounded(sq: Bitmap, r: Float): Bitmap {
        val out = Bitmap.createBitmap(sq.width, sq.height, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(sq, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        Canvas(out).drawRoundRect(RectF(0f, 0f, sq.width.toFloat(), sq.height.toFloat()), r, r, p)
        return out
    }

    private fun circle(sq: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(sq.width, sq.height, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(sq, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        val r = sq.width / 2f
        Canvas(out).drawCircle(r, r, r, p)
        return out
    }

    /** 그림에서 가장 많이 보이는 색을 골라, 흰 글씨가 잘 보이게 조금 어둡고 차분하게 (스포티파이 위젯처럼) */
    private fun mood(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 24, 24, true)
        val bins = Array(12) { FloatArray(4) } // 무게, r, g, b
        val hsv = FloatArray(3)
        var all = 0f; var ar = 0f; var ag = 0f; var ab = 0f
        for (y in 0 until 24) for (x in 0 until 24) {
            val px = s.getPixel(x, y)
            Color.colorToHSV(px, hsv)
            val r = Color.red(px).toFloat(); val g = Color.green(px).toFloat(); val bl = Color.blue(px).toFloat()
            all += 1f; ar += r; ag += g; ab += bl
            if (hsv[2] < 0.15f || hsv[1] < 0.12f) continue
            val w = hsv[1] * hsv[2]
            val bin = bins[((hsv[0] / 30f).toInt()).coerceIn(0, 11)]
            bin[0] += w; bin[1] += r * w; bin[2] += g * w; bin[3] += bl * w
        }
        val best = bins.maxByOrNull { it[0] }!!
        val base = if (best[0] > 8f) Color.rgb((best[1] / best[0]).toInt(), (best[2] / best[0]).toInt(), (best[3] / best[0]).toInt())
        else Color.rgb((ar / all).toInt(), (ag / all).toInt(), (ab / all).toInt())
        Color.colorToHSV(base, hsv)
        hsv[1] = hsv[1].coerceAtMost(0.55f)
        hsv[2] = hsv[2].coerceIn(0.30f, 0.46f)
        return Color.HSVToColor(hsv)
    }
}

/** 플레이어 상태를 위젯에 알려 주는 연결 고리 (알림·잠금 화면과 같은 방식) */
class BtWidgetUi(player: Player) : PlayerUi(player) {
    private fun push() = BtWidgets.refresh(context)

    init { BtWidgets.live = java.lang.ref.WeakReference(player) }

    override fun initPlayer() { super.initPlayer(); push() }
    override fun onPlaying() { super.onPlaying(); push() }
    // 곡이 넘어가면 다음 곡을 받는 동안(버퍼링) 바로 새 제목으로 — 예전엔 받기가 끝나야(onMetadataChanged) 바뀌어 위젯이 늦게 따라왔음
    override fun onBlocked() { super.onBlocked(); push() }
    override fun onBuffering() { super.onBuffering(); push() }
    override fun onPrepared() { super.onPrepared(); push() }
    override fun onPaused() { super.onPaused(); push() }
    override fun onPausedSeek() { super.onPausedSeek(); push() }
    override fun onCompleted() { super.onCompleted(); push() }
    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { super.onShuffleModeEnabledChanged(shuffleModeEnabled); push() }
    override fun onPlayQueueEdited() { super.onPlayQueueEdited(); push() }
    override fun onMetadataChanged(info: StreamInfo) { super.onMetadataChanged(info); push() }
    override fun onUpdateProgress(currentProgress: Int, duration: Int, bufferPercent: Int) {
        super.onUpdateProgress(currentProgress, duration, bufferPercent)
        BtWidgets.onProgress(context)
    }
    override fun destroy() {
        super.destroy()
        if (BtWidgets.live?.get() === player) BtWidgets.live = null
        // 플레이어가 완전히 꺼진 뒤 '마지막 곡'으로
        Handler(Looper.getMainLooper()).postDelayed({
            BtWidgets.refresh(context)
            BtAutoUpdate.installIfIdle(context) // 재생을 끝냈고 앱도 안 보이면 받아 둔 새 버전 설치
        }, 500)
    }
}
