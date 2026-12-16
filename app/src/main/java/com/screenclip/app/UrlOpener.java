package com.screenclip.app;

/**
 * 貼られたチャットURLの開き方。
 *
 * v1.2 までは暗黙の ACTION_VIEW で、端末が選んだアプリ（ブラウザか Claude / ChatGPT）が開いていた。
 * そこに Browser.EXTRA_APPLICATION_ID を付けると、ブラウザがこのアプリ専用のタブを使い回し、
 * 共有ページのままになることがあった。
 *
 * v1.3 はブラウザへ setPackage した。Android 11 以降では resolveActivity が返すパッケージへ
 * 固定すると、startActivity が例外を出さずに捨てられ、リンク先へ飛ばなくなる。
 * パッケージは固定せず、v1.2 と同じ暗黙の VIEW に戻す。パスは /share/ へ書き換えない。
 */
final class UrlOpener {
    static final class Plan {
        final String url;
        final boolean sharedLink;

        Plan(String url, boolean sharedLink) {
            this.url = url;
            this.sharedLink = sharedLink;
        }
    }

    private UrlOpener() {
    }

    /** http(s) でないときは null。パスは変えない。 */
    static Plan plan(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.length() >= 2 && t.charAt(0) == '<' && t.charAt(t.length() - 1) == '>') {
            t = t.substring(1, t.length() - 1).trim();
        }
        int hash = t.indexOf('#');
        if (hash >= 0) t = t.substring(0, hash);
        String lower = t.toLowerCase(java.util.Locale.US);
        if (!(lower.startsWith("https://") || lower.startsWith("http://"))) return null;
        if (t.length() < "http://".length() + 1) return null;
        return new Plan(t, isSharedPath(pathOf(t)));
    }

    static boolean isSharedPath(String path) {
        if (path == null) return false;
        String p = path.toLowerCase(java.util.Locale.US);
        return p.contains("/share/") || p.endsWith("/share")
                || p.contains("/public/") || p.contains("/shared/");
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
