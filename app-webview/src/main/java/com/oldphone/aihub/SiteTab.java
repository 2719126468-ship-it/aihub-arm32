package com.oldphone.aihub;

import androidx.annotation.NonNull;

/**
 * 一个页签的静态描述：标题、默认 URL、是否走用户自定义 URL。
 */
public final class SiteTab {

    public final String id;
    public final String title;
    public final String defaultUrl;
    /** true 表示该页签的 URL 完全由用户在设置里填写 */
    public final boolean custom;

    private SiteTab(String id, String title, String defaultUrl, boolean custom) {
        this.id = id;
        this.title = title;
        this.defaultUrl = defaultUrl;
        this.custom = custom;
    }

    /** 五个页签的固定顺序，索引即 ViewPager2 的 position */
    public static final SiteTab[] ALL = new SiteTab[]{
            new SiteTab("qianwen", "千问", "https://www.qianwen.com/", false),
            new SiteTab("yuanbao", "元宝", "https://yuanbao.tencent.com/", false),
            new SiteTab("kimi", "Kimi", "https://www.kimi.com/", false),
            new SiteTab("zhipu", "智谱", "https://chatglm.cn/", false),
            new SiteTab("custom", "自定义", "https://www.qianwen.com/", true)
    };

    /** 取该页签实际要加载的 URL：自定义页签读设置，其余用默认值 */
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

    /** 该页签的域名，用于判断是否属于站内导航 */
    @NonNull
    public String hostOf(@NonNull String url) {
        try {
            String h = android.net.Uri.parse(url).getHost();
            return h == null ? "" : h;
        } catch (Throwable t) {
            return "";
        }
    }
}
