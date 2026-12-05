package com.oldphone.aihub.chat.data;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 一个会话：标题、服务商、消息列表、时间戳。
 * 序列化为 JSON 存 SharedPreferences，不引入数据库。
 */
public final class Conversation {

    public final String id;
    public String title;
    public String providerId;
    public String model;
    public long createdAt;
    public long updatedAt;
    public final List<Message> messages = new ArrayList<>();

    public Conversation(String providerId, String model) {
        this.id = UUID.randomUUID().toString();
        this.providerId = providerId;
        this.model = model;
        this.title = "新会话";
        this.createdAt = System.currentTimeMillis();
        this.updatedAt = this.createdAt;
    }

    private Conversation(String id, String title, String providerId, String model,
                         long createdAt, long updatedAt) {
        this.id = id;
        this.title = title;
        this.providerId = providerId;
        this.model = model;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /** 用第一条用户消息自动生成标题（截断 24 字） */
    public void autoTitleFromFirstUserMessage() {
        for (Message m : messages) {
            if (m.isUser() && !m.content.isEmpty()) {
                String t = m.content.replaceAll("\s+", " ").trim();
                if (t.length() > 24) {
                    t = t.substring(0, 24) + "…";
                }
                this.title = t.isEmpty() ? "新会话" : t;
                return;
            }
        }
    }

    /** 最近一次用户输入，用于列表副标题 */
    @Nullable
    public String lastSnippet() {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m.isUser()) {
                String t = m.content.replaceAll("\s+", " ").trim();
                return t.length() > 40 ? t.substring(0, 40) + "…" : t;
            }
        }
        return null;
    }

    @NonNull
    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("title", title);
        o.put("providerId", providerId);
        o.put("model", model);
        o.put("createdAt", createdAt);
        o.put("updatedAt", updatedAt);
        JSONArray arr = new JSONArray();
        for (Message m : messages) {
            arr.put(m.toJson());
        }
        o.put("messages", arr);
        return o;
    }

    @NonNull
    public static Conversation fromJson(@NonNull JSONObject o) {
        Conversation c = new Conversation(
                o.optString("id", UUID.randomUUID().toString()),
                o.optString("title", "新会话"),
                o.optString("providerId", "custom"),
                o.optString("model", ""),
                o.optLong("createdAt", System.currentTimeMillis()),
                o.optLong("updatedAt", System.currentTimeMillis()));
        JSONArray arr = o.optJSONArray("messages");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject mo = arr.optJSONObject(i);
                if (mo != null) {
                    c.messages.add(Message.fromJson(mo));
                }
            }
        }
        return c;
    }
}
