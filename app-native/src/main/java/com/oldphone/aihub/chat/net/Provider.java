package com.oldphone.aihub.chat.net;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一个模型服务商的配置描述。
 *
 * 抽象按 docs/api/openai-compat.md 的通用形态设计：
 *   POST {baseUrl}{chatPath}
 *   Header: Content-Type: application/json [+ Authorization: Bearer key] [+ Cookie: cookie]
 *   Body:   {model, stream:true, messages:[{role,content}], ...}
 *   响应:   text/event-stream，每行 "data: {json}"，增量为 choices[0].delta.content
 *
 * 各家差异（body 字段名、增量字段路径）全部收敛到 {@link Providers} 的两个方法里。
 */
public final class Provider {

    /** 服务商 id，用于偏好存储键 */
    public final String id;
    /** 显示名 */
    public final String label;
    /** 默认 baseUrl（设置页可覆盖） */
    public final String defaultBaseUrl;
    /** 默认 chat 路径 */
    public final String chatPath;
    /** 默认模型名 */
    public final String defaultModel;
    /** 认证方式 */
    public final AuthKind authKind;

    public Provider(String id, String label, String defaultBaseUrl, String chatPath,
                    String defaultModel, AuthKind authKind) {
        this.id = id;
        this.label = label;
        this.defaultBaseUrl = defaultBaseUrl;
        this.chatPath = chatPath;
        this.defaultModel = defaultModel;
        this.authKind = authKind;
    }

    public enum AuthKind {
        /** Authorization: Bearer <token> */
        BEARER,
        /** Cookie 头（Web 端会话） */
        COOKIE,
        /** 两者都发（自建反代常用） */
        BOTH,
        /** 自定义 OpenAI 兼容服务 */
        OPENAI_COMPAT
    }

    public Map<String, String> defaults() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("baseUrl", defaultBaseUrl);
        m.put("model", defaultModel);
        m.put("key", "");
        m.put("cookie", "");
        return m;
    }

    @Override
    public String toString() {
        return label;
    }
}
