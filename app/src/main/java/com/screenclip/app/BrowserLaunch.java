package com.screenclip.app;

import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/** ログイン済みのブラウザでチャットURLを開く。チャットアプリには渡さない。 */
final class BrowserLaunch {
    private static int attempt;
    private static volatile String lastPackage;
    private static volatile boolean lastOpenFailed;
    private static volatile boolean settled;

    private BrowserLaunch() {
    }

    static int begin() {
        lastPackage = null;
        lastOpenFailed = false;
        settled = false;
        return ++attempt;
    }

    static String launchedPackage() {
        return lastPackage;
    }

    static boolean lastOpenFailed() {
        return lastOpenFailed;
    }

    /** open() が成功でも失敗でも結果を書いたあと true。 */
    static boolean settled() {
        return settled;
    }

    static String[] packagesToGrant(Context context) {
        List<String> pkgs = new ArrayList<>();
        if (lastPackage != null) pkgs.add(lastPackage);
        String role = defaultBrowser(context);
        if (role != null) pkgs.add(role);
        PackageManager pm = context.getPackageManager();
        for (String known : UrlOpener.BROWSER_PREFERENCE) {
            try {
                pm.getPackageInfo(known, 0);
                pkgs.add(known);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        return pkgs.toArray(new String[0]);
    }

    /** @return 開けたブラウザのパッケージ。失敗時は null。 */
    static String open(Context context, String url, int attemptId) {
        if (attemptId != attempt) return null;
        UrlOpener.Plan plan = UrlOpener.plan(url);
        if (plan == null) {
            lastOpenFailed = true;
            settled = true;
            return null;
        }
        for (UrlOpener.Handler handler : ordered(context)) {
            if (attemptId != attempt) return null;
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(plan.url));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.setComponent(new ComponentName(handler.packageName, handler.className));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // 以前の共有タブを使い回さない。application_id は付けない。
            intent.putExtra("create_new_tab", true);
            try {
                context.startActivity(intent);
                lastPackage = handler.packageName;
                lastOpenFailed = false;
                settled = true;
                return handler.packageName;
            } catch (RuntimeException ignored) {
            }
        }
        lastOpenFailed = true;
        settled = true;
        return null;
    }

    private static List<UrlOpener.Handler> ordered(Context context) {
        PackageManager pm = context.getPackageManager();
        List<UrlOpener.Handler> handlers = new ArrayList<>();
        collect(pm, handlers, null);
        String role = defaultBrowser(context);
        if (role != null) collect(pm, handlers, role);
        return UrlOpener.orderedBrowsers(role, handlers);
    }

    private static void collect(PackageManager pm, List<UrlOpener.Handler> out, String pkg) {
        Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/"));
        probe.addCategory(Intent.CATEGORY_BROWSABLE);
        if (pkg != null) probe.setPackage(pkg);
        List<ResolveInfo> infos;
        try {
            infos = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL);
        } catch (RuntimeException e) {
            return;
        }
        if (infos == null) return;
        for (ResolveInfo info : infos) {
            if (info == null || info.activityInfo == null) continue;
            out.add(new UrlOpener.Handler(info.activityInfo.packageName, info.activityInfo.name));
        }
    }

    private static String defaultBrowser(Context context) {
        RoleManager roles = context.getSystemService(RoleManager.class);
        if (roles == null) return null;
        List<String> holders = roles.getRoleHolders(RoleManager.ROLE_BROWSER);
        if (holders == null || holders.isEmpty()) return null;
        return holders.get(0);
    }
}
