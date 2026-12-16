package com.screenclip.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Insets;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.TextView;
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
 * ・画面の上にボタンを出す（どのアプリを開いていても表示される）
 * ・1回タップで画面を撮り、ギャラリーには保存せずクリップボードへコピー
 * ・3回タップで範囲撮影。ユーザーが自分でスクロールした分を1枚につなぐ
 * ・ドラッグで移動。下の ✕ に置くと終了
 * ・チャットURLが設定されていれば、そのチャットを開いて貼り付け・送信（ChatSender）
 */
public class ClipService extends AccessibilityService
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    private static final String TAG = "ScreenClip";
    private static final int KEEP_FILES = 10;      // キャッシュに残す枚数（古いものから自動削除）
    private static final long HIDE_DELAY_MS = 150; // ボタンが写り込まないよう消してから撮るまでの待ち
    private static final long TAP_WINDOW_MS = 380; // 1回タップと3回タップを区別する待ち
    private static final long MIN_SHOT_GAP_MS = 1100; // 画面キャプチャAPIの間隔制限
    private static final long RANGE_TICK_MS = 1300;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final FrameStitcher stitcher = new FrameStitcher();

    private SharedPreferences prefs;
    private WindowManager wm;
    private ImageView button;
    private WindowManager.LayoutParams lp;
    private TextView dismissView;
    private WindowManager.LayoutParams dismissLp;
    private ChatSender sender;
    private boolean busy;
    private boolean stitching;
    private String lastForegroundPkg;

    private int tapCount;
    private volatile boolean rangeMode;
    private boolean captureBusy;
    private boolean shotScheduled;
    private boolean stopRequested;
    private boolean limitToasted;
    private volatile int rangeGen;
    private String rangePkg;
    private long lastShotUptime;
    private ValueAnimator pulse;

    private final Runnable flushTaps = () -> {
        int n = tapCount;
        tapCount = 0;
        if (n >= 3) startRange();
        else if (n == 1) onButtonTapped();
    };

    private final Runnable rangeTicker = new Runnable() {
        @Override
        public void run() {
            if (!rangeMode) return;
            requestRangeCapture();
            main.postDelayed(this, RANGE_TICK_MS);
        }
    };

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
        if (event == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg == null) return;
            String p = pkg.toString();
            if (!p.equals(getPackageName()) && !p.equals("com.android.systemui")) {
                lastForegroundPkg = p;
            }
        } else if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED && rangeMode) {
            requestRangeCapture();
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
        if (dismissView != null) positionDismissTarget();
    }

    private void cleanup() {
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(this);
        if (sender != null) sender.cancel();
        cancelRange(false);
        removeButton();
        busy = false;
        stitching = false;
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
        if (key == null || Prefs.KEY_RUNNING.equals(key)) applyRunningState();
        if (key == null || Prefs.isAppearanceKey(key)) applyAppearance();
    }

    private void applyRunningState() {
        if (prefs == null) return;
        if (prefs.getBoolean(Prefs.KEY_RUNNING, false)) {
            showButton();
        } else {
            if (sender != null) sender.cancel();
            cancelRange(false);
            removeButton();
            busy = false;
            stitching = false;
        }
    }

    // ---------------------------------------------------------------- floating button

    private void showButton() {
        if (button != null || wm == null) return;
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setOnTouchListener(new DragTouch());
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        button = v;
        applyAppearance();
        Rect b = screenBounds();
        int defX = b.width() - lp.width - dp(8);
        int defY = b.height() / 3;
        if (prefs.contains(Prefs.KEY_BTN_X)) {
            lp.x = prefs.getInt(Prefs.KEY_BTN_X, defX);
            lp.y = prefs.getInt(Prefs.KEY_BTN_Y, defY);
        } else {
            lp.x = defX;
            lp.y = defY;
        }
        try {
            wm.addView(v, lp);
            clampButtonOnScreen();
        } catch (RuntimeException e) {
            Log.e(TAG, "addView failed", e);
            button = null;
        }
    }

    private void removeButton() {
        stopPulse();
        hideDismissTarget();
        if (button == null) return;
        try {
            wm.removeView(button);
        } catch (RuntimeException ignored) {
        }
        button = null;
    }

    private void applyAppearance() {
        if (button == null || lp == null || prefs == null) return;
        ButtonAppearance.apply(button, this, prefs, rangeMode);
        lp.width = ButtonAppearance.widthPx(this, prefs);
        lp.height = ButtonAppearance.heightPx(this, prefs);
        if (!rangeMode) button.setScaleX(1f);
        if (!rangeMode) button.setScaleY(1f);
        if (button.isAttachedToWindow()) clampButtonOnScreen();
    }

    /** 撮影中はボタンを消し、タッチも素通りさせる。 */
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
        if (shown && rangeMode) startPulse();
    }

    private void clampButtonOnScreen() {
        if (button == null || lp == null) return;
        Rect b = screenBounds();
        int maxX = Math.max(0, b.width() - lp.width);
        int maxY = Math.max(0, b.height() - lp.height);
        lp.x = Math.max(0, Math.min(lp.x, maxX));
        lp.y = Math.max(0, Math.min(lp.y, maxY));
        try {
            wm.updateViewLayout(button, lp);
        } catch (RuntimeException ignored) {
        }
    }

    private Rect screenBounds() {
        if (wm != null) return wm.getCurrentWindowMetrics().getBounds();
        return new Rect(0, 0, 1, 1);
    }

    private void rememberPosition() {
        if (prefs == null || lp == null) return;
        prefs.edit().putInt(Prefs.KEY_BTN_X, lp.x).putInt(Prefs.KEY_BTN_Y, lp.y).apply();
    }

    // ---------------------------------------------------------------- dismiss target

    private void showDismissTarget() {
        if (wm == null) return;
        if (dismissView == null) {
            TextView t = new TextView(this);
            t.setText("✕");
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
            t.setGravity(Gravity.CENTER);
            t.setTextColor(0xFFFFFFFF);
            t.setContentDescription(getString(R.string.dismiss_desc));
            int s = dp(72);
            dismissLp = new WindowManager.LayoutParams(
                    s, s,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            dismissLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            positionDismissTarget();
            try {
                wm.addView(t, dismissLp);
                dismissView = t;
            } catch (RuntimeException e) {
                Log.e(TAG, "dismiss add failed", e);
                return;
            }
        }
        positionDismissTarget();
        styleDismiss(false);
        dismissView.setVisibility(View.VISIBLE);
    }

    private void positionDismissTarget() {
        if (dismissLp == null || wm == null) return;
        Insets nav = wm.getCurrentWindowMetrics().getWindowInsets()
                .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars());
        dismissLp.y = nav.bottom + dp(20);
        if (dismissView != null && dismissView.isAttachedToWindow()) {
            try {
                wm.updateViewLayout(dismissView, dismissLp);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void styleDismiss(boolean hot) {
        if (dismissView == null) return;
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(hot ? 0xE6E53935 : 0xCC202830);
        d.setStroke(dp(hot ? 3 : 2), 0xFFFFFFFF);
        dismissView.setBackground(d);
        dismissView.setScaleX(hot ? 1.18f : 1f);
        dismissView.setScaleY(hot ? 1.18f : 1f);
    }

    private void hideDismissTarget() {
        if (dismissView == null) return;
        dismissView.setVisibility(View.GONE);
        styleDismiss(false);
    }

    /** ボタン中心が ✕ に近ければ吸い付けて true。 */
    private boolean magnetToDismiss(int desiredX, int desiredY) {
        if (dismissView == null || dismissLp == null || lp == null) return false;
        Rect b = screenBounds();
        float tx = b.width() / 2f;
        float ty = b.height() - dismissLp.y - dismissLp.height / 2f;
        float cx = desiredX + lp.width / 2f;
        float cy = desiredY + lp.height / 2f;
        float dist = (float) Math.hypot(cx - tx, cy - ty);
        boolean hot = dist < dp(96);
        if (hot) {
            lp.x = Math.round(tx - lp.width / 2f);
            lp.y = Math.round(ty - lp.height / 2f);
        } else {
            lp.x = desiredX;
            lp.y = desiredY;
        }
        styleDismiss(hot);
        try {
            wm.updateViewLayout(button, lp);
        } catch (RuntimeException ignored) {
        }
        return hot;
    }

    private void stopFromButton() {
        cancelRange(false);
        if (prefs != null) prefs.edit().putBoolean(Prefs.KEY_RUNNING, false).apply();
        toast(getString(R.string.toast_stopped));
    }

    // ---------------------------------------------------------------- pulse

    private void startPulse() {
        if (pulse != null || button == null) return;
        pulse = ValueAnimator.ofFloat(0.45f, 1f);
        pulse.setDuration(480);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(a -> {
            if (button == null || !rangeMode) return;
            float t = (float) a.getAnimatedValue();
            button.setAlpha(t);
            float s = 0.94f + (t - 0.45f) / 0.55f * 0.14f;
            button.setScaleX(s);
            button.setScaleY(s);
        });
        pulse.start();
    }

    private void stopPulse() {
        if (pulse != null) {
            pulse.cancel();
            pulse = null;
        }
        if (button != null && !rangeMode) {
            button.setScaleX(1f);
            button.setScaleY(1f);
        }
    }

    // ---------------------------------------------------------------- touch

    /** タップ＝撮影、ドラッグ＝移動、長押し＝終了。3回タップ＝範囲撮影。 */
    private final class DragTouch implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(ClipService.this).getScaledTouchSlop();
        private float downX, downY;
        private int startX, startY;
        private boolean dragging, longFired, overDismiss;

        private final Runnable longPress = () -> {
            longFired = true;
            tapCount = 0;
            main.removeCallbacks(flushTaps);
            if (button != null) button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            stopFromButton();
        };

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            if (lp == null) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    dragging = false;
                    longFired = false;
                    overDismiss = false;
                    main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout() + 400L);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) {
                        dragging = true;
                        main.removeCallbacks(longPress);
                        tapCount = 0;
                        main.removeCallbacks(flushTaps);
                        showDismissTarget();
                    }
                    if (dragging && button != null) {
                        overDismiss = magnetToDismiss(startX + (int) dx, startY + (int) dy);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    main.removeCallbacks(longPress);
                    if (longFired) return true;
                    if (dragging) {
                        hideDismissTarget();
                        if (overDismiss) {
                            if (button != null) {
                                button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            }
                            stopFromButton();
                        } else {
                            clampButtonOnScreen();
                            rememberPosition();
                        }
                    } else if (rangeMode) {
                        v.performClick();
                        requestStopRange();
                    } else if (busy || stitching) {
                        toast(getString(R.string.toast_busy));
                    } else {
                        v.performClick();
                        tapCount++;
                        main.removeCallbacks(flushTaps);
                        main.postDelayed(flushTaps, TAP_WINDOW_MS);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(longPress);
                    hideDismissTarget();
                    return true;
                default:
                    return false;
            }
        }
    }

    // ---------------------------------------------------------------- single capture

    private void onButtonTapped() {
        if (busy || stitching || rangeMode) {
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
                        file = fileFromHardware(hb, cs);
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

    private File fileFromHardware(HardwareBuffer hb, ColorSpace cs) throws IOException {
        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs);
        if (hw == null) throw new IOException("wrapHardwareBuffer returned null");
        Bitmap bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
        hw.recycle();
        if (bmp == null) throw new IOException("copy returned null");
        try {
            return writePng(bmp);
        } finally {
            bmp.recycle();
        }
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
        stitching = false;
        stopRequested = false;
        stopPulse();
        setButtonShown(true);
        applyAppearance();
    }

    // ---------------------------------------------------------------- range capture

    private void startRange() {
        if (busy || stitching || captureBusy) {
            toast(getString(R.string.toast_busy));
            return;
        }
        rangeGen++;
        final int gen = rangeGen;
        io.execute(() -> {
            if (gen == rangeGen) stitcher.clear();
        });
        rangeMode = true;
        stopRequested = false;
        limitToasted = false;
        lastShotUptime = 0;
        rangePkg = currentForegroundPackage();
        if (button != null) button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        toast(getString(R.string.toast_range_start));
        applyAppearance();
        startPulse();
        main.removeCallbacks(rangeTicker);
        main.postDelayed(rangeTicker, 280);
    }

    private void requestStopRange() {
        if (stitching) return;
        if (!rangeMode && !captureBusy) return;
        rangeMode = false;
        main.removeCallbacks(rangeTicker);
        stopPulse();
        if (button != null) button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (captureBusy) {
            stopRequested = true;
            return;
        }
        beginStitchSend();
    }

    /** 範囲撮影を捨てる。send が true のときは、進行中でなければつなぎ送信する。 */
    private void cancelRange(boolean send) {
        boolean was = rangeMode || captureBusy;
        rangeMode = false;
        main.removeCallbacks(rangeTicker);
        stopPulse();
        if (!was && !send) {
            rangeGen++;
            io.execute(stitcher::clear);
            return;
        }
        if (send) {
            requestStopRange();
            return;
        }
        rangeGen++;
        stopRequested = false;
        io.execute(stitcher::clear);
    }

    private void requestRangeCapture() {
        if (!rangeMode || captureBusy || shotScheduled || stitcher.limitReached()) return;
        shotScheduled = true;
        long wait = Math.max(0, MIN_SHOT_GAP_MS - (SystemClock.uptimeMillis() - lastShotUptime));
        final int gen = rangeGen;
        main.postDelayed(() -> {
            shotScheduled = false;
            if (!rangeMode || gen != rangeGen || captureBusy || stitcher.limitReached()) return;
            beginRangeShot(gen);
        }, wait);
    }

    private void beginRangeShot(int gen) {
        captureBusy = true;
        setButtonShown(false);
        main.postDelayed(() -> {
            if (gen != rangeGen) {
                captureBusy = false;
                return;
            }
            lastShotUptime = SystemClock.uptimeMillis();
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    final HardwareBuffer hb = result.getHardwareBuffer();
                    final ColorSpace cs = result.getColorSpace();
                    io.execute(() -> {
                        try {
                            Bitmap bmp = null;
                            try {
                                bmp = bitmapFromHardware(hb, cs);
                                if (bmp != null && gen == rangeGen) stitcher.add(bmp);
                                else if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                            } catch (Throwable ex) {
                                Log.e(TAG, "range frame failed", ex);
                                if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                            } finally {
                                hb.close();
                            }
                        } finally {
                            main.post(() -> onRangeShotFinished(gen));
                        }
                    });
                }

                @Override
                public void onFailure(int errorCode) {
                    Log.w(TAG, "range screenshot failed: " + errorCode);
                    if (errorCode != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        toast(getString(R.string.toast_fail, errorCode));
                    }
                    onRangeShotFinished(gen);
                }
            });
        }, HIDE_DELAY_MS);
    }

    private void onRangeShotFinished(int gen) {
        captureBusy = false;
        if (gen != rangeGen) return;
        if (stopRequested || !rangeMode) {
            beginStitchSend();
            return;
        }
        setButtonShown(true);
        if (stitcher.limitReached() && !limitToasted) {
            limitToasted = true;
            toast(getString(R.string.toast_range_limit));
        }
    }

    private void beginStitchSend() {
        if (stitching) return;
        stitching = true;
        rangeMode = false;
        stopRequested = false;
        stopPulse();
        main.removeCallbacks(rangeTicker);
        if (stitcher.frameCount() >= 2) toast(getString(R.string.toast_range_stitching));
        setButtonShown(false);
        busy = true;
        final String pkg = rangePkg;
        final int gen = rangeGen;
        io.execute(() -> {
            if (gen != rangeGen) {
                main.post(this::finishJob);
                return;
            }
            int count = stitcher.frameCount();
            Bitmap bmp = null;
            File file = null;
            try {
                bmp = stitcher.finish();
                if (bmp == null || count <= 0) {
                    main.post(() -> {
                        toast(getString(R.string.toast_range_empty));
                        finishJob();
                    });
                    return;
                }
                file = writePng(bmp);
            } catch (Throwable ex) {
                Log.e(TAG, "range save failed", ex);
            } finally {
                if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            }
            if (file == null && (bmp == null || count <= 0)) return;
            File out = file;
            main.post(() -> afterSaved(out, pkg));
        });
    }

    private static Bitmap bitmapFromHardware(HardwareBuffer hb, ColorSpace cs) {
        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs);
        if (hw == null) return null;
        Bitmap bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
        hw.recycle();
        return bmp;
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
