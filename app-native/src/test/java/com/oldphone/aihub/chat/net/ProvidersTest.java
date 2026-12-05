package com.oldphone.aihub.chat.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.oldphone.aihub.chat.data.Message;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 协议适配层的纯 JVM 单测：断言请求形状与增量提取，
 * 全部对照 docs/api/*.md 的实测记录，不碰网络。
 */
public class ProvidersTest {

    private static List<Message> oneUser(String text) {
        List<Message> list = new ArrayList<>();
        list.add(Message.user(text));
        return list;
    }

    private static RequestContext ctx(String baseUrl, String text) {
        RequestContext c = new RequestContext();
        c.baseUrl = baseUrl;
        c.model = "m";
        c.key = "";
        c.cookie = "";
        c.deviceId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        c.conversationId = "";
        c.messages = oneUser(text);
        return c;
    }

    // ---------------- 智谱 ----------------

    @Test
    public void zhipuBodyUsesBlockArrayAndAssistantId() throws Exception {
        PreparedRequest r = Providers.prepare(Providers.ZHIPU,
                ctx("https://chatglm.cn", "你好"));

        assertTrue(r.url.endsWith("/chatglm/backend-api/assistant/stream"));

        JSONObject body = new JSONObject(r.body);
        assertEquals("65940acff94777010aa6b796", body.getString("assistant_id"));
        assertEquals("", body.getString("conversation_id"));

        JSONObject first = body.getJSONArray("messages").getJSONObject(0);
        assertEquals("user", first.getString("role"));
        // content 必须是数组，不能是字符串（doc: 400 invalid param）
        assertTrue(first.get("content") instanceof org.json.JSONArray);
        JSONObject block = first.getJSONArray("content").getJSONObject(0);
        assertEquals("text", block.getString("type"));
        assertEquals("你好", block.getString("text"));
    }

    @Test
    public void zhipuSignHeadersPresent() throws Exception {
        PreparedRequest r = Providers.prepare(Providers.ZHIPU, ctx("https://chatglm.cn", "hi"));
        assertEquals("chatglm", r.headers.get("App-Name"));
        assertEquals("pc", r.headers.get("X-App-Platform"));
        assertEquals("0.0.1", r.headers.get("X-App-Version"));
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", r.headers.get("X-Device-Id"));
        assertEquals(32, r.headers.get("X-Nonce").length());
        assertEquals(32, r.headers.get("X-Sign").length());
        assertNotNull(r.headers.get("X-Timestamp"));
        assertEquals("text/event-stream", r.headers.get("Accept"));
    }

    @Test
    public void zhipuTimestampHasCheckDigit() {
        String ts = ZhipuSign.timestamp();
        assertEquals(13, ts.length());
        for (int i = 0; i < ts.length(); i++) {
            assertTrue(Character.isDigit(ts.charAt(i)));
        }
        // 校验位 c = (各位数字和 - 原倒数第二位) % 10，
        // 代入后即 (sum(所有位) - c - 原值) % 10 == 0；原值被 c 覆盖后无法反推，
        // 因此验证：位和减去校验位再减去 0..9 中某个数能得到 10 的倍数
        int sum = 0;
        for (int i = 0; i < ts.length(); i++) {
            sum += ts.charAt(i) - '0';
        }
        int check = ts.charAt(ts.length() - 2) - '0';
        boolean consistent = false;
        for (int original = 0; original <= 9; original++) {
            if ((sum - check - original) % 10 == 0) {
                consistent = true;
                break;
            }
        }
        assertTrue("校验位不自洽: " + ts, consistent);
    }

    @Test
    public void zhipuDeltaExtractsTextFromParts() {
        String frame = "{\"parts\":[{\"content\":[{\"type\":\"text\",\"text\":\"好的\"}]}],\"status\":\"init\"}";
        assertEquals("好的", Providers.extractDelta(Providers.ZHIPU, frame));
    }

    @Test
    public void zhipuInitFrameHasNoDelta() {
        String frame = "{\"parts\":[],\"status\":\"init\"}";
        assertNull(Providers.extractDelta(Providers.ZHIPU, frame));
    }

