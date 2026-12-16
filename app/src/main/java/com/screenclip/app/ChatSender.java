package com.screenclip.app;

import android.accessibilityservice.AccessibilityService;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Browser;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 設定されたチャットURLを開き、入力欄に画像を貼り付けて送信ボタンを押す。
 * 画面の部品を探して操作する仕組みなので、相手アプリの画面が変わると動かなくなることがある。
 * 失敗しても画像はクリップボードに残っているので、手動で貼り付けられる。
 */
final class ChatSender {
    private static final long FIRST_DELAY_MS = 1500;     // URLを開いてから探し始めるまで
    private static final long SKIP_PREV_APP_MS = 4000;   // この間は元のアプリの入力欄を無視
    private static final long FIND_TIMEOUT_MS = 20000;   // 入力欄を探す制限時間
    private static final long POLL_MS = 400;
    private static final long AFTER_PASTE_MS = 1500;     // 貼り付け後、アップロードを待つ最低時間
    private static final long SEND_TIMEOUT_MS = 30000;   // 送信ボタンが押せるようになるまでの制限時間
    private static final long BEFORE_RETURN_MS = 1500;   // 送信後、元のアプリへ戻るまで

    interface Done {
        void onDone(boolean ok);
    }

    private final ClipService svc;
    private final Handler h;
    private Job current;

    ChatSender(ClipService svc, Handler h) {
        this.svc = svc;
        this.h = h;
    }

    /**
     * @param targetPackage Claude / ChatGPT のパッケージ。null なら URL を開く今までの動作。
     * @param image         共有インテントで渡す画像。URL だけのときは null でもよい。
     */
    void send(String url, String targetPackage, String fallbackUrl, Uri image,
              String prevPkg, boolean autoSend, boolean returnBack, Done done) {
        cancel();
        current = new Job(url, targetPackage, fallbackUrl, image, prevPkg, autoSend, returnBack, done);
        current.start();
    }

    void cancel() {
        if (current != null) {
            current.cancelled = true;
            current = null;
        }
    }

    private static long now() {
        return SystemClock.uptimeMillis();
    }

    private final class Job {
        final String url;
        final String targetPackage;
        final String fallbackUrl;
        final Uri image;
        final String prevPkg;
        final boolean autoSend;
        final boolean returnBack;
        final Done done;

        boolean cancelled;
        boolean sent;
        boolean shareMode;
        boolean clipRefreshed;
        long openedAt;
        long deadline;
        long pastedAt;
        int pasteAttempts;
        int openAttempt;
        String chatPkg;
        String browserPkg;

        Job(String url, String targetPackage, String fallbackUrl, Uri image, String prevPkg,
            boolean autoSend, boolean returnBack, Done done) {
            this.url = url;
            this.targetPackage = targetPackage;
            this.fallbackUrl = fallbackUrl;
            this.image = image;
            this.prevPkg = prevPkg;
            this.autoSend = autoSend;
            this.returnBack = returnBack;
            this.done = done;
        }

        void start() {
            if (targetPackage != null) {
                if (!installed(targetPackage)) {
                    svc.toast(svc.getString(R.string.toast_app_missing));
                    if (!openUrl(fallbackUrl != null ? fallbackUrl : url)) {
                        fail(R.string.toast_send_fallback);
                    }
                    return;
                }
                shareMode = image != null && shareTo(targetPackage, image);
                if (!shareMode) {
                    svc.toast(svc.getString(R.string.toast_send_fallback));
                    if (!openUrl(fallbackUrl != null ? fallbackUrl : url)) {
                        fail(R.string.toast_send_fallback);
                        return;
                    }
                }
                openedAt = now();
                deadline = openedAt + FIND_TIMEOUT_MS;
                h.postDelayed(this::findSendOrPaste, 900);
                return;
            }
            if (!openUrl(url)) {
                fail(R.string.toast_url_bad);
                return;
            }
            openedAt = now();
            deadline = openedAt + FIND_TIMEOUT_MS;
            h.postDelayed(this::findAndPaste, FIRST_DELAY_MS);
        }

        private boolean openUrl(String raw) {
            // a5ba162 と同じ。暗黙の VIEW と、同じタブを使い回す application id。
            // パッケージも Component も付けない。検証済みアプリリンクなら Claude / ChatGPT が開く。
            String url = UrlOpener.viewUrl(raw);
            if (url == null) return false;
            UrlOpener.Plan plan = UrlOpener.plan(url);
            if (plan != null && plan.sharedLink) svc.toast(svc.getString(R.string.toast_view_only_link));
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            i.putExtra(Browser.EXTRA_APPLICATION_ID, svc.getPackageName());
            try {
                svc.startActivity(i);
                return true;
            } catch (ActivityNotFoundException | SecurityException e) {
                return false;
            }
        }

