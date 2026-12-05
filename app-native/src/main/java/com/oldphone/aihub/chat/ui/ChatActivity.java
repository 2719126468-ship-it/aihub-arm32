package com.oldphone.aihub.chat.ui;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.oldphone.aihub.chat.R;
import com.oldphone.aihub.chat.data.Conversation;
import com.oldphone.aihub.chat.data.ConversationStore;
import com.oldphone.aihub.chat.data.Message;
import com.oldphone.aihub.chat.data.ProviderSettings;
import com.oldphone.aihub.chat.net.ChatCallback;
import com.oldphone.aihub.chat.net.ChatClient;
import com.oldphone.aihub.chat.net.Provider;
import com.oldphone.aihub.chat.net.Providers;

import java.util.List;

/**
 * 对话界面：发送 / 流式接收 / 停止 / 清空。
 *
 * 状态机：
 *   IDLE --send--> STREAMING --onComplete/onError/onCancelled--> IDLE
 * STREAMING 期间发送按钮变为"停止"，避免并发请求。
 */
public class ChatActivity extends AppCompatActivity {

    public static final String EXTRA_CONVERSATION_ID = "conversation_id";

    private RecyclerView list;
    private MessageAdapter adapter;
    private EditText input;
    private ImageButton sendButton;
    private TextView statusText;

    private ConversationStore store;
    private ProviderSettings providerSettings;
    private Conversation conversation;
    private ChatClient client;