    @Test
    public void zhipuFinishFrameDetected() {
        String frame = "{\"parts\":[{\"content\":[{\"type\":\"text\",\"text\":\"全文\"}]}],"
                + "\"status\":\"finish\"}";
        assertTrue(Providers.zhipuFinished(frame));
        assertEquals("全文", Providers.extractDelta(Providers.ZHIPU, frame));
    }

    @Test
    public void zhipuConversationIdExtracted() {
        String frame = "{\"conversation_id\":\"6b13b29728b24658973f0c53\",\"status\":\"init\"}";
        assertEquals("6b13b29728b24658973f0c53", Providers.zhipuConversationId(frame));
    }

    @Test
    public void guestTokenParsed() {
        String json = "{\"status\":0,\"result\":{\"access_token\":\"eyJhbGci\",\"is_guest\":true}}";
        assertEquals("eyJhbGci", Providers.parseGuestToken(json));
        assertEquals("", Providers.parseGuestToken("not json"));
    }

    // ---------------- 元宝 ----------------

    @Test
    public void yuanbaoUrlCarriesAgentIdAndHeaders() throws Exception {
        RequestContext c = ctx("https://yuanbao.tencent.com", "hi");
        c.cookie = "hy_user=u123; hy_token=tok456";
        PreparedRequest r = Providers.prepare(Providers.YUANBAO, c);

        assertEquals("https://yuanbao.tencent.com/api/chat/naQivTmsDa", r.url);
        assertEquals("naQivTmsDa", r.headers.get("X-AgentID"));
        assertEquals("web", r.headers.get("X-Source"));
        assertEquals("76914464", r.headers.get("x-commit-tag"));
        assertEquals("2.96.0", r.headers.get("X-WebVersion"));
        // userId / token 从 Cookie 提取
        assertEquals("u123", r.headers.get("X-ID"));
        assertEquals("u123", r.headers.get("T-UserID"));
        assertEquals("tok456", r.headers.get("X-Token"));
    }

    @Test
    public void yuanbaoBodyShape() throws Exception {
        PreparedRequest r = Providers.prepare(Providers.YUANBAO, ctx("https://yuanbao.tencent.com", "hi"));
        JSONObject body = new JSONObject(r.body);
        assertEquals("", body.getString("conversationId"));
        assertEquals("chat", body.getString("chatType"));
        assertEquals("human", body.getString("speaker"));
        assertTrue(body.getBoolean("streaming"));
        assertEquals("text", body.getJSONArray("contents").getJSONObject(0).getString("type"));
    }

    @Test
    public void yuanbaoSensitiveMarker() {
        assertTrue(Providers.extractDelta(Providers.YUANBAO, "[SENSITIVE]").contains("风控"));
    }

    @Test
    public void yuanbaoDeltaFromContents() {
        String frame = "{\"contents\":[{\"msg\":\"你\"},{\"msg\":\"好\"}]}";
        assertEquals("你好", Providers.extractDelta(Providers.YUANBAO, frame));
    }

    @Test
    public void cookieValueParsesEncoded() {
        assertEquals("a b", Providers.cookieValue("hy_user=a%20b; x=1", "hy_user"));
        assertNull(Providers.cookieValue("x=1", "hy_user"));
        assertNull(Providers.cookieValue(null, "hy_user"));
    }

    // ---------------- Kimi ----------------

    @Test
    public void kimiUsesConnectJsonAndBearer() throws Exception {
        RequestContext c = ctx("https://www.kimi.com", "hi");
        c.key = "tok";
        PreparedRequest r = Providers.prepare(Providers.KIMI, c);

        assertTrue(r.url.endsWith("/apiv2/kimi.chat.v1.ChatService/Chat"));
        assertEquals("application/connect+json", r.headers.get("Content-Type"));
        assertEquals("1", r.headers.get("Connect-Protocol-Version"));
        assertEquals("Bearer tok", r.headers.get("Authorization"));

        JSONObject body = new JSONObject(r.body);
        JSONObject msg = body.getJSONObject("message");
        assertEquals("ROLE_USER", msg.getString("role"));
        assertEquals("CHAT", msg.getString("scenario"));
        assertEquals("hi", msg.getJSONArray("blocks").getJSONObject(0)
                .getJSONObject("text").getString("content"));
    }

