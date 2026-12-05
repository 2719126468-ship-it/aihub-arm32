package com.oldphone.aihub.chat.net;

import com.oldphone.aihub.chat.data.Message;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.UUID;

/**
 * 四家 Web 端 + 自定义 OpenAI 兼容的协议适配。
 *
 * 全部字段与路径来自 docs/api/*.md 的实测记录（2026-12-05），
 * 这里只做"把统一输入翻译成各家请求 / 把各家帧翻译成增量文本"两件事。
 * 规范更新时只改本类，不动 ChatClient / UI。
 */
public final class Providers {

    private Providers() {
    }

    /** 智谱默认助手 id（docs/api/zhipu.md，E4） */
    private static final String ZHIPU_ASSISTANT_ID = "65940acff94777010aa6b796";
    /** 智谱匿名 guest token 端点 */
    public static final String ZHIPU_GUEST_PATH = "/chatglm/user-api/guest/access";

    public static final Provider ZHIPU = new Provider(
            "zhipu", "智谱清言",
            "https://chatglm.cn",
            "/chatglm/backend-api/assistant/stream",
            "glm-4",
            Provider.AuthKind.BEARER_GUEST,
            Provider.Transport.SSE_JSON);

    public static final Provider QIANWEN = new Provider(
            "qianwen", "千问",
            "https://chat2.qianwen.com",
            "/api/v2/chat",
            "qwen",
            // 千问对话端点的 sign query 原语未下发（docs/api/qianwen.md「第 2 层」），
            // 纯 Java 直连必然 403 EX015，只能在 WebView 里让页面自己签。
            Provider.AuthKind.WEBVIEW_ONLY,
            Provider.Transport.SSE_ARRAY);

    public static final Provider YUANBAO = new Provider(
            "yuanbao", "腾讯元宝",
            "https://yuanbao.tencent.com",
            // 真实路径是 /api/chat/{agentId}，由 prepare() 动态拼接
            "/api/chat/",
            "hunyuan",
            Provider.AuthKind.COOKIE,
            Provider.Transport.SSE_JSON);

    public static final Provider KIMI = new Provider(
            "kimi", "Kimi",
            "https://www.kimi.com",
            "/apiv2/kimi.chat.v1.ChatService/Chat",
            "kimi",
            Provider.AuthKind.BEARER_GUEST,
            Provider.Transport.CONNECT_JSON);

    public static final Provider CUSTOM = new Provider(
            "custom", "自定义 OpenAI 兼容",
            "https://api.openai.com",
            "/v1/chat/completions",
            "gpt-4o-mini",
            Provider.AuthKind.OPENAI_COMPAT,
            Provider.Transport.SSE_JSON);

    /** 顺序即降级顺序：智谱优先（唯一匿名可跑通的） */
    public static final Provider[] ALL = {ZHIPU, QIANWEN, YUANBAO, KIMI, CUSTOM};

    public static Provider byId(String id) {
        if (id != null) {
            for (Provider p : ALL) {
                if (p.id.equals(id)) {
                    return p;
                }
            }
        }
        return ZHIPU;
    }

