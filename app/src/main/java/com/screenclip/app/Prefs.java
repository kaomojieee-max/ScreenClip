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

    private static final String NAME = "screenclip";

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    private Prefs() {
    }
}