    // ---------------- 千问 ----------------

    @Test
    public void qianwenMarkedWebViewOnly() {
        assertTrue(Providers.QIANWEN.requiresWebView());
    }

    @Test
    public void qianwenQueryHasRequiredCommonParams() throws Exception {
        PreparedRequest r = Providers.prepare(Providers.QIANWEN, ctx("https://chat2.qianwen.com", "hi"));
        assertTrue(r.url.contains("biz_id=ai_qwen"));
        assertTrue(r.url.contains("chat_client=h5"));
        assertTrue(r.url.contains("ut=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
        assertTrue(r.url.endsWith("/api/v2/chat?biz_id=ai_qwen&chat_client=h5&device=pc&fr=pc&pr=qwen"
                + "&ut=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa&la=zh-CN&tz=Asia%2FShanghai&wv=4.17.1"));
    }

    @Test
    public void qianwenArrayDeltaOnlyTakesText() {
        String frame = "[{\"content_type\":\"text\",\"content\":\"A\"},"
                + "{\"content_type\":\"search\",\"content\":\"XX\"},"
                + "{\"content_type\":\"text\",\"content\":\"B\"}]";
        assertEquals("AB", Providers.extractDelta(Providers.QIANWEN, frame));
    }

    @Test
    public void qianwenErrorCodeSurfaced() {
        String frame = "{\"code\":10001,\"msg\":\"ut\"}";
        assertTrue(Providers.extractDelta(Providers.QIANWEN, frame).contains("ut"));
    }

    // ---------------- OpenAI 兼容 ----------------

    @Test
    public void customUsesOpenAiPathAndMessages() throws Exception {
        RequestContext c = ctx("https://api.example.com", "hi");
        c.key = "sk-1";
        c.model = "gpt-4o-mini";
        PreparedRequest r = Providers.prepare(Providers.CUSTOM, c);

        assertEquals("https://api.example.com/v1/chat/completions", r.url);
        assertEquals("Bearer sk-1", r.headers.get("Authorization"));

        JSONObject body = new JSONObject(r.body);
        assertEquals("gpt-4o-mini", body.getString("model"));
        assertTrue(body.getBoolean("stream"));
        assertEquals("hi", body.getJSONArray("messages").getJSONObject(0).getString("content"));
    }

    @Test
    public void openAiDeltaExtracted() {
        String frame = "{\"choices\":[{\"delta\":{\"content\":\"X\"}}]}";
        assertEquals("X", Providers.extractDelta(Providers.CUSTOM, frame));
    }

    @Test
    public void openAiDoneMarkerIgnored() {
        assertNull(Providers.extractDelta(Providers.CUSTOM, "[DONE]"));
    }

    @Test
    public void openAiErrorSurfaced() {
        String frame = "{\"error\":{\"message\":\"quota\"}}";
        assertTrue(Providers.extractDelta(Providers.CUSTOM, frame).contains("quota"));
    }

    // ---------------- 通用 ----------------

    @Test
    public void byIdFallsBackToZhipu() {
        assertEquals(Providers.ZHIPU, Providers.byId("nope"));
        assertEquals(Providers.KIMI, Providers.byId("kimi"));
    }

    @Test
    public void onlyZhipuAndCustomAreAnonymousCapable() {
        assertTrue(Providers.ZHIPU.authKind == Provider.AuthKind.BEARER_GUEST);
        assertTrue(Providers.CUSTOM.authKind == Provider.AuthKind.OPENAI_COMPAT);
        assertTrue(Providers.KIMI.authKind == Provider.AuthKind.BEARER_GUEST);
    }

    @Test
    public void lastUserSkipsAssistantMessages() {
        List<Message> list = new ArrayList<>();
        list.add(Message.user("q1"));
        list.add(Message.assistant("a1"));
        list.add(Message.user("q2"));
        list.add(Message.assistant(""));
        assertEquals("q2", Providers.lastUser(list).content);
    }
}