    private static String trimSlash(String s) {
        String v = s == null ? "" : s.trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    private static String hex32() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 构造一次完整请求。
     *
     * @throws JSONException body 序列化失败
     */
    public static PreparedRequest prepare(Provider p, RequestContext ctx) throws JSONException {
        String base = trimSlash(ctx.baseUrl.isEmpty() ? p.defaultBaseUrl : ctx.baseUrl);
        switch (p.id) {
            case "zhipu":
                return prepareZhipu(base, ctx);
            case "qianwen":
                return prepareQianwen(base, ctx);
            case "yuanbao":
                return prepareYuanbao(base, ctx);
            case "kimi":
                return prepareKimi(base, ctx);
            case "custom":
            default:
                return prepareOpenAiCompat(base, ctx);
        }
    }

    // ---------------- 智谱清言 ----------------

    private static PreparedRequest prepareZhipu(String base, RequestContext ctx) throws JSONException {
        // 只放当前这一条 user 消息；历史由服务端按 conversation_id 维护
        Message last = lastUser(ctx.messages);

        JSONArray contentBlocks = new JSONArray();
        JSONObject textBlock = new JSONObject();
        textBlock.put("type", "text");
        textBlock.put("text", last == null ? "" : last.content);
        contentBlocks.put(textBlock);

        JSONObject msg = new JSONObject();
        msg.put("role", "user");
        msg.put("content", contentBlocks);   // 必须是 block 数组，传字符串会 400

        JSONArray messages = new JSONArray();
        messages.put(msg);

        JSONObject body = new JSONObject();
        body.put("assistant_id", ZHIPU_ASSISTANT_ID);
        body.put("conversation_id", ctx.conversationId == null ? "" : ctx.conversationId);
        body.put("messages", messages);

        PreparedRequest req = new PreparedRequest(base + "/chatglm/backend-api/assistant/stream", body.toString());
        String deviceId = ctx.deviceId == null || ctx.deviceId.isEmpty() ? hex32() : ctx.deviceId;
        java.util.Map<String, String> h = new java.util.LinkedHashMap<>();
        ZhipuSign.apply(h, deviceId);
        for (java.util.Map.Entry<String, String> e : h.entrySet()) {
            req.header(e.getKey(), e.getValue());
        }
        req.header("Accept", "text/event-stream");
        req.header("Origin", base);
        req.header("Referer", base + "/main/alltoolsdetail");
        if (ctx.key != null && !ctx.key.isEmpty()) {
            req.header("Authorization", ctx.key.startsWith("Bearer ") ? ctx.key : "Bearer " + ctx.key);
        }
        return req;
    }

    /** 取匿名 guest token 的请求（User-Agent 与签名头都要） */
    public static PreparedRequest prepareZhipuGuest(String baseUrl, String deviceId) {
        String base = trimSlash(baseUrl);
        PreparedRequest req = new PreparedRequest(base + ZHIPU_GUEST_PATH, "{}");
        java.util.Map<String, String> h = new java.util.LinkedHashMap<>();
        ZhipuSign.apply(h, deviceId);
        for (java.util.Map.Entry<String, String> e : h.entrySet()) {
            req.header(e.getKey(), e.getValue());
        }
        req.header("Accept", "text/event-stream");
        req.header("Origin", base);
        req.header("Referer", base + "/main/alltoolsdetail");
        return req;
    }

    /** 从 guest/access 响应里取 result.access_token */
    public static String parseGuestToken(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONObject result = o.optJSONObject("result");
            if (result != null) {
                String t = result.optString("access_token", "");
                if (!t.isEmpty()) {
                    return t;
                }
            }
            return o.optString("access_token", "");
        } catch (JSONException e) {
            return "";
        }
    }

    // ---------------- 千问 ----------------

    private static PreparedRequest prepareQianwen(String base, RequestContext ctx) throws JSONException {
        Message last = lastUser(ctx.messages);

        JSONArray contentBlocks = new JSONArray();
        JSONObject tb = new JSONObject();
        tb.put("type", "text");
        tb.put("text", last == null ? "" : last.content);
        contentBlocks.put(tb);

        JSONObject msg = new JSONObject();
        msg.put("role", "user");
        msg.put("content", contentBlocks);

        JSONArray messages = new JSONArray();
        messages.put(msg);

        JSONObject body = new JSONObject();
        body.put("req_id", hex32());
        body.put("session_id", ctx.conversationId == null ? "" : ctx.conversationId);
        body.put("biz_id", "ai_qwen");
        body.put("scene", "chat");
        body.put("scene_param", "first_turn");
        body.put("messages", messages);

        // 缺 ut（utdid）会返 10001；签名参数 nonce/sign/sign_type/timestamp 缺一即 403 EX015
        String url = base + "/api/v2/chat"
                + "?biz_id=ai_qwen&chat_client=h5&device=pc&fr=pc&pr=qwen"
                + "&ut=" + (ctx.deviceId == null || ctx.deviceId.isEmpty() ? hex32() : ctx.deviceId)
                + "&la=zh-CN&tz=Asia%2FShanghai&wv=4.17.1";

        PreparedRequest req = new PreparedRequest(url, body.toString());
        req.header("Content-Type", "application/json");
        req.header("Accept", "text/event-stream");
        req.header("Origin", "https://www.qianwen.com");
        req.header("Referer", "https://www.qianwen.com/");
        req.header("User-Agent", ZhipuSign.UA_DESKTOP);
        if (ctx.cookie != null && !ctx.cookie.isEmpty()) {
            req.header("Cookie", ctx.cookie);
        }
        // 注意：sign 无法在 Java 侧计算，这里不带，服务端会 403
        return req;
    }

