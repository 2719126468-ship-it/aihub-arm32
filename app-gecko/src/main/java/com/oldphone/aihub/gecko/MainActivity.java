package com.oldphone.aihub.gecko;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.tabs.TabLayout;
import com.google.android.material.tabs.TabLayoutMediator;

import org.mozilla.geckoview.GeckoRuntime;

/**
 * 单 Activity：Toolbar + TabLayout + ViewPager2，每个页签一个 GeckoView。
 *
 * 所有操作都转发给当前页签的 Fragment；离屏页签的 session 可能已被 close，
 * 因此每个操作都要判空。
 * Fragment 取法沿用 FragmentStateAdapter 的默认 tag（"f" + itemId，itemId = position）。
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "GeckoMain";
    private static final String KEY_TAB = "selected_tab";
    private static final int REQ_PERM = 0x6B22;

    private ViewPager2 pager;
    private TabLayout tabLayout;
    private TabPagerAdapter adapter;
    private Settings settings;
    private View bootLayer;
    private MenuItem uaItem;

    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        CrashLog.checkpoint(this, "MainActivity.onCreate 进入");
        super.onCreate(savedInstanceState);
        CrashLog.checkpoint(this, "super.onCreate 完成");
        setContentView(R.layout.activity_main);
        CrashLog.checkpoint(this, "setContentView 完成");

        settings = new Settings(this);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayShowTitleEnabled(false);
        }

        bootLayer = findViewById(R.id.boot_layer);
        pager = findViewById(R.id.pager);
        tabLayout = findViewById(R.id.tabs);

        adapter = new TabPagerAdapter(this);
        pager.setAdapter(adapter);
        // 32 位机上 GeckoSession 每个都吃一份 content 进程，只能留相邻一个
        pager.setOffscreenPageLimit(1);

        new TabLayoutMediator(tabLayout, pager, (tab, position) ->
                tab.setText(SiteTab.of(position).title)).attach();

        int startTab = savedInstanceState != null ? savedInstanceState.getInt(KEY_TAB, 0) : 0;
        if (startTab < 0 || startTab >= SiteTab.ALL.length) {
            startTab = 0;
        }
        pager.setCurrentItem(startTab, false);

        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                hideKeyboard();
                supportInvalidateOptionsMenu();
            }
        });

        ensureRuntimePermissions();
        // 引擎启动遮罩：GeckoRuntime 初始化是异步的（已在 GeckoApp 里 post），
        // 这里延迟撤掉，让首帧有个稳定的观感
        ui.postDelayed(this::hideBootLayer, 900);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideBootLayer();
    }

    private void hideBootLayer() {
        if (bootLayer != null && bootLayer.getVisibility() == View.VISIBLE) {
            bootLayer.setVisibility(View.GONE);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(KEY_TAB, pager == null ? 0 : pager.getCurrentItem());
    }

    // ---------------- 运行时权限 ----------------

    /**
     * CAMERA / RECORD_AUDIO 只在站点真正用语音输入时才需要，
     * 但 Gecko 的 onAndroidPermissionsRequest 回调会无视系统授权状态直接 grant，
     * 所以必须在启动时把系统级权限拿到，否则"授权成功但采集失败"。
     */
    private void ensureRuntimePermissions() {
        java.util.List<String> need = new java.util.ArrayList<>();
        for (String p : new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}) {
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED) {
                need.add(p);
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
        }
        if (!need.isEmpty()) {
            ActivityCompat.requestPermissions(this, need.toArray(new String[0]), REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            for (int i = 0; i < permissions.length && i < grantResults.length; i++) {
                Log.i(TAG, "permission " + permissions[i] + " -> " + grantResults[i]);
            }
        }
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
            editItem.setVisible(currentTab().custom);
        }
        updateUaTitle();
        return super.onPrepareOptionsMenu(menu);
    }

    private void updateUaTitle() {
        if (uaItem != null) {
            uaItem.setTitle(getString(R.string.action_ua) + "：" + settings.getUaProfile().displayName());
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_refresh) {
            GeckoTabFragment f = currentFragment();
            if (f != null) {
                f.refresh();
            }
            return true;
        } else if (id == R.id.action_ua) {
            showUaDialog();
            return true;
        } else if (id == R.id.action_gate_check) {
            runGateCheck();
            return true;
        } else if (id == R.id.action_clear_data) {
            confirmClearData();
            return true;
        } else if (id == R.id.action_downloads) {
            Downloads.openDownloadsUi(this);
            return true;
        } else if (id == R.id.action_edit_url) {
            showEditUrlDialog();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ---------------- UA 三档切换 ----------------

    private void showUaDialog() {
        UaProfile[] all = UaProfile.values();
        String[] labels = new String[all.length];
        int checked = 0;
        UaProfile cur = settings.getUaProfile();
        for (int i = 0; i < all.length; i++) {
            labels[i] = all[i].displayName();
            if (all[i] == cur) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.ua_dialog_title)
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    settings.setUaProfile(all[which]);
                    applyUaToAllTabs(all[which]);
                    d.dismiss();
                    supportInvalidateOptionsMenu();
                    Toast.makeText(this, getString(R.string.ua_applied, all[which].displayName()),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 改 UA 要对所有已存活的页签生效，否则切页签会看到两套行为 */
    private void applyUaToAllTabs(@NonNull UaProfile profile) {
        for (int i = 0; i < SiteTab.ALL.length; i++) {
            Fragment f = getSupportFragmentManager().findFragmentByTag("f" + i);
            if (f instanceof GeckoTabFragment) {
                ((GeckoTabFragment) f).applyUaProfile(profile);
            }
        }
    }

    // ---------------- 门控自检 ----------------

    private void runGateCheck() {
        GeckoTabFragment f = currentFragment();
        if (f == null) {
            Toast.makeText(this, "当前页签未就绪", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!GateProbe.extensionReady()) {
            Toast.makeText(this, "伪装扩展尚未装好，自检可能没有输出",
                    Toast.LENGTH_LONG).show();
        }
        Toast.makeText(this, R.string.gate_check_running, Toast.LENGTH_SHORT).show();
        // JS 侧自检由 gate.js 在 document_idle 跑，这里 reload 让它重新触发
        GateProbe.recheck(f.getSession());
        ui.postDelayed(() -> {
            GeckoRuntime rt = GeckoRuntimeHolder.peek();
            if (rt != null) {
                GateProbe.dumpDiagnostics(rt);
            }
        }, 2500);
    }

    // ---------------- 清数据 ----------------

    private void confirmClearData() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.action_clear_data)
                .setMessage("将清空所有站点的 Cookie、缓存与本地存储，登录状态会丢失。是否继续？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除", (d, w) -> {
                    GeckoRuntime rt = GeckoRuntimeHolder.peek();
                    if (rt != null) {
                        GateProbe.clearSiteData(rt);
                    }
                    GeckoTabFragment f = currentFragment();
                    if (f != null) {
                        f.refresh();
                    }
                    Toast.makeText(this, "已清除站点数据", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    // ---------------- 自定义地址 ----------------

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
                    GeckoTabFragment f = currentFragment();
                    if (f != null) {
                        f.loadUrl(url);
                    }
                })
                .show();
    }

    // ---------------- 页签 / Fragment 取用 ----------------

    @NonNull
    private SiteTab currentTab() {
        int pos = pager == null ? 0 : pager.getCurrentItem();
        return SiteTab.of(pos);
    }

    /** ViewPager2 用 "f"+itemId 作为 tag，itemId 默认等于 position */
    private GeckoTabFragment currentFragment() {
        if (pager == null) {
            return null;
        }
        Fragment cur = getSupportFragmentManager()
                .findFragmentByTag("f" + pager.getCurrentItem());
        return cur instanceof GeckoTabFragment ? (GeckoTabFragment) cur : null;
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

    // ---------------- 返回键 / 生命周期 ----------------

    @Override
    public void onBackPressed() {
        GeckoTabFragment f = currentFragment();
        if (f != null && f.goBackIfPossible()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 记下当前 URL，下次启动恢复
        GeckoTabFragment f = currentFragment();
        if (f != null) {
            String url = f.getCurrentUrl();
            if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                settings.setTabUrl(currentTab().id, url);
            }
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // 外部链接点击（ACTION_VIEW）进来的情况
        if (intent != null && intent.getData() != null) {
            GeckoTabFragment f = currentFragment();
            if (f != null) {
                f.loadUrl(intent.getData().toString());
            }
        }
    }
}
