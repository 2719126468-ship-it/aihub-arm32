package com.oldphone.aihub.chat.net;

/**
 * 一个服务商的静态描述。
 *
 * 字段全部对应 docs/api/ 下的实测规范（2026-12-05）：
 *   zhipu   —— chatglm.cn，签名头 + Bearer(guest)，SSE JSON，**匿名可跑通**
 *   qianwen —— chat2.qianwen.com，query 签名（原语未下发）+ ACS 头，SSE data 数组
 *   yuanbao —— yuanbao.tencent.com，Cookie + X-ID/X-Token，SSE over XHR
 *   kimi    —— kimi.com，Connect-RPC length-prefixed frame，Bearer
 */
public final class Provider {

    /** 传输形态 */
    public enum Transport {
        /** 标准 SSE：每行 "data: {json}"，空行分帧 */
        SSE_JSON,
        /** SSE 但 data 里是数组（千问） */
        SSE_ARRAY,
        /** Connect-RPC：1 字节 flags + 4 字节大端长度 + payload */
        CONNECT_JSON
    }

    /** 鉴权形态 */
    public enum AuthKind {
        /** Authorization: Bearer <token>，缺 token 时可自动取匿名 guest token */
        BEARER_GUEST,
        /** Cookie 头（Web 端会话） */
        COOKIE,
        /** 两者都发 */
        BOTH,
        /** 标准 OpenAI 兼容服务 */
        OPENAI_COMPAT,
        /** 需要页面内签名，纯 Java 直连走不通（千问） */
        WEBVIEW_ONLY
    }

    public final String id;
    public final String label;
    public final String defaultBaseUrl;
    public final String chatPath;
    public final String defaultModel;
    public final AuthKind authKind;
    public final Transport transport;

    public Provider(String id, String label, String defaultBaseUrl, String chatPath,
                    String defaultModel, AuthKind authKind, Transport transport) {
        this.id = id;
        this.label = label;
        this.defaultBaseUrl = defaultBaseUrl;
        this.chatPath = chatPath;
        this.defaultModel = defaultModel;
        this.authKind = authKind;
        this.transport = transport;
    }

    /** 该 provider 是否必须由 WebView 完成（签名原语缺失） */
    public boolean requiresWebView() {
        return authKind == AuthKind.WEBVIEW_ONLY;
    }

    @Override
    public String toString() {
        return label;
    }
}
