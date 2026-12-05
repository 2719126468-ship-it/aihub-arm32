package com.oldphone.aihub.chat.data;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 会话持久化：SharedPreferences + JSON。
 *
 * 存储格式：单个 key "conversations" 保存 JSON 数组。
 * 规模预期是个位数到几十个会话，全量读写的开销可以忽略，换来的是零依赖。
 */
public final class ConversationStore {

    private static final String FILE = "aihub_conversations";
    private static final String KEY_LIST = "conversations";

    private final SharedPreferences sp;

    public ConversationStore(Context context) {
        this.sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 按 updatedAt 倒序返回全部会话 */
    @NonNull
    public List<Conversation> listAll() {
        List<Conversation> out = new ArrayList<>();
        String raw = sp.getString(KEY_LIST, null);
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    out.add(Conversation.fromJson(o));
                }
            }
        } catch (JSONException ignored) {
            // 数据损坏时返回空列表，不崩溃
        }
        Collections.sort(out, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return out;
    }

    @Nullable
    public Conversation findById(String id) {
        for (Conversation c : listAll()) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return null;
    }

    /** 写入或更新（按 id 覆盖） */
    public void save(@NonNull Conversation conversation) {
        conversation.updatedAt = System.currentTimeMillis();
        List<Conversation> all = listAll();
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(conversation.id)) {
                all.set(i, conversation);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            all.add(0, conversation);
        }
        persist(all);
    }

    public void delete(@NonNull String id) {
        List<Conversation> all = listAll();
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i).id.equals(id)) {
                all.remove(i);
            }
        }
        persist(all);
    }

    public void clear() {
        sp.edit().remove(KEY_LIST).apply();
    }

    private void persist(List<Conversation> all) {
        JSONArray arr = new JSONArray();
        for (Conversation c : all) {
            try {
                arr.put(c.toJson());
            } catch (JSONException ignored) {
                // 单条序列化失败不影响其它会话
            }
        }
        sp.edit().putString(KEY_LIST, arr.toString()).apply();
    }
}
