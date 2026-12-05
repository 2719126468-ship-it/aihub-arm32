package com.oldphone.aihub.chat.ui;

import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.oldphone.aihub.chat.R;
import com.oldphone.aihub.chat.data.Conversation;
import com.oldphone.aihub.chat.net.Providers;

import java.util.ArrayList;
import java.util.List;

/**
 * 会话列表适配器。
 */
public class ConversationAdapter extends RecyclerView.Adapter<ConversationAdapter.VH> {

    public interface Listener {
        void onClick(@NonNull Conversation conversation);

        void onLongClick(@NonNull Conversation conversation);
    }

    private final List<Conversation> items = new ArrayList<>();
    private final Listener listener;

    public ConversationAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submit(List<Conversation> list) {
        items.clear();
        if (list != null) {
            items.addAll(list);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_conversation, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        final Conversation c = items.get(position);
        holder.title.setText(c.title);

        String snippet = c.lastSnippet();
        holder.snippet.setText(snippet == null ? "（空会话）" : snippet);

        String providerLabel = Providers.byId(c.providerId).label;
        String time = DateUtils.getRelativeTimeSpanString(c.updatedAt,
                System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString();
        holder.meta.setText(providerLabel + " · " + time);

        holder.itemView.setOnClickListener(v -> listener.onClick(c));
        holder.itemView.setOnLongClickListener(v -> {
            listener.onLongClick(c);
            return true;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView snippet;
        final TextView meta;

        VH(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.conv_title);
            snippet = itemView.findViewById(R.id.conv_snippet);
            meta = itemView.findViewById(R.id.conv_meta);
        }
    }
}
