package com.oldphone.aihub.chat.net;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.oldphone.aihub.chat.data.Message;
import com.oldphone.aihub.chat.data.ProviderSettings;

import java.io.BufferedReader;
import java.io.IOException;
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
 *   1) 手写 SSE 解析（{@link SseParser}），不引入 okhttp-sse 之类的额外依赖；
 *   2) 用同步 read 循环 + Call.cancel() 实现"停止"，不做自动重连；
 *   3) 回调统一切到主线程，UI 侧不用再关心线程；
 *   4) 直连 IPv4/IPv6 都可能，OkHttp 默认双栈，旧机 32 位不受影响（纯 Java）。
 */
public final class ChatClient {

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final String ACCEPT_SSE = "text/event-stream";

    private final OkHttpClient client;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Nullable
    private volatile Call currentCall;
    @Nullable
    private volatile ChatCallback currentCallback;
    private final StringBuilder partial = new StringBuilder();
    private volatile boolean cancelled;

    public ChatClient() {
        this(new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                // 流式响应整体可能很长，读超时设大，靠 cancel() 中断
                .readTimeout(180, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build());
    }

    public ChatClient(OkHttpClient client) {
        this.client = client;
    }

    public boolean isRunning() {
        return currentCall != null && !currentCall.isCanceled();
    }

    /**
     * 发起一次流式请求。
     *
     * @param provider  服务商定义
     * @param settings  用户配置（baseUrl / model / key / cookie）
     * @param messages  完整对话历史
     * @param callback  回调（主线程）
     */
    public void send(@NonNull Provider provider, @NonNull ProviderSettings settings,
                     @NonNull List<Message> messages, @NonNull ChatCallback callback) {
        cancel(); // 同一时刻只允许一个请求

        this.currentCallback = callback;
        this.cancelled = false;
        this.partial.setLength(0);

        final String url = settings.resolveBaseUrl(provider) + provider.chatPath;
        final String bodyJson;
        try {
            bodyJson = Providers.buildRequestBody(provider, settings.resolveModel(provider), messages);
        } catch (Exception e) {
            postError(callback, e, "");
            return;
        }

        Request.Builder rb = new Request.Builder()
                .url(url)
                .post(RequestBody.create(bodyJson, JSON))
                .header("Accept", ACCEPT_SSE)
                .header("Cache-Control", "no-cache")
                .header("Content-Type", "application/json; charset=utf-8")
                // 伪装成 Web 端，服务端才会走流式分支
                .header("User-Agent",
                        "Mozilla/5.0 (Linux; Android 8.1.0; armeabi-v7a) AppleWebKit/537.36 "
                                + "(KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36")
                .header("Origin", settings.resolveBaseUrl(provider))
                .header("Referer", settings.resolveBaseUrl(provider) + "/");

        // 智谱：每次请求都要重新算 x-sign 三元组，且 X-Device-Id 必须跨请求稳定
        if ("zhipu".equals(provider.id)) {
            java.util.Map<String, String> zh = new java.util.LinkedHashMap<>();
            ZhipuSign.apply(zh, settings.resolveDeviceId());
            for (java.util.Map.Entry<String, String> e : zh.entrySet()) {
                rb.header(e.getKey(), e.getValue());
            }
        }

        String key = settings.resolveKey(provider);
        String cookie = settings.resolveCookie(provider);
        boolean withBearer = provider.authKind == Provider.AuthKind.BEARER
                || provider.authKind == Provider.AuthKind.BOTH
                || provider.authKind == Provider.AuthKind.OPENAI_COMPAT;
        boolean withCookie = provider.authKind == Provider.AuthKind.COOKIE
                || provider.authKind == Provider.AuthKind.BOTH;

        if (withBearer && key != null && !key.isEmpty()) {
            rb.header("Authorization", key.startsWith("Bearer ") ? key : "Bearer " + key);
        }
        if (withCookie && cookie != null && !cookie.isEmpty()) {
            rb.header("Cookie", cookie);
        }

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
                clearCall();
            }

            @Override
            public void onResponse(@NonNull Call c, @NonNull Response response) {
                try {
                    if (!response.isSuccessful()) {
                        String errBody = "";
                        ResponseBody eb = response.body();
                        if (eb != null) {
                            try {
                                errBody = eb.string();
                            } catch (IOException ignored) {
                                // 读错误体失败不影响主流程
                            }
                        }
                        String msg = "HTTP " + response.code()
                                + (errBody.isEmpty() ? "" : "：" + truncate(errBody, 400));
                        postError(callback, new IOException(msg), partial.toString());
                        return;
                    }
                    readStream(c, response, provider, callback);
                } catch (Throwable t) {
                    if (cancelled || c.isCanceled()) {
                        postCancelled(callback);
                    } else {
                        postError(callback, t, partial.toString());
                    }
                } finally {
                    try {
                        response.close();
                    } catch (Throwable ignored) {
                        // 关闭失败无需处理
                    }
                    clearCall();
                }
            }
        });
    }

    /** 逐行读流并解析 SSE */
    private void readStream(Call call, Response response, Provider provider,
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
            // 由 SseParser 统一处理空行/字段语义，这里只补回换行
            List<SseParser.Event> events = parser.feed(line + "\n");
            for (SseParser.Event ev : events) {
                if (ev.isDone()) {
                    postComplete(callback);
                    return;
                }
                String delta = Providers.extractDelta(provider, ev.data);
                if (delta != null && !delta.isEmpty()) {
                    partial.append(delta);
                    postDelta(callback, delta);
                }
            }
        }

        for (SseParser.Event ev : parser.flush()) {
            if (ev.isDone()) {
                break;
            }
            String delta = Providers.extractDelta(provider, ev.data);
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
                // cancel 本身失败不影响状态机
            }
        }
    }

    private void clearCall() {
        currentCall = null;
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

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }
}
