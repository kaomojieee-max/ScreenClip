package com.screenclip.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** UrlOpener は Android に依存しないので、素の javac で確認する。 */
public class UrlOpenerTest {
    public static void main(String[] args) {
        ownChatIsNotShared();
        shareLinksAreShared();
        fragmentDoesNotChangePath();
        viewUrlKeepsFragment();
        rejectsNonHttp();
        prefersDefaultBrowserOverChatApp();
        skipsResolverAndChatApp();
        fallsBackToKnownBrowser();
        chatAppHandlesOwnUrlBeforeBrowser();
        shareUrlStillPrefersInstalledApp();
        unknownHostDoesNotPreferChatApp();
        appThatCannotHandleUrlFallsBackToBrowser();
        System.out.println("UrlOpenerTest ok");
    }

    private static void ownChatIsNotShared() {
        check(false, "https://claude.ai/chat/abc");
        check(false, "https://chatgpt.com/c/abc");
        check(false, "https://chat.openai.com/c/abc");
        check(false, "  <https://claude.ai/chat/abc>  ");
    }

    private static void shareLinksAreShared() {
        check(true, "https://claude.ai/share/abc");
        check(true, "https://chatgpt.com/share/abc");
        check(true, "https://chatgpt.com/share/e/abc");
        check(true, "https://claude.ai/public/abc");
        check(true, "https://example.com/shared/abc");
        check(true, "https://claude.ai/share");
    }

    private static void fragmentDoesNotChangePath() {
        UrlOpener.Plan plan = UrlOpener.plan("https://claude.ai/chat/abc#share");
        expect(plan != null && !plan.sharedLink && plan.url.equals("https://claude.ai/chat/abc"), plan);
    }

    private static void viewUrlKeepsFragment() {
        expect("https://claude.ai/chat/abc#keep".equals(UrlOpener.viewUrl("  https://claude.ai/chat/abc#keep  ")),
                UrlOpener.viewUrl("https://claude.ai/chat/abc#keep"));
        expect(UrlOpener.viewUrl("ftp://claude.ai/chat/abc") == null, "ftp");
    }

    private static void rejectsNonHttp() {
        expect(UrlOpener.plan("claude.ai/chat/abc") == null, "relative");
        expect(UrlOpener.plan("") == null, "empty");
        expect(UrlOpener.plan(null) == null, "null");
    }

    private static void prefersDefaultBrowserOverChatApp() {
        List<UrlOpener.Handler> handlers = Arrays.asList(
                new UrlOpener.Handler("com.anthropic.claude", "com.anthropic.claude.Main"),
                new UrlOpener.Handler("com.android.chrome", "com.google.android.apps.chrome.Main"),
                new UrlOpener.Handler("org.mozilla.firefox", "org.mozilla.firefox.App")
        );
        List<UrlOpener.Handler> ordered = UrlOpener.orderedBrowsers("org.mozilla.firefox", handlers);
        expect(ordered.size() == 2, ordered);
        expect(ordered.get(0).packageName.equals("org.mozilla.firefox"), ordered);
        expect(ordered.get(1).packageName.equals("com.android.chrome"), ordered);
    }

    private static void skipsResolverAndChatApp() {
        List<UrlOpener.Handler> handlers = Arrays.asList(
                new UrlOpener.Handler("android", "com.android.internal.app.ResolverActivity"),
                new UrlOpener.Handler("com.android.intentresolver", "com.android.intentresolver.Chooser"),
                new UrlOpener.Handler("com.openai.chatgpt", "com.openai.chatgpt.Main"),
                new UrlOpener.Handler("com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.SBrowserMainActivity")
        );
        List<UrlOpener.Handler> ordered = UrlOpener.orderedBrowsers("android", handlers);
        expect(ordered.size() == 1, ordered);
        expect(ordered.get(0).packageName.equals("com.sec.android.app.sbrowser"), ordered);
    }

