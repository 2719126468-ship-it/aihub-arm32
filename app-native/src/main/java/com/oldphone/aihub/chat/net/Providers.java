package com.oldphone.aihub.chat.net;

import com.oldphone.aihub.chat.data.Message;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

/**
 * 五家服务商的静态定义与各自的请求体 / 增量响应适配。
 *
 * 各家的 Web 端接口会随时间变化，接口规范由 docs/api/ 维护；
 * 本类把"协议差异"压缩到 {@link #buildRequestBody} 与 {@link #extractDelta}
 * 两个方法里，规范更新时只改这里，不动 ChatClient 与 UI。
 */
public final class Providers {

    private Providers() {
    }

    /**
     * 千问 Web。
     *
     * 实测（2026-12-05）：域名是 chat-side.qianwen.com，未登录返回
     * {"errorCode":"NOT_LOGIN","httpCode":401,...} 且 HTTP 恒为 200，
     * 所以判错必须看 body 的 success 字段。
     */
    public static final Provider QIANWEN = new Provider(
            "qianwen", "千问",
            "https://chat-side.qianwen.com",
            "/api/chat",
            "qwen-max",
            Provider.AuthKind.COOKIE);

    public static final Provider YUANBAO = new Provider(
            "yuanbao", "腾讯元宝",
            "https://yuanbao.tencent.com",
            "/api/chat/completions",
            "hunyuan-turbos-latest",
            Provider.AuthKind.BOTH);

    public static final Provider KIMI = new Provider(
            "kimi", "Kimi",
            "https://kimi.moonshot.cn",
            // 两步流程：POST /api/chat 建会话拿 id，再 POST /api/chat/{id}/completion/stream
            // 这里先用建会话端点，拿到 id 后由 ChatClient 拼接流式地址
            "/api/chat",
            "kimi-k2",
            Provider.AuthKind.BEARER);

    public static final Provider ZHIPU = new Provider(
            "zhipu", "智谱清言",
            "https://chatglm.cn",
            "/chatglm/agent-api/chat/stream",
            "glm-4-plus",
            Provider.AuthKind.BEARER);

    public static final Provider CUSTOM = new Provider(
            "custom", "自定义 OpenAI 兼容",
            "https://api.openai.com",
            "/v1/chat/completions",
            "gpt-4o-mini",
            Provider.AuthKind.OPENAI_COMPAT);

    public static final Provider[] ALL = {QIANWEN, YUANBAO, KIMI, ZHIPU, CUSTOM};

    public static Provider byId(String id) {
        if (id != null) {
            for (Provider p : ALL) {
                if (p.id.equals(id)) {
                    return p;
                }
            }
        }
        return CUSTOM;
    }

    /** 构造请求体；各家私有字段在这里追加 */
    public static String buildRequestBody(Provider provider, String model, List<Message> messages)
            throws JSONException {
        JSONObject root = new JSONObject();
        root.put("model", model);
        root.put("stream", true);

        JSONArray arr = new JSONArray();
        for (Message m : messages) {
            JSONObject o = new JSONObject();
            o.put("role", m.role);
            o.put("content", m.content);
            arr.put(o);
        }
        root.put("messages", arr);

        if ("qianwen".equals(provider.id)) {
            JSONObject opts = new JSONObject();
            opts.put("include_usage", true);
            root.put("stream_options", opts);
        } else if ("yuanbao".equals(provider.id)) {
            root.put("chat_id", "conv-" + System.currentTimeMillis());
        } else if ("zhipu".equals(provider.id)) {
            root.put("conversation_id", "conv-" + System.currentTimeMillis());
        }
        return root.toString();
    }

    /**
     * 从一条 SSE 事件的 data JSON 中提取增量文本。
     * 返回 null 表示该帧不含文本（心跳 / usage / 空帧）。
     */
    public static String extractDelta(Provider provider, String dataJson) {
        if (dataJson == null) {
            return null;
        }
        String s = dataJson.trim();
        if (s.isEmpty() || "[DONE]".equals(s)) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(s);

            if (o.has("error")) {
                Object err = o.opt("error");
                if (err instanceof JSONObject) {
                    return "\n[错误] " + ((JSONObject) err).optString("message", err.toString());
                }
                return "\n[错误] " + err;
            }

            if ("zhipu".equals(provider.id)) {
                JSONArray parts = o.optJSONArray("parts");
                if (parts != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject part = parts.optJSONObject(i);
                        if (part == null) {
                            continue;
                        }
                        JSONArray content = part.optJSONArray("content");
                        if (content == null) {
                            continue;
                        }
                        for (int k = 0; k < content.length(); k++) {
                            JSONObject c = content.optJSONObject(k);
                            if (c != null && "text".equals(c.optString("type"))) {
                                sb.append(c.optString("text"));
                            }
                        }
                    }
                    if (sb.length() > 0) {
                        return sb.toString();
                    }
                }
                String plain = o.optString("text", "");
                return plain.isEmpty() ? openAiDelta(o) : plain;
            }

            if ("kimi".equals(provider.id) && o.has("text")) {
                String t = o.optString("text", "");
                if (!t.isEmpty()) {
                    return t;
                }
            }

            if ("yuanbao".equals(provider.id) && o.opt("content") instanceof String) {
                String t = o.optString("content", "");
                if (!t.isEmpty()) {
                    return t;
                }
            }

            return openAiDelta(o);
        } catch (JSONException e) {
            return null;
        }
    }

    /** 标准 OpenAI 结构：choices[0].delta.content */
    private static String openAiDelta(JSONObject o) {
        JSONArray choices = o.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            return null;
        }
        JSONObject first = choices.optJSONObject(0);
        if (first == null) {
            return null;
        }
        JSONObject delta = first.optJSONObject("delta");
        if (delta != null) {
            String c = delta.optString("content", "");
            if (!c.isEmpty()) {
                return c;
            }
        }
        JSONObject message = first.optJSONObject("message");
        if (message != null) {
            String c = message.optString("content", "");
            if (!c.isEmpty()) {
                return c;
            }
        }
        String text = first.optString("text", "");
        return text.isEmpty() ? null : text;
    }
}