        private boolean installed(String pkg) {
            try {
                svc.getPackageManager().getPackageInfo(pkg, 0);
                return true;
            } catch (PackageManager.NameNotFoundException e) {
                return false;
            }
        }

        private boolean shareTo(String pkg, Uri uri) {
            try {
                svc.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (RuntimeException ignored) {
            }
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("image/png");
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.setClipData(ClipData.newUri(svc.getContentResolver(), "shot", uri));
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            share.setPackage(pkg);
            try {
                svc.startActivity(share);
                return true;
            } catch (ActivityNotFoundException | SecurityException e) {
                return false;
            }
        }

        /** 開き先のブラウザに着いたか。撮影していた画面の「閲覧専用」では判断しない。 */
        private boolean arrived() {
            if (browserPkg == null) browserPkg = BrowserLaunch.launchedPackage();
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null || root.getPackageName() == null) return false;
            String pkg = root.getPackageName().toString();
            if (pkg.equals(svc.getPackageName()) || pkg.equals("com.android.systemui")) return false;
            if (UrlOpener.isResolver(pkg)) return false;
            if (browserPkg != null && pkg.equals(browserPkg)) {
                if (prevPkg != null && pkg.equals(prevPkg)) return now() - openedAt > 1200;
                return true;
            }
            if (browserPkg != null) return false;
            if (prevPkg != null && pkg.equals(prevPkg)) return false;
            return now() - openedAt > 800;
        }

        private void refreshClip(boolean force) {
            if (image == null) return;
            if (browserPkg == null) browserPkg = BrowserLaunch.launchedPackage();
            ShotClipboard.grant(svc, image, browserPkg);
            if (force || !clipRefreshed) {
                clipRefreshed = true;
                ShotClipboard.publish(svc, image);
            }
        }

        /**
         * 入力欄があるページは編集できる。履歴に「閲覧専用」と書いてあっても貼る。
         * 撮影元の画面は arrived() で除外済み。
         */
        private boolean viewOnlyDestination() {
            if (browserPkg != null && browserPkg.equals(prevPkg) && now() - openedAt < SKIP_PREV_APP_MS) {
                return false;
            }
            if (composer() != null) return false;
            return pageSaysViewOnly();
        }

        private boolean pageSaysViewOnly() {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null) return false;
            String text = visibleText(root, 0).toLowerCase(java.util.Locale.ROOT);
            return text.contains("閲覧専用") || text.contains("view only")
                    || text.contains("read-only") || text.contains("read only");
        }

        private String visibleText(AccessibilityNodeInfo n, int depth) {
            if (n == null || depth > 8) return "";
            StringBuilder b = new StringBuilder();
            CharSequence t = n.getText();
            if (t != null) b.append(t).append(' ');
            CharSequence d = n.getContentDescription();
            if (d != null) b.append(d).append(' ');
            int count = Math.min(n.getChildCount(), 40);
            for (int i = 0; i < count; i++) {
                b.append(visibleText(n.getChild(i), depth + 1));
            }
            return b.toString();
        }

        void findSendOrPaste() {
            if (cancelled) return;
            if (!arrived()) {
                if (BrowserLaunch.settled() && BrowserLaunch.lastOpenFailed()
                        && BrowserLaunch.launchedPackage() == null) {
                    fail(R.string.toast_url_bad);
                    return;
                }
                if (now() > deadline) fail(R.string.toast_url_bad);
                else h.postDelayed(this::findSendOrPaste, POLL_MS);
                return;
            }
            refreshClip(false);
            if (viewOnlyDestination()) {
                fail(R.string.toast_view_only_page);
                return;
            }
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            AccessibilityNodeInfo send = root == null ? null : sendButton(root, composer());
            if (autoSend && send != null) {
                if (!NodeFinder.click(send)) {
                    Rect r = new Rect();
                    send.getBoundsInScreen(r);
                    svc.tapAt(r.centerX(), r.centerY());
                }
                sent = true;
                svc.toast(svc.getString(R.string.toast_sent));
                if (returnBack) h.postDelayed(this::returnToPrevious, BEFORE_RETURN_MS);
                else finish();
                return;
            }
            if (composer() != null) {
                findAndPaste();
                return;
            }
            if (now() > deadline) {
                fail(R.string.toast_send_fallback);
            } else {
                h.postDelayed(this::findSendOrPaste, POLL_MS);
            }
        }

