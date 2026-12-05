package com.oldphone.aihub.chat.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import com.oldphone.aihub.chat.net.Provider;
import com.oldphone.aihub.chat.net.Providers;
import com.oldphone.aihub.chat.net.ZhipuSign;

/**
 * 全局连接配置：每 provider 的 baseUrl / model / token / cookie，
 * 外加全局 deviceId 与元宝 agentId。
 */
public final class ProviderSettings {

    private static final String FILE = "aihub_providers";

    private final SharedPreferences sp;

    public ProviderSettings(Context context) {
        this.sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    @NonNull
    public String get(String providerId, String field, String fallback) {
        String v = sp.getString(providerId + "." + field, null);
        return v == null || v.isEmpty() ? fallback : v;
    }

    public void put(String providerId, String field, String value) {
        sp.edit().putString(providerId + "." + field, value == null ? "" : value).apply();
    }

    // ---------------- 当前 provider ----------------

    @NonNull
    public String getActiveProviderId() {
        return sp.getString("active_provider", Providers.ZHIPU.id);
    }

    public void setActiveProviderId(String id) {
        sp.edit().putString("active_provider", id).apply();
    }

    @NonNull
    public Provider getActiveProvider() {
        return Providers.byId(getActiveProviderId());
    }

    // ---------------- 每 provider 字段 ----------------

    @NonNull
    public String resolveBaseUrl(Provider p) {
        String v = get(p.id, "baseUrl", p.defaultBaseUrl).trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    @NonNull
    public String resolveModel(Provider p) {
        return get(p.id, "model", p.defaultModel).trim();
    }

    @NonNull
    public String resolveKey(Provider p) {
        return get(p.id, "key", "");
    }

    @NonNull
    public String resolveCookie(Provider p) {
        return get(p.id, "cookie", "");
    }

    public void resetProvider(Provider p) {
        sp.edit()
                .remove(p.id + ".baseUrl")
                .remove(p.id + ".model")
                .remove(p.id + ".key")
                .remove(p.id + ".cookie")
                .apply();
    }

    // ---------------- 全局 ----------------

    /**
     * 设备 id：智谱要求 32 位 hex 且长期稳定（否则判设备漂移），
     * 千问用它当 ut（utdid）。首次调用生成并持久化。
     */
    @NonNull
    public String resolveDeviceId() {
        String v = sp.getString("device_id", null);
        if (v == null || v.length() != 32) {
            v = ZhipuSign.newDeviceId();
            sp.edit().putString("device_id", v).apply();
        }
        return v;
    }

    /** 元宝的路由 agentId，主助手默认 naQivTmsDa */
    @NonNull
    public String resolveAgentId() {
        return sp.getString("yuanbao_agent_id", "naQivTmsDa");
    }

    public void setAgentId(String agentId) {
        sp.edit().putString("yuanbao_agent_id", agentId == null ? "" : agentId).apply();
    }
}
