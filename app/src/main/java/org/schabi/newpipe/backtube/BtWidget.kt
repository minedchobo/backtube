package org.schabi.newpipe.backtube

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.notification.NotificationConstants
import org.schabi.newpipe.player.ui.PlayerUi
import org.schabi.newpipe.util.image.CoilHelper

/**
 * 귤튜브 홈 화면 위젯: 앨범 그림 · '곡 - 가수' · 이전 / 재생·멈춤 / 다음 / 셔플.
 * 재생 중이면 플레이어에 바로 신호를 보내고, 꺼져 있으면 마지막에 듣던 재생목록을 이어 들음.
 */
class BtWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        render(c)
        if (!alive) loadSavedArt(c)
    }

    override fun onEnabled(c: Context) {
        render(c)
        loadSavedArt(c)
    }

    companion object {
        private val main = Handler(Looper.getMainLooper())

        @Volatile private var alive = false
        @Volatile private var playing = false
        @Volatile private var shuffle = false
        @Volatile private var title: String? = null
        @Volatile private var artist: String? = null
        @Volatile private var art: Bitmap? = null
        private var savedArtFor: String? = null
        private var lastKey: String? = null
        private var pending = false

        private fun has(c: Context): Boolean = runCatching {
            AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, BtWidget::class.java)).isNotEmpty()
        }.getOrDefault(false)

        /** 여러 신호가 한꺼번에 와도 한 번만 그림 */
        fun refresh(c: Context) {
            val app = c.applicationContext
            synchronized(this) {
                if (pending) return
                pending = true
            }
            main.postDelayed({
                synchronized(this) { pending = false }
                render(app)
            }, 120)
        }

        private fun broadcast(c: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(c, code, Intent(action).setPackage(c.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun resumeIntent(c: Context, code: Int): PendingIntent =
            PendingIntent.getActivity(c, code, Intent(c, MusicResumeActivity::class.java)
                .putExtra(MusicResumeActivity.EXTRA_BACKGROUND, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        fun render(c: Context) {
            if (!has(c)) return
            var t = title
            var who = artist
            if (!alive || t == null) {
                val s = runCatching { MusicResume.load(c) }.getOrNull()
                val song = s?.songs?.getOrNull(s.index)
                if (song != null) { t = song.title; who = song.channel }
            }
            val shownTitle = t?.let { BtLyrics.displayTitle(it).ifBlank { it } } ?: "귤튜브"
            val shownArtist = who?.let { runCatching { BtLyrics.cleanArtist(it) }.getOrNull() ?: it }
                ?: if (alive) "" else "눌러서 이어 듣기"
            val bmp = art
            val key = listOf(alive, playing, shuffle, shownTitle, shownArtist, System.identityHashCode(bmp)).joinToString("|")
            if (key == lastKey) return
            lastKey = key

            val v = RemoteViews(c.packageName, R.layout.bt_widget)
            v.setTextViewText(R.id.bt_w_title, shownTitle)
            v.setTextViewText(R.id.bt_w_artist, shownArtist)
            if (bmp != null) v.setImageViewBitmap(R.id.bt_w_art, bmp) else v.setImageViewResource(R.id.bt_w_art, R.drawable.bt_w_note)
            v.setImageViewResource(R.id.bt_w_play, if (alive && playing) R.drawable.bt_w_pause else R.drawable.bt_w_play)
            v.setInt(R.id.bt_w_shuffle, "setColorFilter", if (alive && shuffle) 0xFFFF9F1C.toInt() else 0xFFFFFFFF.toInt())
            v.setInt(R.id.bt_w_shuffle, "setImageAlpha", if (alive && shuffle) 255 else 150)

            val open = c.packageManager.getLaunchIntentForPackage(c.packageName)?.let {
                PendingIntent.getActivity(c, 10, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            if (open != null) {
                v.setOnClickPendingIntent(R.id.bt_w_root, open)
                v.setOnClickPendingIntent(R.id.bt_w_art, open)
            }
            if (alive) {
                v.setOnClickPendingIntent(R.id.bt_w_prev, broadcast(c, NotificationConstants.ACTION_PLAY_PREVIOUS, 1))
                v.setOnClickPendingIntent(R.id.bt_w_play, broadcast(c, NotificationConstants.ACTION_PLAY_PAUSE, 2))
                v.setOnClickPendingIntent(R.id.bt_w_next, broadcast(c, NotificationConstants.ACTION_PLAY_NEXT, 3))
                v.setOnClickPendingIntent(R.id.bt_w_shuffle, broadcast(c, NotificationConstants.ACTION_SHUFFLE, 4))
            } else {
                // 플레이어가 꺼져 있으면 어느 버튼이든 마지막 재생목록을 이어 들음
                val r = resumeIntent(c, 5)
                listOf(R.id.bt_w_prev, R.id.bt_w_play, R.id.bt_w_next, R.id.bt_w_shuffle).forEach { v.setOnClickPendingIntent(it, r) }
            }
            runCatching { AppWidgetManager.getInstance(c).updateAppWidget(ComponentName(c, BtWidget::class.java), v) }
        }

        /** 플레이어가 꺼져 있을 때: 마지막에 듣던 곡 그림 */
        private fun loadSavedArt(c: Context) {
            val app = c.applicationContext
            val s = runCatching { MusicResume.load(app) }.getOrNull() ?: return
            val url = s.songs.getOrNull(s.index)?.thumbnail ?: s.thumb ?: return
            if (url == savedArtFor && art != null) return
            savedArtFor = url
            Thread {
                val b = runCatching { CoilHelper.loadBitmapBlocking(app, url)?.let { cover(it) } }.getOrNull() ?: return@Thread
                main.post {
                    if (alive) return@post
                    art = b
                    render(app)
                }
            }.start()
        }

        /** 가운데를 정사각형으로 잘라 모서리를 둥글게 (위젯은 그림 크기에 한도가 있어 작게) */
        fun cover(src0: Bitmap): Bitmap {
            // Coil 이 주는 그림은 '하드웨어 그림'일 수 있어 그대로는 못 그림 → 보통 그림으로 복사
            val src = if (android.os.Build.VERSION.SDK_INT >= 26 && src0.config == Bitmap.Config.HARDWARE) src0.copy(Bitmap.Config.ARGB_8888, false) else src0
            val side = minOf(src.width, src.height)
            val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
            val size = 240
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val r = RectF(0f, 0f, size.toFloat(), size.toFloat())
            cv.drawRoundRect(r, 28f, 28f, p)
            p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
            cv.drawBitmap(sq, null, r, p)
            return out
        }

        internal fun onPlayer(c: Context, on: Boolean, isPlaying: Boolean, isShuffle: Boolean) {
            alive = on
            playing = isPlaying
            shuffle = isShuffle
            refresh(c)
        }

        internal fun onSong(c: Context, name: String?, who: String?) {
            if (name != title || who != artist) {
                title = name
                artist = who
                art = null
                savedArtFor = null
            }
            refresh(c)
        }

        internal fun onArt(c: Context, b: Bitmap?) {
            if (b == null) { art = null; refresh(c); return }
            val app = c.applicationContext
            Thread {
                val r = runCatching { cover(b) }.getOrNull()
                main.post { art = r; refresh(app) }
            }.start()
        }
    }
}

/** 플레이어 상태를 위젯에 알려 주는 연결 고리 (알림·잠금 화면과 같은 방식) */
class BtWidgetUi(player: Player) : PlayerUi(player) {
    private fun push() = BtWidget.onPlayer(context, true, player.isPlaying, player.playQueue?.isShuffled == true)

    override fun initPlayer() { super.initPlayer(); push() }
    override fun onPlaying() { super.onPlaying(); push() }
    override fun onPaused() { super.onPaused(); push() }
    override fun onPausedSeek() { super.onPausedSeek(); push() }
    override fun onCompleted() { super.onCompleted(); push() }
    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        super.onShuffleModeEnabledChanged(shuffleModeEnabled)
        BtWidget.onPlayer(context, true, player.isPlaying, shuffleModeEnabled)
    }
    override fun onPlayQueueEdited() { super.onPlayQueueEdited(); push() }
    override fun onMetadataChanged(info: StreamInfo) {
        super.onMetadataChanged(info)
        val item = player.playQueue?.item
        BtWidget.onSong(context, item?.title?.takeIf { it.isNotBlank() } ?: info.name,
            item?.uploader?.takeIf { it.isNotBlank() } ?: info.uploaderName)
        push()
    }
    override fun onThumbnailLoaded(bitmap: Bitmap?) {
        super.onThumbnailLoaded(bitmap)
        BtWidget.onArt(context, bitmap)
    }
    override fun destroy() {
        super.destroy()
        BtWidget.onPlayer(context, false, false, false)
    }
}
