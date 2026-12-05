package com.oldphone.aihub.chat.net;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Providers.prepare() 的产物：已经拼好 URL、头、body 的一次请求。
 * 把"构造"和"发送"分开，方便单元测试直接断言请求形状（不碰网络）。
 */
public final class PreparedRequest {

    public final String url;
    public final Map<String, String> headers = new LinkedHashMap<>();
    public final String body;

    public PreparedRequest(String url, String body) {
        this.url = url;
        this.body = body;
    }

    public PreparedRequest header(String k, String v) {
        if (k != null && v != null) {
            headers.put(k, v);
        }
        return this;
    }

    @Override
    public String toString() {
        return "POST " + url + "\n" + headers + "\n" + body;
    }
}
