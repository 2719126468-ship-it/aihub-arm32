package com.oldphone.aihub.chat.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.oldphone.aihub.chat.R;
import com.oldphone.aihub.chat.data.Conversation;
import com.oldphone.aihub.chat.data.ConversationStore;
import com.oldphone.aihub.chat.data.ProviderSettings;

import java.util.List;

/**
 * 会话列表主页。
 * 新建会话 -> 进入 ChatActivity；长按删除；菜单进设置。
 */
public class MainActivity extends AppCompatActivity implements ConversationAdapter.Listener {

    private RecyclerView list;
    private ConversationAdapter adapter;
    private ConversationStore store;
    private ProviderSettings providerSettings;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_conversations);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(R.string.app_name);
        }

        store = new ConversationStore(this);
        providerSettings = new ProviderSettings(this);

        list = findViewById(R.id.conversation_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new ConversationAdapter(this);
        list.setAdapter(adapter);

        FloatingActionButton fab = findViewById(R.id.fab_new_chat);
        fab.setOnClickListener(v -> startNewConversation());
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        List<Conversation> all = store.listAll();
        adapter.submit(all);
        if (all.isEmpty()) {
            Toast.makeText(this, "还没有会话，点右下角开始", Toast.LENGTH_SHORT).show();
        }
    }

    private void startNewConversation() {
        Conversation c = new Conversation(
                providerSettings.getActiveProviderId(),
                providerSettings.resolveModel(providerSettings.getActiveProvider()));
        store.save(c);
        openChat(c.id);
    }

    private void openChat(String conversationId) {
        Intent intent = new Intent(this, ChatActivity.class);
        intent.putExtra(ChatActivity.EXTRA_CONVERSATION_ID, conversationId);
        startActivity(intent);
    }

    @Override
    public void onClick(@NonNull Conversation conversation) {
        openChat(conversation.id);
    }

    @Override
    public void onLongClick(@NonNull Conversation conversation) {
        new AlertDialog.Builder(this)
                .setTitle("删除会话")
                .setMessage(conversation.title)
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> {
                    store.delete(conversation.id);
                    reload();
                })
                .show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main_conversations, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        } else if (id == R.id.action_clear_all) {
            new AlertDialog.Builder(this)
                    .setTitle("清空全部会话")
                    .setMessage("该操作不可撤销")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清空", (d, w) -> {
                        store.clear();
                        reload();
                    })
                    .show();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
