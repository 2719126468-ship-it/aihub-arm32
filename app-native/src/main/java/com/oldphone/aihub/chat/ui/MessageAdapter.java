package com.oldphone.aihub.chat.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.oldphone.aihub.chat.R;
import com.oldphone.aihub.chat.data.Message;

import java.util.ArrayList;
import java.util.List;

/**
 * 消息列表适配器：用户消息右对齐、助手消息左对齐。
 * 只用两种 item 类型，不引入第三方 markdown 渲染库（保持零 native 依赖）。
 */
public class MessageAdapter extends RecyclerView.Adapter<MessageAdapter.VH> {

    private static final int TYPE_USER = 0;
    private static final int TYPE_ASSISTANT = 1;

    private final List<Message> items = new ArrayList<>();

    public void submit(List<Message> messages) {
        items.clear();
        if (messages != null) {
            items.addAll(messages);
        }
        notifyDataSetChanged();
    }

    public void append(Message message) {
        items.add(message);
        notifyItemInserted(items.size() - 1);
    }

    /** 原地更新最后一条（流式增量时逐帧刷新，避免整表重绘） */
    public void updateLast(String content) {
        if (items.isEmpty()) {
            return;
        }
        int idx = items.size() - 1;
        Message last = items.get(idx);
        items.set(idx, last.withContent(content));
        notifyItemChanged(idx);
    }

    public Message lastItem() {
        return items.isEmpty() ? null : items.get(items.size() - 1);
    }

    public int size() {
        return items.size();
    }

    @Override
    public int getItemViewType(int position) {
        return items.get(position).isUser() ? TYPE_USER : TYPE_ASSISTANT;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        int layout = viewType == TYPE_USER
                ? R.layout.item_message_user : R.layout.item_message_assistant;
        View v = LayoutInflater.from(parent.getContext()).inflate(layout, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        Message m = items.get(position);
        String text = m.content;
        if (m.streaming && text.isEmpty()) {
            text = "…";
        }
        holder.text.setText(text);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView text;

        VH(@NonNull View itemView) {
            super(itemView);
            text = itemView.findViewById(R.id.message_text);
        }
    }
}
