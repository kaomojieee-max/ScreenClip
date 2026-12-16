package com.screenclip.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Browser;

/**
 * スクショ直後にサービスから直接 startActivity すると、システムに捨てられることがある。
 * 自分の画面を一度前に出してから、最初の版と同じ暗黙の VIEW を開く。
 */
public class OpenLinkActivity extends Activity {
    static final String EXTRA_URL = "url";
    private static volatile boolean failed;
    private boolean launched;

    static boolean lastFailed() {
        return failed;
    }

    static void start(Context context, String url) {
        failed = false;
        Intent i = new Intent(context, OpenLinkActivity.class);
        i.putExtra(EXTRA_URL, url);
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
            failed = !openOriginal(getIntent().getStringExtra(EXTRA_URL));
        }
        getWindow().getDecorView().post(() -> {
            if (!isFinishing()) {
                finish();
                overridePendingTransition(0, 0);
            }
        });
    }

    /** a5ba162 と同じ Intent。パッケージも Component も create_new_tab も付けない。 */
    private boolean openOriginal(String raw) {
        String url = UrlOpener.viewUrl(raw);
        if (url == null) return false;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        i.putExtra(Browser.EXTRA_APPLICATION_ID, getPackageName());
        try {
            startActivity(i);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }
}
