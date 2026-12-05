package com.oldphone.aihub.chat.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import com.oldphone.aihub.chat.net.Provider;
import com.oldphone.aihub.chat.net.Providers;

/**
 * 每个服务商的连接配置：baseUrl / model / token / cookie。
 * 键名形如 "qianwen.baseUrl"，方便整体遍历与清理。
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

    /** 当前选中的服务商 id */
    @NonNull
    public String getActiveProviderId() {
        return sp.getString("active_provider", Providers.CUSTOM.id);
    }

    public void setActiveProviderId(String id) {
        sp.edit().putString("active_provider", id).apply();
    }

    @NonNull
    public Provider getActiveProvider() {
        return Providers.byId(getActiveProviderId());
    }

    /** 解析出实际请求用的 baseUrl（去掉末尾斜杠） */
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

    /**
     * 稳定的设备 id：智谱的 x-sign 体系要求 X-Device-Id 跨请求不变，
     * 否则服务端会判设备漂移并让 guest token 失效。
     * 首次生成后写进 SharedPreferences，之后一直复用。
     */
    @NonNull
    public String resolveDeviceId() {
        String id = get("global", "device_id", "");
        if (id != null && id.length() == 32) {
            return id;
        }
        String fresh = java.util.UUID.randomUUID().toString().replace("-", "");
        put("global", "device_id", fresh);
        return fresh;
    }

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
}
