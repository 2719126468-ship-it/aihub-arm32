package com.oldphone.aihub;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewpager2.adapter.FragmentStateAdapter;

/**
 * 固定 5 个页签的适配器。
 * 用 FragmentStateAdapter 而不是 FragmentPagerAdapter：滑出窗口的 Fragment 会被回收，
 * 32 位旧机内存吃紧时必须这样。
 */
public class TabPagerAdapter extends FragmentStateAdapter {

    public TabPagerAdapter(@NonNull FragmentActivity activity) {
        super(activity);
    }

    @NonNull
    @Override
    public Fragment createFragment(int position) {
        return WebTabFragment.newInstance(position);
    }

    @Override
    public int getItemCount() {
        return SiteTab.ALL.length;
    }
}
