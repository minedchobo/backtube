package org.schabi.newpipe.ytaccount

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.schabi.newpipe.R
import org.schabi.newpipe.backtube.BtUi
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.util.image.CoilHelper

/** 귤튜브: 계정의 좋아요 동영상 / 재생목록 / 재생목록 안 동영상 목록 (그린튜브 모양). */
class YtListActivity : AppCompatActivity() {

    private sealed class Row {
        data class Pl(val p: YtApi.Playlist) : Row()
        data class Vid(val v: YtApi.Video) : Row()
    }

    private val rows = ArrayList<Row>()
    private lateinit var status: TextView
    private lateinit var countText: TextView
    private lateinit var loading: ProgressBar
    private lateinit var actions: LinearLayout
    private val adapter = RowAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        val c = this
        fun dp(v: Int) = BtUi.dp(c, v)
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_LIKED
        val heading = intent.getStringExtra(EXTRA_TITLE) ?: "목록"
        title = heading

        // 머리말: 큰 제목 / [내 채널 사진·이름 ....... 동영상 N개] / [배경 | 모두 재생 | 섞기]
        val header = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
        }
        header.addView(BtUi.text(c, heading, 26f, bold = true, lines = 2))
        val owner = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(4))
        }
        val ava = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(18).toFloat())
            clipToOutline = true
        }
        CoilHelper.loadAvatar(ava, YtAccount.channelAvatar(c))
        owner.addView(ava, LinearLayout.LayoutParams(dp(36), dp(36)))
        owner.addView(
            BtUi.text(c, YtAccount.channelTitle(c) ?: "", 16f, lines = 1),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
        )
        countText = BtUi.text(c, "", 16f, alpha = 0.8f)
        owner.addView(countText)
        header.addView(owner)

        status = BtUi.text(c, "불러오는 중…", 15f, alpha = 0.7f).apply { setPadding(0, dp(8), 0, 0) }
        header.addView(status)
        loading = ProgressBar(c)
        header.addView(loading, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(16)
        })

        actions = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = BtUi.rounded(0x1A808080, dp(14).toFloat())
            visibility = View.GONE
        }
        val w = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        actions.addView(BtUi.actionButton(c, R.drawable.ic_headset, "소리만") { playAll(background = true) }, w)
        actions.addView(BtUi.divider(c, vertical = true))
        actions.addView(BtUi.actionButton(c, R.drawable.ic_play_arrow, "모두 재생") { playAll(false) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        actions.addView(BtUi.divider(c, vertical = true))
        actions.addView(BtUi.actionButton(c, R.drawable.ic_shuffle, "섞기") { playAll(false, shuffle = true) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        if (mode == MODE_PLAYLISTS) {
            val add = BtUi.actionButton(c, R.drawable.ic_add, "새 재생목록") {
                org.schabi.newpipe.backtube.SaveToPlaylist.newPlaylist(this, null) { reload() }
            }.apply { background = BtUi.rounded(0x1A808080, dp(14).toFloat()) }
            header.addView(add, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        }

        val list = ListView(c).apply {
            divider = null
            addHeaderView(header, null, false)
            adapter = this@YtListActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> onRowClick(pos - headerViewsCount) }
        }
        val topTitle = when (mode) {
            MODE_PLAYLIST -> "재생목록"
            else -> heading
        }
        setContentView(BtUi.withTopBar(c, topTitle, list))

        load(mode, intent.getStringExtra(EXTRA_PLAYLIST_ID))
    }

    private fun load(mode: String, playlistId: String?) {
        Thread {
            try {
                val token = YtAccount.tokenBlocking(applicationContext)
                    ?: throw IllegalStateException("보관함 → 계정에서 다시 로그인해 주세요.")
                val api = YtApi(token)
                val result: List<Row> = when (mode) {
                    MODE_PLAYLISTS -> api.playlists().map { Row.Pl(it) }
                    MODE_PLAYLIST -> api.playlistVideos(playlistId!!).map { Row.Vid(it) }
                    else -> api.likedVideos().map { Row.Vid(it) }
                }
                runOnUiThread {
                    rows.clear()
                    rows.addAll(result)
                    adapter.notifyDataSetChanged()
                    loading.visibility = View.GONE
                    val videos = result.any { it is Row.Vid }
                    countText.text = if (videos) "동영상 ${result.size}개" else "재생목록 ${result.size}개"
                    status.visibility = if (result.isEmpty()) View.VISIBLE else View.GONE
                    status.text = "아직 아무것도 없어요."
                    actions.visibility = if (videos) View.VISIBLE else View.GONE
                }
            } catch (e: Exception) {
                runOnUiThread {
                    loading.visibility = View.GONE
                    status.text = AccountActivity.errorText(e)
                }
            }
        }.start()
    }

    // 재생목록 곡은 모두 음악 방식: 곡은 늘 처음부터, '이어 듣기'에 기억
    private fun songs() = rows.filterIsInstance<Row.Vid>().map { it.v }
    private fun listKey() = intent.getStringExtra(EXTRA_PLAYLIST_ID) ?: "__liked__"

    private fun playAll(background: Boolean, shuffle: Boolean = false, start: Int = 0) {
        val songs = songs()
        if (songs.isEmpty()) return
        org.schabi.newpipe.backtube.MusicResume.play(
            this, listKey(), title.toString(), songs.firstOrNull()?.thumbnail, songs,
            start = start, background = background, shuffle = shuffle
        )
    }

    private fun onRowClick(pos: Int) {
        if (pos !in rows.indices) return
        when (val r = rows[pos]) {
            is Row.Pl -> openPlaylist(this, r.p.id, r.p.title)
            // 누른 곡부터 목록 끝까지
            is Row.Vid -> playAll(background = false, start = songs().indexOf(r.v))
        }
    }

    private class Holder(val view: LinearLayout, val thumb: ImageView, val count: TextView?,
                         val t1: TextView, val t2: TextView, val more: View? = null)

    private fun playlistMenu(p: YtApi.Playlist) = org.schabi.newpipe.backtube.PlaylistMenu.show(this, p) { reload() }

    private fun reload() = load(intent.getStringExtra(EXTRA_MODE) ?: MODE_LIKED, intent.getStringExtra(EXTRA_PLAYLIST_ID))

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Pl) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val r = rows[position]
            val h = (convertView?.tag as? Holder) ?: makeRow(r is Row.Pl)
            when (r) {
                is Row.Pl -> {
                    h.t1.text = r.p.title
                    h.t2.text = listOf(org.schabi.newpipe.backtube.BtSheet.privacyName(r.p.privacy), "재생목록")
                        .filter { it.isNotEmpty() }.joinToString(" • ")
                    h.count?.text = "동영상 ${r.p.count}개"
                    h.more?.visibility = View.VISIBLE
                    h.more?.setOnClickListener { playlistMenu(r.p) }
                    CoilHelper.loadThumbnail(h.thumb, r.p.thumbnail)
                }
                is Row.Vid -> {
                    h.t1.text = r.v.title
                    h.t2.text = r.v.channel ?: ""
                    CoilHelper.loadThumbnail(h.thumb, r.v.thumbnail)
                }
            }
            return h.view
        }

        private fun makeRow(playlist: Boolean): Holder {
            val c = this@YtListActivity
            val tablet = resources.configuration.smallestScreenWidthDp >= 600
            val (box, img, count) = BtUi.thumbBox(c, if (tablet) 240 else 168, playlist)
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(BtUi.dp(c, 16), BtUi.dp(c, 8), BtUi.dp(c, 16), BtUi.dp(c, 8))
                layoutParams = android.widget.AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            row.addView(box)
            val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            val t1 = BtUi.text(c, "", if (tablet) 18f else 16f, lines = 2)
            val t2 = BtUi.text(c, "", 14f, alpha = 0.65f, lines = 1).apply {
                setPadding(0, BtUi.dp(c, 4), 0, 0)
            }
            texts.addView(t1)
            texts.addView(t2)
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = BtUi.dp(c, 12)
            })
            var more: View? = null
            if (playlist) {
                more = BtUi.icon(c, R.drawable.ic_more_vert, 24).apply {
                    setPadding(BtUi.dp(c, 8), BtUi.dp(c, 4), 0, BtUi.dp(c, 4))
                    isFocusable = false
                }
                row.addView(more, LinearLayout.LayoutParams(BtUi.dp(c, 32), BtUi.dp(c, 36)))
            }
            val h = Holder(row, img, count, t1, t2, more)
            row.tag = h
            return h
        }
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PLAYLIST_ID = "playlist_id"
        private const val MODE_LIKED = "liked"
        private const val MODE_PLAYLISTS = "playlists"
        private const val MODE_PLAYLIST = "playlist"

        fun openLiked(c: Context) = c.startActivity(
            Intent(c, YtListActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_LIKED).putExtra(EXTRA_TITLE, "좋아요 표시한 동영상")
        )

        fun openPlaylists(c: Context) = c.startActivity(
            Intent(c, YtListActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_PLAYLISTS).putExtra(EXTRA_TITLE, "내 재생목록")
        )

        fun openPlaylist(c: Context, id: String, title: String) = c.startActivity(
            Intent(c, YtListActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_PLAYLIST).putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_PLAYLIST_ID, id)
        )
    }
}
