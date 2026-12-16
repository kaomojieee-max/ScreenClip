package com.screenclip.app;

import android.content.Context;
import android.content.SharedPreferences;

/** アプリの設定値（アプリ画面とサービスで共有）。 */
final class Prefs {
    static final String KEY_RUNNING = "running";
    static final String KEY_CHAT_URL = "chat_url";
    static final String KEY_AUTO_SEND = "auto_send";
    static final String KEY_RETURN_BACK = "return_back";
    static final String KEY_BTN_X = "btn_x";
    static final String KEY_BTN_Y = "btn_y";
    static final String KEY_BTN_COLOR = "btn_color";
    static final String KEY_BTN_SIZE = "btn_size";
    static final String KEY_BTN_ALPHA = "btn_alpha";
    static final String KEY_BTN_SHAPE = "btn_shape";
    static final String KEY_BTN_ICON = "btn_icon";
    static final String KEY_SEND_MODE = "send_mode";
    static final int SEND_COPY = 0;
    static final int SEND_URL = 1;
    static final int SEND_CLAUDE = 2;
    static final int SEND_CHATGPT = 3;
    static final String PKG_CLAUDE = "com.anthropic.claude";
    static final String PKG_CHATGPT = "com.openai.chatgpt";

    private static final String NAME = "screenclip";

    static boolean isAppearanceKey(String key) {
        return KEY_BTN_COLOR.equals(key) || KEY_BTN_SIZE.equals(key) || KEY_BTN_ALPHA.equals(key)
                || KEY_BTN_SHAPE.equals(key) || KEY_BTN_ICON.equals(key);
    }

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    private Prefs() {
    }
}
