package com.screenclip.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 貼られたチャットURLの開き方。
 *
 * 自分の会話は claude.ai/chat/… と chatgpt.com/c/…（または chat.openai.com/c/…）。
 * 共有スナップショットは /share/ や /public/ で、ID も別なので書き換えられない。
 * 閲覧専用になるのはその共有URLと、ブラウザが以前の共有タブを使い回したとき。
 * ChatGPT の /c/ はアプリの既存会話を開くディープリンクとして確認されている。
 *
 * そのホストを扱える Claude / ChatGPT アプリがあれば、その Activity を明示して開く。
 * アプリが無い、またはそのURLを扱えないときだけブラウザに落とす。
 * リゾルバへ setPackage すると startActivity が例外なしで捨てられるので、使わない。
 * Browser.EXTRA_APPLICATION_ID は付けない。共有タブを使い回す。
 */
final class UrlOpener {
    static final String PKG_CLAUDE = "com.anthropic.claude";
    static final String PKG_CHATGPT = "com.openai.chatgpt";
    static final String PKG_CHATGPT_LEGACY = "com.openai.chat";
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

    /**
     * 最初の版と同じ。トリムするだけで、パスもフラグメントも書き換えない。
     * http(s) でなければ null。
     */
    static String viewUrl(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        String lower = t.toLowerCase(Locale.US);
        if (!(lower.startsWith("https://") || lower.startsWith("http://"))) return null;
        if (t.length() < "http://".length() + 1) return null;
        return t;
    }

    /** http(s) でないときは null。共有判定用にフラグメントだけ外す。開き先のURLは viewUrl を使う。 */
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
        return PKG_CLAUDE.equals(pkg) || PKG_CHATGPT.equals(pkg) || PKG_CHATGPT_LEGACY.equals(pkg);
    }

    static String hostOf(String url) {
        if (url == null) return "";
        int scheme = url.indexOf("://");
        if (scheme < 0) return "";
        int start = scheme + 3;
        int end = url.length();
        for (int i = start; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String host = url.substring(start, end);
        int at = host.lastIndexOf('@');
        if (at >= 0) host = host.substring(at + 1);
        int colon = host.indexOf(':');
        if (colon >= 0) host = host.substring(0, colon);
        return host.toLowerCase(Locale.US);
    }

    /** このホストの会話を開けるアプリ。入っていて、このURLの Intent を持つときだけ使う。 */
    static List<String> chatPackagesForHost(String host) {
        List<String> out = new ArrayList<>();
        if (host == null || host.isEmpty()) return out;
        String h = host.toLowerCase(Locale.US);
        if (h.equals("claude.ai") || h.endsWith(".claude.ai")) {
            out.add(PKG_CLAUDE);
        } else if (h.equals("chatgpt.com") || h.endsWith(".chatgpt.com")
                || h.equals("chat.openai.com") || h.equals("chatgpt.openai.com")) {
            out.add(PKG_CHATGPT);
            out.add(PKG_CHATGPT_LEGACY);
        }
        return out;
    }

    /**
     * 開き先。先に、このURLを扱えるチャットアプリ。そのあとブラウザ。
     * リゾルバは入れない。example.com 用のハンドラ一覧だけからはチャットアプリを選ばない。
     */
    static List<Handler> orderedOpeners(String url, String defaultBrowser,
                                         List<Handler> urlHandlers, List<Handler> browserHandlers) {
        List<Handler> ordered = new ArrayList<>();
        for (String pkg : chatPackagesForHost(hostOf(url))) {
            Handler h = usable(urlHandlers, pkg);
            if (h != null) ordered.add(h);
        }
        List<Handler> browsers = new ArrayList<>();
        if (browserHandlers != null) browsers.addAll(browserHandlers);
        if (urlHandlers != null) {
            for (Handler h : urlHandlers) {
                if (h != null && !isChatApp(h.packageName)) browsers.add(h);
            }
        }
        for (Handler h : orderedBrowsers(defaultBrowser, browsers)) {
            if (!containsPackage(ordered, h.packageName)) ordered.add(h);
        }
        return ordered;
    }

    private static Handler usable(List<Handler> handlers, String pkg) {
        if (handlers == null || pkg == null || isResolver(pkg)) return null;
        for (Handler h : handlers) {
            if (h == null || h.className == null || h.className.isEmpty()) continue;
            if (!pkg.equals(h.packageName)) continue;
            return h;
        }
        return null;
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