    private static void chatAppHandlesOwnUrlBeforeBrowser() {
        List<UrlOpener.Handler> urlHandlers = Arrays.asList(
                new UrlOpener.Handler("com.android.chrome", "com.google.android.apps.chrome.Main"),
                new UrlOpener.Handler("com.anthropic.claude", "com.anthropic.claude.MainActivity")
        );
        List<UrlOpener.Handler> browsers = Collections.singletonList(
                new UrlOpener.Handler("com.android.chrome", "com.google.android.apps.chrome.Main")
        );
        List<UrlOpener.Handler> ordered = UrlOpener.orderedOpeners(
                "https://claude.ai/chat/abc", "com.android.chrome", urlHandlers, browsers);
        expect(ordered.get(0).packageName.equals("com.anthropic.claude"), ordered);
        expect(ordered.get(0).className.equals("com.anthropic.claude.MainActivity"), ordered);
        expect(ordered.get(1).packageName.equals("com.android.chrome"), ordered);

        List<UrlOpener.Handler> gpt = Arrays.asList(
                new UrlOpener.Handler("com.openai.chatgpt", "com.openai.chatgpt.MainActivity"),
                new UrlOpener.Handler("org.mozilla.firefox", "org.mozilla.firefox.App")
        );
        List<UrlOpener.Handler> gptOrdered = UrlOpener.orderedOpeners(
                "https://chatgpt.com/c/abc", null, gpt, gpt);
        expect(gptOrdered.get(0).packageName.equals("com.openai.chatgpt"), gptOrdered);
        List<UrlOpener.Handler> legacy = UrlOpener.orderedOpeners(
                "https://chat.openai.com/c/abc", null,
                Collections.singletonList(new UrlOpener.Handler("com.openai.chat", "com.openai.chat.Main")),
                browsers);
        expect(legacy.get(0).packageName.equals("com.openai.chat"), legacy);
    }

    private static void shareUrlStillPrefersInstalledApp() {
        List<UrlOpener.Handler> handlers = Arrays.asList(
                new UrlOpener.Handler("com.android.intentresolver", "com.android.intentresolver.Chooser"),
                new UrlOpener.Handler("com.openai.chatgpt", "com.openai.chatgpt.MainActivity"),
                new UrlOpener.Handler("com.android.chrome", "com.google.android.apps.chrome.Main")
        );
        List<UrlOpener.Handler> ordered = UrlOpener.orderedOpeners(
                "https://chatgpt.com/share/abc", "android", handlers, handlers);
        expect(ordered.get(0).packageName.equals("com.openai.chatgpt"), ordered);
        expect(!ordered.get(0).packageName.equals("android"), ordered);
        for (UrlOpener.Handler h : ordered) {
            expect(!UrlOpener.isResolver(h.packageName), h.packageName);
        }
    }

    private static void unknownHostDoesNotPreferChatApp() {
        List<UrlOpener.Handler> handlers = Arrays.asList(
                new UrlOpener.Handler("com.anthropic.claude", "com.anthropic.claude.MainActivity"),
                new UrlOpener.Handler("com.android.chrome", "com.google.android.apps.chrome.Main")
        );
        List<UrlOpener.Handler> ordered = UrlOpener.orderedOpeners(
                "https://example.com/page", "com.android.chrome", handlers, handlers);
        expect(ordered.get(0).packageName.equals("com.android.chrome"), ordered);
    }

    private static void appThatCannotHandleUrlFallsBackToBrowser() {
        List<UrlOpener.Handler> browsers = Collections.singletonList(
                new UrlOpener.Handler("com.android.chrome", "com.google.android.apps.chrome.Main")
        );
        List<UrlOpener.Handler> ordered = UrlOpener.orderedOpeners(
                "https://claude.ai/chat/abc", null, Collections.emptyList(), browsers);
        expect(ordered.size() == 1 && ordered.get(0).packageName.equals("com.android.chrome"), ordered);
    }

    private static void fallsBackToKnownBrowser() {
        List<UrlOpener.Handler> handlers = Collections.singletonList(
                new UrlOpener.Handler("com.example.browser", "com.example.browser.Main")
        );
        List<UrlOpener.Handler> ordered = UrlOpener.orderedBrowsers(null, handlers);
        expect(ordered.size() == 1 && ordered.get(0).packageName.equals("com.example.browser"), ordered);
        expect(UrlOpener.orderedBrowsers(null, Collections.emptyList()).isEmpty(), "none");
    }

    private static void check(boolean shared, String url) {
        UrlOpener.Plan plan = UrlOpener.plan(url);
        expect(plan != null && plan.sharedLink == shared, url + " -> " + plan);
    }

    private static void expect(boolean ok, Object detail) {
        if (!ok) throw new AssertionError(String.valueOf(detail));
    }
}
