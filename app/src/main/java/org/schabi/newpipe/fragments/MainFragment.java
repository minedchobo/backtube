package org.schabi.newpipe.fragments;

import static android.widget.RelativeLayout.ABOVE;
import static android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM;
import static android.widget.RelativeLayout.ALIGN_PARENT_TOP;
import static android.widget.RelativeLayout.BELOW;
import static com.google.android.material.tabs.TabLayout.INDICATOR_GRAVITY_BOTTOM;
import static com.google.android.material.tabs.TabLayout.INDICATOR_GRAVITY_TOP;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentStatePagerAdapterMenuWorkaround;
import androidx.preference.PreferenceManager;
import androidx.viewpager.widget.ViewPager;

import com.google.android.material.tabs.TabLayout;

import org.schabi.newpipe.BaseFragment;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.FragmentMainBinding;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.local.playlist.LocalPlaylistFragment;
import org.schabi.newpipe.settings.tabs.Tab;
import org.schabi.newpipe.settings.tabs.TabsManager;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.views.ScrollableTabLayout;

import java.util.ArrayList;
import java.util.List;

public class MainFragment extends BaseFragment
        implements TabLayout.OnTabSelectedListener, BackPressable {
    private FragmentMainBinding binding;

    /** 귤튜브: 다녀온 탭 순서 (홈→쇼츠→보관함에서 뒤로 = 쇼츠 → 홈 → 앱 끝). */
    private final java.util.ArrayDeque<Integer> tabHistory = new java.util.ArrayDeque<>();
    private boolean goingBack = false;
    private SelectedTabsPagerAdapter pagerAdapter;

    private final List<Tab> tabsList = new ArrayList<>();
    private TabsManager tabsManager;

    private boolean hasTabsChanged = false;

    private SharedPreferences prefs;
    private boolean youtubeRestrictedModeEnabled;
    private String youtubeRestrictedModeEnabledKey;
    private boolean mainTabsPositionBottom;
    private String mainTabsPositionKey;

    /*//////////////////////////////////////////////////////////////////////////
    // Fragment's LifeCycle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
        tabsManager = TabsManager.getManager(activity);
        tabsManager.setSavedTabsListener(() -> {
            if (DEBUG) {
                Log.d(TAG, "TabsManager.SavedTabsChangeListener: "
                        + "onTabsChanged called, isResumed = " + isResumed());
            }
            if (isResumed()) {
                setupTabs();
            } else {
                hasTabsChanged = true;
            }
        });

        prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        youtubeRestrictedModeEnabledKey = getString(R.string.youtube_restricted_mode_enabled);
        youtubeRestrictedModeEnabled = prefs.getBoolean(youtubeRestrictedModeEnabledKey, false);
        mainTabsPositionKey = getString(R.string.main_tabs_position_key);
        mainTabsPositionBottom = prefs.getBoolean(mainTabsPositionKey, true) && !wideTopTabs();
    }

    /**
     * 귤튜브: 태블릿 가로는 탭 줄을 위로 (아래는 탭 줄 + 작은 플레이어 + 시스템 버튼이 겹쳐 화면이 좁았음).
     * 아이콘·글자를 한 줄로 낮게.
     */
    private boolean wideTopTabs() {
        final android.content.res.Configuration cfg = getResources().getConfiguration();
        // 태블릿은 세로여도 위 (세로에서 아래 탭이면 음악 재생 중 작은 플레이어가 탭을 가렸음)
        return cfg.smallestScreenWidthDp >= 600;
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_main, container, false);
    }

    @Override
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);

        binding = FragmentMainBinding.bind(rootView);

        binding.mainTabLayout.setupWithViewPager(binding.pager);
        binding.mainTabLayout.addOnTabSelectedListener(this);

        setupTabs();
        updateTabLayoutPosition();
        addWideSearchButton(rootView);
    }

    /** 귤튜브: 태블릿 가로 — 위 제목 줄 대신 탭 줄 오른쪽 끝에 검색 단추 */
    private View wideSearchBtn;
    private android.widget.ImageView wideSearchIcon;

    private void addWideSearchButton(final View rootView) {
        if (!(rootView instanceof RelativeLayout)) {
            return;
        }
        final android.widget.ImageView b = new android.widget.ImageView(requireContext());
        b.setImageResource(R.drawable.ic_search);
        b.setImageTintList(ColorStateList.valueOf(android.graphics.Color.WHITE));
        final int pad = (int) (12 * getResources().getDisplayMetrics().density);
        b.setPadding(pad, pad, pad, pad);
        b.setContentDescription(getString(R.string.search));
        final android.util.TypedValue tv = new android.util.TypedValue();
        requireContext().getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, tv, true);
        b.setBackgroundResource(tv.resourceId);
        b.setOnClickListener(v -> openSearchForTab());
        final int sz = (int) (48 * getResources().getDisplayMetrics().density);
        wideSearchIcon = b;
        if (wideTopTabs()) {
            // 태블릿: 탭 줄 오른쪽 끝에 [알림] [검색] [계정]
            final android.widget.LinearLayout row = new android.widget.LinearLayout(requireContext());
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            if (!org.schabi.newpipe.backtube.BtNotify.OFF.equals(
                    org.schabi.newpipe.backtube.BtNotify.mode(requireContext()))) {
                row.addView(org.schabi.newpipe.backtube.BtNotify.bellView(requireActivity(),
                        android.graphics.Color.WHITE), new android.widget.LinearLayout.LayoutParams(sz, sz));
            }
            row.addView(b, new android.widget.LinearLayout.LayoutParams(sz,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(org.schabi.newpipe.backtube.BtNotify.accountView(requireActivity(),
                    android.graphics.Color.WHITE), new android.widget.LinearLayout.LayoutParams(sz, sz));
            final RelativeLayout.LayoutParams rlp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.addRule(RelativeLayout.ALIGN_PARENT_END);
            rlp.addRule(RelativeLayout.ALIGN_TOP, R.id.main_tab_layout);
            rlp.addRule(RelativeLayout.ALIGN_BOTTOM, R.id.main_tab_layout);
            rlp.setMarginEnd(pad / 2);
            row.setElevation(binding.mainTabLayout.getElevation() + 1f);
            ((RelativeLayout) rootView).addView(row, rlp);
            wideSearchBtn = row;
            row.setVisibility(View.GONE);
            return;
        }
        // 탭 줄 높이에 맞춰 세로 가운데 (폰은 아이콘 아래 글자라 탭 줄이 더 높음)
        final RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(sz,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.ALIGN_PARENT_END);
        lp.addRule(RelativeLayout.ALIGN_TOP, R.id.main_tab_layout);
        lp.addRule(RelativeLayout.ALIGN_BOTTOM, R.id.main_tab_layout);
        lp.setMarginEnd(pad / 2);
        b.setElevation(binding.mainTabLayout.getElevation() + 1f);
        ((RelativeLayout) rootView).addView(b, lp);
        wideSearchBtn = b;
        b.setVisibility(View.GONE);
    }

    /**
     * 귤튜브: 태블릿 가로는 탭 줄이 위에 있으니 그 위 제목 줄('음악' + 검색)은 숨겨 화면을 넓게.
     * 다른 화면(채널·검색 등)으로 가면 제목 줄을 다시 보임.
     */
    /** 탭 줄이 위에 있는지 (태블릿은 늘 위, 폰은 설정) */
    private boolean tabsOnTop() {
        return wideTopTabs() || !prefs.getBoolean(mainTabsPositionKey, true);
    }

    private void applyCompactTop(final boolean on) {
        if (activity == null) {
            return;
        }
        final View bar = activity.findViewById(R.id.toolbar_layout);
        final View holder = activity.findViewById(R.id.fragment_holder);
        if (bar == null || holder == null) {
            return;
        }
        bar.setVisibility(on ? View.GONE : View.VISIBLE);
        final android.util.TypedValue tv = new android.util.TypedValue();
        int abs = 0;
        if (activity.getTheme().resolveAttribute(androidx.appcompat.R.attr.actionBarSize, tv, true)) {
            abs = android.util.TypedValue.complexToDimensionPixelSize(tv.data,
                    getResources().getDisplayMetrics());
        }
        final ViewGroup.MarginLayoutParams lp =
                (ViewGroup.MarginLayoutParams) holder.getLayoutParams();
        final int top = on ? 0 : abs;
        if (lp.topMargin != top) {
            lp.topMargin = top;
            holder.setLayoutParams(lp);
        }
        if (wideSearchBtn != null) {
            wideSearchBtn.setVisibility(on ? View.VISIBLE : View.GONE);
        }
        // 폰은 탭이 폭을 꽉 채우므로 오른쪽에 검색 단추 자리를 비움 (태블릿은 탭이 가운데라 필요 없음)
        if (binding != null) {
            final var tp = (RelativeLayout.LayoutParams) binding.mainTabLayout.getLayoutParams();
            // 태블릿: 오른쪽 '지금 재생 중' 칸이 생겨 탭 줄이 좁아지면 [알림][검색][계정] 이 '보관함' 위에 겹쳤음
            // → 그 줄 폭만큼 비워 둠 (넓을 땐 탭이 가운데라 거의 그대로)
            final float dn = getResources().getDisplayMetrics().density;
            final int me;
            if (!on) {
                me = 0;
            } else if (wideTopTabs()) {
                me = wideSearchBtn instanceof ViewGroup
                        ? (int) ((((ViewGroup) wideSearchBtn).getChildCount() * 48 + 6) * dn) : 0;
            } else {
                me = (int) (46 * dn);
            }
            if (tp.getMarginEnd() != me) {
                tp.setMarginEnd(me);
                binding.mainTabLayout.setLayoutParams(tp);
            }
            // 폰: 검색 단추 자리만큼 좁아져 '보관함'이 '보관…'으로 잘렸음 → 탭 안 좌우 여백을 줄임
            final int side = (int) ((on && !wideTopTabs() ? 2 : 12)
                    * getResources().getDisplayMetrics().density);
            for (int i = 0; i < binding.mainTabLayout.getTabCount(); i++) {
                final TabLayout.Tab t = binding.mainTabLayout.getTabAt(i);
                if (t != null) {
                    t.view.setPaddingRelative(side, t.view.getPaddingTop(), side,
                            t.view.getPaddingBottom());
                }
            }
        }
    }

    @Override
    public void onPause() {
        applyCompactTop(false);
        super.onPause();
    }

    @Override
    public void onConfigurationChanged(@NonNull final android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (isResumed()) {
            applyCompactTop(tabsOnTop());
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        final boolean newYoutubeRestrictedModeEnabled =
                prefs.getBoolean(youtubeRestrictedModeEnabledKey, false);
        if (youtubeRestrictedModeEnabled != newYoutubeRestrictedModeEnabled || hasTabsChanged) {
            youtubeRestrictedModeEnabled = newYoutubeRestrictedModeEnabled;
            setupTabs();
        }

        applyCompactTop(tabsOnTop());
        final boolean newMainTabsPosition = prefs.getBoolean(mainTabsPositionKey, true)
                && !wideTopTabs();
        if (mainTabsPositionBottom != newMainTabsPosition) {
            mainTabsPositionBottom = newMainTabsPosition;
            updateTabLayoutPosition();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        tabsManager.unsetSavedTabsListener();
        if (binding != null) {
            binding.pager.setAdapter(null);
            binding = null;
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Menu
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreateOptionsMenu(@NonNull final Menu menu,
                                    @NonNull final MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        if (DEBUG) {
            Log.d(TAG, "onCreateOptionsMenu() called with: "
                    + "menu = [" + menu + "], inflater = [" + inflater + "]");
        }
        inflater.inflate(R.menu.menu_main_fragment, menu);
        searchMenuItem = menu.findItem(R.id.action_search);
        paintSearchIcon();
        // 귤튜브: 검색 왼쪽에 알림(종), 오른쪽에 계정
        org.schabi.newpipe.backtube.BtNotify.setupMenu(requireActivity(), menu,
                org.schabi.newpipe.backtube.BtUi.INSTANCE.textColor(requireContext()));

        final ActionBar supportActionBar = activity.getSupportActionBar();
        if (supportActionBar != null) {
            supportActionBar.setDisplayHomeAsUpEnabled(false);
        }
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (item.getItemId() == R.id.action_search) {
            openSearchForTab();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Tabs
    //////////////////////////////////////////////////////////////////////////*/

    private void setupTabs() {
        tabsList.clear();
        tabsList.addAll(tabsManager.getTabs());

        if (pagerAdapter == null || !pagerAdapter.sameTabs(tabsList)) {
            pagerAdapter = new SelectedTabsPagerAdapter(requireContext(),
                    getChildFragmentManager(), tabsList);
        }

        binding.pager.setAdapter(null);
        binding.pager.setAdapter(pagerAdapter);
        // 귤튜브: 탭을 오갈 때마다 화면을 새로 만들어 다시 불러오던 것 → 한 번 만든 탭은 그대로 둠
        // (앱이 뜨는 속도는 그대로이게, 첫 화면이 그려진 뒤에 나머지 탭을 만듦)
        final int keep = Math.max(1, tabsList.size() - 1);
        binding.pager.postDelayed(() -> {
            if (binding != null && binding.pager.getOffscreenPageLimit() < keep) {
                binding.pager.setOffscreenPageLimit(keep);
            }
        }, 1500);

        updateTabsIconAndDescription();
        updateTitleForTab(binding.pager.getCurrentItem());

        // 탭을 다시 만들 때 생긴 선택 변화는 '다녀온 탭'이 아님
        tabHistory.clear();
        hasTabsChanged = false;
    }

    private void updateTabsIconAndDescription() {
        for (int i = 0; i < tabsList.size(); i++) {
            final TabLayout.Tab tabToSet = binding.mainTabLayout.getTabAt(i);
            if (tabToSet != null) {
                final Tab tab = tabsList.get(i);
                tabToSet.setIcon(tab.getTabIconRes(requireContext()));
                tabToSet.setContentDescription(tab.getTabName(requireContext()));
                // 귤튜브: 아래 탭에 글자도 보이게 (피드 탭은 '구독')
                tabToSet.setText(tab instanceof Tab.FeedTab ? "구독" : tab.getTabName(requireContext()));
            }
        }
    }

    private void updateTitleForTab(final int tabPosition) {
        final Tab t = tabsList.get(tabPosition);
        if (t instanceof Tab.HomeTab && activity != null
                && activity.getSupportActionBar() != null) {
            // 귤튜브: 홈은 '홈' 글자 대신 유튜브처럼 왼쪽 위에 로고 (주황 막대 + 귤튜브)
            activity.getSupportActionBar().setDisplayShowTitleEnabled(true);
            activity.getSupportActionBar().setTitle(
                    org.schabi.newpipe.backtube.BtUi.logoTitle(requireContext()));
        } else {
            setTitle(t.getTabName(requireContext()));
        }
        shownTab = tabPosition;
        paintSearchIcon();
    }

    /** 귤튜브: 음악 탭이면 검색 단추 = 음악 검색 (아이콘에 음표), 다른 탭은 일반 검색 */
    private MenuItem searchMenuItem;
    /** 탭을 누른 순간엔 pager 가 아직 옛 탭이라, 고른 탭 번호를 따로 기억 */
    private int shownTab = -1;

    private boolean onMusicTab() {
        if (binding == null || tabsList == null) {
            return false;
        }
        final int i = shownTab >= 0 ? shownTab : binding.pager.getCurrentItem();
        return i >= 0 && i < tabsList.size() && tabsList.get(i) instanceof Tab.MusicTab;
    }

    private void paintSearchIcon() {
        final int icon = onMusicTab() ? R.drawable.ic_bt_music_search : R.drawable.ic_search;
        final String desc = onMusicTab() ? "음악 검색" : getString(R.string.search);
        if (wideSearchIcon != null) {
            wideSearchIcon.setImageResource(icon);
            wideSearchIcon.setContentDescription(desc);
        }
        if (searchMenuItem != null) {
            searchMenuItem.setIcon(icon);
            searchMenuItem.setTitle(desc);
        }
    }

    private void openSearchForTab() {
        try {
            if (onMusicTab()) {
                org.schabi.newpipe.backtube.YtmPageFragment.openSearch(getFM());
            } else {
                NavigationHelper.openSearchFragment(getFM(),
                        ServiceHelper.getSelectedServiceId(activity), "");
            }
        } catch (final Exception e) {
            ErrorUtil.showUiErrorSnackbar(this, "Opening search fragment", e);
        }
    }

    /** 귤튜브: 서랍 메뉴에서 '홈' 탭으로 바로 이동. */
    public boolean selectTab(final int tabId) {
        if (binding == null) {
            return false;
        }
        for (int i = 0; i < tabsList.size(); i++) {
            if (tabsList.get(i).getTabId() == tabId) {
                binding.pager.setCurrentItem(i, false);
                return true;
            }
        }
        return false;
    }
    public void commitPlaylistTabs() {
        pagerAdapter.getLocalPlaylistFragments()
                .stream()
                .forEach(LocalPlaylistFragment::saveImmediate);
    }

    private void updateTabLayoutPosition() {
        final ScrollableTabLayout tabLayout = binding.mainTabLayout;
        final ViewPager viewPager = binding.pager;
        final boolean bottom = mainTabsPositionBottom;

        // change layout params to make the tab layout appear either at the top or at the bottom
        final var tabParams = (RelativeLayout.LayoutParams) tabLayout.getLayoutParams();
        final var pagerParams = (RelativeLayout.LayoutParams) viewPager.getLayoutParams();

        tabParams.removeRule(bottom ? ALIGN_PARENT_TOP : ALIGN_PARENT_BOTTOM);
        tabParams.addRule(bottom ? ALIGN_PARENT_BOTTOM : ALIGN_PARENT_TOP);
        pagerParams.removeRule(bottom ? BELOW : ABOVE);
        pagerParams.addRule(bottom ? ABOVE : BELOW, R.id.main_tab_layout);
        tabLayout.setSelectedTabIndicatorGravity(
                bottom ? INDICATOR_GRAVITY_TOP : INDICATOR_GRAVITY_BOTTOM);

        tabLayout.setLayoutParams(tabParams);
        viewPager.setLayoutParams(pagerParams);
        // 귤튜브: 아래 탭(폰)이면 밀어서 탭 넘기기 끔 (눌러서만). 태블릿(위 탭)은 옆으로 밀어 탭 넘기기
        // (옆으로 넘기는 줄은 그 줄이 끝까지 넘어간 뒤에만 탭이 넘어감 — ViewPager 가 안쪽 줄을 먼저 밀어 줌)
        binding.pager.setSwipeEnabled(!bottom);
        // 태블릿 가로만 아이콘 옆에 글자 (폰은 칸이 좁아 글자가 '…' 로 잘렸음 → 아이콘 아래 글자)
        tabLayout.setInlineLabel(!bottom && wideTopTabs());

        // change the background and icon color of the tab layout:
        // service-colored at the top, app-background-colored at the bottom
        tabLayout.setBackgroundColor(ThemeHelper.resolveColorFromAttr(requireContext(),
                bottom ? android.R.attr.windowBackground : R.attr.colorPrimary));

        // 귤튜브: 그린튜브처럼 고른 탭만 귤색, 나머지는 회색 (밑줄 없음)
        final int green = org.schabi.newpipe.backtube.BtUi.ACCENT;
        final int idle = bottom ? 0xFF9E9E9E : 0xCCFFFFFF;
        final ColorStateList tint = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_selected}, new int[]{}},
                new int[]{green, idle});
        if (bottom) {
            tabLayout.setBackgroundColor(ThemeHelper.resolveColorFromAttr(requireContext(),
                    R.attr.card_item_background_color));
        }
        tabLayout.setTabRippleColor(ColorStateList.valueOf(green).withAlpha(32));
        tabLayout.setTabIconTint(tint);
        tabLayout.setTabTextColors(tint);
        // 투명 색은 TabLayout 이 무시하므로 밑줄 높이를 0 으로
        tabLayout.setSelectedTabIndicatorColor(green);
        tabLayout.setSelectedTabIndicatorHeight(bottom ? 0
                : (int) (3 * getResources().getDisplayMetrics().density));
    }

    @Override
    public void onTabSelected(final TabLayout.Tab selectedTab) {
        if (DEBUG) {
            Log.d(TAG, "onTabSelected() called with: selectedTab = [" + selectedTab + "]");
        }
        updateTitleForTab(selectedTab.getPosition());
        tabHistory.remove(selectedTab.getPosition());
        // 귤튜브: 탭을 누르면 중간 탭들을 미끄러져 지나가지 않고 바로, 살짝 페이드로 (아이폰처럼)
        if (binding != null && (mainTabsPositionBottom || wideTopTabs())
                && binding.pager.getCurrentItem() != selectedTab.getPosition()) {
            binding.pager.setCurrentItem(selectedTab.getPosition(), false);
            binding.pager.setAlpha(0.55f);
            binding.pager.animate().alpha(1f).setDuration(160).start();
        }
    }

    @Override
    public void onTabUnselected(final TabLayout.Tab tab) {
        // 떠나는 탭을 기록 (뒤로 가기로 돌아올 곳)
        if (!goingBack) {
            tabHistory.remove(tab.getPosition());
            tabHistory.push(tab.getPosition());
        }
    }

    @Override
    public void onTabReselected(final TabLayout.Tab tab) {
        if (DEBUG) {
            Log.d(TAG, "onTabReselected() called with: tab = [" + tab + "]");
        }
        updateTitleForTab(tab.getPosition());
        // 귤튜브: 보고 있는 탭을 한 번 더 누르면 맨 위로 부드럽게 (아이폰·유튜브처럼)
        if (binding != null) {
            final ViewPager vp = binding.pager;
            for (int i = 0; i < vp.getChildCount(); i++) {
                final View child = vp.getChildAt(i);
                if (child.getLeft() == vp.getScrollX()) {
                    if (org.schabi.newpipe.backtube.BtUi.INSTANCE.scrollToTop(child)) {
                        tab.view.performHapticFeedback(
                                android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                    }
                    break;
                }
            }
        }
    }

    public static final class SelectedTabsPagerAdapter
            extends FragmentStatePagerAdapterMenuWorkaround {
        private final Context context;
        private final List<Tab> internalTabsList;
        /**
         * Keep reference to LocalPlaylistFragments, because their data can be modified by the user
         * during runtime and changes are not committed immediately. However, in some cases,
         * the changes need to be committed immediately by calling
         * {@link LocalPlaylistFragment#saveImmediate()}.
         * The fragments are removed when {@link LocalPlaylistFragment#onDestroy()} is called.
         */
        private final List<LocalPlaylistFragment> localPlaylistFragments = new ArrayList<>();

        private SelectedTabsPagerAdapter(final Context context,
                                         final FragmentManager fragmentManager,
                                         final List<Tab> tabsList) {
            super(fragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT);
            this.context = context;
            this.internalTabsList = new ArrayList<>(tabsList);
        }

        @NonNull
        @Override
        public Fragment getItem(final int position) {
            final Tab tab = internalTabsList.get(position);

            final Fragment fragment;
            try {
                fragment = tab.getFragment(context);
            } catch (final Throwable t) {
                return new BlankFragment(new ErrorInfo(t, UserAction.GETTING_MAIN_SCREEN_TAB,
                        "Tab " + tab.getClass().getSimpleName() + ":" + tab.getTabName(context)));
            }

            if (fragment instanceof BaseFragment) {
                ((BaseFragment) fragment).useAsFrontPage(true);
            }

            if (fragment instanceof LocalPlaylistFragment) {
                localPlaylistFragments.add((LocalPlaylistFragment) fragment);
            }

            return fragment;
        }

        public List<LocalPlaylistFragment> getLocalPlaylistFragments() {
            return localPlaylistFragments;
        }

        @Override
        public int getItemPosition(@NonNull final Object object) {
            // Causes adapter to reload all Fragments when
            // notifyDataSetChanged is called
            return POSITION_NONE;
        }

        @Override
        public int getCount() {
            return internalTabsList.size();
        }

        public boolean sameTabs(final List<Tab> tabsToCompare) {
            return internalTabsList.equals(tabsToCompare);
        }
    }

    /** 귤튜브: 뒤로 가기 = 바로 전에 보던 탭으로. 더 없으면 false (앱 닫힘). */
    @Override
    public boolean onBackPressed() {
        if (binding == null) {
            return false;
        }
        while (!tabHistory.isEmpty()) {
            final int prev = tabHistory.pop();
            final TabLayout.Tab t = binding.mainTabLayout.getTabAt(prev);
            if (t != null && prev != binding.pager.getCurrentItem()) {
                goingBack = true;
                try {
                    t.select();
                } finally {
                    goingBack = false;
                }
                return true;
            }
        }
        return false;
    }
}
