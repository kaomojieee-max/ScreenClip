package com.screenclip.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** 開始・終了、送信先チャット、ボタンの見た目。 */
public class MainActivity extends Activity {
    private SharedPreferences prefs;
    private TextView status;
    private EditText urlInput;
    private ImageView preview;
    private final View[] swatches = new View[ButtonAppearance.COLORS.length];
    private final Button[] shapeButtons = new Button[ButtonAppearance.SHAPE_COUNT];
    private final Button[] iconButtons = new Button[ButtonAppearance.ICON_COUNT];
    private final Button[] sendButtons = new Button[2];
    private TextView sendHelp;
    private TextView sizeLabel;
    private TextView alphaLabel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = Prefs.get(this);
        int savedMode = prefs.getInt(Prefs.KEY_SEND_MODE, Prefs.SEND_URL);
        if (savedMode != Prefs.SEND_COPY && savedMode != Prefs.SEND_URL) {
            prefs.edit().putInt(Prefs.KEY_SEND_MODE, Prefs.SEND_URL).apply();
        }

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

        preview = findViewById(R.id.preview_button);
        sendHelp = findViewById(R.id.send_mode_help);
        sizeLabel = findViewById(R.id.look_size);
        alphaLabel = findViewById(R.id.look_alpha);
        buildSendRow();
        buildColorRow();
        buildChoiceRow(R.id.shape_row, shapeButtons, ButtonAppearance.SHAPE_LABELS, Prefs.KEY_BTN_SHAPE);
        buildChoiceRow(R.id.icon_row, iconButtons, ButtonAppearance.ICON_LABELS, Prefs.KEY_BTN_ICON);
        setupSeek(R.id.size_seek, ButtonAppearance.SIZE_MIN_DP, ButtonAppearance.SIZE_MAX_DP,
                ButtonAppearance.sizeDp(prefs), Prefs.KEY_BTN_SIZE);
        setupSeek(R.id.alpha_seek, ButtonAppearance.ALPHA_MIN, ButtonAppearance.ALPHA_MAX,
                ButtonAppearance.alphaPercent(prefs), Prefs.KEY_BTN_ALPHA);
        refreshPreview();
        refreshChoices();
        refreshSendMode();
        refreshSeekLabels();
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

    private void buildSendRow() {
        int[] labels = {
                R.string.send_mode_copy,
                R.string.send_mode_url
        };
        LinearLayout row = findViewById(R.id.send_mode_row);
        for (int i = 0; i < labels.length; i++) {
            Button b = chipButton(labels[i]);
            final int index = i;
            b.setOnClickListener(v -> {
                prefs.edit().putInt(Prefs.KEY_SEND_MODE, index).apply();
                refreshSendMode();
            });
            sendButtons[i] = b;
            row.addView(b);
        }
    }

    private void refreshSendMode() {
        int mode = prefs.getInt(Prefs.KEY_SEND_MODE, Prefs.SEND_URL);
        paintChoices(sendButtons, mode);
        int help = mode == Prefs.SEND_COPY ? R.string.send_help_copy : R.string.send_help_url;
        sendHelp.setText(help);
        int urlVis = mode == Prefs.SEND_URL ? View.VISIBLE : View.GONE;
        findViewById(R.id.url_help).setVisibility(urlVis);
        findViewById(R.id.chat_url).setVisibility(urlVis);
        findViewById(R.id.url_actions).setVisibility(urlVis);
    }

    private void buildColorRow() {
        LinearLayout row = findViewById(R.id.color_row);
        int pad = dp(6);
        int size = dp(36);
        for (int i = 0; i < ButtonAppearance.COLORS.length; i++) {
            View dot = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.setMargins(pad, pad, pad, pad);
            dot.setLayoutParams(lp);
            dot.setContentDescription(getString(R.string.color_desc, i + 1));
            final int index = i;
            dot.setOnClickListener(v -> {
                prefs.edit().putInt(Prefs.KEY_BTN_COLOR, index).apply();
                refreshPreview();
                refreshChoices();
            });
            swatches[i] = dot;
            row.addView(dot);
        }
    }

    private void buildChoiceRow(int rowId, Button[] out, int[] labels, String prefKey) {
        LinearLayout row = findViewById(rowId);
        for (int i = 0; i < labels.length; i++) {
            Button b = chipButton(labels[i]);
            final int index = i;
            b.setOnClickListener(v -> {
                prefs.edit().putInt(prefKey, index).apply();
                refreshPreview();
                refreshChoices();
            });
            out[i] = b;
            row.addView(b);
        }
    }

    private void setupSeek(int id, int min, int max, int current, String prefKey) {
        SeekBar bar = findViewById(id);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(current);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                prefs.edit().putInt(prefKey, progress).apply();
                refreshPreview();
                refreshSeekLabels();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
    }

    private void refreshPreview() {
        if (preview == null) return;
        ViewGroup.LayoutParams lp = preview.getLayoutParams();
        lp.width = ButtonAppearance.widthPx(this, prefs);
        lp.height = ButtonAppearance.heightPx(this, prefs);
        preview.setLayoutParams(lp);
        ButtonAppearance.apply(preview, this, prefs, false);
    }

    private void refreshChoices() {
        int color = ButtonAppearance.colorIndex(prefs);
        int size = dp(36);
        for (int i = 0; i < swatches.length; i++) {
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(ButtonAppearance.COLORS[i]);
            d.setStroke(dp(i == color ? 3 : 1), i == color ? 0xFFFFFFFF : 0x66000000);
            swatches[i].setBackground(d);
            ViewGroup.LayoutParams lp = swatches[i].getLayoutParams();
            int s = i == color ? size + dp(6) : size;
            lp.width = s;
            lp.height = s;
            swatches[i].setLayoutParams(lp);
        }
        paintChoices(shapeButtons, ButtonAppearance.shape(prefs));
        paintChoices(iconButtons, ButtonAppearance.icon(prefs));
    }

    private Button chipButton(int label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setSingleLine(true);
        b.setMinHeight(dp(44));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), dp(2), dp(4), dp(2));
        b.setLayoutParams(lp);
        return b;
    }

    private void refreshSeekLabels() {
        sizeLabel.setText(getString(R.string.look_size) + "  " + ButtonAppearance.sizeDp(prefs));
        alphaLabel.setText(getString(R.string.look_alpha) + "  " + ButtonAppearance.alphaPercent(prefs) + "%");
    }

    private void paintChoices(Button[] buttons, int selected) {
        for (int i = 0; i < buttons.length; i++) {
            boolean on = i == selected;
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(22));
            d.setColor(on ? 0xFF1E2A38 : 0xFFE4E7EC);
            buttons[i].setBackground(d);
            buttons[i].setTextColor(on ? 0xFFFFFFFF : 0xFF1A1A1A);
            int h = dp(14);
            int v = dp(8);
            buttons[i].setPadding(h, v, h, v);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