    private boolean streaming;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_chat);

        store = new ConversationStore(this);
        providerSettings = new ProviderSettings(this);
        client = new ChatClient();

        String id = getIntent().getStringExtra(EXTRA_CONVERSATION_ID);
        conversation = id == null ? null : store.findById(id);
        if (conversation == null) {
            conversation = new Conversation(providerSettings.getActiveProviderId(),
                    providerSettings.resolveModel(providerSettings.getActiveProvider()));
            store.save(conversation);
        }

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(conversation.title);
        }

        list = findViewById(R.id.message_list);
        LinearLayoutManager lm = new LinearLayoutManager(this);
        lm.setStackFromEnd(true);
        list.setLayoutManager(lm);
        adapter = new MessageAdapter();
        list.setAdapter(adapter);
        adapter.submit(conversation.messages);

        input = findViewById(R.id.input);
        sendButton = findViewById(R.id.btn_send);
        statusText = findViewById(R.id.status);

        sendButton.setOnClickListener(v -> {
            if (streaming) {
                stopStreaming();
            } else {
                sendMessage();
            }
        });

        updateProviderStatus();
    }

    private Provider currentProvider() {
        return Providers.byId(conversation.providerId);
    }

    private void updateProviderStatus() {
        Provider p = currentProvider();
        String model = providerSettings.resolveModel(p);
        statusText.setText(p.label + " · " + model);
    }

    // ---------------- 发送 ----------------

    private void sendMessage() {
        String text = input.getText().toString().trim();
        if (TextUtils.isEmpty(text)) {
            return;
        }
        input.setText("");

        Message userMsg = Message.user(text);
        conversation.messages.add(userMsg);
        adapter.append(userMsg);
        scrollToBottom();

        conversation.autoTitleFromFirstUserMessage();
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(conversation.title);
        }

        final Message assistantMsg = new Message(Message.ROLE_ASSISTANT, "");
        assistantMsg.streaming = true;
        conversation.messages.add(assistantMsg);
        adapter.append(assistantMsg);
        scrollToBottom();

        Provider provider = currentProvider();
        String cookie = providerSettings.resolveCookie(provider);
        String key = providerSettings.resolveKey(provider);
        if ((provider.authKind == Provider.AuthKind.COOKIE && cookie.isEmpty())
                || (provider.authKind == Provider.AuthKind.BEARER && key.isEmpty())) {
            finishAssistantWithError("未配置认证信息，请到设置页填写 "
                    + (provider.authKind == Provider.AuthKind.COOKIE ? "Cookie" : "Token"));
            return;
        }

        setStreaming(true);
        client.send(provider, providerSettings, conversation.messages, new ChatCallback() {

            @Override
            public void onStart() {
                statusText.setText("思考中…");
            }

            @Override
            public void onDelta(String delta) {
                Message last = adapter.lastItem();
                String merged = (last == null ? "" : last.content) + delta;
                adapter.updateLast(merged);
                statusText.setText("接收中…");
                scrollToBottom();
            }

            @Override
            public void onComplete(String fullText) {
                // 把最终文本写回模型末尾
                Message last = adapter.lastItem();
                if (last != null) {
                    conversation.messages.set(conversation.messages.size() - 1,
                            last.withContent(fullText));
                    adapter.updateLast(fullText);
                }
                setStreaming(false);
                persist();
                scrollToBottom();
            }

            @Override
            public void onError(Throwable error, String partialText) {
                finishAssistantWithError("请求失败：" + (error == null
                        ? "未知错误" : error.getMessage()));
            }

            @Override
            public void onCancelled(String partialText) {
                Message last = adapter.lastItem();
                if (last != null) {
                    conversation.messages.set(conversation.messages.size() - 1,
                            last.withContent(partialText));
                    adapter.updateLast(partialText);
                }
                setStreaming(false);
                persist();
                statusText.setText("已停止");
            }
        });
    }

    private void finishAssistantWithError(String message) {
        Message last = adapter.lastItem();
        if (last == null || last.isUser()) {
            Message errMsg = new Message(Message.ROLE_ASSISTANT, message);
            conversation.messages.add(errMsg);
            adapter.append(errMsg);
        } else {
            String merged = last.content.isEmpty() ? message : last.content + "\n\n" + message;
            conversation.messages.set(conversation.messages.size() - 1, last.withContent(merged));
            adapter.updateLast(merged);
        }
        setStreaming(false);
        persist();
        statusText.setText("出错");
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        scrollToBottom();
    }

    private void stopStreaming() {
        client.cancel();
    }

    private void setStreaming(boolean value) {
        streaming = value;
        sendButton.setImageResource(value
                ? android.R.drawable.ic_delete : android.R.drawable.ic_menu_send);
        if (!value) {
            updateProviderStatus();
        }
    }

    private void persist() {
        conversation.updatedAt = System.currentTimeMillis();
        store.save(conversation);
    }

    private void scrollToBottom() {
        if (adapter.getItemCount() == 0) {
            return;
        }
        list.post(() -> list.smoothScrollToPosition(adapter.getItemCount() - 1));
    }

    // ---------------- 菜单 ----------------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.chat, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            onBackPressed();
            return true;
        } else if (id == R.id.action_clear) {
            confirmClear();
            return true;
        } else if (id == R.id.action_switch_provider) {
            showProviderPicker();
            return true;
        } else if (id == R.id.action_settings) {
            startActivity(new android.content.Intent(this, SettingsActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空对话")
                .setMessage("将清除本会话的全部消息")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    if (streaming) {
                        client.cancel();
                    }
                    conversation.messages.clear();
                    adapter.submit(conversation.messages);
                    persist();
                    statusText.setText("已清空");
                })
                .show();
    }

    private void showProviderPicker() {
        final Provider[] all = Providers.ALL;
        String[] labels = new String[all.length];
        for (int i = 0; i < all.length; i++) {
            labels[i] = all[i].label;
        }
        new AlertDialog.Builder(this)
                .setTitle("切换服务商")
                .setItems(labels, (d, which) -> {
                    Provider p = all[which];
                    conversation.providerId = p.id;
                    conversation.model = providerSettings.resolveModel(p);
                    providerSettings.setActiveProviderId(p.id);
                    persist();
                    updateProviderStatus();
                    Toast.makeText(this, "已切换到 " + p.label, Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateProviderStatus();
    }

    @Override
    protected void onPause() {
        super.onPause();
        persist();
    }

    @Override
    protected void onDestroy() {
        client.cancel();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        View focus = getCurrentFocus();
        if (focus != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
        }
        super.onBackPressed();
    }
}
