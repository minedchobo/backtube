package org.schabi.newpipe.fragments.detail;

import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.fragment.app.FragmentPagerAdapter;

import java.util.ArrayList;
import java.util.List;

public class TabAdapter extends FragmentPagerAdapter {
    private final List<Fragment> mFragmentList = new ArrayList<>();
    private final List<String> mFragmentTitleList = new ArrayList<>();
    private final FragmentManager fragmentManager;

    public TabAdapter(final FragmentManager fm) {
        // if changed to BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT => crash if enqueueing stream in
        // the background and then clicking on it to open VideoDetailFragment:
        // "Cannot setMaxLifecycle for Fragment not attached to FragmentManager"
        super(fm, BEHAVIOR_SET_USER_VISIBLE_HINT);
        this.fragmentManager = fm;
    }

    @NonNull
    @Override
    public Fragment getItem(final int position) {
        return mFragmentList.get(position);
    }

    /**
     * 귤튜브: 탭이 앞에 끼어들 때(실시간 채팅) 위치 번호로 찾으면 예전 화면이 붙어 버림
     * → 화면마다 고유 번호를 씀.
     */
    @Override
    public long getItemId(final int position) {
        return System.identityHashCode(mFragmentList.get(position));
    }

    @Override
    public int getCount() {
        return mFragmentList.size();
    }

    public void addFragment(final Fragment fragment, final String title) {
        mFragmentList.add(fragment);
        mFragmentTitleList.add(title);
    }

    public void clearAllItems() {
        // 귤튜브: 화면마다 고유 번호를 쓰므로 버린 화면은 직접 떼어 내야 쌓이지 않음
        // (안 떼면 영상을 넘길수록 옛 탭이 쌓여 앱을 내릴 때 TransactionTooLarge 로 꺼짐)
        removeFromManager(new ArrayList<>(mFragmentList));
        mFragmentList.clear();
        mFragmentTitleList.clear();
    }

    private void removeFromManager(final List<Fragment> old) {
        if (old.isEmpty() || fragmentManager.isDestroyed()) {
            return;
        }
        final FragmentTransaction tx = fragmentManager.beginTransaction();
        boolean any = false;
        for (final Fragment f : old) {
            if (f != null && f.isAdded()) {
                tx.remove(f);
                any = true;
            }
        }
        if (any) {
            tx.commitAllowingStateLoss();
        }
    }

    public void removeItem(final int position) {
        mFragmentList.remove(position == 0 ? 0 : position - 1);
        mFragmentTitleList.remove(position == 0 ? 0 : position - 1);
    }

    public void updateItem(final int position, final Fragment fragment) {
        final Fragment old = mFragmentList.get(position);
        mFragmentList.set(position, fragment);
        if (old != null && old != fragment) {
            removeFromManager(java.util.Collections.singletonList(old));
        }
    }

    public void updateItem(final String title, final Fragment fragment) {
        final int index = mFragmentTitleList.indexOf(title);
        if (index != -1) {
            updateItem(index, fragment);
        }
    }

    @Override
    public int getItemPosition(@NonNull final Object object) {
        if (mFragmentList.contains(object)) {
            return mFragmentList.indexOf(object);
        } else {
            return POSITION_NONE;
        }
    }

    public int getItemPositionByTitle(final String title) {
        return mFragmentTitleList.indexOf(title);
    }

    @Nullable
    public String getItemTitle(final int position) {
        if (position < 0 || position >= mFragmentTitleList.size()) {
            return null;
        }
        return mFragmentTitleList.get(position);
    }

    public void notifyDataSetUpdate() {
        notifyDataSetChanged();
    }

    @Override
    public void destroyItem(@NonNull final ViewGroup container,
                            final int position,
                            @NonNull final Object object) {
        fragmentManager.beginTransaction().remove((Fragment) object).commitNowAllowingStateLoss();
    }

}