        /** 今アクティブな画面から、チャットの入力欄を探す。 */
        private AccessibilityNodeInfo composer() {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null || root.getPackageName() == null) return null;
            String pkg = root.getPackageName().toString();
            if (pkg.equals(svc.getPackageName()) || pkg.equals("com.android.systemui")) return null;
            if (targetPackage != null && shareMode && !pkg.equals(targetPackage)
                    && !pkg.equals("com.android.chrome") && !pkg.contains("browser")) {
                // 共有先以外（元のアプリ）は無視する
                if (pkg.equals(prevPkg)) return null;
            }
            if (pkg.equals(prevPkg) && now() - openedAt < SKIP_PREV_APP_MS) return null;
            AccessibilityNodeInfo edit = NodeFinder.findComposer(root);
            if (edit != null) chatPkg = pkg;
            return edit;
        }

        void findAndPaste() {
            if (cancelled) return;
            boolean here = arrived();
            if (here) refreshClip(false);
            boolean openFailed = BrowserLaunch.settled() && BrowserLaunch.lastOpenFailed()
                    && BrowserLaunch.launchedPackage() == null;
            // 最初の版は「閲覧専用」では止めなかった。入力欄があれば貼る。
            SendFlow.Decision decision = SendFlow.afterOpen(here, openFailed,
                    here && composer() != null, false, now() > deadline);
            if (decision == SendFlow.Decision.WAIT) {
                h.postDelayed(this::findAndPaste, POLL_MS);
                return;
            }
            if (decision == SendFlow.Decision.FAIL_OPEN) {
                fail(R.string.toast_url_bad);
                return;
            }
            if (decision == SendFlow.Decision.STOP_VIEW_ONLY) {
                fail(R.string.toast_view_only_page);
                return;
            }
            if (decision == SendFlow.Decision.FAIL_NO_INPUT) {
                fail(R.string.toast_no_input);
                return;
            }
            AccessibilityNodeInfo edit = composer();
            if (edit == null) {
                h.postDelayed(this::findAndPaste, POLL_MS);
                return;
            }
            edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            edit.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            h.postDelayed(this::paste, 400);
        }

        void paste() {
            if (cancelled) return;
            refreshClip(true);
            AccessibilityNodeInfo edit = composer();
            boolean ok = edit != null && edit.performAction(AccessibilityNodeInfo.ACTION_PASTE);
            if (!ok) {
                if (++pasteAttempts < 4 && now() < deadline) {
                    if (edit != null) edit.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    h.postDelayed(this::paste, 600);
                } else {
                    fail(R.string.toast_paste_failed);
                }
                return;
            }
            pastedAt = now();
            if (!autoSend) {
                svc.toast(svc.getString(R.string.toast_pasted));
                sent = true;
                finish();
                return;
            }
            deadline = pastedAt + SEND_TIMEOUT_MS;
            h.postDelayed(this::checkPasteAndSend, 600);
        }

        void checkPasteAndSend() {
            if (cancelled) return;
            AccessibilityNodeInfo edit = composer();
            if (edit != null && NodeFinder.removeUriText(edit)) {
                // 画像ではなく「content://…」という文字として貼られてしまった → 消して中止
                fail(R.string.toast_paste_failed);
                return;
            }
            if (now() - pastedAt < AFTER_PASTE_MS) {
                h.postDelayed(this::checkPasteAndSend, POLL_MS);
                return;
            }
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            AccessibilityNodeInfo send = root == null ? null : sendButton(root, edit);
            if (send == null) {
                if (now() > deadline) {
                    fail(R.string.toast_no_send);
                } else {
                    h.postDelayed(this::checkPasteAndSend, POLL_MS);
                }
                return;
            }
            if (!NodeFinder.click(send)) {
                Rect r = new Rect();
                send.getBoundsInScreen(r);
                svc.tapAt(r.centerX(), r.centerY());
            }
            sent = true;
            svc.toast(svc.getString(R.string.toast_sent));
            if (returnBack) {
                h.postDelayed(this::returnToPrevious, BEFORE_RETURN_MS);
            } else {
                finish();
            }
        }

        void returnToPrevious() {
            if (cancelled) return;
            if (prevPkg != null && !prevPkg.equals(chatPkg)) {
                if (prevPkg.equals(homePackage())) {
                    svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
                } else {
                    Intent li = svc.getPackageManager().getLaunchIntentForPackage(prevPkg);
                    if (li != null) {
                        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                        try {
                            svc.startActivity(li);
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
            }
            finish();
        }

        private String homePackage() {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = svc.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null ? ri.activityInfo.packageName : null;
        }

        void fail(int msgRes) {
            if (cancelled) return;
            svc.toast(svc.getString(msgRes));
            finish();
        }

        private AccessibilityNodeInfo sendButton(AccessibilityNodeInfo root, AccessibilityNodeInfo edit) {
            Rect area = new Rect();
            if (edit != null) {
                edit.getBoundsInScreen(area);
            } else {
                root.getBoundsInScreen(area);
                area.top = area.top + (int) (area.height() * 0.45f);
            }
            return NodeFinder.findSendButton(root, area, svc.dp(220));
        }

        void finish() {
            if (current == this) current = null;
            cancelled = true;
            done.onDone(sent);
        }
    }

    /** ACTION_SET_TEXT 用の引数を作る（NodeFinder から利用）。 */
    static Bundle setTextArgs(CharSequence text) {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return b;
    }
}
