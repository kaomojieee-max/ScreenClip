package com.screenclip.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 常駐サービス本体。
 * ・画面の上に丸いボタンを出す（どのアプリを開いていても表示される）
 * ・タップで画面を撮り、ギャラリーには保存せずクリップボードへコピー
 * ・チャットURLが設定されていれば、そのチャットを開いて貼り付け・送信（ChatSender）
 */
public class ClipService extends AccessibilityService
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    private static final String TAG = "ScreenClip";
    private static final int KEEP_FILES = 10;      // キャッシュに残す枚数（古いものから自動削除）
    private static final long HIDE_DELAY_MS = 150; // ボタンが写り込まないよう消してから撮るまでの待ち

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private SharedPreferences prefs;
    private WindowManager wm;
    private ImageView button;
    private WindowManager.LayoutParams lp;
    private ChatSender sender;
    private boolean busy;
    private String lastForegroundPkg;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        prefs = Prefs.get(this);
        prefs.registerOnSharedPreferenceChangeListener(this);
        wm = getSystemService(WindowManager.class);
        sender = new ChatSender(this, main);
        applyRunningState();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        String p = pkg.toString();
        if (!p.equals(getPackageName()) && !p.equals("com.android.systemui")) {
            lastForegroundPkg = p;
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        io.shutdown();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        clampButtonOnScreen();
    }

    private void cleanup() {
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(this);
        if (sender != null) sender.cancel();
        removeButton();
        busy = false;
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
        if (key == null || Prefs.KEY_RUNNING.equals(key)) applyRunningState();
    }

    private void applyRunningState() {
        if (prefs == null) return;
        if (prefs.getBoolean(Prefs.KEY_RUNNING, false)) {
            showButton();
        } else {
            if (sender != null) sender.cancel();
            removeButton();
            busy = false;
        }
    }

    // ---------------------------------------------------------------- floating button

    private void showButton() {
        if (button != null || wm == null) return;
        int size = dp(56);
        DisplayMetrics dm = getResources().getDisplayMetrics();

        ImageView v = new ImageView(this);
        v.setImageResource(R.drawable.ic_shot);
        v.setBackgroundResource(R.drawable.bg_float);
        int pad = dp(14);
        v.setPadding(pad, pad, pad, pad);
        v.setContentDescription(getString(R.string.btn_desc));
        v.setAlpha(0.85f);

        lp = new WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = prefs.getInt(Prefs.KEY_BTN_X, dm.widthPixels - size - dp(8));
        lp.y = prefs.getInt(Prefs.KEY_BTN_Y, dm.heightPixels / 3);

        v.setOnTouchListener(new DragTouch());
        try {
            wm.addView(v, lp);
            button = v;
            clampButtonOnScreen();
        } catch (RuntimeException e) {
            Log.e(TAG, "addView failed", e);
        }
    }

    private void removeButton() {
        if (button == null) return;
        try {
            wm.removeView(button);
        } catch (RuntimeException ignored) {
        }
        button = null;
    }

    /** 撮影・送信中はボタンを消し、タッチも素通りさせる。 */
    private void setButtonShown(boolean shown) {
        if (button == null) return;
        button.setVisibility(shown ? View.VISIBLE : View.INVISIBLE);
        if (shown) {
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        } else {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        try {
            wm.updateViewLayout(button, lp);
        } catch (RuntimeException ignored) {
        }
    }

    private void clampButtonOnScreen() {
        if (button == null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        lp.x = Math.max(0, Math.min(lp.x, dm.widthPixels - lp.width));
        lp.y = Math.max(0, Math.min(lp.y, dm.heightPixels - lp.height));
        try {
            wm.updateViewLayout(button, lp);
        } catch (RuntimeException ignored) {
        }
    }

    /** タップ＝撮影、ドラッグ＝移動、長押し＝終了。 */
    private final class DragTouch implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(ClipService.this).getScaledTouchSlop();
        private float downX, downY;
        private int startX, startY;
        private boolean dragging, longFired;

        private final Runnable longPress = () -> {
            longFired = true;
            if (button != null) button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            toast(getString(R.string.toast_stopped));
            prefs.edit().putBoolean(Prefs.KEY_RUNNING, false).apply();
        };

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    dragging = false;
                    longFired = false;
                    main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout() + 400L);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) {
                        dragging = true;
                        main.removeCallbacks(longPress);
                    }
                    if (dragging && button != null) {
                        lp.x = startX + (int) dx;
                        lp.y = startY + (int) dy;
                        try {
                            wm.updateViewLayout(button, lp);
                        } catch (RuntimeException ignored) {
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    main.removeCallbacks(longPress);
                    if (longFired) return true;
                    if (dragging) {
                        clampButtonOnScreen();
                        prefs.edit().putInt(Prefs.KEY_BTN_X, lp.x).putInt(Prefs.KEY_BTN_Y, lp.y).apply();
                    } else {
                        v.performClick();
                        onButtonTapped();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(longPress);
                    return true;
                default:
                    return false;
            }
        }
    }

    // ---------------------------------------------------------------- capture

    private void onButtonTapped() {
        if (busy) {
            toast(getString(R.string.toast_busy));
            return;
        }
        busy = true;
        final String prevPkg = currentForegroundPackage();
        if (button != null) button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        setButtonShown(false);
        main.postDelayed(() -> capture(prevPkg), HIDE_DELAY_MS);
    }

    private String currentForegroundPackage() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && root.getPackageName() != null) {
            String p = root.getPackageName().toString();
            if (!p.equals(getPackageName())) return p;
        }
        return lastForegroundPkg;
    }

    private void capture(final String prevPkg) {
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
            @Override
            public void onSuccess(ScreenshotResult result) {
                final HardwareBuffer hb = result.getHardwareBuffer();
                final ColorSpace cs = result.getColorSpace();
                io.execute(() -> {
                    File file = null;
                    try {
                        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs);
                        if (hw == null) throw new IOException("wrapHardwareBuffer returned null");
                        Bitmap bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
                        hw.recycle();
                        if (bmp == null) throw new IOException("copy returned null");
                        file = writePng(bmp);
                        bmp.recycle();
                    } catch (Exception ex) {
                        Log.e(TAG, "save failed", ex);
                    } finally {
                        hb.close();
                    }
                    final File f = file;
                    main.post(() -> afterSaved(f, prevPkg));
                });
            }

            @Override
            public void onFailure(int errorCode) {
                Log.w(TAG, "takeScreenshot failed: " + errorCode);
                if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                    toast(getString(R.string.toast_too_fast));
                } else {
                    toast(getString(R.string.toast_fail, errorCode));
                }
                finishJob();
            }
        });
    }

    private File writePng(Bitmap bmp) throws IOException {
        File dir = ShotProvider.dir(this);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdirs failed");
        String name = "shot_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()) + ".png";
        File f = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("compress failed");
        }
        pruneOld(dir);
        return f;
    }

    private static void pruneOld(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= KEEP_FILES) return;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = KEEP_FILES; i < files.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    private void afterSaved(File f, String prevPkg) {
        if (f == null) {
            toast(getString(R.string.toast_fail, -1));
            finishJob();
            return;
        }
        Uri uri = ShotProvider.uriFor(this, f);
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        ClipData clip = new ClipData(getString(R.string.clip_label),
                new String[]{ShotProvider.MIME}, new ClipData.Item(uri));
        cm.setPrimaryClip(clip);

        String url = prefs.getString(Prefs.KEY_CHAT_URL, "");
        url = url == null ? "" : url.trim();
        if (url.isEmpty()) {
            // Android 13 以降はシステムが「コピーしました」を表示するので出さない
            if (Build.VERSION.SDK_INT < 33) toast(getString(R.string.toast_copied));
            finishJob();
            return;
        }
        sender.send(url, prevPkg,
                prefs.getBoolean(Prefs.KEY_AUTO_SEND, true),
                prefs.getBoolean(Prefs.KEY_RETURN_BACK, true),
                this::finishJob);
    }

    private void finishJob() {
        busy = false;
        setButtonShown(true);
    }

    // ---------------------------------------------------------------- helpers for ChatSender

    void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /** ACTION_CLICK が効かない部品用の予備：その位置を指でタップしたのと同じ操作をする。 */
    boolean tapAt(int x, int y) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60))
                .build();
        return dispatchGesture(g, null, null);
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
