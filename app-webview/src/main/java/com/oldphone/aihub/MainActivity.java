package com.oldphone.aihub;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.fragment.app.Fragment;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.tabs.TabLayout;
import com.google.android.material.tabs.TabLayoutMediator;

/**
 * 单 Activity：Toolbar + TabLayout + ViewPager2，每个页签一个 WebView。
 *
 * 所有 WebView 操作都转发给当前页签的 Fragment；离屏页签的 WebView 可能已被回收，
 * 因此每个操作都要判空。Fragment 取法依赖 FragmentStateAdapter 的默认 tag
 * （"f" + itemId，itemId 默认等于 position）。
 */
public class MainActivity extends AppCompatActivity {

    private static final String KEY_TAB = "selected_tab";

    private ViewPager2 pager;
    private TabLayout tabLayout;
    private TabPagerAdapter adapter;
    private Settings settings;
    private Toolbar toolbar;
    private MenuItem uaItem;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        settings = new Settings(this);
        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayShowTitleEnabled(false);
        }

        pager = findViewById(R.id.pager);
        tabLayout = findViewById(R.id.tabs);
        adapter = new TabPagerAdapter(this);
        pager.setAdapter(adapter);
        // 只保留相邻一个页签的 WebView，减少 32 位进程内存压力
        pager.setOffscreenPageLimit(1);
        pager.setUserInputEnabled(true);

        new TabLayoutMediator(tabLayout, pager, (tab, position) ->
                tab.setText(SiteTab.ALL[position].title)).attach();

        int startTab = savedInstanceState != null ? savedInstanceState.getInt(KEY_TAB, 0) : 0;
        if (startTab < 0 || startTab >= SiteTab.ALL.length) {
            startTab = 0;
        }
        pager.setCurrentItem(startTab, false);

        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                super.onPageSelected(position);
                hideKeyboard();
                supportInvalidateOptionsMenu();
            }
        });
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(KEY_TAB, pager.getCurrentItem());
    }

    // ---------------- 菜单 ----------------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main, menu);
        uaItem = menu.findItem(R.id.action_ua);
        updateUaTitle();
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem editItem = menu.findItem(R.id.action_edit_url);
        if (editItem != null) {
            // 只有自定义页签才显示"改地址"
            editItem.setVisible(currentTab().custom);
        }
        updateUaTitle();
        return super.onPrepareOptionsMenu(menu);
    }

    private void updateUaTitle() {
        if (uaItem == null) {
            return;
        }
        uaItem.setTitle(settings.isDesktopUa() ? "切换为手机 UA" : "切换为桌面 UA");
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_refresh) {
            WebTabFragment f = currentFragment();
            if (f != null) {
                f.refresh();
            }
            return true;
        } else if (id == R.id.action_ua) {
            toggleUa();
            return true;
        } else if (id == R.id.action_clear_cookie) {
            confirmClearCookie();
            return true;
        } else if (id == R.id.action_downloads) {
            openDownloads();
            return true;
        } else if (id == R.id.action_edit_url) {
            showEditUrlDialog();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ---------------- 操作实现 ----------------

    private SiteTab currentTab() {
        int pos = pager == null ? 0 : pager.getCurrentItem();
        if (pos < 0 || pos >= SiteTab.ALL.length) {
            pos = 0;
        }
        return SiteTab.ALL[pos];
    }

    /** 取当前页签的 Fragment；ViewPager2 用 "f"+itemId 作为 tag，itemId 默认是 position */
    private WebTabFragment currentFragment() {
        if (pager == null) {
            return null;
        }
        Fragment cur = getSupportFragmentManager()
                .findFragmentByTag("f" + pager.getCurrentItem());
        return cur instanceof WebTabFragment ? (WebTabFragment) cur : null;
    }

    private void toggleUa() {
        boolean desktop = !settings.isDesktopUa();
        settings.setUaMode(desktop ? Settings.UA_DESKTOP : Settings.UA_MOBILE);
        supportInvalidateOptionsMenu();

        WebTabFragment frag = currentFragment();
        if (frag != null) {
            frag.applyUaMode(desktop);
        }
        Toast.makeText(this, desktop ? "已切换桌面 UA" : "已切换手机 UA", Toast.LENGTH_SHORT).show();
    }

    private void confirmClearCookie() {
        new AlertDialog.Builder(this)
                .setTitle("清除 Cookie")
                .setMessage("将清空所有站点的登录状态与缓存，是否继续？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除", (d, w) -> {
                    WebTabFragment frag = currentFragment();
                    if (frag != null) {
                        frag.clearCookieAndReload();
                    } else {
                        CookieManager cm = CookieManager.getInstance();
                        cm.removeAllCookies(null);
                        cm.flush();
                    }
                    Toast.makeText(this, "已清除 Cookie", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void openDownloads() {
        try {
            Intent intent = new Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (intent.resolveActivity(getPackageManager()) != null) {
                startActivity(intent);
                return;
            }
        } catch (Throwable ignored) {
            // 落到下面的兜底提示
        }
        Toast.makeText(this, "系统下载界面不可用，请到文件管理器查看 Download 目录",
                Toast.LENGTH_LONG).show();
    }

    @SuppressLint("InflateParams")
    private void showEditUrlDialog() {
        SiteTab tab = currentTab();
        View v = getLayoutInflater().inflate(R.layout.dialog_edit_url, null, false);
        EditText input = v.findViewById(R.id.edit_url);
        input.setText(tab.resolveUrl(settings));
        input.setSelection(input.getText().length());

        new AlertDialog.Builder(this)
                .setTitle("自定义页签地址")
                .setView(v)
                .setNegativeButton("取消", null)
                .setPositiveButton("加载", (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (TextUtils.isEmpty(url)) {
                        return;
                    }
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        url = "https://" + url;
                    }
                    settings.setCustomUrl(url);
                    WebTabFragment frag = currentFragment();
                    if (frag != null) {
                        frag.loadUrl(url);
                    }
                })
                .show();
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus == null) {
            return;
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    // ---------------- 返回键 ----------------

    @Override
    public void onBackPressed() {
        WebTabFragment frag = currentFragment();
        if (frag != null && frag.goBackIfPossible()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
        WebTabFragment frag = currentFragment();
        if (frag != null) {
            WebView wv = frag.getWebView();
            if (wv != null && wv.getUrl() != null) {
                settings.setTabUrl(frag.getTabId(), wv.getUrl());
            }
        }
    }

    @Override
    protected void onDestroy() {
        CookieManager.getInstance().flush();
        super.onDestroy();
    }
}
