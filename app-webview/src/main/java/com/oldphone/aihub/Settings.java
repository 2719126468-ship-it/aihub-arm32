package com.oldphone.aihub;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

/**
 * 轻量偏好存储：每个页签最后访问的 URL、滚动位置、UA 模式、自定义 URL。
 * 用 SharedPreferences 即可，不引入 Room/DataStore。
 */
public final class Settings {

    private static final String FILE = "aihub_settings";

    public static final int UA_MOBILE = 0;
    public static final int UA_DESKTOP = 1;

    /** 桌面 Chrome UA：很多站点对桌面 UA 才下发完整功能（含文件上传、长上下文） */
    public static final String UA_DESKTOP_STRING =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";

    private final SharedPreferences sp;

    public Settings(Context context) {
        this.sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ---------- 页签 URL ----------

    @Nullable
    public String getTabUrl(String tabId, String fallback) {
        return sp.getString("url_" + tabId, fallback);
    }

    public void setTabUrl(String tabId, String url) {
        sp.edit().putString("url_" + tabId, url).apply();
    }

    // ---------- 滚动位置 ----------

    public int getScrollY(String tabId) {
        return sp.getInt("scroll_" + tabId, 0);
    }

    public void setScrollY(String tabId, int y) {
        sp.edit().putInt("scroll_" + tabId, Math.max(0, y)).apply();
    }

    // ---------- 自定义页签 ----------

    public String getCustomUrl() {
        return sp.getString("custom_url", "https://www.qianwen.com/");
    }

    public void setCustomUrl(String url) {
        sp.edit().putString("custom_url", url).apply();
    }

    // ---------- UA 模式 ----------

    public int getUaMode() {
        return sp.getInt("ua_mode", UA_MOBILE);
    }

    public void setUaMode(int mode) {
        sp.edit().putInt("ua_mode", mode).apply();
    }

    public boolean isDesktopUa() {
        return getUaMode() == UA_DESKTOP;
    }

    // ---------- 全局 ----------

    public void clearAll() {
        sp.edit().clear().apply();
    }
}
