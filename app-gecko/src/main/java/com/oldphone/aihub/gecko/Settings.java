package com.oldphone.aihub.gecko;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

/**
 * 轻量偏好：UA 档位、各页签最后 URL、自定义页签 URL。
 * 与 app-webview 的 Settings 保持同样的键风格，但文件独立，避免两个 App 互相污染。
 */
public final class Settings {

    private static final String FILE = "aihub_gecko_settings";

    private final SharedPreferences sp;

    public Settings(Context context) {
        this.sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ---------- UA ----------

    public UaProfile getUaProfile() {
        return UaProfile.fromName(sp.getString("ua_profile", null));
    }

    public void setUaProfile(UaProfile profile) {
        sp.edit().putString("ua_profile", profile.name()).apply();
    }

    // ---------- 页签 URL ----------

    @Nullable
    public String getTabUrl(String tabId, String fallback) {
        return sp.getString("url_" + tabId, fallback);
    }

    public void setTabUrl(String tabId, String url) {
        sp.edit().putString("url_" + tabId, url).apply();
    }

    public String getCustomUrl() {
        return sp.getString("custom_url", "https://www.qianwen.com/");
    }

    public void setCustomUrl(String url) {
        sp.edit().putString("custom_url", url).apply();
    }

    public void clearAll() {
        sp.edit().clear().apply();
    }
}
