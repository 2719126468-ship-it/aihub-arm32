package com.oldphone.aihub.gecko;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewpager2.adapter.FragmentStateAdapter;

/**
 * 固定 5 个页签。
 *
 * 用 FragmentStateAdapter 而不是 FragmentPagerAdapter：
 * GeckoSession 每个都吃一份 content 进程，32 位机内存必须靠"滑出即销毁"来控制。
 */
public class TabPagerAdapter extends FragmentStateAdapter {

    public TabPagerAdapter(@NonNull FragmentActivity activity) {
        super(activity);
    }

    @NonNull
    @Override
    public Fragment createFragment(int position) {
        return GeckoTabFragment.newInstance(position);
    }

    @Override
    public int getItemCount() {
        return SiteTab.ALL.length;
    }
}
