/*
 * Copyright 2019 Mauricio Colli <mauriciocolli@outlook.com>
 * FeedFragment.kt is part of NewPipe
 *
 * License: GPL-3.0+
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */

package org.schabi.newpipe.local.feed

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.Parcelable
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.evernote.android.state.State
import com.xwray.groupie.GroupieAdapter
import com.xwray.groupie.Item
import com.xwray.groupie.OnItemClickListener
import com.xwray.groupie.OnItemLongClickListener
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.schedulers.Schedulers
import java.time.OffsetDateTime
import java.util.function.Consumer
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.feed.model.FeedGroupEntity
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.databinding.FragmentFeedBinding
import org.schabi.newpipe.error.ErrorInfo
import org.schabi.newpipe.error.ErrorUtil
import org.schabi.newpipe.error.UserAction
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.fragments.BaseStateFragment
import org.schabi.newpipe.info_list.ItemViewMode
import org.schabi.newpipe.info_list.dialog.InfoItemDialog
import org.schabi.newpipe.ktx.animate
import org.schabi.newpipe.ktx.animateHideRecyclerViewAllowingScrolling
import org.schabi.newpipe.ktx.slideUp
import org.schabi.newpipe.local.feed.item.StreamItem
import org.schabi.newpipe.local.feed.service.FeedLoadService
import org.schabi.newpipe.local.subscription.SubscriptionManager
import org.schabi.newpipe.util.DeviceUtils
import org.schabi.newpipe.util.Localization
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.ThemeHelper.getGridSpanCountStreams
import org.schabi.newpipe.util.ThemeHelper.getItemViewMode
import org.schabi.newpipe.util.ThemeHelper.resolveDrawable
import org.schabi.newpipe.util.ThemeHelper.shouldUseGridLayout

class FeedFragment : BaseStateFragment<FeedState>() {
    private var _feedBinding: FragmentFeedBinding? = null
    private val feedBinding get() = _feedBinding!!

    private val disposables = CompositeDisposable()

    private lateinit var viewModel: FeedViewModel

    @State
    @JvmField
    var listState: Parcelable? = null

    private var groupId = FeedGroupEntity.GROUP_ALL_ID
    private var groupName = ""
    private var oldestSubscriptionUpdate: OffsetDateTime? = null

    private lateinit var groupAdapter: GroupieAdapter

    private var onSettingsChangeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var updateListViewModeOnResume = false
    private var isRefreshing = false
    private var autoReloaded = false

    private var lastNewItemsCount = 0

