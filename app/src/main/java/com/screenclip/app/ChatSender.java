package com.screenclip.app;

import android.accessibilityservice.AccessibilityService;
import android.content.ActivityNotFoundException;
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

    private final ClipService svc;
    private final Handler h;
    private Job current;

    ChatSender(ClipService svc, Handler h) {
        this.svc = svc;
        this.h = h;
    }

    void send(String url, String prevPkg, boolean autoSend, boolean returnBack, Runnable done) {
        cancel();
        current = new Job(url, prevPkg, autoSend, returnBack, done);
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
        final String prevPkg;
        final boolean autoSend;
        final boolean returnBack;
        final Runnable done;

        boolean cancelled;
        long openedAt;
        long deadline;
        long pastedAt;
        int pasteAttempts;
        String chatPkg;

        Job(String url, String prevPkg, boolean autoSend, boolean returnBack, Runnable done) {
            this.url = url;
            this.prevPkg = prevPkg;
            this.autoSend = autoSend;
            this.returnBack = returnBack;
            this.done = done;
        }

        void start() {
            Uri uri = Uri.parse(url);
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equals("https") || scheme.equals("http"))) {
                fail(R.string.toast_url_bad);
                return;
            }
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // ブラウザで開く場合、毎回新しいタブが増えないよう同じタブを使い回す
            i.putExtra(Browser.EXTRA_APPLICATION_ID, svc.getPackageName());
            try {
                svc.startActivity(i);
            } catch (ActivityNotFoundException | SecurityException e) {
                fail(R.string.toast_url_bad);
                return;
            }
            openedAt = now();
            deadline = openedAt + FIND_TIMEOUT_MS;
            h.postDelayed(this::findAndPaste, FIRST_DELAY_MS);
        }

        /** 今アクティブな画面から、チャットの入力欄を探す。 */
        private AccessibilityNodeInfo composer() {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null || root.getPackageName() == null) return null;
            String pkg = root.getPackageName().toString();
            if (pkg.equals(svc.getPackageName()) || pkg.equals("com.android.systemui")) return null;
            if (pkg.equals(prevPkg) && now() - openedAt < SKIP_PREV_APP_MS) return null;
            AccessibilityNodeInfo edit = NodeFinder.findComposer(root);
            if (edit != null) chatPkg = pkg;
            return edit;
        }

        void findAndPaste() {
            if (cancelled) return;
            AccessibilityNodeInfo edit = composer();
            if (edit == null) {
                if (now() > deadline) {
                    fail(R.string.toast_no_input);
                } else {
                    h.postDelayed(this::findAndPaste, POLL_MS);
                }
                return;
            }
            edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            edit.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            h.postDelayed(this::paste, 400);
        }

        void paste() {
            if (cancelled) return;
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
            AccessibilityNodeInfo send = null;
            if (root != null && edit != null) {
                Rect area = new Rect();
                edit.getBoundsInScreen(area);
                send = NodeFinder.findSendButton(root, area, svc.dp(160));
            }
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

        void finish() {
            if (current == this) current = null;
            cancelled = true;
            done.run();
        }
    }

    /** ACTION_SET_TEXT 用の引数を作る（NodeFinder から利用）。 */
    static Bundle setTextArgs(CharSequence text) {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return b;
    }
}
