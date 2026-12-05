package com.oldphone.aihub.gecko;

import androidx.annotation.NonNull;

/**
 * 一个页签的静态描述，顺序即 ViewPager2 的 position。
 * 与 app-webview 完全一致的五个页签，方便两个形态对照排查。
 */
public final class SiteTab {

    public final String id;
    public final String title;
    public final String defaultUrl;
    /** true 表示 URL 完全由用户填写 */
    public final boolean custom;

    private SiteTab(String id, String title, String defaultUrl, boolean custom) {
        this.id = id;
        this.title = title;
        this.defaultUrl = defaultUrl;
        this.custom = custom;
    }

    public static final SiteTab[] ALL = new SiteTab[]{
            new SiteTab("qianwen", "千问", "https://www.qianwen.com/", false),
            new SiteTab("yuanbao", "元宝", "https://yuanbao.tencent.com/", false),
            new SiteTab("kimi", "Kimi", "https://www.kimi.com/", false),
            new SiteTab("zhipu", "智谱", "https://chatglm.cn/", false),
            new SiteTab("custom", "自定义", "https://www.qianwen.com/", true)
    };

    public static SiteTab of(int position) {
        if (position < 0 || position >= ALL.length) {
            return ALL[0];
        }
        return ALL[position];
    }

    /** 取实际要加载的 URL，并补全 scheme */
    @NonNull
    public String resolveUrl(@NonNull Settings settings) {
        String url = custom ? settings.getCustomUrl() : settings.getTabUrl(id, defaultUrl);
        if (url == null || url.trim().isEmpty()) {
            url = defaultUrl;
        }
        url = url.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://" + url;
        }
        return url;
    }
}