    init {
        setHasOptionsMenu(true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        groupId = arguments?.getLong(KEY_GROUP_ID, FeedGroupEntity.GROUP_ALL_ID)
            ?: FeedGroupEntity.GROUP_ALL_ID
        groupName = arguments?.getString(KEY_GROUP_NAME) ?: ""

        onSettingsChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (getString(R.string.list_view_mode_key).equals(key)) {
                updateListViewModeOnResume = true
            }
        }
        PreferenceManager.getDefaultSharedPreferences(activity)
            .registerOnSharedPreferenceChangeListener(onSettingsChangeListener)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_feed, container, false)
    }

    override fun onViewCreated(rootView: View, savedInstanceState: Bundle?) {
        // super.onViewCreated() calls initListeners() which require the binding to be initialized
        _feedBinding = FragmentFeedBinding.bind(rootView)
        super.onViewCreated(rootView, savedInstanceState)

        val factory = FeedViewModel.getFactory(requireContext(), groupId)
        viewModel = ViewModelProvider(this, factory)[FeedViewModel::class.java]
        viewModel.stateLiveData.observe(viewLifecycleOwner) { it?.let(::handleResult) }

        groupAdapter = GroupieAdapter().apply {
            setOnItemClickListener(listenerStreamItem)
            setOnItemLongClickListener(listenerStreamItem)
        }

        feedBinding.itemsList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                // Check if we scrolled to the top
                if (newState == RecyclerView.SCROLL_STATE_IDLE &&
                    !recyclerView.canScrollVertically(-1)
                ) {
                    if (tryGetNewItemsLoadedButton()?.isVisible == true) {
                        hideNewItemsLoaded(true)
                    }
                }
            }
        })

        feedBinding.itemsList.adapter = groupAdapter
        setupListViewMode()
    }

    override fun onPause() {
        super.onPause()
        listState = feedBinding.itemsList.layoutManager?.onSaveInstanceState()
    }

    override fun onResume() {
        super.onResume()
        updateRelativeTimeViews()
        view?.post { flushPendingErrors() }

        if (groupName.isNotEmpty()) {
            activity?.supportActionBar?.subtitle = groupName
        }

        if (updateListViewModeOnResume) {
            updateListViewModeOnResume = false

            setupListViewMode()
            if (viewModel.stateLiveData.value != null) {
                handleResult(viewModel.stateLiveData.value!!)
            }
        }
    }

    override fun onStop() {
        super.onStop()

        // Clear the activities' action bar subtitle when leaving the fragment to prevent
        // the feed group name from leaking into subsequent views. (#13366)
        if (activity?.supportActionBar?.subtitle == groupName) {
            activity?.supportActionBar?.subtitle = null
        }
    }

    private fun setupListViewMode() {
        // does everything needed to setup the layouts for grid or list modes
        // 귤튜브: 넓은 화면은 칸을 꽉 채우는 카드 (홈과 같게)
        groupAdapter.spanCount = if (shouldUseGridLayout(context)) org.schabi.newpipe.backtube.BtFeedFragment.gridSpan(resources.configuration.screenWidthDp) else 1
        feedBinding.itemsList.layoutManager = GridLayoutManager(requireContext(), groupAdapter.spanCount).apply {
            spanSizeLookup = groupAdapter.spanSizeLookup
        }
    }

    override fun initListeners() {
        super.initListeners()
        feedBinding.refreshRootView.setOnClickListener { reloadContent() }
        feedBinding.swipeRefreshLayout.setOnRefreshListener { reloadContent() }
        feedBinding.newItemsLoadedButton.setOnClickListener {
            hideNewItemsLoaded(true)
            feedBinding.itemsList.scrollToPosition(0)
        }
    }

    // /////////////////////////////////////////////////////////////////////////
    // Menu
    // /////////////////////////////////////////////////////////////////////////

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        activity.supportActionBar?.setDisplayShowTitleEnabled(true)
        activity.supportActionBar?.setTitle(R.string.fragment_feed_title)
        activity.supportActionBar?.subtitle = groupName

        inflater.inflate(R.menu.menu_feed_fragment, menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.menu_item_feed_help) {
            val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())

            val usingDedicatedMethod = sharedPreferences
                .getBoolean(getString(R.string.feed_use_dedicated_fetch_method_key), true)
            val enableDisableButtonText = when {
                usingDedicatedMethod -> R.string.feed_use_dedicated_fetch_method_disable_button
                else -> R.string.feed_use_dedicated_fetch_method_enable_button
            }

            AlertDialog.Builder(requireContext())
                .setMessage(R.string.feed_use_dedicated_fetch_method_help_text)
                .setNeutralButton(enableDisableButtonText) { _, _ ->
                    sharedPreferences.edit {
                        putBoolean(getString(R.string.feed_use_dedicated_fetch_method_key), !usingDedicatedMethod)
                    }
                }
                .setPositiveButton(resources.getString(R.string.ok), null)
                .show()
            return true
        } else if (item.itemId == R.id.menu_item_feed_toggle_played_items) {
            showStreamVisibilityDialog()
        }

        return super.onOptionsItemSelected(item)
    }

    private fun showStreamVisibilityDialog() {
        val dialogItems = arrayOf(
            getString(R.string.feed_show_watched),
            getString(R.string.feed_show_partially_watched),
            getString(R.string.feed_show_upcoming)
        )

        val checkedDialogItems = booleanArrayOf(
            viewModel.getShowPlayedItemsFromPreferences(),
            viewModel.getShowPartiallyPlayedItemsFromPreferences(),
            viewModel.getShowFutureItemsFromPreferences()
        )

        AlertDialog.Builder(requireContext())
            .setTitle(R.string.feed_hide_streams_title)
            .setMultiChoiceItems(dialogItems, checkedDialogItems) { _, which, isChecked ->
                checkedDialogItems[which] = isChecked
            }
            .setPositiveButton(R.string.ok) { _, _ ->
                viewModel.setSaveShowPlayedItems(checkedDialogItems[0])
                viewModel.setSaveShowPartiallyPlayedItems(checkedDialogItems[1])
                viewModel.setSaveShowFutureItems(checkedDialogItems[2])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onDestroyOptionsMenu() {
        super.onDestroyOptionsMenu()
        if (
            (groupName != "") &&
            (activity?.supportActionBar?.subtitle == groupName)
        ) {
            activity?.supportActionBar?.subtitle = null
        }
    }

    override fun onDestroy() {
        disposables.dispose()
        if (onSettingsChangeListener != null) {
            PreferenceManager.getDefaultSharedPreferences(activity)
                .unregisterOnSharedPreferenceChangeListener(onSettingsChangeListener)
            onSettingsChangeListener = null
        }

        super.onDestroy()
    }

    override fun onDestroyView() {
        // Ensure that all animations are canceled
        tryGetNewItemsLoadedButton()?.clearAnimation()

        feedBinding.itemsList.adapter = null
        _feedBinding = null
        super.onDestroyView()
    }

    // //////////////////////////////////////////////////////////////////////////
    // Handling
    // //////////////////////////////////////////////////////////////////////////

    override fun showLoading() {
        super.showLoading()
        feedBinding.itemsList.animateHideRecyclerViewAllowingScrolling()
        feedBinding.refreshRootView.animate(false, 0)
        feedBinding.loadingProgressText.animate(true, 200)
        feedBinding.swipeRefreshLayout.isRefreshing = true
        isRefreshing = true
    }

    override fun hideLoading() {
        super.hideLoading()
        feedBinding.itemsList.animate(true, 0)
        feedBinding.refreshRootView.animate(true, 200)
        feedBinding.loadingProgressText.animate(false, 0)
        feedBinding.swipeRefreshLayout.isRefreshing = false
        isRefreshing = false
    }

    override fun showEmptyState() {
        super.showEmptyState()
        feedBinding.itemsList.animateHideRecyclerViewAllowingScrolling()
        feedBinding.refreshRootView.animate(true, 200)
        feedBinding.loadingProgressText.animate(false, 0)
        feedBinding.swipeRefreshLayout.isRefreshing = false
    }

    override fun handleResult(result: FeedState) {
        when (result) {
            is FeedState.ProgressState -> handleProgressState(result)
            is FeedState.LoadedState -> handleLoadedState(result)
            is FeedState.ErrorState -> if (handleErrorState(result)) return
        }

        updateRefreshViewState()
    }

    override fun handleError() {
        super.handleError()
        feedBinding.itemsList.animateHideRecyclerViewAllowingScrolling()
        feedBinding.refreshRootView.animate(false, 0)
        feedBinding.loadingProgressText.animate(false, 0)
        feedBinding.swipeRefreshLayout.isRefreshing = false
        isRefreshing = false
    }

    /**
     * 귤튜브: 이미 보이는 영상이 있으면 새 영상을 뒤에서 받음 — 보던 목록을 그대로 두고(눌러서 볼 수 있게)
     * 위쪽 줄에만 '새 영상 불러오는 중'을 띄움. 다 받으면 목록이 바뀌고 '새 영상' 단추가 뜸.
     * (예전엔 새로고침하면 목록이 사라지고 다 받을 때까지 진행 막대만 보여서 기다려야 했음)
     */
    private var bgRefresh = false
    private var bgProgress: String? = null

    private fun handleProgressState(progressState: FeedState.ProgressState) {
        if (groupAdapter.itemCount > 0) {
            if (!bgRefresh) {
                bgRefresh = true
                context?.let { Toast.makeText(it, "새 영상을 불러올게요", Toast.LENGTH_SHORT).show() }
            }
            feedBinding.swipeRefreshLayout.isRefreshing = false
            isRefreshing = false
            bgProgress = if (progressState.maxProgress > 0 && progressState.currentProgress >= 0) {
                "${progressState.currentProgress}/${progressState.maxProgress}"
            } else {
                null
            }
            feedBinding.itemsList.animate(true, 0)
            feedBinding.refreshRootView.animate(true, 0)
            feedBinding.loadingProgressText.animate(false, 0)
            return
        }
        showLoading()

        val isIndeterminate = progressState.currentProgress == -1 &&
            progressState.maxProgress == -1

        feedBinding.loadingProgressText.text = if (!isIndeterminate) {
            "${progressState.currentProgress}/${progressState.maxProgress}"
        } else if (progressState.progressMessage > 0) {
            getString(progressState.progressMessage)
        } else {
            "∞/∞"
        }

        feedBinding.loadingProgressBar.isIndeterminate = isIndeterminate ||
            (progressState.maxProgress > 0 && progressState.currentProgress == 0)
        feedBinding.loadingProgressBar.progress = progressState.currentProgress

        feedBinding.loadingProgressBar.max = progressState.maxProgress
    }

    private fun showInfoItemDialog(item: StreamInfoItem) {
        val context = context
        val activity: Activity? = getActivity()
        if (context == null || context.resources == null || activity == null) return

        InfoItemDialog.Builder(activity, context, this, item).create().show()
    }

    private val listenerStreamItem = object : OnItemClickListener, OnItemLongClickListener {
        override fun onItemClick(item: Item<*>, view: View) {
            if (item is StreamItem && !isRefreshing) {
                val stream = item.streamWithState.stream
                NavigationHelper.openVideoDetailFragment(
                    requireContext(),
                    fm,
                    stream.serviceId,
                    stream.url,
                    stream.title,
                    null,
                    false
                )
            }
        }

        override fun onItemLongClick(item: Item<*>, view: View): Boolean {
            if (item is StreamItem && !isRefreshing) {
                showInfoItemDialog(item.streamWithState.stream.toStreamInfoItem())
                return true
            }
            return false
        }
    }

    /**
     * 귤튜브: 자주 올리는 채널이 줄줄이 이어지지 않게 섞음 (대체로 최신순은 유지).
     * 같은 채널은 바로 앞 3개 안에 다시 안 나오게 미뤘다가, 8칸 넘게 밀리면 그냥 넣음.
     */
    private var diversifySeq = 0

    private fun diversify(items: List<StreamItem>): List<StreamItem> {
        fun ch(i: StreamItem) = i.streamWithState.stream.uploaderUrl
        val out = ArrayList<StreamItem>(items.size)
        val pending = ArrayList<Pair<StreamItem, Int>>()
        fun ok(i: StreamItem) = out.takeLast(3).none { ch(it) == ch(i) }
        // 몇 달·몇 년 뒤로 잡아 둔 '예정' 방송(프리챗 등)이 늘 맨 위를 차지했음 → 이틀 넘게 남은 건 맨 뒤로
        val soon = java.time.OffsetDateTime.now().plusDays(2)
        val (later, now) = items.partition { it.streamWithState.stream.uploadDate?.isAfter(soon) == true }
        for (item in now) {
            var moved = true
            while (moved) {
                moved = false
                val idx = pending.indexOfFirst { (p, at) -> ok(p) || out.size - at > 8 }
                if (idx >= 0) { out += pending.removeAt(idx).first; moved = true }
            }
            if (ok(item)) out += item else pending += item to out.size
        }
        pending.forEach { out += it.first }
        out += later
        return out
    }

    @SuppressLint("StringFormatMatches")
    private fun handleLoadedState(loadedState: FeedState.LoadedState) {
        bgRefresh = false
        bgProgress = null
        val itemVersion = when (getItemViewMode(requireContext())) {
            ItemViewMode.GRID -> StreamItem.ItemVersion.CARD
            ItemViewMode.CARD -> StreamItem.ItemVersion.CARD
            else -> StreamItem.ItemVersion.NORMAL
        }
        loadedState.items.forEach { it.itemVersion = itemVersion }

        // This need to be saved in a variable as the update occurs async
        val oldOldestSubscriptionUpdate = oldestSubscriptionUpdate

        // 귤튜브: 채널 섞기는 뒤에서 (영상이 수천 개면 화면이 잠깐 멈췄음). 늦게 끝난 옛 결과는 버림
        val seq = ++diversifySeq
        val raw = loadedState.items
        disposables.add(
            Single.fromCallable { diversify(raw) }
                .subscribeOn(Schedulers.computation())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe({ list ->
                    if (seq != diversifySeq || view == null) return@subscribe
                    val highlight = {
                        oldOldestSubscriptionUpdate?.run {
                            highlightNewItemsAfter(oldOldestSubscriptionUpdate)
                        }
                    }
                    // 영상이 많으면(수백~수천) 바뀐 곳을 하나씩 알려 주는 것보다 통째로 바꾸는 게 훨씬 가벼움
                    // (하나씩 알리면 목록이 그 변경을 처리하느라 0.5초씩 멈췄음)
                    if (list.size > 200 || groupAdapter.itemCount > 200) {
                        groupAdapter.replaceAll(list)
                        highlight()
                    } else {
                        groupAdapter.updateAsync(list, false) { highlight() }
                    }
                }, { t -> Log.e(TAG, "diversify", t) })
        )

        listState?.run {
            feedBinding.itemsList.layoutManager?.onRestoreInstanceState(listState)
            listState = null
        }

        val feedsNotLoaded = loadedState.notLoadedCount > 0
        feedBinding.refreshSubtitleText.isVisible = feedsNotLoaded
        if (feedsNotLoaded) {
            feedBinding.refreshSubtitleText.text = getString(
                R.string.feed_subscription_not_loaded_count,
                loadedState.notLoadedCount
            )
        }

        if (oldestSubscriptionUpdate != loadedState.oldestUpdate ||
            (oldestSubscriptionUpdate == null && loadedState.oldestUpdate == null)
        ) {
            // ignore errors if they have already been handled for the current update
            handleItemsErrors(loadedState.itemsErrors)
        }
        oldestSubscriptionUpdate = loadedState.oldestUpdate

        // 귤튜브: 한 번도 안 불러온 구독 채널이 있으면 (로그인 직후·새로 구독) 알아서 새 영상 불러오기
        val btPrefs = requireContext().getSharedPreferences("bt_feed", android.content.Context.MODE_PRIVATE)
        val lastAuto = btPrefs.getLong("auto_at", 0L)
        if (loadedState.oldestUpdate == null && !autoReloaded && !isRefreshing &&
            System.currentTimeMillis() - lastAuto > 6 * 60 * 60 * 1000L
        ) {
            autoReloaded = true
            btPrefs.edit().putLong("auto_at", System.currentTimeMillis()).apply()
            disposables.add(
                Single.fromCallable {
                    NewPipeDatabase.getInstance(requireContext()).subscriptionDAO().rowCount().blockingFirst()
                }.subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe({ n -> if (n > 0 && isAdded) reloadContent() }, { })
            )
        }

        if (loadedState.items.isEmpty()) {
            showEmptyState()
        } else {
            hideLoading()
        }
    }

    private fun handleErrorState(errorState: FeedState.ErrorState): Boolean {
        bgRefresh = false
        bgProgress = null
        return if (errorState.error == null) {
            hideLoading()
            false
        } else {
            showError(ErrorInfo(errorState.error, UserAction.REQUESTED_FEED, "Loading feed"))
            true
        }
    }

    /**
     * 귤튜브: 피드 오류 창은 구독 탭을 보고 있을 때만 (다른 탭 위에 갑자기 뜨지 않게).
     * 안 보고 있으면 모아 두었다가 구독 탭을 열 때 보여 줌.
     */
    private var pendingItemsErrors: List<Throwable> = emptyList()

    private fun tabShown() = isResumed && isMenuVisible && (parentFragment?.isMenuVisible ?: true)

    override fun setMenuVisibility(menuVisible: Boolean) {
        super.setMenuVisibility(menuVisible)
        if (menuVisible) view?.post { flushPendingErrors() }
    }

    private fun flushPendingErrors() {
        if (pendingItemsErrors.isEmpty() || !tabShown()) return
        val e = pendingItemsErrors
        pendingItemsErrors = emptyList()
        handleItemsErrors(e)
    }

    /** '취소'를 고른 채널은 다시 묻지 않음 */
    private fun goneIgnored() = requireContext().getSharedPreferences("bt_feed_gone", Context.MODE_PRIVATE)

    private fun handleItemsErrors(errors: List<Throwable>) {
        if (errors.isEmpty()) return
        if (!tabShown()) {
            pendingItemsErrors = pendingItemsErrors + errors
            return
        }
        errors.forEachIndexed { i, t ->
            if (t is FeedLoadService.RequestException &&
                t.cause is ContentNotAvailableException
            ) {
                disposables.add(
                    Single.fromCallable {
                        NewPipeDatabase.getInstance(requireContext()).subscriptionDAO()
                            .getSubscription(t.subscriptionId)
                    }
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(
                            { subscriptionEntity ->
                                if (goneIgnored().getBoolean(subscriptionEntity.url.orEmpty(), false)) {
                                    handleItemsErrors(errors.subList(i + 1, errors.size))
                                    return@subscribe
                                }
                                handleFeedNotAvailable(
                                    subscriptionEntity,
                                    t.cause,
                                    errors.subList(i + 1, errors.size)
                                )
                            },
                            { throwable ->
                                // 그 사이 구독에서 빠진 채널이면 나머지 오류만 계속 처리
                                Log.e(TAG, "Unable to process", throwable)
                                handleItemsErrors(errors.subList(i + 1, errors.size))
                            }
                        )
                )
                // this will be called on the remaining errors by handleFeedNotAvailable()
                return@handleItemsErrors
            }
        }

        if (errors.isNotEmpty()) {
            // if no error was a ContentNotAvailableException, show a general error snackbar
            ErrorUtil.showSnackbar(this, ErrorInfo(errors, UserAction.REQUESTED_FEED, ""))
        }
    }

    private fun handleFeedNotAvailable(
        subscriptionEntity: SubscriptionEntity,
        cause: Throwable?,
        nextItemsErrors: List<Throwable>
    ) {
        // 귤튜브: 쉬운 말로. 예전엔 '빠른 모드 비활성화' 단추가 있었는데 누르면 구독 영상 받기가 아주 느려져서 뺌.
        // 고르지 않고 닫아도(바깥 누름·뒤로) '그대로 두기'와 같음 → 다음에 다시 묻지 않음
        val name = subscriptionEntity.name.orEmpty()
        val why = if (cause is AccountTerminatedException) "채널이 정지됐어요." else "채널이 없어졌거나 주소가 바뀌었어요."
        val keep = { goneIgnored().edit { putBoolean(subscriptionEntity.url.orEmpty(), true) } }
        AlertDialog.Builder(requireContext())
            .setTitle("'$name' 채널을 볼 수 없어요")
            .setMessage("$why\n구독 목록에서 뺄까요?")
            .setPositiveButton("구독 취소") { _, _ ->
                SubscriptionManager(requireContext())
                    .deleteSubscription(subscriptionEntity.serviceId, subscriptionEntity.url!!)
                    .subscribe()
                handleItemsErrors(nextItemsErrors)
            }
            .setNegativeButton("그대로 두기") { _, _ -> keep() }
            .setOnCancelListener { keep() }
            .show()
    }

    private fun updateRelativeTimeViews() {
        updateRefreshViewState()
        groupAdapter.notifyItemRangeChanged(
            0,
            groupAdapter.itemCount,
            StreamItem.UPDATE_RELATIVE_TIME
        )
    }

    private fun updateRefreshViewState() {
        if (bgRefresh) {
            feedBinding.refreshText.text = "새 영상 불러오는 중…" + (bgProgress?.let { " $it" } ?: "")
            return
        }
        feedBinding.refreshText.text = getString(
            R.string.feed_oldest_subscription_update,
            oldestSubscriptionUpdate?.let { Localization.relativeTime(it) } ?: "—"
        )
    }

    /**
     * Highlights all items that are after the specified time
     */
    private fun highlightNewItemsAfter(updateTime: OffsetDateTime) {
        var highlightCount = 0

        var doCheck = true

        for (i in 0 until groupAdapter.itemCount) {
            val item = groupAdapter.getItem(i) as StreamItem

            var typeface = Typeface.DEFAULT
            var backgroundSupplier = { ctx: Context ->
                resolveDrawable(ctx, android.R.attr.selectableItemBackground)
            }
            if (doCheck) {
                // If the uploadDate is null or true we should highlight the item
                if (item.streamWithState.stream.uploadDate?.isAfter(updateTime) != false) {
                    highlightCount++

                    typeface = Typeface.DEFAULT_BOLD
                    backgroundSupplier = { ctx: Context ->
                        // Merge the drawables together. Otherwise we would lose the "select" effect
                        LayerDrawable(
                            arrayOf(
                                resolveDrawable(ctx, R.attr.dashed_border),
                                resolveDrawable(ctx, android.R.attr.selectableItemBackground)
                            )
                        )
                    }
                } else {
                    // Decreases execution time due to the order of the items (newest always on top)
                    // Once a item is is before the updateTime we can skip all following items
                    doCheck = false
                }
            }

            // The highlighter has to be always set
            // When it's only set on items that are highlighted it will highlight all items
            // due to the fact that itemRoot is getting recycled
            item.execBindEnd = Consumer { viewBinding ->
                val context = viewBinding.itemRoot.context
                viewBinding.itemRoot.background = backgroundSupplier.invoke(context)
                viewBinding.itemVideoTitleView.typeface = typeface
            }
        }

        // Force updates all items so that the highlighting is correct
        // If this isn't done visible items that are already highlighted will stay in a highlighted
        // state until the user scrolls them out of the visible area which causes a update/bind-call
        groupAdapter.notifyItemRangeChanged(
            0,
            highlightCount.coerceIn(lastNewItemsCount, groupAdapter.itemCount)
        )

        if (highlightCount > 0) {
            showNewItemsLoaded()
        }

        lastNewItemsCount = highlightCount
    }

    private fun showNewItemsLoaded() {
        tryGetNewItemsLoadedButton()?.clearAnimation()
        tryGetNewItemsLoadedButton()
            ?.slideUp(
                250L,
                delay = 100,
                execOnEnd = {
                    // Disabled animations would result in immediately hiding the button
                    // after it showed up
                    // Context can be null in some cases, so we have to make sure it is not null in
                    // order to avoid a NullPointerException
                    context?.let {
                        if (DeviceUtils.hasAnimationsAnimatorDurationEnabled(it)) {
                            // Hide the new items button after 10s
                            hideNewItemsLoaded(true, 10000)
                        }
                    }
                }
            )
    }

    private fun hideNewItemsLoaded(animate: Boolean, delay: Long = 0) {
        tryGetNewItemsLoadedButton()?.clearAnimation()
        if (animate) {
            tryGetNewItemsLoadedButton()?.animate(
                false,
                200,
                delay = delay,
                execOnEnd = {
                    // Make the layout invisible so that the onScroll toTop method
                    // only does necessary work
                    tryGetNewItemsLoadedButton()?.isVisible = false
                }
            )
        } else {
            tryGetNewItemsLoadedButton()?.isVisible = false
        }
    }

    /**
     * The view/button can be disposed/set to null under certain circumstances.
     * E.g. when the animation is still in progress but the view got destroyed.
     * This method is a helper for such states and can be used in affected code blocks.
     */
    private fun tryGetNewItemsLoadedButton(): Button? {
        return _feedBinding?.newItemsLoadedButton
    }

    // /////////////////////////////////////////////////////////////////////////
    // Load Service Handling
    // /////////////////////////////////////////////////////////////////////////

    override fun doInitialLoadLogic() {}

    override fun reloadContent() {
        hideNewItemsLoaded(false)

        getActivity()?.startService(
            Intent(requireContext(), FeedLoadService::class.java).apply {
                putExtra(FeedLoadService.EXTRA_GROUP_ID, groupId)
            }
        )
        listState = null
    }

    companion object {
        const val KEY_GROUP_ID = "ARG_GROUP_ID"
        const val KEY_GROUP_NAME = "ARG_GROUP_NAME"

        @JvmStatic
        fun newInstance(groupId: Long = FeedGroupEntity.GROUP_ALL_ID, groupName: String? = null): FeedFragment {
            val feedFragment = FeedFragment()
            feedFragment.arguments = bundleOf(KEY_GROUP_ID to groupId, KEY_GROUP_NAME to groupName)
            return feedFragment
        }
    }
}
