package org.schabi.newpipe.ytaccount

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.util.image.CoilHelper

/** 백튜브: 계정의 좋아요 동영상 / 재생목록 / 재생목록 안 동영상 목록. */
class YtListActivity : AppCompatActivity() {

    private sealed class Row {
        data class Pl(val p: YtApi.Playlist) : Row()
        data class Vid(val v: YtApi.Video) : Row()
    }

    private val rows = ArrayList<Row>()
    private lateinit var status: TextView
    private lateinit var actions: LinearLayout
    private val adapter = RowAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_LIKED
        val heading = intent.getStringExtra(EXTRA_TITLE) ?: "목록"
        title = heading

        val pad = dp(12)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(TextView(this).apply {
            text = heading
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(pad, pad, pad, dp(4))
        })
        status = TextView(this).apply {
            setPadding(pad, 0, pad, dp(4))
            text = "불러오는 중…"
        }
        root.addView(status)

        actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(pad, 0, pad, 0)
            visibility = View.GONE
        }
        actions.addView(Button(this).apply {
            text = "배경"
            setOnClickListener { playAll(background = true) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        actions.addView(Button(this).apply {
            text = "모두 재생"
            setOnClickListener { playAll(background = false) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        actions.addView(Button(this).apply {
            text = "섞기"
            setOnClickListener { playAll(background = false, shuffle = true) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(actions)

        val list = ListView(this)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> onRowClick(pos) }
        root.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)

        load(mode, intent.getStringExtra(EXTRA_PLAYLIST_ID))
    }

    private fun load(mode: String, playlistId: String?) {
        Thread {
            try {
                val token = YtAccount.tokenBlocking(applicationContext)
                    ?: throw IllegalStateException("유튜브 계정 화면에서 다시 로그인해 주세요.")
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
                    status.text = if (result.isEmpty()) "비어 있어요." else "${result.size}개"
                    actions.visibility =
                        if (result.any { it is Row.Vid }) View.VISIBLE else View.GONE
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = AccountActivity.errorText(e) }
            }
        }.start()
    }

    private fun videoItems() = rows.filterIsInstance<Row.Vid>().map { it.v.toStreamInfoItem() }

    private fun playAll(background: Boolean, shuffle: Boolean = false) {
        val items = videoItems().let { if (shuffle) it.shuffled() else it }
        if (items.isEmpty()) return
        val queue = SinglePlayQueue(items, 0)
        if (background) {
            NavigationHelper.playOnBackgroundPlayer(this, queue, false)
        } else {
            NavigationHelper.playOnMainPlayer(this, queue, false)
        }
    }

    private fun onRowClick(pos: Int) {
        when (val r = rows[pos]) {
            is Row.Pl -> openPlaylist(this, r.p.id, r.p.title)
            is Row.Vid -> {
                // 누른 영상부터 목록 끝까지 이어서 재생
                val items = videoItems()
                val index = rows.filterIsInstance<Row.Vid>().indexOf(r)
                NavigationHelper.playOnMainPlayer(this, SinglePlayQueue(items, index), false)
            }
        }
    }

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: makeRowView()
            val thumb = row.getChildAt(0) as ImageView
            val texts = row.getChildAt(1) as LinearLayout
            val t1 = texts.getChildAt(0) as TextView
            val t2 = texts.getChildAt(1) as TextView
            when (val r = rows[position]) {
                is Row.Pl -> {
                    t1.text = r.p.title
                    t2.text = "동영상 ${r.p.count}개"
                    CoilHelper.loadThumbnail(thumb, r.p.thumbnail)
                }
                is Row.Vid -> {
                    t1.text = r.v.title
                    t2.text = r.v.channel ?: ""
                    CoilHelper.loadThumbnail(thumb, r.v.thumbnail)
                }
            }
            return row
        }

        private fun makeRowView(): LinearLayout {
            val c = this@YtListActivity
            return LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12), dp(6), dp(12), dp(6))
                addView(ImageView(c).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }, LinearLayout.LayoutParams(dp(128), dp(72)))
                addView(LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), 0, 0, 0)
                    addView(TextView(c).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    })
                    addView(TextView(c).apply {
                        maxLines = 1
                        alpha = 0.7f
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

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
