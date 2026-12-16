package com.screenclip.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.animation.ValueAnimator;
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
import android.widget.FrameLayout;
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
 * ・3回タップで範囲。開始と終了を画面上でタップし、そのあいだを送る
 * ・ドラッグで移動。下の ✕ に置くと終了
 * ・チャットURLが設定されていれば、そのチャットを開いて貼り付け・送信（ChatSender）
 */
public class ClipService extends AccessibilityService
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    private static final String TAG = "ScreenClip";
    private static final int KEEP_FILES = 10;      // キャッシュに残す枚数（古いものから自動削除）
    private static final long HIDE_DELAY_MS = 150; // ボタンが写り込まないよう消してから撮るまでの待ち
    private static final long TAP_WINDOW_MS = 380; // 1回タップと3回タップを区別する待ち
    private static final long OPEN_AFTER_SHOT_MS = 500; // スクショコールバックの外で URL を開く

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private SharedPreferences prefs;
    private WindowManager wm;
    private FrameLayout button;
    private FrameLayout clip;
    private ImageView face;
    private TypingDotsView dots;
    private WindowManager.LayoutParams lp;
    private FrameLayout dismissRoot;
    private View dismissCircle;
    private WindowManager.LayoutParams dismissLp;
    private boolean dismissHot;
    private int buttonStatus = ButtonAppearance.STATUS_IDLE;
    private ChatSender sender;
    private boolean busy;
    private boolean stitching;
    private String lastForegroundPkg;

    private int tapCount;
    private volatile boolean rangeMode;
    private static final int RANGE_OFF = 0;
    private static final int RANGE_START = 1;
    private static final int RANGE_END = 2;
    private int rangePhase = RANGE_OFF;
    private boolean stopRequested;
    private volatile int rangeGen;
    private int deliverGen;
    private String rangePkg;
    private ValueAnimator statusAnim;
    private FrameLayout markLayer;
    private TextView markLabel;
    private WindowManager.LayoutParams markLp;
    private final java.util.ArrayList<File> rangeFrames = new java.util.ArrayList<>();
    private int rangeStartY = -1;
    private int rangeEndY = -1;
    private int rangeScreenH = 1;
    private boolean rangeScrolled;
    private boolean rangeShotBusy;
    private boolean wantEndShot;
    private boolean wantScrollFrame;
    private boolean revealEndAfterShot;
    private boolean queuedScroll;
    private float queuedX0;
    private float queuedY0;
    private float queuedX1;
    private float queuedY1;
    private long queuedDur;
    private int concealToken;
    private int previewToken;
    private int shotTries;
    private float savedButtonAlpha = 1f;
    private boolean awaitingConsent;
    private String pendingRangePkg;
    private boolean limitStop;
    private boolean following;
    private boolean followLifted;
    private boolean needStartFrame;
    private boolean naturalScroll;
    private boolean capturingScroll;
    /** 開始タップのページを先頭コマとして保存できた。 */
    private boolean anchorSaved;
    /** 開始ページの保存が終わるまで、ページはスクロールさせない。 */
    private boolean anchorPending;
    private boolean touchControlOn;
    /** API 33 未満では PageTouches を読み込まない。 */
    private Object pageTouches;
    private int naturalGen;
    private long lastScrollMotion;
    private int scrollEndGen;
    private int startHoldToken;
    private float followX;
    private float followY;
    private float followPrevX;
    private float followPrevY;
    private long followPrevAt;
    private long followDownAt;
    private final java.util.ArrayList<Float> followPts = new java.util.ArrayList<>();

    private final ProjectionService.Listener projectionListener = new ProjectionService.Listener() {
        @Override
        public void onReady() {
            // 許可画面が閉じて元のページに戻ってから、そこで範囲を選ばせる。
            main.postDelayed(() -> {
                if (!awaitingConsent) return;
                awaitingConsent = false;
                openRangeUi();
            }, 350);
        }

        @Override
        public void onDenied() {
            main.post(() -> {
                awaitingConsent = false;
                toast(getString(R.string.toast_range_denied));
                cancelRange(false);
            });
        }

        @Override
        public void onStopped() {
            main.post(() -> {
                if (!rangeMode || stitching) return;
                toast(getString(R.string.toast_range_denied));
                cancelRange(false);
            });
        }

        @Override
        public void onLimit() {
            main.post(() -> {
                if (!rangeMode || stitching) return;
                limitStop = true;
                finishLongRange();
            });
        }
    };
    private static final long MARK_PREVIEW_MS = 700;
    private static final long START_SEEN_MS = 450;
    private long lastRangeShot;
    private RangeMarksView marks;
    private boolean markAttached;

    private final Runnable flushTaps = () -> {
        int n = tapCount;
        tapCount = 0;
        if (n >= 3) startRange();
        else if (n == 1) onButtonTapped();
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        prefs = Prefs.get(this);
        prefs.registerOnSharedPreferenceChangeListener(this);
        wm = getSystemService(WindowManager.class);
        sender = new ChatSender(this, main);
        ProjectionService.setListener(projectionListener);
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
            if (!isOwnOrSystemUi(p)) lastForegroundPkg = p;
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
        if (dismissRoot != null) positionDismissTarget();
    }

    private void cleanup() {
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(this);
        if (sender != null) sender.cancel();
        cancelRange(false);
        removeButton();
        ProjectionService.setListener(null);
        ProjectionService.stop(this);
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
            ProjectionService.stop(this);
            busy = false;
            stitching = false;
        }
    }

    // ---------------------------------------------------------------- floating button

    private void showButton() {
        if (button != null || wm == null) return;
        int inset = dp(16);
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setOnTouchListener(new DragTouch());
        int w = ButtonAppearance.widthPx(this, prefs);
        int h = ButtonAppearance.heightPx(this, prefs);
        clip = new FrameLayout(this);
        clip.setClipChildren(true);
        clip.setClipToPadding(true);
        face = new ImageView(this);
        face.setScaleType(ImageView.ScaleType.FIT_CENTER);
        clip.addView(face, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        dots = new TypingDotsView(this);
        dots.setVisibility(View.GONE);
        clip.addView(dots, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(clip, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        button = root;
        lp = new WindowManager.LayoutParams(
                w + inset * 2,
                h + inset * 2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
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
            wm.addView(root, lp);
            clampButtonOnScreen();
        } catch (RuntimeException e) {
            Log.e(TAG, "addView failed", e);
            button = null;
            clip = null;
            face = null;
            dots = null;
        }
    }

    private void removeButton() {
        stopStatusAnim();
        hideDismissTarget();
        if (button == null) return;
        try {
            wm.removeView(button);
        } catch (RuntimeException ignored) {
        }
        button = null;
        clip = null;
        face = null;
        dots = null;
    }

    private void applyAppearance() {
        if (face == null || lp == null || prefs == null) return;
        ButtonAppearance.apply(face, this, prefs, buttonStatus);
        int inset = dp(16);
        int w = ButtonAppearance.widthPx(this, prefs);
        int h = ButtonAppearance.heightPx(this, prefs);
        if (clip != null) {
            clip.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
            ButtonAppearance.clipToShape(clip, prefs);
            clip.invalidateOutline();
        }
        FrameLayout.LayoutParams fill = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        face.setLayoutParams(fill);
        if (dots != null) dots.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        lp.width = w + inset * 2;
        lp.height = h + inset * 2;
        if (buttonStatus != ButtonAppearance.STATUS_RECORDING
                && buttonStatus != ButtonAppearance.STATUS_WORKING) {
            face.setScaleX(1f);
            face.setScaleY(1f);
            face.setTranslationX(0f);
        }
        if (button != null && button.isAttachedToWindow()) clampButtonOnScreen();
        restartStatusAnim();
    }

    private void setStatus(int status) {
        buttonStatus = status;
        applyAppearance();
    }

    /**
     * 撮影の瞬間だけボタンを透明にして、タッチを素通りさせる。
     * INVISIBLE にするとオーバーレイ窓が戻らないことがあるので、消しても窓は付けたままにする。
     */
    private void setButtonShown(boolean shown) {
        if (button == null || lp == null || wm == null) return;
        if (shown) {
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            button.setVisibility(View.VISIBLE);
            button.setAlpha(savedButtonAlpha > 0f ? savedButtonAlpha : 1f);
        } else {
            if (button.getAlpha() > 0.01f) savedButtonAlpha = button.getAlpha();
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            button.setAlpha(0f);
            button.setVisibility(View.VISIBLE);
        }
        try {
            if (button.isAttachedToWindow()) {
                wm.updateViewLayout(button, lp);
            } else if (shown) {
                wm.addView(button, lp);
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "button layout", e);
            if (shown && !button.isAttachedToWindow()) {
                try {
                    wm.addView(button, lp);
                } catch (RuntimeException ignored) {
                }
            }
        }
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

    private Rect visualButtonRect() {
        int w = face != null ? ButtonAppearance.widthPx(this, prefs) : 0;
        int h = face != null ? ButtonAppearance.heightPx(this, prefs) : 0;
        int x = lp.x + Math.max(0, (lp.width - w) / 2);
        int y = lp.y + Math.max(0, (lp.height - h) / 2);
        int pad = dp(8);
        return new Rect(x - pad, y - pad, x + w + pad, y + h + pad);
    }

    private void rememberPosition() {
        if (prefs == null || lp == null) return;
        prefs.edit().putInt(Prefs.KEY_BTN_X, lp.x).putInt(Prefs.KEY_BTN_Y, lp.y).apply();
    }

    // ---------------------------------------------------------------- dismiss target

    private void showDismissTarget() {
        if (wm == null) return;
        if (dismissRoot == null) {
            int window = dp(128);
            int circle = dp(64);
            FrameLayout root = new FrameLayout(this);
            root.setClipChildren(false);
            root.setClipToPadding(false);
            View disc = new View(this);
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(circle, circle, Gravity.CENTER);
            root.addView(disc, dlp);
            ImageView mark = new ImageView(this);
            mark.setImageResource(R.drawable.ic_dismiss_x);
            int icon = dp(28);
            root.addView(mark, new FrameLayout.LayoutParams(icon, icon, Gravity.CENTER));
            root.setContentDescription(getString(R.string.dismiss_desc));
            dismissCircle = disc;
            dismissLp = new WindowManager.LayoutParams(
                    window, window,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            dismissLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            positionDismissTarget();
            try {
                wm.addView(root, dismissLp);
                dismissRoot = root;
            } catch (RuntimeException e) {
                Log.e(TAG, "dismiss add failed", e);
                return;
            }
        }
        positionDismissTarget();
        dismissHot = false;
        styleDismiss(false);
        dismissRoot.setVisibility(View.VISIBLE);
        dismissRoot.setAlpha(0f);
        dismissRoot.animate().alpha(1f).setDuration(160).start();
    }

    private void positionDismissTarget() {
        if (dismissLp == null || wm == null) return;
        Insets nav = wm.getCurrentWindowMetrics().getWindowInsets()
                .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars());
        dismissLp.y = nav.bottom + dp(8);
        if (dismissRoot != null && dismissRoot.isAttachedToWindow()) {
            try {
                wm.updateViewLayout(dismissRoot, dismissLp);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void styleDismiss(boolean hot) {
        if (dismissCircle == null) return;
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(hot ? 0xF2E53935 : 0xCC1C1C1E);
        d.setStroke(dp(hot ? 2 : 1), hot ? 0xFFFFFFFF : 0x66FFFFFF);
        dismissCircle.setBackground(d);
        float scale = hot ? 1.12f : 1f;
        dismissCircle.animate().scaleX(scale).scaleY(scale).setDuration(140).start();
    }

    private void hideDismissTarget() {
        if (dismissRoot == null) return;
        dismissRoot.animate().alpha(0f).setDuration(120).withEndAction(() -> {
            if (dismissRoot != null) dismissRoot.setVisibility(View.GONE);
        }).start();
        dismissHot = false;
    }

    /** ボタン中心が ✕ に近ければ吸い付けて true。 */
    private boolean magnetToDismiss(int desiredX, int desiredY) {
        if (dismissRoot == null || dismissLp == null || lp == null) return false;
        Rect b = screenBounds();
        float tx = b.width() / 2f;
        float ty = b.height() - dismissLp.y - dismissLp.height / 2f;
        float cx = desiredX + lp.width / 2f;
        float cy = desiredY + lp.height / 2f;
        float dist = (float) Math.hypot(cx - tx, cy - ty);
        boolean hot = dist < dp(108);
        if (hot != dismissHot) {
            dismissHot = hot;
            styleDismiss(hot);
        }
        if (hot) {
            lp.x = Math.round(tx - lp.width / 2f);
            lp.y = Math.round(ty - lp.height / 2f);
        } else {
            lp.x = desiredX;
            lp.y = desiredY;
        }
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

    // ---------------------------------------------------------------- status animation

    private void restartStatusAnim() {
        stopStatusAnim();
        if (face == null) return;
        boolean working = buttonStatus == ButtonAppearance.STATUS_WORKING;
        if (face != null) face.setImageAlpha(working ? 0 : 255);
        if (dots != null) {
            dots.setVisibility(working ? View.VISIBLE : View.GONE);
            if (working) {
                int c = ButtonAppearance.COLORS[ButtonAppearance.colorIndex(prefs)];
                int lum = (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114) / 1000;
                dots.setDotColor(lum > 170 ? 0xFF1A1A1A : 0xFFFFFFFF);
            }
        }
        if (buttonStatus == ButtonAppearance.STATUS_RECORDING) {
            statusAnim = breathe(1400, 0.75f, 1f);
        } else if (working) {
            statusAnim = ValueAnimator.ofFloat(0f, 1f);
            statusAnim.setDuration(980);
            statusAnim.setRepeatCount(ValueAnimator.INFINITE);
            statusAnim.setInterpolator(new android.view.animation.LinearInterpolator());
            statusAnim.addUpdateListener(a -> {
                if (dots != null) dots.setPhase((float) a.getAnimatedValue());
            });
            statusAnim.start();
        } else if (buttonStatus == ButtonAppearance.STATUS_SENDING) {
            statusAnim = ValueAnimator.ofFloat(0f, 1f);
            statusAnim.setDuration(1100);
            statusAnim.setRepeatMode(ValueAnimator.REVERSE);
            statusAnim.setRepeatCount(ValueAnimator.INFINITE);
            statusAnim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            final float lift = ButtonAppearance.heightPx(this, prefs) * 0.035f;
            statusAnim.addUpdateListener(a -> {
                if (face == null) return;
                float t = (float) a.getAnimatedValue();
                face.setTranslationY(-lift * t);
                face.setAlpha(0.86f + 0.14f * t);
            });
            statusAnim.start();
        } else if (buttonStatus == ButtonAppearance.STATUS_OK && face != null) {
            face.setScaleX(0.92f);
            face.setScaleY(0.92f);
            face.animate().scaleX(1f).scaleY(1f).setDuration(180).start();
        } else if (buttonStatus == ButtonAppearance.STATUS_BAD && face != null) {
            float dx = ButtonAppearance.heightPx(this, prefs) * 0.045f;
            face.animate().translationX(dx).setDuration(90).withEndAction(() -> {
                if (face == null) return;
                face.animate().translationX(-dx * 0.75f).setDuration(90).withEndAction(() -> {
                    if (face != null) face.animate().translationX(0f).setDuration(80).start();
                }).start();
            }).start();
        }
    }

    private ValueAnimator breathe(int duration, float alphaFrom, float alphaTo) {
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(duration);
        anim.setRepeatMode(ValueAnimator.REVERSE);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        anim.addUpdateListener(a -> {
            if (face == null) return;
            float t = (float) a.getAnimatedValue();
            face.setAlpha(alphaFrom + (alphaTo - alphaFrom) * t);
        });
        anim.start();
        return anim;
    }

    private void stopStatusAnim() {
        if (statusAnim != null) {
            statusAnim.cancel();
            statusAnim = null;
        }
        if (face != null) {
            face.animate().cancel();
            face.setRotation(0f);
            face.setTranslationX(0f);
            face.setTranslationY(0f);
        }
        if (dots != null) dots.setVisibility(View.GONE);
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
                        if (naturalScroll && rangeStartY >= 0 && !touchControlOn) armEndPick();
                        else if (naturalScroll) toast(getString(R.string.toast_range_tap_end));
                        else toast(getString(R.string.toast_range_tap_start));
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
        setStatus(ButtonAppearance.STATUS_WORKING);
        setButtonShown(false);
        main.postDelayed(() -> capture(prevPkg), HIDE_DELAY_MS);
    }

    private boolean isOwnOrSystemUi(String pkg) {
        return pkg.equals(getPackageName())
                || pkg.equals("android")
                || pkg.equals("com.android.systemui")
                || pkg.contains("permissioncontroller")
                || pkg.contains("packageinstaller");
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
                showOutcome(false);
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
            out.flush();
            out.getFD().sync();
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
            showOutcome(false);
            return;
        }
        Uri uri = ShotProvider.uriFor(this, f);
        ShotClipboard.publish(this, uri);

        int mode = prefs.getInt(Prefs.KEY_SEND_MODE, Prefs.SEND_URL);
        if (mode != Prefs.SEND_COPY && mode != Prefs.SEND_URL) {
            mode = Prefs.SEND_URL;
            prefs.edit().putInt(Prefs.KEY_SEND_MODE, Prefs.SEND_URL).apply();
        }
        String url = prefs.getString(Prefs.KEY_CHAT_URL, "");
        url = url == null ? "" : url.trim();
        if (!SendFlow.mayOpen(true, mode == Prefs.SEND_COPY, url.isEmpty())) {
            if (Build.VERSION.SDK_INT < 33) toast(getString(R.string.toast_copied));
            showOutcome(true);
            return;
        }
        busy = true;
        setButtonShown(true);
        setStatus(ButtonAppearance.STATUS_SENDING);
        final int gen = ++deliverGen;
        final String openUrl = url;
        // 単押しは takeScreenshot のコールバックから来ている。同じターンで開くと
        // システムが startActivity を捨てる。範囲撮影と同じく、ファイルを書き終えてから開く。
        main.postDelayed(() -> {
            if (gen != deliverGen || !busy) return;
            sender.send(openUrl, null, null, uri, prevPkg,
                    prefs.getBoolean(Prefs.KEY_AUTO_SEND, true),
                    prefs.getBoolean(Prefs.KEY_RETURN_BACK, true),
                    this::showOutcome);
        }, OPEN_AFTER_SHOT_MS);
    }

    private void showOutcome(boolean ok) {
        deliverGen++;
        busy = false;
        stitching = false;
        stopRequested = false;
        setButtonShown(true);
        setStatus(ok ? ButtonAppearance.STATUS_OK : ButtonAppearance.STATUS_BAD);
        main.postDelayed(() -> {
            if (buttonStatus == ButtonAppearance.STATUS_OK || buttonStatus == ButtonAppearance.STATUS_BAD) {
                setStatus(ButtonAppearance.STATUS_IDLE);
            }
        }, ok ? 900 : 700);
    }

    // ---------------------------------------------------------------- range taps

    private void startRange() {
        if (busy || stitching) {
            toast(getString(R.string.toast_busy));
            return;
        }
        if (!ProjectionService.isReady()) {
            pendingRangePkg = currentForegroundPackage();
            awaitingConsent = true;
            toast(getString(R.string.toast_range_need));
            ProjectionService.requestConsent(this);
            return;
        }
        openRangeUi();
    }

    private void openRangeUi() {
        if (rangeMode) cancelRange(false);
        rangePkg = pendingRangePkg != null ? pendingRangePkg : currentForegroundPackage();
        pendingRangePkg = null;
        rangeGen++;
        rangeMode = true;
        stopRequested = false;
        rangeScrolled = false;
        wantEndShot = false;
        wantScrollFrame = false;
        rangeShotBusy = false;
        revealEndAfterShot = false;
        queuedScroll = false;
        previewToken++;
        concealToken++;
        rangeStartY = -1;
        rangeEndY = -1;
        limitStop = false;
        following = false;
        followLifted = false;
        needStartFrame = false;
        anchorSaved = false;
        anchorPending = false;
        disablePageTouches();
        naturalScroll = false;
        naturalGen++;
        rangeScreenH = Math.max(1, screenBounds().height());
        clearRangeFrames();
        if (!ProjectionService.startRecording(new File(getCacheDir(), "range"))) {
            rangeMode = false;
            toast(getString(R.string.toast_range_denied));
            return;
        }
        ProjectionService.setAcceptFrames(false);
        if (button != null) button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        showMarkLayer(true);
        setRangePhase(RANGE_START);
        toast(getString(R.string.toast_range_tap_start));
    }

    private void onRangePoint(float rawY) {
        if (stitching) return;
        int y = Math.round(rawY);
        if (rangePhase == RANGE_START) {
            // 線を描く前に、今のページそのものを先頭コマにする。このあとスクロールしても先頭はここ。
            rangeStartY = y;
            anchorSaved = false;
            anchorPending = true;
            needStartFrame = true;
            setRangePhase(RANGE_END);
            concealVisuals();
            final int gen = rangeGen;
            main.postDelayed(() -> captureStartPage(gen, y, 0), 80);
            return;
        }
        if (rangePhase == RANGE_END) {
            ProjectionService.setAcceptFrames(false);
            disablePageTouches();
            naturalScroll = false;
            naturalGen++;
            rangeEndY = y;
            queuedScroll = false;
            if (marks != null) marks.setEnd(y);
            if (rangeShotBusy) {
                // シャッター前ならその撮影を取りやめ、戻ってから線と帯を見せる。
                concealToken++;
                revealEndAfterShot = true;
                return;
            }
            revealVisuals();
            scheduleEndPreview();
        }
    }

    /** 開始と終了の線と帯を見せてから、そのあとで隠して撮る。 */
    private void scheduleEndPreview() {
        final int token = ++previewToken;
        main.postDelayed(() -> {
            if (token != previewToken || !rangeMode || stitching || rangeEndY < 0) return;
            captureStillFrame(this::finishLongRange);
        }, MARK_PREVIEW_MS);
    }

    /**
     * 線を消したことで届くバッファを、画面が止まっていても保存する。
     * 窓は外さない。開始タップでは呼ばない。
     */
    private void captureStillFrame(Runnable after) {
        if (!rangeMode || stitching) return;
        if (rangeShotBusy) {
            revealEndAfterShot = after != null;
            return;
        }
        rangeShotBusy = true;
        final long mark = SystemClock.uptimeMillis();
        final int gen = rangeGen;
        concealVisuals();
        main.postDelayed(() -> awaitHeld(mark, gen, 0, after), 70);
    }

    private void awaitHeld(long mark, int gen, int tries, Runnable after) {
        if (gen != rangeGen || !rangeMode || stitching) {
            rangeShotBusy = false;
            setButtonShown(true);
            return;
        }
        boolean fresh = ProjectionService.heldTime() >= mark;
        if (fresh || tries >= 4) {
            if (fresh) ProjectionService.saveHeldFrame();
            else ProjectionService.saveHeldIfClean();
            rangeShotBusy = false;
            if (revealEndAfterShot) {
                revealEndAfterShot = false;
                revealVisuals();
                scheduleEndPreview();
                return;
            }
            revealVisuals();
            if (after != null) after.run();
            return;
        }
        main.postDelayed(() -> awaitHeld(mark, gen, tries + 1, after), 70);
    }

    private void pumpRangeShots() {
        if (rangeShotBusy || !rangeMode || stitching) return;
        if (wantEndShot) {
            wantEndShot = false;
            captureRangeFrame(true);
            return;
        }
        if (wantScrollFrame && rangePhase == RANGE_END) {
            wantScrollFrame = false;
            captureRangeFrame(false);
        }
    }

    private void setRangePhase(int phase) {
        rangePhase = phase;
        if (markLabel == null) return;
        int text = phase == RANGE_END ? R.string.range_hint_end : R.string.range_hint_start;
        markLabel.setText(text);
    }

    private void showMarkLayer(boolean touchable) {
        if (wm == null) return;
        if (markLayer == null) {
            FrameLayout root = new FrameLayout(this);
            marks = new RangeMarksView(this);
            root.addView(marks, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            TextView label = new TextView(this);
            label.setTextColor(0xFFFFFFFF);
            label.setTextSize(15);
            label.setPadding(dp(16), dp(10), dp(16), dp(10));
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xF21C1C1E);
            bg.setCornerRadius(dp(12));
            label.setBackground(bg);
            label.setClickable(false);
            FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            tlp.topMargin = dp(40);
            root.addView(label, tlp);
            root.setOnTouchListener(new MarkTouch());
            markLp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            markLp.gravity = Gravity.TOP | Gravity.START;
            try {
                wm.addView(root, markLp);
            } catch (RuntimeException e) {
                Log.e(TAG, "mark layer", e);
                return;
            }
            markLayer = root;
            markLabel = label;
            markAttached = true;
            raiseButton();
        }
        if (touchable) markLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        else markLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        markLayer.setVisibility(View.VISIBLE);
        try {
            wm.updateViewLayout(markLayer, markLp);
        } catch (RuntimeException ignored) {
        }
    }

    private void raiseButton() {
        if (button == null || wm == null || lp == null) return;
        try {
            if (button.isAttachedToWindow()) wm.removeView(button);
        } catch (RuntimeException ignored) {
        }
        try {
            if (!button.isAttachedToWindow()) wm.addView(button, lp);
        } catch (RuntimeException e) {
            Log.e(TAG, "raise button", e);
        }
    }

    private void hideMarkLayer() {
        rangePhase = RANGE_OFF;
        detachMarkLayer();
        markLayer = null;
        markLabel = null;
        marks = null;
        markLp = null;
        markAttached = false;
    }

    private void detachMarkLayer() {
        if (!markAttached || markLayer == null || wm == null) return;
        try {
            wm.removeView(markLayer);
        } catch (RuntimeException ignored) {
        }
        markAttached = false;
    }

    private void attachMarkLayer() {
        if (markAttached || markLayer == null || markLp == null || wm == null) return;
        if (rangePhase != RANGE_START && rangePhase != RANGE_END) return;
        try {
            wm.addView(markLayer, markLp);
            markAttached = true;
            raiseButton();
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * 線とボタンの描画だけ消して撮る。窓は残し、タップは受け続ける。
     * required の失敗では終了せず、もう一度終了位置をタップできる。
     */
    private void captureRangeFrame(boolean required) {
        if (!rangeMode || stitching) return;
        if (rangeShotBusy) {
            if (required) wantEndShot = true;
            else wantScrollFrame = true;
            return;
        }
        rangeShotBusy = true;
        shotTries = 0;
        lastRangeShot = SystemClock.uptimeMillis();
        final int token = ++concealToken;
        final int gen = rangeGen;
        concealVisuals();
        main.postDelayed(() -> {
            if (token != concealToken || gen != rangeGen || !rangeMode) {
                rangeShotBusy = false;
                if (rangeMode) revealVisuals();
                else setButtonShown(true);
                if (revealEndAfterShot) {
                    revealEndAfterShot = false;
                    scheduleEndPreview();
                } else {
                    pumpRangeShots();
                }
                return;
            }
            takeRangeShot(required, gen);
        }, HIDE_DELAY_MS);
    }

    /** 線・ラベル・ボタンの絵だけ消す。窓は残し、ボタンのタッチは素通りさせる。 */
    private void concealVisuals() {
        ProjectionService.setCaptureClean(true);
        if (marks != null) marks.setAlpha(0f);
        if (markLabel != null) markLabel.setAlpha(0f);
        setButtonShown(false);
    }

    private void revealVisuals() {
        ProjectionService.setCaptureClean(false);
        if (!rangeMode) {
            setButtonShown(true);
            return;
        }
        if (marks != null) marks.setAlpha(1f);
        if (markLabel != null) markLabel.setAlpha(1f);
        setButtonShown(true);
    }

    /**
     * 開始線を描く前の画面がまだ無いとき、線が写っていないコマだけを待つ。
     * 線が入った画面は開始コマにしない。スクロールでページが動く前の、線を消した画面も使う。
     */
    private void pollStartHold(int gen, int token, int tries) {
        if (gen != rangeGen || token != startHoldToken || !needStartFrame) return;
        if (ProjectionService.saveHeldWithoutStartLine(rangeStartY, rangeScreenH)) {
            needStartFrame = false;
            return;
        }
        if (followLifted) return;
        if (tries < 25) main.postDelayed(() -> pollStartHold(gen, token, tries + 1), 40);
    }

    private void takeRangeShot(boolean required, int gen) {
        if (gen != rangeGen || !rangeMode) {
            rangeShotBusy = false;
            return;
        }
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
            @Override
            public void onSuccess(ScreenshotResult result) {
                HardwareBuffer hb = result.getHardwareBuffer();
                android.graphics.ColorSpace cs = result.getColorSpace();
                io.execute(() -> {
                    File file = null;
                    try {
                        file = rangeFileFromHardware(hb, cs);
                    } catch (Exception ex) {
                        Log.e(TAG, "range frame", ex);
                    } finally {
                        hb.close();
                    }
                    File saved = file;
                    main.post(() -> finishShotAttempt(required, gen, saved, 0));
                });
            }

            @Override
            public void onFailure(int errorCode) {
                main.post(() -> finishShotAttempt(required, gen, null, errorCode));
            }
        });
    }

    private void finishShotAttempt(boolean required, int gen, File saved, int errorCode) {
        if (gen != rangeGen) {
            rangeShotBusy = false;
            if (saved != null) //noinspection ResultOfMethodCallIgnored
                saved.delete();
            return;
        }
        if (saved == null && required && rangeMode && !revealEndAfterShot
                && (errorCode == 0 || errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT)
                && shotTries < 4) {
            shotTries++;
            main.postDelayed(() -> takeRangeShot(true, gen), 450);
            return;
        }
        rangeShotBusy = false;
        if (saved != null && rangeMode) rangeFrames.add(saved);
        else if (saved != null) //noinspection ResultOfMethodCallIgnored
            saved.delete();
        if (queuedScroll && !(required && saved != null)) {
            queuedScroll = false;
            revealEndAfterShot = false;
            previewToken++;
            rangeEndY = -1;
            if (marks != null) marks.clearEnd();
            revealVisuals();
            return;
        }
        queuedScroll = false;
        if (revealEndAfterShot) {
            revealEndAfterShot = false;
            revealVisuals();
            scheduleEndPreview();
            return;
        }
        if (required) {
            if (saved != null) {
                finishRange();
                return;
            }
            toast(getString(R.string.toast_range_shot_fail, errorCode));
            revealVisuals();
            wantEndShot = false;
            return;
        }
        if (rangeMode) revealVisuals();
        if (revealEndAfterShot || rangeEndY >= 0) {
            revealEndAfterShot = false;
            scheduleEndPreview();
            return;
        }
        pumpRangeShots();
    }

    /** 失敗しても ✕ にはしない。線を戻して、終了位置からやり直せる。 */
    private void rangeRetry(String message) {
        stitching = false;
        busy = false;
        rangeShotBusy = false;
        if (!rangeMode) rangeMode = true;
        rangePhase = RANGE_END;
        setStatus(ButtonAppearance.STATUS_IDLE);
        revealVisuals();
        attachMarkLayer();
        toast(message);
    }

    private void finishRange() {
        if (stitching) return;
        stitching = true;
        toast(getString(R.string.toast_range_stitching));
        final java.util.ArrayList<File> frames = new java.util.ArrayList<>(rangeFrames);
        rangeFrames.clear();
        final int startY = rangeStartY;
        final int endY = rangeEndY < 0 ? startY : rangeEndY;
        final int screenH = rangeScreenH;
        final boolean scrolled = rangeScrolled;
        if (scrolled && frames.size() < 2) {
            for (File f : frames) //noinspection ResultOfMethodCallIgnored
                f.delete();
            rangeRestart(getString(R.string.toast_range_partial));
            return;
        }
        final String pkg = rangePkg;
        final int gen = rangeGen;
        io.execute(() -> {
            Bitmap bmp = null;
            File file = null;
            try {
                bmp = buildRangeBitmap(frames, startY, endY, screenH, scrolled);
                if (bmp == null) {
                    main.post(() -> rangeRetry(getString(R.string.toast_range_empty)));
                    return;
                }
                file = writePng(bmp);
            } catch (Throwable ex) {
                Log.e(TAG, "range save", ex);
            } finally {
                if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                for (File f : frames) //noinspection ResultOfMethodCallIgnored
                    f.delete();
            }
            if (file == null) {
                main.post(() -> rangeRetry(getString(R.string.toast_range_empty)));
                return;
            }
            File out = file;
            main.post(() -> {
                if (gen != rangeGen) {
                    rangeRetry(getString(R.string.toast_range_empty));
                    return;
                }
                rangeMode = false;
                busy = true;
                hideMarkLayer();
                setButtonShown(true);
                setStatus(ButtonAppearance.STATUS_WORKING);
                afterSaved(out, pkg);
            });
        });
    }

    private static Bitmap buildRangeBitmap(java.util.List<File> frames, int startY, int endY,
                                           int screenH, boolean scrolled) {
        java.util.ArrayList<Bitmap> bitmaps = new java.util.ArrayList<>();
        try {
            for (File f : frames) {
                Bitmap b = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
                if (b != null) bitmaps.add(b);
            }
            if (bitmaps.isEmpty()) return null;
            if (scrolled && bitmaps.size() < 2) return null;
            Bitmap last = bitmaps.get(bitmaps.size() - 1);
            int frameH = last.getHeight();
            int sy = scaleY(startY, screenH, frameH);
            int ey = scaleY(endY, screenH, frameH);
            if (RangeSpan.useSingleCrop(scrolled, bitmaps.size())) {
                int[] rows = RangeSpan.rows(frameH, frameH, sy, ey, false);
                return crop(last, rows[0], rows[1]);
            }
            int w = bitmaps.get(0).getWidth();
            int h = bitmaps.get(0).getHeight();
            int[][] px = new int[bitmaps.size()][];
            for (int i = 0; i < bitmaps.size(); i++) {
                Bitmap b = bitmaps.get(i);
                if (b.getWidth() != w || b.getHeight() != h) {
                    Bitmap scaled = Bitmap.createScaledBitmap(b, w, h, true);
                    if (scaled != b) b.recycle();
                    b = scaled;
                    bitmaps.set(i, b);
                }
                int[] row = new int[w * h];
                b.getPixels(row, 0, w, 0, 0, w, h);
                px[i] = row;
            }
            StitchMath.Panorama panorama = StitchMath.stitch(px, w, h, null, 0, 0);
            if (panorama.height <= 0) return null;
            Bitmap full = Bitmap.createBitmap(panorama.width, panorama.height, Bitmap.Config.ARGB_8888);
            full.setPixels(panorama.pixels, 0, panorama.width, 0, 0, panorama.width, panorama.height);
            int[] rows = RangeSpan.rows(panorama.height, h, sy, ey, true);
            Bitmap cut = crop(full, rows[0], rows[1]);
            if (cut != full) full.recycle();
            return cut;
        } finally {
            for (Bitmap b : bitmaps) if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    private static int scaleY(int screenY, int screenH, int frameH) {
        if (screenH <= 0) return 0;
        return Math.max(0, Math.min(frameH - 1, screenY * frameH / screenH));
    }

    private File rangeFileFromHardware(HardwareBuffer hb, android.graphics.ColorSpace cs) throws IOException {
        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs);
        if (hw == null) throw new IOException("wrapHardwareBuffer returned null");
        Bitmap bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
        hw.recycle();
        if (bmp == null) throw new IOException("copy returned null");
        try {
            File dir = new File(getCacheDir(), "range-marks");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdirs failed");
            File f = new File(dir, "m_" + System.nanoTime() + ".jpg");
            try (FileOutputStream out = new FileOutputStream(f)) {
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)) throw new IOException("compress failed");
                out.flush();
                out.getFD().sync();
            }
            return f;
        } finally {
            bmp.recycle();
        }
    }

    private static Bitmap crop(Bitmap src, int top, int bottom) {
        int y = Math.max(0, Math.min(top, src.getHeight() - 1));
        int h = Math.max(1, Math.min(bottom, src.getHeight()) - y);
        Bitmap region = Bitmap.createBitmap(src, 0, y, src.getWidth(), h);
        Bitmap copy = region.copy(Bitmap.Config.ARGB_8888, false);
        if (region != copy && region != src) region.recycle();
        return copy != null ? copy : region;
    }

    private void cancelRange(boolean send) {
        boolean was = rangeMode;
        rangeMode = false;
        rangePhase = RANGE_OFF;
        wantEndShot = false;
        wantScrollFrame = false;
        revealEndAfterShot = false;
        queuedScroll = false;
        previewToken++;
        concealToken++;
        rangeGen++;
        stitching = false;
        rangeShotBusy = false;
        following = false;
        followLifted = true;
        anchorPending = false;
        disablePageTouches();
        naturalScroll = false;
        naturalGen++;
        scrollEndGen++;
        startHoldToken++;
        limitStop = false;
        ProjectionService.setAcceptFrames(false);
        setMarkTouchable(true);
        setButtonShown(true);
        if (!send) {
            ProjectionService.Recording rec = ProjectionService.stopRecording();
            for (RangeAssembler.Shot s : rec.shots) {
                if (s.file != null) //noinspection ResultOfMethodCallIgnored
                    s.file.delete();
            }
        }
        if (send && was) {
            finishRange();
            return;
        }
        hideMarkLayer();
        clearRangeFrames();
        if (buttonStatus == ButtonAppearance.STATUS_WORKING) setStatus(ButtonAppearance.STATUS_IDLE);
    }

    private void clearRangeFrames() {
        for (File f : rangeFrames) //noinspection ResultOfMethodCallIgnored
            f.delete();
        rangeFrames.clear();
    }

    private final class MarkTouch implements View.OnTouchListener {
        private final float slop = RangeSpan.tapSlopPx(
                ViewConfiguration.get(ClipService.this).getScaledTouchSlop(), dp(20));
        private float downX, downY;
        private long downTime;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    downTime = e.getEventTime();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    boolean tap = e.getActionMasked() == MotionEvent.ACTION_UP
                            && RangeSpan.isTap(dx, dy, slop);
                    if (tap && rangePhase == RANGE_START) {
                        onRangePoint(e.getRawY());
                    } else if (tap && rangePhase == RANGE_END && !naturalScroll && !anchorPending) {
                        onRangePoint(e.getRawY());
                    } else if (!tap && rangePhase == RANGE_END && !naturalScroll && !anchorPending) {
                        releaseForFingerScroll();
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    /**
     * 開始ページを保存したあと、全面の窓はタッチを取らない。指はそのままページをスクロールする。
     * 収録は開始ページの次のコマから足していく。終了はそのページをタップする。
     */
    private void releaseForFingerScroll() {
        if (anchorPending) return;
        if (!rangeMode || stitching || rangePhase != RANGE_END || rangeEndY >= 0) return;
        naturalScroll = true;
        capturingScroll = true;
        lastScrollMotion = 0;
        final int gen = ++naturalGen;
        if (marks != null) marks.setStart(rangeStartY);
        if (markLabel != null) markLabel.setText(R.string.range_hint_end);
        setMarkTouchable(false);
        // 線を画像に焼き込まない。先頭コマはすでに開始ページなので、線が消えてから足す。
        concealVisuals();
        ProjectionService.setAcceptFrames(false);
        ProjectionService.watchForChange();
        boolean watchingTaps = enablePageTouches();
        if (!watchingTaps) {
            // タップを見られない機種だけ、ボタンを出して終了位置の選択に切り替える。
            setButtonShown(true);
            if (markLabel != null) markLabel.setAlpha(1f);
        }
        toast(getString(watchingTaps
                ? R.string.toast_range_scroll_free
                : R.string.toast_range_scroll_button));
        main.postDelayed(() -> {
            if (gen != naturalGen || !naturalScroll || !rangeMode) return;
            ProjectionService.setAcceptFrames(true);
            pumpFingerScroll(gen);
        }, 80);
    }

    private void pumpFingerScroll(int gen) {
        if (gen != naturalGen || !naturalScroll || !rangeMode || stitching) return;
        if (ProjectionService.consumeContentChange()) {
            rangeScrolled = true;
            lastScrollMotion = SystemClock.uptimeMillis();
            // 画面上の線を今のページへ描き直さない。画像の先頭は開始タップのページのまま。
            if (marks != null) marks.hideStartMarker();
        }
        main.postDelayed(() -> pumpFingerScroll(gen), 80);
    }

    /**
     * 開始タップの瞬間に見えていたページを、線もボタンも入っていない先頭コマとして残す。
     * この処理が終わるまで窓はタッチを取るので、ページはまだ動かない。
     */
    private void captureStartPage(int gen, int y, int tries) {
        if (gen != rangeGen || !rangeMode || stitching) {
            anchorPending = false;
            setButtonShown(true);
            return;
        }
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
            @Override
            public void onSuccess(ScreenshotResult result) {
                HardwareBuffer hb = result.getHardwareBuffer();
                ColorSpace cs = result.getColorSpace();
                io.execute(() -> {
                    Bitmap bmp = null;
                    boolean saved = false;
                    try {
                        bmp = bitmapFromHardware(hb, cs);
                        if (bmp != null) saved = ProjectionService.saveAnchor(bmp);
                    } catch (Exception ex) {
                        Log.e(TAG, "start page", ex);
                    } finally {
                        if (bmp != null) bmp.recycle();
                        hb.close();
                    }
                    boolean ok = saved;
                    main.post(() -> afterStartPage(gen, y, ok));
                });
            }

            @Override
            public void onFailure(int errorCode) {
                main.post(() -> {
                    if (gen == rangeGen && tries < 2
                            && errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        main.postDelayed(() -> captureStartPage(gen, y, tries + 1), 450);
                        return;
                    }
                    afterStartPage(gen, y, ProjectionService.saveHeldFrame());
                });
            }
        });
    }

    private void afterStartPage(int gen, int y, boolean saved) {
        anchorPending = false;
        if (gen != rangeGen || !rangeMode) {
            setButtonShown(true);
            return;
        }
        anchorSaved = saved;
        needStartFrame = !saved;
        if (marks != null) {
            marks.setAlpha(1f);
            marks.setStart(y);
        }
        if (markLabel != null) {
            markLabel.setAlpha(1f);
            markLabel.setText(R.string.range_hint_end);
        }
        setButtonShown(true);
        if (rangeEndY >= 0 || stitching) return;
        main.postDelayed(() -> {
            if (gen == rangeGen && rangeMode && rangePhase == RANGE_END && rangeEndY < 0) {
                releaseForFingerScroll();
            }
        }, 400);
    }

    private static Bitmap bitmapFromHardware(HardwareBuffer hb, ColorSpace cs) {
        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs);
        if (hw == null) return null;
        Bitmap copy = hw.copy(Bitmap.Config.ARGB_8888, false);
        hw.recycle();
        return copy;
    }

    /**
     * 指のスクロールはページへ渡し、指を離したタップだけを終了位置にする。
     * 録画した軌跡をあとから再生しない。API 32 以下ではボタンで終了位置に切り替える。
     */
    private boolean enablePageTouches() {
        if (Build.VERSION.SDK_INT < 33) return false;
        if (touchControlOn && pageTouches != null) return true;
        try {
            PageTouches taps = (PageTouches) pageTouches;
            if (taps == null) {
                taps = PageTouches.attach(this);
                pageTouches = taps;
            } else {
                taps.resume();
            }
            touchControlOn = taps != null;
            if (!touchControlOn) disablePageTouches();
            return touchControlOn;
        } catch (RuntimeException ex) {
            Log.w(TAG, "page touch", ex);
            disablePageTouches();
            return false;
        }
    }

    private void disablePageTouches() {
        touchControlOn = false;
        if (Build.VERSION.SDK_INT < 33 || pageTouches == null) return;
        try {
            ((PageTouches) pageTouches).detach();
        } catch (RuntimeException ex) {
            Log.w(TAG, "page touch off", ex);
        }
    }

    boolean watchingPageTouches() {
        return touchControlOn && rangeMode && !stitching && !anchorPending;
    }

    boolean readyForEndTap() {
        return watchingPageTouches()
                && rangePhase == RANGE_END && naturalScroll && rangeEndY < 0;
    }

    void notePageEnd(float rawY) {
        if (readyForEndTap()) onRangePoint(rawY);
    }

    boolean buttonContains(float x, float y) {
        if (button == null || lp == null || button.getAlpha() < 0.01f) return false;
        return x >= lp.x && x < lp.x + lp.width && y >= lp.y && y < lp.y + lp.height;
    }

    int touchSlopPx() {
        return ViewConfiguration.get(this).getScaledTouchSlop();
    }

    /** スクロールを止めて、ページ上の終了位置をタップできるようにする。 */
    private void armEndPick() {
        if (!rangeMode || stitching || rangeStartY < 0) return;
        naturalScroll = false;
        naturalGen++;
        capturingScroll = false;
        ProjectionService.setAcceptFrames(false);
        setMarkTouchable(true);
        revealVisuals();
        if (rangeScrolled && marks != null) marks.hideStartMarker();
        if (markLabel != null) markLabel.setText(R.string.toast_range_arm_end);
        toast(getString(R.string.toast_range_arm_end));
    }


    private void setMarkTouchable(boolean touchable) {
        if (markLp == null || markLayer == null || !markAttached || wm == null) return;
        if (touchable) markLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        else markLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        try {
            wm.updateViewLayout(markLayer, markLp);
        } catch (RuntimeException ignored) {
        }
    }

    private void finishLongRange() {
        if (stitching) return;
        stitching = true;
        disablePageTouches();
        ProjectionService.setAcceptFrames(false);
        revealVisuals();
        toast(getString(R.string.toast_range_stitching));
        setStatus(ButtonAppearance.STATUS_WORKING);
        ProjectionService.Recording rec = ProjectionService.stopRecording();
        final int startY = rangeStartY;
        final int endY = rangeEndY;
        final boolean haveEnd = endY >= 0 && !limitStop;
        final boolean scrolled = rangeScrolled;
        final boolean haveAnchor = anchorSaved;
        final int screenH = rec.screenH > 0 ? rec.screenH : rangeScreenH;
        final String pkg = rangePkg;
        final int gen = rangeGen;
        hideMarkLayer();
        io.execute(() -> {
            if (scrolled && !haveAnchor) {
                for (RangeAssembler.Shot s : rec.shots) {
                    if (s.file != null) //noinspection ResultOfMethodCallIgnored
                        s.file.delete();
                }
                main.post(() -> {
                    if (gen != rangeGen) return;
                    rangeRestart(getString(R.string.toast_range_no_anchor));
                });
                return;
            }
            RangeAssembler.Built built = null;
            File file = null;
            try {
                built = RangeAssembler.build(rec.shots, startY, endY, screenH, scrolled, haveEnd);
                if (built != null && !built.gap && built.bitmap != null) file = writePng(built.bitmap);
            } catch (Throwable ex) {
                Log.e(TAG, "range save", ex);
            } finally {
                if (built != null && built.bitmap != null && !built.bitmap.isRecycled()) built.bitmap.recycle();
                for (RangeAssembler.Shot s : rec.shots) {
                    if (s.file != null) //noinspection ResultOfMethodCallIgnored
                        s.file.delete();
                }
            }
            RangeAssembler.Built done = built;
            if (file == null) {
                String msg = done != null && done.gap
                        ? getString(R.string.toast_range_gap)
                        : getString(R.string.toast_range_empty);
                main.post(() -> {
                    if (gen != rangeGen) return;
                    rangeRestart(msg);
                });
                return;
            }
            File out = file;
            boolean cut = done != null && done.capped;
            main.post(() -> {
                if (gen != rangeGen) {
                    //noinspection ResultOfMethodCallIgnored
                    out.delete();
                    rangeMode = false;
                    stitching = false;
                    busy = false;
                    setButtonShown(true);
                    setStatus(ButtonAppearance.STATUS_IDLE);
                    return;
                }
                if (cut) toast(getString(R.string.toast_range_limit));
                rangeMode = false;
                limitStop = false;
                busy = true;
                setButtonShown(true);
                setStatus(ButtonAppearance.STATUS_WORKING);
                afterSaved(out, pkg);
            });
        });
    }

    /** 途中が飛んだ・画像が無いときは ✕ にしない。開始からやり直す。 */
    private void rangeRestart(String message) {
        stitching = false;
        busy = false;
        rangeShotBusy = false;
        limitStop = false;
        rangeScrolled = false;
        following = false;
        followLifted = false;
        needStartFrame = false;
        anchorSaved = false;
        anchorPending = false;
        disablePageTouches();
        naturalScroll = false;
        naturalGen++;
        startHoldToken++;
        rangeStartY = -1;
        rangeEndY = -1;
        wantEndShot = false;
        revealEndAfterShot = false;
        queuedScroll = false;
        previewToken++;
        rangeMode = true;
        setMarkTouchable(true);
        setButtonShown(true);
        if (marks != null) marks.clearAll();
        revealVisuals();
        showMarkLayer(true);
        setRangePhase(RANGE_START);
        setStatus(ButtonAppearance.STATUS_IDLE);
        if (!ProjectionService.startRecording(new File(getCacheDir(), "range"))) {
            toast(getString(R.string.toast_range_denied));
            cancelRange(false);
            return;
        }
        ProjectionService.setAcceptFrames(false);
        toast(message);
    }

    private boolean scrollByNode(boolean forward) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        AccessibilityNodeInfo node = findScrollable(root, 0);
        if (node == null) return false;
        return node.performAction(forward
                ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    private static AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 12) return null;
        if (n.isScrollable()) return n;
        int count = Math.min(n.getChildCount(), 24);
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo found = findScrollable(n.getChild(i), depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    private void restoreMarkTouch() {
        main.post(() -> {
            if (!rangeMode || stitching) return;
            setButtonShown(true);
            attachMarkLayer();
        });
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
