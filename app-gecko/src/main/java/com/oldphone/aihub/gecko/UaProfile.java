package com.oldphone.aihub.gecko;

import android.os.Build;

import androidx.annotation.Nullable;

/**
 * UA 三档策略。
 *
 * 为什么必须做：GeckoView 默认 UA 形如
 *   Mozilla/5.0 (Android 10; Mobile; rv:128.0) Gecko/128.0 Firefox/128.0
 * 站点拿到 "Gecko/... Firefox/128.0" 会走 Firefox 分支：qianwen 的门控
 * （见 docs/qianwen-browser-gate.md） 里 firefox:78 分支虽然版本够，
 * 但 Finder/指纹链路差异会让部分站点降级，且很多国内站点直接把 Gecko 当 "异常客户端"。
 * 所以默认伪装成桌面 Chrome 131。
 *
 * 注意：这里只改 UA 字符串，不做 32 位 / ABI / GPU 伪装 —— 实测千问门控
 * 只看 UA 版本号 + 6 项 ES/DOM 特性，GeckoView 128 内核天然满足全部特性。
 */
public enum UaProfile {

    /** 桌面 Chrome：默认档，站点走 PC 完整功能分支 */
    DESKTOP_CHROME,
    /** 移动 Chrome：想让页面拿到移动端布局/能力时用 */
    MOBILE_CHROME,
    /** 原生 Gecko：不覆盖，用于对比排查（会暴露 Firefox） */
    NATIVE_GECKO;

    /** Chrome 大版本号：门控要求 >= 71，这里用 131 留足余量 */
    private static final String CHROME_MAJOR = "131";
    private static final String CHROME_FULL = CHROME_MAJOR + ".0.0.0";

    /** 桌面 UA：Windows + Chrome 131，与 spoof.js 里的 navigator 覆盖保持一致 */
    public static final String UA_DESKTOP_CHROME =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/" + CHROME_FULL + " Safari/537.36";

    /**
     * 移动 UA：Android 版本用设备真实值。
     * 写死 8.1.0 会在 Android 10 机器上自相矛盾（UA 说 8.1，devicePixelRatio/WebGL 又说别的），
     * 反而增加异常分。用 Build.VERSION.RELEASE 保证内部一致。
     */
    public static String mobileChromeUa() {
        String rel = Build.VERSION.RELEASE == null ? "10" : Build.VERSION.RELEASE;
        String model = sanitize(Build.MODEL);
        return "Mozilla/5.0 (Linux; Android " + rel + "; " + model + ") AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/" + CHROME_FULL + " Mobile Safari/537.36";
    }

    /** Build.MODEL 里可能带空白和括号，UA 里要清理成单 token */
    private static String sanitize(String s) {
        if (s == null || s.trim().isEmpty()) {
            return "Generic";
        }
        return s.trim().replaceAll("[\\r\\n\\t]", " ").replace('(', ' ').replace(')', ' ')
                .replaceAll("\\s+", " ").trim();
    }

    /**
     * 该档位要设进 GeckoSessionSettings 的 UA 覆盖值。
     *
     * @return null 表示不覆盖，使用内核默认 UA
     */
    @Nullable
    public String resolveUserAgent() {
        switch (this) {
            case DESKTOP_CHROME:
                return UA_DESKTOP_CHROME;
            case MOBILE_CHROME:
                return mobileChromeUa();
            case NATIVE_GECKO:
            default:
                return null;
        }
    }

    /** 是否按桌面站点渲染（影响 viewportMode 与页面 CSS 断点） */
    public boolean isDesktopLike() {
        return this == DESKTOP_CHROME;
    }

    /** 显示名，用于菜单 Toast */
    public String displayName() {
        switch (this) {
            case DESKTOP_CHROME:
                return "桌面 Chrome " + CHROME_MAJOR;
            case MOBILE_CHROME:
                return "移动 Chrome " + CHROME_MAJOR;
            case NATIVE_GECKO:
            default:
                return "原生 Gecko";
        }
    }

    public static UaProfile fromName(@Nullable String name) {
        if (name != null) {
            for (UaProfile p : values()) {
                if (p.name().equals(name)) {
                    return p;
                }
            }
        }
        return DESKTOP_CHROME;
    }
}
