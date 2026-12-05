package com.oldphone.aihub.chat.ui;

import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.oldphone.aihub.chat.R;
import com.oldphone.aihub.chat.data.ProviderSettings;
import com.oldphone.aihub.chat.net.Provider;
import com.oldphone.aihub.chat.net.Providers;

/**
 * 设置页：选择服务商，填写 baseUrl / model / Token / Cookie。
 * 所有改动即时写入 ProviderSettings（SharedPreferences），不需要"保存"按钮也不会丢。
 */
public class SettingsActivity extends AppCompatActivity {

    private Spinner providerSpinner;
    private EditText baseUrlInput;
    private EditText modelInput;
    private EditText keyInput;
    private EditText cookieInput;

    private ProviderSettings settings;
    private Provider current;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle("设置");
        }

        settings = new ProviderSettings(this);
        providerSpinner = findViewById(R.id.spinner_provider);
        baseUrlInput = findViewById(R.id.input_base_url);
        modelInput = findViewById(R.id.input_model);
        keyInput = findViewById(R.id.input_key);
        cookieInput = findViewById(R.id.input_cookie);
        Button resetButton = findViewById(R.id.btn_reset);

        String[] labels = new String[Providers.ALL.length];
        for (int i = 0; i < Providers.ALL.length; i++) {
            labels[i] = Providers.ALL[i].label;
        }
        ArrayAdapter<String> sa = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, labels);
        sa.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        providerSpinner.setAdapter(sa);

        String activeId = settings.getActiveProviderId();
        for (int i = 0; i < Providers.ALL.length; i++) {
            if (Providers.ALL[i].id.equals(activeId)) {
                providerSpinner.setSelection(i);
                break;
            }
        }

        providerSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                loadProvider(Providers.ALL[position]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // 保持当前选择
            }
        });

        // 失焦即保存，避免用户忘记点保存
        View.OnFocusChangeListener saveOnBlur = (v, hasFocus) -> {
            if (!hasFocus) {
                persistFields();
            }
        };
        baseUrlInput.setOnFocusChangeListener(saveOnBlur);
        modelInput.setOnFocusChangeListener(saveOnBlur);
        keyInput.setOnFocusChangeListener(saveOnBlur);
        cookieInput.setOnFocusChangeListener(saveOnBlur);

        resetButton.setOnClickListener(v -> {
            if (current == null) {
                return;
            }
            settings.resetProvider(current);
            loadProvider(current);
            Toast.makeText(this, "已恢复默认值", Toast.LENGTH_SHORT).show();
        });
    }

    private void loadProvider(@NonNull Provider p) {
        current = p;
        settings.setActiveProviderId(p.id);
        baseUrlInput.setText(settings.resolveBaseUrl(p));
        modelInput.setText(settings.resolveModel(p));
        keyInput.setText(settings.get(p.id, "key", ""));
        cookieInput.setText(settings.get(p.id, "cookie", ""));
    }

    private void persistFields() {
        if (current == null) {
            return;
        }
        settings.put(current.id, "baseUrl", baseUrlInput.getText().toString().trim());
        settings.put(current.id, "model", modelInput.getText().toString().trim());
        settings.put(current.id, "key", keyInput.getText().toString().trim());
        settings.put(current.id, "cookie", cookieInput.getText().toString().trim());
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            persistFields();
            onBackPressed();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onPause() {
        persistFields();
        super.onPause();
    }
}
