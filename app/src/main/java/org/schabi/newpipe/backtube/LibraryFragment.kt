package org.schabi.newpipe.backtube

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.schabi.newpipe.BaseFragment
import org.schabi.newpipe.R
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.local.history.HistoryRecordManager
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.image.CoilHelper
import org.schabi.newpipe.ytaccount.AccountActivity
import org.schabi.newpipe.ytaccount.DeviceLists
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi
import org.schabi.newpipe.ytaccount.YtListActivity

/**
 * 귤튜브 보관함 (그린튜브 '도서관' 모양):
 * 계정 머리말 → 최근 본 동영상(가로 줄) → 기록·좋아요·다운로드… → 내 재생목록 → 설정
 */
class LibraryFragment : BaseFragment() {

    private lateinit var accountAvatar: ImageView
    private lateinit var accountName: TextView
    private lateinit var accountSub: TextView
    private lateinit var recentBox: LinearLayout
    private lateinit var recentRow: LinearLayout
    private lateinit var musicHint: LinearLayout
    private lateinit var musicHintTitle: TextView
    private lateinit var playlistBox: LinearLayout
    private var shownPlaylistsFor: String? = null

    private fun dp(v: Int) = BtUi.dp(requireContext(), v)
    private val tablet get() = resources.configuration.smallestScreenWidthDp >= 600

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val c = requireContext()
        // 화면을 새로 만들면 재생목록 칸도 새로 비어 있음 → 다시 불러오게 (기록 등을 보고 돌아오면 '재생목록'이 텅 비었음)
        shownPlaylistsFor = null
        val fm = { requireActivity().supportFragmentManager }
        val list = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(32))
        }

        // 계정 머리말
        val acc = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(12), dp(12))
        }
        accountAvatar = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = BtUi.rounded(0x33808080, dp(28).toFloat())
            clipToOutline = true
        }
        acc.addView(accountAvatar, LinearLayout.LayoutParams(dp(56), dp(56)))
        val accTexts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        accountName = BtUi.text(c, "", 20f, bold = true, lines = 1)
        accountSub = BtUi.text(c, "", 14f, alpha = 0.65f, lines = 1)
        accTexts.addView(accountName)
        accTexts.addView(accountSub)
        acc.addView(accTexts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(16) })
        acc.addView(BtUi.icon(c, R.drawable.ic_chevron_right, 26).apply { alpha = 0.6f })
        BtUi.clickable(acc) { AccountActivity.open(requireActivity()) }
        list.addView(acc)

        // 최근 본 동영상 (가로로 넘기기)
        recentBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        // 더보기 → 내가 본 동영상 전체 (기록)
        recentBox.addView(BtUi.sectionWithMore(c, "최근 본 동영상") { NavigationHelper.openStatisticFragment(fm()) })
        recentRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        recentBox.addView(BtHScroll(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(recentRow)
        })
        // 음악을 '최근 본 동영상'에서 찾는 사람에게: 들은 노래는 '최근 들은 음악'에 따로 모여 있다고 알려 줌
        musicHint = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = BtUi.rounded(0x22FF9500, dp(14).toFloat())
            setPadding(dp(14), dp(10), dp(10), dp(10))
            visibility = View.GONE
        }
        musicHint.addView(BtUi.icon(c, R.drawable.ic_music_note, 26, BtUi.ACCENT), LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(12) })
        val hintTexts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        musicHintTitle = BtUi.text(c, "최근 들은 음악", 15f, bold = true)
        hintTexts.addView(musicHintTitle)
        hintTexts.addView(BtUi.text(c, "들은 노래만 모아 봤어요 · 누르면 바로 음악으로 재생", 13f, alpha = 0.7f))
        musicHint.addView(hintTexts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        musicHint.addView(BtUi.icon(c, R.drawable.ic_chevron_right, 24).apply { alpha = 0.6f })
        BtUi.clickable(musicHint) { YtmPageFragment.openHistory(requireActivity().supportFragmentManager) }
        recentBox.addView(musicHint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(16), dp(10), dp(16), dp(2))
        })
        list.addView(recentBox)

        list.addView(BtUi.divider(c, vertical = false))
        list.addView(BtUi.navRow(c, R.drawable.ic_history, "기록", "내가 본 동영상") {
            NavigationHelper.openStatisticFragment(fm())
        })
        list.addView(BtUi.navRow(c, R.drawable.ic_thumb_up, "좋아요 표시한 동영상", if (YtAccount.noChannel(c)) "이 기기에 저장" else "유튜브 계정") {
            needLogin { YtListActivity.openLiked(c) }
        })
        list.addView(BtUi.navRow(c, R.drawable.ic_bookmark, "저장한 재생목록", "이 기기에 저장") {
            NavigationHelper.openBookmarksFragment(fm())
        })
        list.addView(BtUi.navRow(c, R.drawable.ic_file_download, "다운로드", "인터넷 없이 보기") {
            NavigationHelper.openDownloads(requireActivity())
        })
        list.addView(BtUi.navRow(c, R.drawable.ic_tv, "구독 채널", "채널 목록 보기·정리") {
            NavigationHelper.openSubscriptionFragment(fm())
        })

        list.addView(BtUi.section(c, "재생목록"))
        playlistBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        list.addView(playlistBox)

        // 예전 왼쪽 ≡ 메뉴에 있던 설정·정보는 여기로 (유튜브 '내 페이지'처럼 맨 아래)
        list.addView(BtUi.divider(c, vertical = false))
        list.addView(BtUi.navRow(c, R.drawable.ic_settings, "설정", "재생·다운로드·화면·알림") { NavigationHelper.openSettings(c) })
        list.addView(BtUi.navRow(c, R.drawable.ic_info_outline, "귤튜브 정보", "버전 ${org.schabi.newpipe.BuildConfig.VERSION_NAME} · 업데이트 확인 · 바뀐 점") { NavigationHelper.openAbout(c) })

        return ScrollView(c).apply { addView(BtUi.centered(c, list, maxDp = 900, wrapHeight = true)) }
    }

    override fun onResume() {
        super.onResume()
        val c = requireContext()
        val loggedIn = YtAccount.isLoggedIn(c)
        if (loggedIn) {
            accountName.text = YtAccount.channelTitle(c)
            accountSub.text = "계정 관리"
            CoilHelper.loadAvatar(accountAvatar, YtAccount.channelAvatar(c))
        } else {
            accountName.text = "로그인"
            accountSub.text = "구글 계정으로 내 구독·재생목록 보기"
            accountAvatar.setImageResource(R.drawable.placeholder_person)
        }
        loadRecent()
        loadPlaylists(loggedIn)
        // 유튜브에서 채널을 새로 만들었으면 바로 반영 (채널 이름·사진, '이 기기에 저장' 안내)
        if (loggedIn) YtAccount.refreshChannel(c) { if (isAdded && view != null) { shownPlaylistsFor = null; onResume() } }
    }

    private fun needLogin(action: () -> Unit) {
        if (YtAccount.isLoggedIn(requireContext())) action() else AccountActivity.open(requireActivity())
    }

    // ---------- 최근 본 동영상 ----------

    private fun loadRecent() {
        val app = requireContext().applicationContext
        Thread {
            val items = runCatching {
                HistoryRecordManager(app).getStreamHistorySortedById().blockingFirst()
                    .sortedByDescending { it.accessDate }
                    .distinctBy { it.streamId }
                    .take(15)
                    .map { it.streamEntity to it.accessDate.toInstant().toEpochMilli() }
            }.getOrDefault(emptyList())
            view?.post { showRecent(items) }
        }.start()
    }

    private fun showRecent(items: List<Pair<StreamEntity, Long>>) {
        if (!isAdded) return
        val c = requireContext()
        recentRow.removeAllViews()
        recentBox.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        val w = if (tablet) 260 else 180
        // 음악 탭(노래 모드)에서 들은 곡 → 누르면 영상 화면이 아니라 바로 음악으로
        val music = BtMusicHistory.list(c).associateBy { it.id }
        var musicCount = 0
        for ((s, seenAt) in items) {
            val vid = YtApi.videoIdFromUrl(s.url)
            // 마지막으로 튼 게 음악 탭(노래 모드)일 때만 — 그 뒤에 영상으로 다시 봤으면 영상 화면으로
            // (음악 기록은 10초 들은 뒤 남고, 시청 기록은 틀 때 남음 → 음악 기록이 시청 기록보다 앞서면 영상으로 본 것)
            // (영상으로 들은 노래는 '최근 들은 음악'에는 있어도 여기선 영상으로)
            val song = vid?.let { music[it] }?.takeIf { !it.video && it.at >= seenAt - 5_000 }
            if (vid != null && music[vid] != null) musicCount++ // 안내 카드용: 영상으로 들은 노래도 셈
            val card = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6), 0, dp(6), dp(4))
            }
            val (box, img, _) = BtUi.thumbBox(c, w, playlist = false)
            CoilHelper.loadThumbnail(img, s.thumbnailUrl)
            if (song != null) {
                // 왼쪽 위 작은 ♪ 표시: 음악으로 열림
                box.addView(BtUi.icon(c, R.drawable.ic_music_note, 16, android.graphics.Color.WHITE).apply {
                    background = BtUi.rounded(0xCC000000.toInt(), dp(12).toFloat())
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                }, android.widget.FrameLayout.LayoutParams(dp(24), dp(24), Gravity.START or Gravity.TOP).apply {
                    setMargins(dp(6), dp(6), 0, 0)
                })
            }
            card.addView(box)
            val tv = BtUi.text(c, s.title, 15f, lines = 2).apply { setPadding(0, dp(6), 0, 0) }
            val uv = BtUi.text(c, s.uploader, 13f, alpha = 0.65f, lines = 1)
            BtTitles.bind(tv, s.url, s.title, uv, s.uploader) // 영어 음원 제목·'X - Topic' 도 내 언어로
            card.addView(tv, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
            card.addView(uv, LinearLayout.LayoutParams(dp(w), WRAP_CONTENT))
            BtUi.clickable(card) {
                if (song != null && vid != null) {
                    BtMix.start(requireActivity(), vid, song.title, song.artist, song.thumb ?: s.thumbnailUrl)
                } else {
                    NavigationHelper.openVideoDetailFragment(
                        c, requireActivity().supportFragmentManager,
                        s.serviceId, s.url, s.title, null, false
                    )
                }
            }
            recentRow.addView(card)
        }
        // 최근 본 것 중 노래가 여럿이면 '최근 들은 음악'으로 안내
        val total = BtMusicHistory.list(c).size
        musicHint.visibility = if (musicCount >= 2 && total > 0) View.VISIBLE else View.GONE
        musicHintTitle.text = "최근 들은 음악 ${total}곡"
    }

    // ---------- 내 재생목록 (유튜브 계정) ----------

    private fun loadPlaylists(loggedIn: Boolean) {
        val c = requireContext()
        if (!loggedIn) {
            shownPlaylistsFor = null
            playlistBox.removeAllViews()
            playlistBox.addView(BtUi.navRow(c, R.drawable.ic_playlist_play, "내 재생목록 보기", "구글 계정으로 로그인하면 보여요") {
                AccountActivity.open(requireActivity())
            })
            return
        }
        val who = YtAccount.channelTitle(c)
        if (shownPlaylistsFor == who) return // 이미 보여 줌
        shownPlaylistsFor = who
        playlistBox.removeAllViews()
        playlistBox.addView(BtUi.text(c, "불러오는 중…", 15f, alpha = 0.6f).apply {
            setPadding(dp(18), dp(4), dp(18), dp(8))
        })
        val app = c.applicationContext
        Thread {
            val result = runCatching {
                val token = YtAccount.tokenBlocking(app) ?: error("다시 로그인해 주세요.")
                YtApi(token).playlists()
            }
            view?.post { showPlaylists(result) }
        }.start()
    }

    private fun showPlaylists(result: Result<List<YtApi.Playlist>>) {
        if (!isAdded) return
        val c = requireContext()
        playlistBox.removeAllViews()
        val lists = result.getOrElse {
            shownPlaylistsFor = null
            playlistBox.addView(BtUi.text(c, AccountActivity.errorText(it), 15f, alpha = 0.7f).apply {
                setPadding(dp(18), dp(4), dp(18), dp(8))
            })
            // 채널 없는 계정: 계정 화면으로 바로
            if (it is YtApi.NoChannel) {
                playlistBox.addView(BtUi.navRow(c, R.drawable.ic_person, "다른 계정으로 로그인", null) {
                    AccountActivity.open(requireActivity())
                })
            }
            return
        }
        val noChannel = YtAccount.noChannel(c)
        if (noChannel) {
            // 채널 없는 계정: 재생목록·좋아요를 이 기기에 저장해서 똑같이 씀
            playlistBox.addView(BtUi.text(c, "유튜브 채널이 없는 계정이라 재생목록은 이 기기에 저장돼요.", 14f, alpha = 0.6f).apply {
                setPadding(dp(18), dp(4), dp(18), dp(8))
            })
        }
        if (lists.isEmpty()) {
            playlistBox.addView(BtUi.text(c, if (noChannel) "아직 만든 재생목록이 없어요." else "유튜브에 만든 재생목록이 없어요.", 15f, alpha = 0.6f).apply {
                setPadding(dp(18), dp(4), dp(18), dp(8))
            })
        }
        playlistBox.addView(BtUi.navRow(c, R.drawable.ic_add, "새 재생목록", null) {
            SaveToPlaylist.newPlaylist(requireActivity(), null) { shownPlaylistsFor = null; loadPlaylists(true) }
        })
        if (lists.isEmpty()) return
        for (p in lists) {
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(18), dp(8), dp(18), dp(8))
            }
            val (box, img, count) = BtUi.thumbBox(c, if (tablet) 220 else 160, playlist = true)
            CoilHelper.loadThumbnail(img, p.thumbnail)
            count?.text = "동영상 ${p.count}개"
            row.addView(box)
            val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(BtUi.text(c, p.title, 17f, lines = 2))
            texts.addView(BtUi.text(c, listOf(if (DeviceLists.isDevice(p.id)) "이 기기" else BtSheet.privacyName(p.privacy), "재생목록").filter { it.isNotEmpty() }.joinToString(" • "),
                14f, alpha = 0.65f).apply { setPadding(0, dp(4), 0, 0) })
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
            // ⋮ : 수정 · 삭제 (누를 때만 메뉴가 뜸)
            val more = BtUi.icon(c, R.drawable.ic_more_vert, 24).apply { setPadding(dp(8), dp(4), 0, dp(4)) }
            BtUi.clickable(more) { PlaylistMenu.show(requireActivity(), p) { shownPlaylistsFor = null; loadPlaylists(true) } }
            row.addView(more, LinearLayout.LayoutParams(dp(36), dp(40)))
            BtUi.clickable(row) { YtListActivity.openPlaylist(c, p.id, p.title) }
            playlistBox.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }
}
