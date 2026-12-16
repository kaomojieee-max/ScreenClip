package com.screenclip.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 貼られたチャットURLの開き方。
 *
 * 暗黙の ACTION_VIEW は、claude.ai / chatgpt.com のアプリリンクで
 * Claude や ChatGPT のアプリが開く。外部から開いた会話は、そのアプリでは
 * 閲覧専用になる。ログイン済みの編集画面はブラウザ側にある。
 *
 * v1.3 は resolveActivity のパッケージへ setPackage した。Android 11 以降では
 * それがリゾルバだと startActivity が例外を出さずに捨てられ、単押しでも飛ばない。
 * ブラウザの Activity を ComponentName で明示する。Browser.EXTRA_APPLICATION_ID は
 * 付けない。付けると、共有ページのタブを使い回す。
 */
final class UrlOpener {
    static final String[] BROWSER_PREFERENCE = {
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.sec.android.app.sbrowser",
            "org.mozilla.firefox",
            "com.microsoft.emmx",
            "com.brave.browser",
            "com.opera.browser",
            "com.duckduckgo.mobile.android",
            "com.vivaldi.browser",
            "com.android.browser",
    };

    static final class Plan {
        final String url;
        final boolean sharedLink;

        Plan(String url, boolean sharedLink) {
            this.url = url;
            this.sharedLink = sharedLink;
        }
    }

    static final class Handler {
        final String packageName;
        final String className;

        Handler(String packageName, String className) {
            this.packageName = packageName;
            this.className = className;
        }
    }

    private UrlOpener() {
    }

    /** http(s) でないときは null。パスは変えない。フラグメントだけ外す。 */
    static Plan plan(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.length() >= 2 && t.charAt(0) == '<' && t.charAt(t.length() - 1) == '>') {
            t = t.substring(1, t.length() - 1).trim();
        }
        int hash = t.indexOf('#');
        if (hash >= 0) t = t.substring(0, hash);
        String lower = t.toLowerCase(Locale.US);
        if (!(lower.startsWith("https://") || lower.startsWith("http://"))) return null;
        if (t.length() < "http://".length() + 1) return null;
        return new Plan(t, isSharedPath(pathOf(t)));
    }

    static boolean isSharedPath(String path) {
        if (path == null) return false;
        String p = path.toLowerCase(Locale.US);
        return p.contains("/share/") || p.endsWith("/share")
                || p.contains("/public/") || p.contains("/shared/");
    }

    static boolean isChatApp(String pkg) {
        return "com.anthropic.claude".equals(pkg)
                || "com.openai.chatgpt".equals(pkg)
                || "com.openai.chat".equals(pkg);
    }

    /** 画面を持たないリゾルバ。setPackage するとリンクが捨てられる。 */
    static boolean isResolver(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        return pkg.equals("android")
                || pkg.equals("com.android.intentresolver")
                || pkg.equals("com.android.internal.app")
                || pkg.startsWith("com.android.internal.app.")
                || pkg.equals("com.google.android.permissioncontroller");
    }

    /** 優先するブラウザを先頭にした、重複なしの一覧。チャットアプリは含めない。 */
    static List<Handler> orderedBrowsers(String defaultBrowser, List<Handler> handlers) {
        List<Handler> browsers = new ArrayList<>();
        if (handlers != null) {
            for (Handler h : handlers) {
                if (h == null || h.packageName == null || h.className == null || h.className.isEmpty()) {
                    continue;
                }
                if (isChatApp(h.packageName) || isResolver(h.packageName)) continue;
                if (containsPackage(browsers, h.packageName)) continue;
                browsers.add(h);
            }
        }
        List<Handler> ordered = new ArrayList<>();
        Handler best = pick(defaultBrowser, browsers);
        if (best != null) ordered.add(best);
        for (String pref : BROWSER_PREFERENCE) {
            for (Handler h : browsers) {
                if (pref.equals(h.packageName) && !containsPackage(ordered, h.packageName)) {
                    ordered.add(h);
                }
            }
        }
        for (Handler h : browsers) {
            if (!containsPackage(ordered, h.packageName)) ordered.add(h);
        }
        return ordered;
    }

    private static Handler pick(String defaultBrowser, List<Handler> browsers) {
        if (defaultBrowser != null && !isChatApp(defaultBrowser) && !isResolver(defaultBrowser)) {
            for (Handler h : browsers) {
                if (defaultBrowser.equals(h.packageName)) return h;
            }
        }
        for (String pref : BROWSER_PREFERENCE) {
            for (Handler h : browsers) {
                if (pref.equals(h.packageName)) return h;
            }
        }
        return browsers.isEmpty() ? null : browsers.get(0);
    }

    private static boolean containsPackage(List<Handler> handlers, String pkg) {
        for (Handler h : handlers) {
            if (pkg.equals(h.packageName)) return true;
        }
        return false;
    }

    private static String pathOf(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) return "";
        int slash = url.indexOf('/', scheme + 3);
        if (slash < 0) return "";
        int query = url.indexOf('?', slash);
        return query < 0 ? url.substring(slash) : url.substring(slash, query);
    }
}
