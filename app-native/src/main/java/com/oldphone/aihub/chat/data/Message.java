package com.oldphone.aihub.chat.data;

import androidx.annotation.NonNull;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 一条对话消息（role + content）。
 * 就两个字段，不需要 getter/setter 噪音。
 */
public final class Message {

    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";
    public static final String ROLE_SYSTEM = "system";

    public final String role;
    public final String content;
    /** 生成中标记：只用于 UI 显示 loading 光标，不持久化 */
    public transient boolean streaming;

    public Message(String role, String content) {
        this.role = role == null ? ROLE_USER : role;
        this.content = content == null ? "" : content;
    }

    public static Message user(String text) {
        return new Message(ROLE_USER, text);
    }

    public static Message assistant(String text) {
        return new Message(ROLE_ASSISTANT, text);
    }

    public boolean isUser() {
        return ROLE_USER.equals(role);
    }

    @NonNull
    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("role", role);
        o.put("content", content);
        return o;
    }

    @NonNull
    public static Message fromJson(@NonNull JSONObject o) {
        return new Message(o.optString("role", ROLE_USER), o.optString("content", ""));
    }

    @NonNull
    public Message withContent(@NonNull String newContent) {
        return new Message(role, newContent);
    }
}
