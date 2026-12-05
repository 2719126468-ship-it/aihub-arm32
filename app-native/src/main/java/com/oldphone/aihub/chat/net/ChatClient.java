package com.oldphone.aihub.chat.net;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.oldphone.aihub.chat.data.Message;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 流式对话客户端。
 *
 * 设计要点：
 *   1) 三种传输各自独立处理：标准 SSE / 千问数组 SSE / Kimi Connect-RPC 长度前缀帧；
 *   2) SSE 解析手写（{@link SseParser}），不引入 okhttp-sse 之类依赖；
 *   3) 用 Call.cancel() 实现"停止"，回调统一切主线程；
 *   4) 智谱的末帧是全量文本，走覆盖而不是追加（见 {@link Providers#zhipuFinished}）。
 */
public final class ChatClient {

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private final OkHttpClient client;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Nullable
    private volatile Call currentCall;
    private final StringBuilder partial = new StringBuilder();
    private volatile boolean cancelled;
    /** 智谱回传的会话 id，多轮必须带上 */
    private volatile String conversationId = "";

    public ChatClient() {
        this(new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                // 流式响应可能很长，读超时设大，靠 cancel() 中断
                .readTimeout(180, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build());
    }

    public ChatClient(OkHttpClient client) {
        this.client = client;
    }

    public boolean isRunning() {
        Call c = currentCall;
        return c != null && !c.isCanceled();
    }

    public String conversationId() {
        return conversationId;
    }

    /**
     * 发起一次流式请求。
     */
    public void send(@NonNull Provider provider, @NonNull RequestContext ctx,
                     @NonNull ChatCallback callback) {
        cancel();
        this.cancelled = false;
        this.partial.setLength(0);
        ctx.conversationId = conversationId;

        final PreparedRequest prepared;
        try {
            prepared = Providers.prepare(provider, ctx);
        } catch (Exception e) {
            postError(callback, e, "");
            return;
        }

        Request.Builder rb = new Request.Builder().url(prepared.url);
        for (java.util.Map.Entry<String, String> e : prepared.headers.entrySet()) {
            rb.header(e.getKey(), e.getValue());
        }
        if ("CONNECT_JSON".equals(provider.transport.name())) {
            rb.header("Content-Type", "application/connect+json");
        }
        rb.post(RequestBody.create(prepared.body, JSON));

        Call call = client.newCall(rb.build());
        currentCall = call;
        postStart(callback);

        call.enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call c, @NonNull IOException e) {
                if (cancelled || c.isCanceled()) {
                    postCancelled(callback);
                } else {
                    postError(callback, e, partial.toString());
                }
                currentCall = null;
            }

            @Override
            public void onResponse(@NonNull Call c, @NonNull Response response) {
                try {
                    if (!response.isSuccessful()) {
                        String errBody = readSafely(response.body());
                        postError(callback,
                                new IOException("HTTP " + response.code()
                                        + (errBody.isEmpty() ? "" : "：" + truncate(errBody, 400))),
                                partial.toString());
                        return;
                    }
                    if (provider.transport == Provider.Transport.CONNECT_JSON) {
                        readConnectStream(c, response, provider, callback);
                    } else {
                        readSseStream(c, response, provider, callback);
                    }
                } catch (Throwable t) {
                    if (cancelled || c.isCanceled()) {
                        postCancelled(callback);
                    } else {
                        postError(callback, t, partial.toString());
                    }
                } finally {
                    closeQuietly(response);
                    currentCall = null;
                }
            }
        });
    }

    // ---------------- SSE ----------------

    private void readSseStream(Call call, Response response, Provider provider,
                               ChatCallback callback) throws IOException {
        ResponseBody body = response.body();
        if (body == null) {
            postError(callback, new IOException("响应体为空"), partial.toString());
            return;
        }

        SseParser parser = new SseParser();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(body.byteStream(), StandardCharsets.UTF_8));

        String line;
        while ((line = reader.readLine()) != null) {
            if (cancelled || call.isCanceled()) {
                postCancelled(callback);
                return;
            }
            for (SseParser.Event ev : parser.feed(line + "\n")) {
                if (handleEvent(provider, ev, callback)) {
                    return;
                }
            }
        }

        for (SseParser.Event ev : parser.flush()) {
            if (handleEvent(provider, ev, callback)) {
                return;
            }
        }
        postComplete(callback);
    }

    /**
     * 处理一个 SSE 事件。
     *
     * @return true 表示流已终结（调用方应立即返回，不要再 postComplete）
     */
    private boolean handleEvent(Provider provider, SseParser.Event ev, ChatCallback callback) {
        if (ev.isDone()) {
            postComplete(callback);
            return true;
        }

        String data = ev.data;

        // 智谱：capture conversation_id，且 finish 帧是全量覆盖
        if ("zhipu".equals(provider.id)) {
            String cid = Providers.zhipuConversationId(data);
            if (cid != null && !cid.isEmpty()) {
                conversationId = cid;
            }
            if (Providers.zhipuFinished(data)) {
                String full = Providers.extractDelta(provider, data);
                if (full != null && !full.isEmpty()) {
                    partial.setLength(0);
                    partial.append(full);
                    postReplace(callback, full);
                }
                postComplete(callback);
                return true;
            }
        }

        String delta = Providers.extractDelta(provider, data);
        if (delta != null && !delta.isEmpty()) {
            partial.append(delta);
            postDelta(callback, delta);
        }
        return false;
    }

    // ---------------- Connect-RPC（Kimi） ----------------

    /**
     * Connect server-streaming 帧：1 字节 flags + 4 字节大端长度 + payload。
     * flags 0x02 = end-stream（payload 是 trailer JSON）。
     */
    private void readConnectStream(Call call, Response response, Provider provider,
                                   ChatCallback callback) throws IOException {
        ResponseBody body = response.body();
        if (body == null) {
            postError(callback, new IOException("响应体为空"), partial.toString());
            return;
        }
        InputStream in = body.byteStream();
        DataInputStream dis = new DataInputStream(in);

        while (true) {
            if (cancelled || call.isCanceled()) {
                postCancelled(callback);
                return;
            }
            int flags;
            try {
                flags = dis.readUnsignedByte();
            } catch (IOException eof) {
                break; // 正常结束
            }
            int len;
            try {
                len = dis.readInt();
            } catch (IOException eof) {
                break;
            }
            if (len < 0 || len > 16 * 1024 * 1024) {
                postError(callback, new IOException("Connect 帧长度异常: " + len), partial.toString());
                return;
            }
            byte[] payload = new byte[len];
            dis.readFully(payload);
            String text = new String(payload, StandardCharsets.UTF_8);

            // 0x02 = end-stream，payload 是 trailer
            if ((flags & 0x02) != 0) {
                if (text.contains("\"error\"")) {
                    postError(callback, new IOException("上游错误: " + truncate(text, 300)),
                            partial.toString());
                    return;
                }
                break;
            }

            String delta = Providers.extractDelta(provider, text);
            if (delta != null && !delta.isEmpty()) {
                partial.append(delta);
                postDelta(callback, delta);
            }
        }
        postComplete(callback);
    }

    /** 用户主动停止 */
    public void cancel() {
        cancelled = true;
        Call call = currentCall;
        if (call != null) {
            try {
                call.cancel();
            } catch (Throwable ignored) {
                // cancel 失败不影响状态机
            }
        }
    }

    /** 换会话时清空上下文 */
    public void resetConversation() {
        conversationId = "";
    }

    // ---------------- 智谱匿名 token ----------------

    /**
     * 取智谱匿名 guest token（同步，需在工作线程调用）。
     *
     * @return access_token；失败返回空串
     */
    public String fetchZhipuGuestToken(String baseUrl, String deviceId) {
        try {
            PreparedRequest req = Providers.prepareZhipuGuest(baseUrl, deviceId);
            Request.Builder rb = new Request.Builder().url(req.url);
            for (java.util.Map.Entry<String, String> e : req.headers.entrySet()) {
                rb.header(e.getKey(), e.getValue());
            }
            rb.post(RequestBody.create(req.body, JSON));
            Response resp = client.newCall(rb.build()).execute();
            try {
                if (!resp.isSuccessful()) {
                    return "";
                }
                String bodyText = readSafely(resp.body());
                return Providers.parseGuestToken(bodyText);
            } finally {
                closeQuietly(resp);
            }
        } catch (Throwable t) {
            return "";
        }
    }

    // ---------------- 工具 ----------------

    private static String readSafely(@Nullable ResponseBody body) {
        if (body == null) {
            return "";
        }
        try {
            return body.string();
        } catch (Throwable t) {
            return "";
        }
    }

    private static void closeQuietly(Response response) {
        try {
            response.close();
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("[\\s]+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    // ---------------- 主线程回调 ----------------

    private void postStart(final ChatCallback cb) {
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.onStart();
            }
        });
    }

    private void postDelta(final ChatCallback cb, final String delta) {
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.onDelta(delta);
            }
        });
    }

    /** 全量覆盖（智谱 finish 帧） */
    private void postReplace(final ChatCallback cb, final String full) {
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.onReplace(full);
            }
        });
    }

    private void postComplete(final ChatCallback cb) {
        final String full = partial.toString();
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.onComplete(full);
            }
        });
    }

    private void postError(final ChatCallback cb, final Throwable t, final String part) {
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.onError(t, part);
            }
        });
    }

    private void postCancelled(final ChatCallback cb) {
        final String full = partial.toString();
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.onCancelled(full);
            }
        });
    }
}
