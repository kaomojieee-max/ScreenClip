package com.screenclip.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

/**
 * スクショ直後の startActivity はシステムに捨てられることがある。
 * いったん自分の画面を前に出してから、ブラウザへ明示的に渡す。
 */
public class OpenLinkActivity extends Activity {
    static final String EXTRA_URL = "url";
    static final String EXTRA_ATTEMPT = "attempt";
    private boolean launched;

    static void start(Context context, String url, int attempt) {
        Intent i = new Intent(context, OpenLinkActivity.class);
        i.putExtra(EXTRA_URL, url);
        i.putExtra(EXTRA_ATTEMPT, attempt);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_NO_ANIMATION
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        context.startActivity(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!launched) {
            launched = true;
            // onCreate で finish すると、続けて開くブラウザが一緒に捨てられる。
            BrowserLaunch.open(this, getIntent().getStringExtra(EXTRA_URL),
                    getIntent().getIntExtra(EXTRA_ATTEMPT, 0));
        }
        getWindow().getDecorView().post(() -> {
            if (!isFinishing()) {
                finish();
                overridePendingTransition(0, 0);
            }
        });
    }
}
