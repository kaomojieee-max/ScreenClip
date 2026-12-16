package com.screenclip.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/** チャットURLを、そのリンクを扱えるアプリで開く。無ければブラウザ。 */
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
        for (String chat : new String[]{
                UrlOpener.PKG_CLAUDE, UrlOpener.PKG_CHATGPT, UrlOpener.PKG_CHATGPT_LEGACY}) {
            try {
                pm.getPackageInfo(chat, 0);
                pkgs.add(chat);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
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
        for (UrlOpener.Handler handler : ordered(context, plan.url)) {
            if (attemptId != attempt) return null;
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(plan.url));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.setComponent(new ComponentName(handler.packageName, handler.className));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // ブラウザだけ新しいタブ。application_id は付けない（共有タブを使い回す）。
            if (!UrlOpener.isChatApp(handler.packageName)) {
                intent.putExtra("create_new_tab", true);
            }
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

    private static List<UrlOpener.Handler> ordered(Context context, String url) {
        PackageManager pm = context.getPackageManager();
        List<UrlOpener.Handler> urlHandlers = new ArrayList<>();
        collect(pm, urlHandlers, url, null);
        for (String pkg : UrlOpener.chatPackagesForHost(UrlOpener.hostOf(url))) {
            collect(pm, urlHandlers, url, pkg);
        }
        List<UrlOpener.Handler> browsers = new ArrayList<>();
        collect(pm, browsers, "https://example.com/", null);
        String role = defaultBrowser(context);
        if (role != null) collect(pm, browsers, "https://example.com/", role);
        return UrlOpener.orderedOpeners(url, role, urlHandlers, browsers);
    }

    private static void collect(PackageManager pm, List<UrlOpener.Handler> out, String url, String pkg) {
        query(pm, out, url, pkg, true);
        // アプリのフィルタに BROWSABLE が無い場合でも、そのURLを扱えるなら拾う。
        if (pkg != null) query(pm, out, url, pkg, false);
    }

    private static void query(PackageManager pm, List<UrlOpener.Handler> out, String url, String pkg,
                              boolean browsable) {
        Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        if (browsable) probe.addCategory(Intent.CATEGORY_BROWSABLE);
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

    /**
     * 汎用の https を開く既定アプリ。claude.ai ではなく example.com を聞くので、
     * チャットアプリのアプリリンクではなくブラウザが返る。
     * RoleManager.getRoleHolders は公開 SDK に無い。
     */
    private static String defaultBrowser(Context context) {
        Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/"));
        probe.addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo info;
        try {
            info = context.getPackageManager().resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY);
        } catch (RuntimeException e) {
            return null;
        }
        if (info == null || info.activityInfo == null) return null;
        String pkg = info.activityInfo.packageName;
        if (UrlOpener.isChatApp(pkg) || UrlOpener.isResolver(pkg)) return null;
        return pkg;
    }
}
