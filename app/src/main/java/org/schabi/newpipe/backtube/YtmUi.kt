package org.schabi.newpipe.backtube

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.fragment.app.Fragment
import org.schabi.newpipe.R
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브: 유튜브 뮤직 칸 그리기 (음악 탭·아티스트·앨범·검색 화면이 같이 씀).
 * 노래=4줄씩 넘기는 목록, 뮤비=넓은 그림, 아티스트=동그라미, 앨범·재생목록=네모 + 재생 버튼.
 */
class YtmUi(
    private val act: () -> androidx.fragment.app.FragmentActivity,
    private val alive: () -> Boolean,
    private val afterPlayed: () -> Unit,
) {
    /** 화면(프래그먼트)에서 쓸 때 */
    constructor(f: Fragment, afterPlayed: () -> Unit) : this({ f.requireActivity() }, { f.isAdded }, afterPlayed)

    private var busy = false

    private fun playingId(): String? = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull
        ?.playQueue?.item?.url?.let { u -> YtApi.videoIdFromUrl(u) }
    private fun dp(v: Int) = BtUi.dp(act(), v)

    private val tabletLike get() = act().resources.configuration.smallestScreenWidthDp >= 600

    /** 유튜브 뮤직처럼 칸마다 모양이 다름: 노래=4줄씩 넘기는 목록, 뮤비=넓은 그림, 아티스트=동그라미, 앨범·재생목록=네모 */
    fun shelf(sec: YtMusic.Section): View {
        val c = act()
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, dp(4)) }
        val playable = sec.items.filter { it.videoId != null }
        // 머리: 작은 윗글 + 제목 + [모두 재생]
        val head = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(14), dp(8))
        }
        val titles = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        if (sec.strapline.isNotBlank()) titles.addView(BtUi.text(c, sec.strapline.uppercase(), 12f, alpha = 0.6f, lines = 1))
        if (sec.title.isNotBlank()) titles.addView(BtUi.text(c, sec.title, 20f, bold = true, lines = 2))
        head.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (playable.size >= 2) {
            val all = BtUi.text(c, "▶ 모두 재생", 13f, bold = true).apply {
                background = BtUi.rounded(0x00000000, dp(16).toFloat()).apply { setStroke(dp(1), 0x66808080) }
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            BtUi.clickable(all) { playSection(sec, playable.first()) }
            head.addView(all)
        }
        box.addView(head)

        val songs = sec.items.count { it.kind == YtMusic.Kind.SONG }
        val content: View = if (songs * 2 >= sec.items.size) songPages(sec) else {
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), 0, dp(10), 0) }
            sec.items.forEach { item ->
                row.addView(when (item.kind) {
                    YtMusic.Kind.VIDEO -> videoTile(sec, item)
                    YtMusic.Kind.ARTIST -> artistTile(item)
                    YtMusic.Kind.SONG -> squareTile(item) { playSection(sec, item) }
                    else -> squareTile(item, null)
                })
            }
            BtHScroll(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        }
        box.addView(content)
        return box
    }

    /** 노래 칸: 4줄씩 한 묶음, 옆으로 넘김 (유튜브 뮤직 '빠른 선곡'처럼) */
    private fun songPages(sec: YtMusic.Section): View {
        val c = act()
        val colW = if (tabletLike) 380 else 300
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), 0, dp(8), 0) }
        sec.items.chunked(4).forEach { group ->
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            group.forEach { col.addView(songRow(sec, it)) }
            row.addView(col, LinearLayout.LayoutParams(dp(colW), WRAP_CONTENT))
        }
        return BtHScroll(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    fun songRow(sec: YtMusic.Section, it: YtMusic.Item, showArt: Boolean = true): View {
        val c = act()
        val r = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        if (it.rank != null) r.addView(BtUi.text(c, it.rank, 15f, bold = true).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(30), WRAP_CONTENT))
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(6).toFloat()); clipToOutline = true
        }
        if (showArt) {
            CoilHelper.loadThumbnail(img, it.thumb)
            r.addView(img, LinearLayout.LayoutParams(dp(52), dp(52)))
        }
        val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(if (showArt) 12 else 10), if (showArt) 0 else dp(6), 0, if (showArt) 0 else dp(6)) }
        val nowOf = { it.videoId != null && it.videoId == playingId() }
        var isNow = nowOf()
        // 영어 음원 제목·'X - Topic' 도 내 언어로 (믹스·재생목록·검색 줄 모두)
        val tv = BtUi.text(c, it.title, 15f, bold = true, lines = 1).apply {
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val normalColor = tv.textColors
        if (isNow) tv.setTextColor(BtUi.ACCENT)
        val sv = BtUi.text(c, it.subtitle, 13f, alpha = 0.65f, lines = 1).apply { ellipsize = android.text.TextUtils.TruncateAt.END }
        BtTitles.bindSong(tv, sv, it.videoId, it.title, it.subtitle, prefixOf = { if (isNow) "▶ " else "" })
        // 곡이 넘어가면(저절로·다른 화면에서) ▶ 표시도 따라감 — 화면에 붙어 있는 동안만 1초마다 확인
        if (it.videoId != null) {
            val tick = object : Runnable {
                override fun run() {
                    val n = nowOf()
                    if (n != isNow) {
                        isNow = n
                        if (n) tv.setTextColor(BtUi.ACCENT) else tv.setTextColor(normalColor)
                        val body = tv.text.toString().removePrefix("▶ ")
                        tv.text = if (n) "▶ $body" else body
                    }
                    tv.postDelayed(this, 1000)
                }
            }
            tv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { v.removeCallbacks(tick); v.postDelayed(tick, 1000) }
                override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(tick) }
            })
        }
        t.addView(tv); t.addView(sv)
        r.addView(t, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        BtUi.clickable(r) { if (it.videoId != null) playSection(sec, it) else openYtm(it) }
        if (it.videoId != null && BtLikes.isLiked(c, it.videoId)) {
            // 좋아요 표시한 곡이면 ✓
            r.addView(ImageView(c).apply {
                setImageResource(R.drawable.ic_bt_check_circle)
                imageTintList = android.content.res.ColorStateList.valueOf(BtUi.ACCENT)
                setPadding(dp(6), dp(6), dp(6), dp(6))
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
        }
        if (it.videoId != null) {
            // ⋮ = 다음에 재생 / 맨 끝에 추가 (꾹 눌러도 같음)
            val more = ImageView(c).apply {
                setImageResource(R.drawable.ic_more_vert)
                imageTintList = android.content.res.ColorStateList.valueOf(BtUi.textColor(c))
                alpha = 0.7f
                setPadding(dp(10), dp(10), dp(4), dp(10))
            }
            BtUi.clickable(more) { songMenu(it) }
            r.addView(more, LinearLayout.LayoutParams(dp(40), dp(48)))
            r.setOnLongClickListener { _ -> songMenu(it); true }
        }
        if (it.videoId == null) return r
        // 옆으로 끌기: 오른쪽 = 다음에 재생, 왼쪽 = 재생목록 맨 끝에 추가 (스포티파이처럼)
        val v = YtApi.Video(it.videoId, it.title, it.subtitle.substringBefore(" · "), it.thumb)
        return swipeRow(r, v)
    }

    private fun swipeRow(r: LinearLayout, v: YtApi.Video): View {
        val c = act()
        val wrap = android.widget.FrameLayout(c)
        val bg = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.INVISIBLE }
        val ic = ImageView(c).apply { imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE) }
        val label = BtUi.text(c, "", 14f, bold = true).apply { setTextColor(android.graphics.Color.WHITE) }
        bg.addView(ic, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginStart = dp(20); marginEnd = dp(8) })
        bg.addView(label)
        wrap.addView(bg, android.widget.FrameLayout.LayoutParams(-1, -1))
        val origBg = r.background
        val dragBg = android.graphics.drawable.ColorDrawable(0xFF161616.toInt())
        wrap.addView(r, android.widget.FrameLayout.LayoutParams(-1, -2))
        val slop = android.view.ViewConfiguration.get(c).scaledTouchSlop
        var downX = 0f; var downY = 0f; var horiz = false; var decided = false
        r.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; horiz = false; decided = false; false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!decided && (kotlin.math.abs(dx) > slop * 2 || kotlin.math.abs(dy) > slop * 2)) {
                        decided = true; horiz = kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f
                        if (horiz) { view.parent?.requestDisallowInterceptTouchEvent(true); view.isPressed = false; view.cancelLongPress() }
                    }
                    if (horiz) {
                        view.translationX = dx
                        if (view.background !== dragBg) view.background = dragBg
                        val right = dx > 0
                        bg.visibility = View.VISIBLE
                        bg.setBackgroundColor(if (right) 0xFF1DB954.toInt() else 0xFF2D6CDF.toInt())
                        bg.gravity = (if (right) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
                        ic.setImageResource(if (right) R.drawable.ic_bt_queue_next else R.drawable.ic_bt_queue_last)
                        label.text = if (right) "다음에 재생" else "맨 끝에 추가"
                        true
                    } else false
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (!horiz) return@setOnTouchListener false
                    val dx = e.rawX - downX
                    if (e.actionMasked == android.view.MotionEvent.ACTION_UP && kotlin.math.abs(dx) > view.width * 0.3f) {
                        if (dx > 0) BtQueue.playNext(c, v)
                        else if (org.schabi.newpipe.player.helper.PlayerHolder.getInstance().isPlayQueueReady) BtQueue.addToEnd(c, v)
                        else BtQueue.playNext(c, v)
                    }
                    view.animate().translationX(0f).setDuration(180).withEndAction { bg.visibility = View.INVISIBLE; view.background = origBg }.start()
                    true
                }
                else -> false
            }
        }
        return wrap
    }

    private fun unusedEnd(r: View): View {
        return r
    }

    /** 노래·영상 메뉴: 다음에 재생 · 재생목록 맨 끝에 추가 */
    fun songMenu(it: YtMusic.Item) {
        val vid = it.videoId ?: return
        val a = act()
        val v = YtApi.Video(vid, it.title, it.subtitle.substringBefore(" · "), it.thumb)
        BtSheet.show(a, it.title) { body, d ->
            body.addView(BtSheet.row(a, R.drawable.ic_share, "공유", null) {
                d.dismiss()
                a.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, v.url); putExtra(android.content.Intent.EXTRA_SUBJECT, it.title)
                }, "공유"))
            })
            body.addView(BtSheet.row(a, R.drawable.ic_add_circle_outline, "플레이리스트에 추가", "내 유튜브 재생목록에 저장") {
                d.dismiss(); SaveToPlaylist.show(a, v.url, emptyList())
            })
            val liked = BtLikes.isLiked(a, vid)
            body.addView(BtSheet.row(a, if (liked) R.drawable.ic_bt_check_circle else R.drawable.ic_bt_add_circle,
                if (liked) "좋아요 표시한 곡에서 빼기" else "좋아요 표시한 곡에 추가", null) { d.dismiss(); BtLikes.toggle(a, v) })
            body.addView(BtSheet.row(a, R.drawable.ic_radio, "믹스 시작", "이 곡과 비슷한 노래로 끝없이") {
                d.dismiss(); BtMix.start(a, vid, it.title, v.channel, it.thumb)
            })
            body.addView(BtSheet.row(a, R.drawable.ic_playlist_play, "다음에 재생",
                "지금 영상 바로 다음 (재생 중인 게 없으면 새로 재생)") {
                d.dismiss(); BtQueue.playNext(a, v)
            })
            if (org.schabi.newpipe.player.helper.PlayerHolder.getInstance().isPlayQueueReady) {
                body.addView(BtSheet.row(a, R.drawable.ic_playlist_add, "재생목록 맨 끝에 추가", null) {
                    d.dismiss(); BtQueue.addToEnd(a, v)
                })
            }
            if (it.browseId?.startsWith("MPRE") == true) {
                body.addView(BtSheet.row(a, R.drawable.ic_bt_album, "앨범으로 가기", null) { d.dismiss(); YtmPageFragment.open(a.supportFragmentManager, it.browseId, it.title) })
            } else {
                body.addView(BtSheet.row(a, R.drawable.ic_bt_album, "앨범으로 가기", null) {
                    d.dismiss(); YtmPageFragment.openAlbumOf(a, BtLyrics.cleanTitle(it.title), BtLyrics.cleanArtist(v.channel))
                })
            }
            BtLyrics.cleanArtist(v.channel)?.let { who ->
                body.addView(BtSheet.row(a, R.drawable.ic_person, "아티스트로 이동하기", who) { d.dismiss(); YtmPageFragment.openArtistByName(a, who) })
            }
            body.addView(BtSheet.row(a, R.drawable.ic_bt_timer, "수면 타이머", null) { d.dismiss(); BtAudio.showSleepSheet(a) })
        }
    }

    /** 뮤직비디오: 넓은 16:9 그림 */
    private fun videoTile(sec: YtMusic.Section, it: YtMusic.Item): View {
        val c = act()
        val w = if (tabletLike) 300 else 250
        val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(4), dp(6), dp(8)) }
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(12).toFloat()); clipToOutline = true
        }
        CoilHelper.loadThumbnail(img, it.thumb)
        t.addView(img, LinearLayout.LayoutParams(dp(w), dp(w * 9 / 16)))
        val tv = BtUi.text(c, it.title, 15f, bold = true, lines = 2).apply { setPadding(0, dp(6), 0, 0) }
        val sv = BtUi.text(c, it.subtitle, 13f, alpha = 0.65f, lines = 1)
        BtTitles.bindSong(tv, sv, it.videoId, it.title, it.subtitle)
        t.addView(tv, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        t.addView(sv, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        BtUi.clickable(t) { if (it.videoId != null) playSection(sec, it) else openYtm(it) }
        if (it.videoId != null) t.setOnLongClickListener { _ -> songMenu(it); true }
        return t
    }

    /** 아티스트: 동그라미 */
    private fun artistTile(it: YtMusic.Item): View {
        val c = act()
        val w = if (tabletLike) 160 else 130
        val t = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(4), dp(8), dp(8))
        }
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(w / 2).toFloat()); clipToOutline = true
        }
        CoilHelper.loadAvatar(img, it.thumb)
        t.addView(img, LinearLayout.LayoutParams(dp(w), dp(w)))
        t.addView(BtUi.text(c, it.title, 15f, bold = true, lines = 1).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0)
        }, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        BtUi.clickable(t) { openYtm(it) }
        return t
    }

    /** 앨범·재생목록: 네모 그림 + 오른쪽 아래 재생 동그라미 (누르면 바로 재생, 그림을 누르면 곡 목록) */
    private fun squareTile(it: YtMusic.Item, onPlay: (() -> Unit)?): View {
        val c = act()
        val w = if (tabletLike) 180 else 150
        val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(4), dp(6), dp(8)) }
        val frame = FrameLayout(c)
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(12).toFloat()); clipToOutline = true
        }
        CoilHelper.loadThumbnail(img, it.thumb)
        frame.addView(img, FrameLayout.LayoutParams(dp(w), dp(w)))
        val play = onPlay ?: it.playlistId?.let { pl -> { playPlaylist(pl, it.title, it.thumb) } }
        if (play != null) {
            val btn = ImageView(c).apply {
                setImageResource(R.drawable.ic_play_arrow)
                imageTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
                background = BtUi.rounded(BtUi.ACCENT, dp(20).toFloat())
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            BtUi.clickable(btn) { play() }
            frame.addView(btn, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(8), dp(8)) })
        }
        t.addView(frame)
        t.addView(BtUi.text(c, it.title, 15f, bold = true, lines = 2).apply { setPadding(0, dp(6), 0, 0) }, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        t.addView(BtUi.text(c, it.subtitle, 13f, alpha = 0.65f, lines = 1), LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
        BtUi.clickable(t) { if (onPlay != null) onPlay() else openYtm(it) }
        return t
    }

    /** 칸 안의 노래들을 이어서 재생 (누른 곡부터) */
    /** '노래 믹스' 같은 믹스 칸은 바로 틀지 않고 곡 목록 화면부터 (목록 화면 안에서는 false) */
    var openMixAsList = true

    /** 곡을 누르면 큰 재생 화면을 띄움 (재생목록·앨범 화면 안에서는 false — 목록 그대로, 아래 작은 플레이어로) */
    var openPlayerOnPlay = true

    /** 검색 화면: 곡을 누르면 그 곡 + 어울리는 곡 믹스를 자동으로 (설정 '자동 믹스') */
    var autoMix: (() -> Boolean)? = null

    /** 아티스트 화면: 곡을 누르면 그 아티스트 믹스로 (처리했으면 true) */
    var artistPlay: ((YtMusic.Item) -> Boolean)? = null

    fun playSection(sec: YtMusic.Section, from: YtMusic.Item) {
        val vid = from.videoId
        if (vid != null && artistPlay?.invoke(from) == true) {
            afterPlayed()
            return
        }
        if (vid != null && autoMix?.invoke() == true && BtMix.autoOn(act())) {
            if (!MusicResume.jumpInPlaying("mix:$vid", vid)) {
                BtMix.start(act(), vid, from.title, from.subtitle.substringBefore(" · ").ifBlank { null }, from.thumb, openScreen = openPlayerOnPlay)
            }
            afterPlayed()
            return
        }
        if (openMixAsList && Regex("(?i)믹스|mix|ミックス").containsMatchIn(sec.title)) {
            YtmPageFragment.openSection(act().supportFragmentManager, sec)
            return
        }
        val songs = sec.items.filter { it.videoId != null }
        if (songs.isEmpty()) return
        val start = songs.indexOf(from).coerceAtLeast(0)
        val key = "ytm:" + sec.title.ifEmpty { "music" }
        // 이미 이 목록을 듣는 중이면 누른 곡으로 넘기기만
        if (from.videoId != null && MusicResume.jumpInPlaying(key, from.videoId)) {
            afterPlayed()
            return
        }
        MusicResume.play(
            act(), key, sec.title.ifEmpty { "유튜브 뮤직" },
            songs.first().thumb, songs.map { YtApi.Video(it.videoId!!, it.title, it.subtitle.substringBefore(" · ").ifBlank { null }, it.thumb) },
            start = start, shuffle = false, openScreen = openPlayerOnPlay
        )
        afterPlayed()
    }

    /** 앨범·재생목록을 곡 목록으로 받아 바로 재생 */
    fun playPlaylist(playlistId: String, title: String, thumb: String?) {
        if (busy) return
        busy = true
        val c = act()
        Toast.makeText(c, "'$title' 불러오는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching {
                // 유튜브 뮤직 재생목록(RDCLAK…)은 NewPipe 가 믹스로 보고 못 염 → 유튜브 재생목록 페이지에서 곡을 받음
                val viaNewPipe = if (playlistId.startsWith("RDCLAK")) emptyList() else runCatching {
                    val info = org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(
                        org.schabi.newpipe.extractor.NewPipe.getService(YtAccount.youtubeServiceId),
                        "https://www.youtube.com/playlist?list=$playlistId"
                    )
                    info.relatedItems.mapNotNull { s ->
                        val id = Regex("[?&]v=([\\w-]{11})").find(s.url)?.groupValues?.get(1) ?: return@mapNotNull null
                        YtApi.Video(id, s.name, s.uploaderName, s.thumbnails.lastOrNull()?.url)
                    }
                }.getOrDefault(emptyList())
                viaNewPipe.ifEmpty {
                    YtMusic.youtubePlaylist(c, playlistId).second.map { YtApi.Video(it.videoId!!, it.title, it.subtitle.ifBlank { null }, it.thumb) }
                }
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                busy = false
                if (!alive()) return@post
                r.onSuccess { songs ->
                    MusicResume.play(act(), "ytm:$playlistId", title, thumb ?: songs.firstOrNull()?.thumbnail, songs, shuffle = false)
                    afterPlayed()
                }.onFailure { Toast.makeText(act(), "불러오지 못했어요: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    fun openYtm(it: YtMusic.Item) {
        val fm = act().supportFragmentManager
        val bid = it.browseId
        when {
            it.videoId != null -> {
                MusicResume.play(
                    act(), "ytm:" + it.videoId, it.title, it.thumb,
                    listOf(YtApi.Video(it.videoId, it.title, it.subtitle, it.thumb)), shuffle = false
                )
                afterPlayed()
            }
            bid != null && (bid.startsWith("UC") || bid.startsWith("MPRE") || bid.startsWith("VL")) ->
                YtmPageFragment.open(fm, bid, it.title)
            it.playlistId != null -> YtmPageFragment.open(fm, "VL" + it.playlistId, it.title)
            else -> Toast.makeText(act(), "이 항목은 열 수 없어요.", Toast.LENGTH_SHORT).show()
        }
    }
}
