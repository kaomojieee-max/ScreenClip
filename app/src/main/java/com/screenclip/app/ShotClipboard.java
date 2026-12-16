package com.screenclip.app;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;

/** スクショの URI を、アプリを切り替えたあともブラウザが読めるように渡す。 */
final class ShotClipboard {
    private ShotClipboard() {
    }

    static void publish(Context context, Uri uri) {
        if (context == null || uri == null) return;
        for (String pkg : BrowserLaunch.packagesToGrant(context)) {
            grant(context, uri, pkg);
        }
        ClipboardManager cm = context.getSystemService(ClipboardManager.class);
        if (cm == null) return;
        ClipData clip = ClipData.newUri(context.getContentResolver(),
                context.getString(R.string.clip_label), uri);
        if (Build.VERSION.SDK_INT >= 33) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false);
            clip.getDescription().setExtras(extras);
        }
        cm.setPrimaryClip(clip);
    }

    static void grant(Context context, Uri uri, String pkg) {
        if (context == null || uri == null || pkg == null || pkg.isEmpty()) return;
        try {
            context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (RuntimeException ignored) {
        }
    }
}