    // ---------------- 腾讯元宝 ----------------

    private static PreparedRequest prepareYuanbao(String base, RequestContext ctx) throws JSONException {
        Message last = lastUser(ctx.messages);

        JSONArray contents = new JSONArray();
        JSONObject block = new JSONObject();
        block.put("type", "text");
        block.put("text", last == null ? "" : last.content);
        contents.put(block);

        JSONObject body = new JSONObject();
        body.put("conversationId", ctx.conversationId == null ? "" : ctx.conversationId);
        body.put("agentId", ctx.agentId == null || ctx.agentId.isEmpty() ? "naQivTmsDa" : ctx.agentId);
        body.put("chatType", "chat");
        body.put("speaker", "human");
        body.put("contents", contents);
        body.put("streaming", true);

        String agentId = body.optString("agentId");
        PreparedRequest req = new PreparedRequest(base + "/api/chat/" + agentId, body.toString());
        req.header("Content-Type", "application/json");
        req.header("Accept", "text/event-stream");
        req.header("Origin", base);
        req.header("Referer", base + "/");
        req.header("X-Source", "web");
        req.header("X-AgentID", agentId);
        // 这两个是前端硬编码的构建号/版本，缺了会被风控拦（docs/api/yuanbao.md E4）
        req.header("x-commit-tag", "76914464");
        req.header("X-WebVersion", "2.96.0");
        req.header("X-Requested-With", "XMLHttpRequest");

        String userId = cookieValue(ctx.cookie, "hy_user");
        if (userId != null) {
            req.header("X-ID", userId);
            req.header("T-UserID", userId);
        }
        String token = cookieValue(ctx.cookie, "hy_token");
        if (token != null) {
            req.header("X-Token", token);
        }
        if (ctx.cookie != null && !ctx.cookie.isEmpty()) {
            req.header("Cookie", ctx.cookie);
        }
        return req;
    }

