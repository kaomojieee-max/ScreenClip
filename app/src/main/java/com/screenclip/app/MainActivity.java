package com.screenclip.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** 開始・終了と、送信先チャットURLの設定だけを行う画面。 */
public class MainActivity extends Activity {
    private SharedPreferences prefs;
    private TextView status;
    private EditText urlInput;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = Prefs.get(this);

        status = findViewById(R.id.status);
        urlInput = findViewById(R.id.chat_url);
        Switch autoSend = findViewById(R.id.auto_send);
        Switch returnBack = findViewById(R.id.return_back);

        urlInput.setText(prefs.getString(Prefs.KEY_CHAT_URL, ""));
        autoSend.setChecked(prefs.getBoolean(Prefs.KEY_AUTO_SEND, true));
        returnBack.setChecked(prefs.getBoolean(Prefs.KEY_RETURN_BACK, true));

        findViewById(R.id.btn_start).setOnClickListener(v -> start());
        findViewById(R.id.btn_stop).setOnClickListener(v -> stop());
        findViewById(R.id.btn_app_info).setOnClickListener(v -> openAppInfo());
        findViewById(R.id.btn_paste_url).setOnClickListener(v -> pasteUrl());
        findViewById(R.id.btn_clear_url).setOnClickListener(v -> urlInput.setText(""));

        urlInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                prefs.edit().putString(Prefs.KEY_CHAT_URL, s.toString().trim()).apply();
                updateStatus();
            }
        });
        autoSend.setOnCheckedChangeListener((b, checked) ->
                prefs.edit().putBoolean(Prefs.KEY_AUTO_SEND, checked).apply());
        returnBack.setOnCheckedChangeListener((b, checked) ->
                prefs.edit().putBoolean(Prefs.KEY_RETURN_BACK, checked).apply());
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
    }

    private void start() {
        prefs.edit().putBoolean(Prefs.KEY_RUNNING, true).apply();
        if (!isServiceEnabled()) {
            Toast.makeText(this, R.string.toast_enable_a11y, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        Toast.makeText(this, R.string.toast_started, Toast.LENGTH_SHORT).show();
        updateStatus();
        moveTaskToBack(true); // すぐ元の画面に戻って使えるように
    }

    private void stop() {
        prefs.edit().putBoolean(Prefs.KEY_RUNNING, false).apply();
        Toast.makeText(this, R.string.toast_stopped, Toast.LENGTH_SHORT).show();
        updateStatus();
    }

    private void openAppInfo() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        startActivity(i);
    }

    private void pasteUrl() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            Toast.makeText(this, R.string.toast_clip_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        urlInput.setText(text == null ? "" : text.toString().trim());
    }

    private boolean isServiceEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        ComponentName me = new ComponentName(this, ClipService.class);
        for (String s : enabled.split(":")) {
            if (me.equals(ComponentName.unflattenFromString(s))) return true;
        }
        return false;
    }

    private void updateStatus() {
        String url = prefs.getString(Prefs.KEY_CHAT_URL, "");
        url = url == null ? "" : url.trim();
        String text;
        if (!isServiceEnabled()) {
            text = getString(R.string.status_off);
        } else if (prefs.getBoolean(Prefs.KEY_RUNNING, false)) {
            text = getString(url.isEmpty() ? R.string.status_running : R.string.status_running_send);
        } else {
            text = getString(R.string.status_stopped);
        }
        if (!url.isEmpty() && !(url.startsWith("https://") || url.startsWith("http://"))) {
            text += getString(R.string.status_bad_url);
        }
        status.setText(text);
    }
}