    /**
     * 最小 percent-decoding。
     * 不用 android.net.Uri.decode，是为了让本类保持纯 JVM 可单测。
     */
    static String percentDecode(String s) {
        if (s.indexOf('%') < 0) {
            return s;
        }
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    bos.write((hi << 4) + lo);
                    i += 2;
                    continue;
                }
            }
            byte[] bytes = String.valueOf(c).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            bos.write(bytes, 0, bytes.length);
        }
        return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 从 Cookie 串里取某个键的值（做 percent-decoding） */
    static String cookieValue(String cookie, String key) {
        if (cookie == null || key == null) {
            return null;
        }
        String[] parts = cookie.split(";");
        for (String part : parts) {
            String s = part.trim();
            int eq = s.indexOf('=');
            if (eq > 0 && s.substring(0, eq).trim().equals(key)) {
                String v = s.substring(eq + 1).trim();
                return v.isEmpty() ? null : percentDecode(v);
            }
        }
        return null;
    }

    // ---------------- Kimi（Connect-RPC JSON） ----------------

    private static PreparedRequest prepareKimi(String base, RequestContext ctx) throws JSONException {
        Message last = lastUser(ctx.messages);

        JSONObject textBlock = new JSONObject();
        textBlock.put("content", last == null ? "" : last.content);

        JSONArray blocks = new JSONArray();
        JSONObject blockWrap = new JSONObject();
        blockWrap.put("text", textBlock);
        blocks.put(blockWrap);

        JSONObject message = new JSONObject();
        message.put("role", "ROLE_USER");
        message.put("blocks", blocks);
        message.put("scenario", "CHAT");

        JSONObject body = new JSONObject();
        body.put("chatId", ctx.conversationId == null ? "" : ctx.conversationId);
        body.put("message", message);

        PreparedRequest req = new PreparedRequest(base + "/apiv2/kimi.chat.v1.ChatService/Chat", body.toString());
        // Connect server-streaming 用 connect+json 编码
        req.header("Content-Type", "application/connect+json");
        req.header("Accept", "application/connect+json");
        req.header("Connect-Protocol-Version", "1");
        req.header("Origin", base);
        req.header("Referer", base + "/");
        if (ctx.key != null && !ctx.key.isEmpty()) {
            req.header("Authorization", ctx.key.startsWith("Bearer ") ? ctx.key : "Bearer " + ctx.key);
        }
        if (ctx.cookie != null && !ctx.cookie.isEmpty()) {
            req.header("Cookie", ctx.cookie);
        }
        return req;
    }

    // ---------------- 通用 OpenAI 兼容 ----------------

    private static PreparedRequest prepareOpenAiCompat(String base, RequestContext ctx) throws JSONException {
        JSONObject body = new JSONObject();
        body.put("model", ctx.model == null || ctx.model.isEmpty() ? "gpt-4o-mini" : ctx.model);
        body.put("stream", true);
        body.put("messages", toOpenAiMessages(ctx.messages));

        PreparedRequest req = new PreparedRequest(base + "/v1/chat/completions", body.toString());
        req.header("Content-Type", "application/json");
        req.header("Accept", "text/event-stream");
        req.header("Cache-Control", "no-cache");
        if (ctx.key != null && !ctx.key.isEmpty()) {
            req.header("Authorization", ctx.key.startsWith("Bearer ") ? ctx.key : "Bearer " + ctx.key);
        }
        return req;
    }

    static JSONArray toOpenAiMessages(List<Message> messages) throws JSONException {
        JSONArray arr = new JSONArray();
        if (messages == null) {
            return arr;
        }
        for (Message m : messages) {
            JSONObject o = new JSONObject();
            o.put("role", m.role);
            o.put("content", m.content);
            arr.put(o);
        }
        return arr;
    }

    static Message lastUser(List<Message> messages) {
        if (messages == null) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m.isUser()) {
                return m;
            }
        }
        return messages.isEmpty() ? null : messages.get(messages.size() - 1);
    }

    // ---------------- 增量提取 ----------------

    /**
     * 从一帧 payload 里提取增量文本。
     *
     * @return null 表示此帧无文本（心跳/初始化/usage）
     */
    public static String extractDelta(Provider p, String payload) {
        if (payload == null) {
            return null;
        }
        String s = payload.trim();
        if (s.isEmpty() || "[DONE]".equals(s)) {
            return null;
        }
        switch (p.id) {
            case "zhipu":
                return zhipuDelta(s);
            case "qianwen":
                return qianwenDelta(s);
            case "yuanbao":
                return yuanbaoDelta(s);
            case "kimi":
                return kimiDelta(s);
            case "custom":
            default:
                return openAiDelta(s);
        }
    }

    /**
     * 智谱：{parts:[{content:[{type,text}]}], status}
     *
     * 关键坑：末两帧的 text 是**全量**而非增量（docs/api/zhipu.md）。
     * 所以 status==finish 时不走 delta 路径，由 ChatClient 用全量覆盖。
     */
    private static String zhipuDelta(String s) {
        try {
            JSONObject o = new JSONObject(s);
            String status = o.optString("status", "");
            if ("error".equals(status) || "intervene".equals(status)) {
                JSONObject err = o.optJSONObject("last_error");
                String msg = err == null ? status : err.optString("message", status);
                return "\n[错误] " + msg;
            }
            JSONArray parts = o.optJSONArray("parts");
            if (parts == null || parts.length() == 0) {
                return null;
            }
            JSONObject part = parts.optJSONObject(0);
            if (part == null) {
                return null;
            }
            JSONArray content = part.optJSONArray("content");
            if (content == null) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject c = content.optJSONObject(i);
                if (c != null && "text".equals(c.optString("type"))) {
                    sb.append(c.optString("text", ""));
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        } catch (JSONException e) {
            return null;
        }
    }

    /** 智谱是否到了结束帧（status == finish） */
    public static boolean zhipuFinished(String payload) {
        try {
            return "finish".equals(new JSONObject(payload).optString("status", ""));
        } catch (JSONException e) {
            return false;
        }
    }

    /** 智谱帧里的 conversation_id（多轮必须回传） */
    public static String zhipuConversationId(String payload) {
        try {
            return new JSONObject(payload).optString("conversation_id", "");
        } catch (JSONException e) {
            return "";
        }
    }

    /**
     * 千问：data 里是数组，元素形如
     * {"content_type":"text","content":"..."} 或卡片类型。
     */
    private static String qianwenDelta(String s) {
        try {
            if (s.startsWith("[")) {
                JSONArray arr = new JSONArray(s);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    if (!"text".equals(o.optString("content_type", "text"))) {
                        continue;   // 搜索卡片/思考过程直接丢弃
                    }
                    sb.append(o.optString("content", ""));
                }
                return sb.length() == 0 ? null : sb.toString();
            }
            JSONObject o = new JSONObject(s);
            if (o.has("code") && o.optInt("code", 0) != 0) {
                return "\n[错误] " + o.optString("msg", "code=" + o.optInt("code"));
            }
            String c = o.optString("content", "");
            return c.isEmpty() ? null : c;
        } catch (JSONException e) {
            return null;
        }
    }

    /** 元宝：contents[].msg / contents[].text，结束靠 [DONE] / [SENSITIVE] */
    private static String yuanbaoDelta(String s) {
        if ("[SENSITIVE]".equals(s)) {
            return "\n[内容被风控拦截]";
        }
        try {
            JSONObject o = new JSONObject(s);
            JSONObject err = o.optJSONObject("error");
            if (err != null && !err.optString("message", "").isEmpty()) {
                return "\n[错误] " + err.optString("message");
            }
            JSONArray contents = o.optJSONArray("contents");
            if (contents == null) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < contents.length(); i++) {
                JSONObject c = contents.optJSONObject(i);
                if (c == null) {
                    continue;
                }
                String msg = c.optString("msg", "");
                sb.append(msg.isEmpty() ? c.optString("text", "") : msg);
            }
            return sb.length() == 0 ? null : sb.toString();
        } catch (JSONException e) {
            return null;
        }
    }

    /**
     * Kimi：Connect JSON 帧里是 ChatMessage 的 patch。
     * 这里走最小实现——把可能出现的 text 字段捞出来，
     * 完整 FieldMask 合并留给后续版本（docs/api/kimi.md 说明需要维护状态树）。
     */
    private static String kimiDelta(String s) {
        try {
            JSONObject o = new JSONObject(s);
            // patch 形态：{"op":"set","mask":{"paths":["block"]},"block":{...}}
            JSONObject block = o.optJSONObject("block");
            String fromBlock = extractKimiBlocks(block);
            if (fromBlock != null) {
                return fromBlock;
            }
            // 兜底：直接给的 message
            JSONObject message = o.optJSONObject("message");
            String fromMessage = extractKimiBlocks(message);
            if (fromMessage != null) {
                return fromMessage;
            }
            JSONObject err = o.optJSONObject("error");
            if (err != null) {
                return "\n[错误] " + err.optString("message", "kimi error");
            }
            return null;
        } catch (JSONException e) {
            return null;
        }
    }

    private static String extractKimiBlocks(JSONObject holder) {
        if (holder == null) {
            return null;
        }
        JSONArray blocks = holder.optJSONArray("blocks");
        if (blocks == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < blocks.length(); i++) {
            JSONObject b = blocks.optJSONObject(i);
            if (b == null) {
                continue;
            }
            JSONObject text = b.optJSONObject("text");
            if (text != null) {
                sb.append(text.optString("content", ""));
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 标准 OpenAI：choices[0].delta.content */
    private static String openAiDelta(String s) {
        try {
            JSONObject o = new JSONObject(s);
            JSONObject err = o.optJSONObject("error");
            if (err != null) {
                return "\n[错误] " + err.optString("message", err.toString());
            }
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
        } catch (JSONException e) {
            return null;
        }
    }
}
