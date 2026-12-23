package com.screenclip.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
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
    private boolean userScrolled;
    /** 指のスクロールで増えた量。正なら終了は開始より下。 */
    private int fingerTravel;
    private int lastFingerScrollY = Integer.MIN_VALUE;
    /** 位置が読めないとき、終了から開始へ戻る向き。true は下へ。 */
    private boolean openDown;
    /** 向きをまだ決めていない。画面が動かなければ反対へ折り返す。 */
    private boolean openUnverified;
    private boolean openFlipped;
    private float rawAtStart = Float.NaN;
    private float rawAtEnd = Float.NaN;
    /** 画素の区間ごとに、覆った範囲。離れた穴は一つの区間にまとめない。 */
    private int[][] sectionSpanTop = new int[0][];
    private int[][] sectionSpanBot = new int[0][];
    private int[] sectionSpanCount = new int[0];
    private boolean sectionSurveying;
    /** 0 は上へ、1 は下へ、2 は元の位置へ戻る。 */
    private int surveyPhase;
    private int surveyMoves;
    private int surveyLimit;
    private long surveySeenAt;
    private boolean seekForward;
    private boolean seekFlipped;
    private int seekSteps;
    private int seekPasses;
    private int surveyNet;
    private int surveyTick;
    private int surveyTickAtStep;
    private int surveyStall;
    private boolean surveyExtentKnown;
    private int lastScrollFrom = -1;
    private int lastScrollCount = -1;
    private int lastScrollMax = -1;
    private int lastFingerDir;
    private int contentOffscreen;
    private boolean visualPlan;
    private int[][] sectionSigs = new int[0][];
    private final java.util.ArrayList<int[]> surveyList = new java.util.ArrayList<>();
    private final java.util.ArrayList<Bitmap> sectionThumbs = new java.util.ArrayList<>();
    private Bitmap surveyFar;
    private int surveyProbe;
    private int surveySpan;
    private int surveyProbeSteps;
    private int surveyHere = -1;
    private int surveyDelta = -1;
    private int seekSeenEdge;
    private Bitmap surveyFrame;
    private Bitmap surveyLast;
    private int fingerTrack;
    private int surveyAnchor;
    private boolean surveyReachedTop;
    private boolean surveyReachedBottom;
    private int scrollKind = SectionGrid.NONE;
    private int startKind = SectionGrid.NONE;
    private int endKind = SectionGrid.NONE;
    private int sectionPlanKind = SectionGrid.NONE;
    private int sectionPlanMin;
    private int sectionPlanMax;
    private int[] plannedSections = new int[0];
    private int[] plannedHeights = new int[0];
    private String[] planKeys = new String[0];
    private Bitmap[] blockShots;
    private boolean[] blockSeenTop;
    private boolean[] blockSeenBot;
    /** 上端と下端のあいだが、重なりを測れずに抜けている。 */
    private boolean[] blockGap;
    private String startKey;
    private String endKey;
    private int startTapOff = -1;
    private int endTapOff = -1;
    private int startBlock = -1;
    private int endBlock = -1;
    /** 直前に見えていた塊の位置と区間。文言が無くても、ずれで同じ区間に対応する。 */
    private int[] lastTops = new int[0];
    private int[] lastBots = new int[0];
    private int[] lastSlots = new int[0];
    /** 開始の画面で先頭に見えていた塊。 */
    private int anchorSlot = -1;
    private int anchorTop;
    private int anchorPitch;
    /** 直前のスクロール通知の項目番号。距離ではない。 */
    private int notedFrom = -1;
    /** 位置で対応したときの、画面のずれ。0 に近いときは同じ場所に見えている。 */
    private int lastPlaceShift = Integer.MIN_VALUE;
    /** 子の番号を文書の位置に使えたときだけ。画面外の子があるだけでは立てない。 */
    private boolean planByChild;
    /** 開始の画面と終了の画面が、あいだの区間を飛ばさずにつながった。 */
    private boolean rangeJoined;
    /** 今の画面は前と重ならない。残してから戻る。 */
    private boolean stepSkipped;
    /** 開始と終了のあいだに残している空き。ここが残るあいだは、隣同士ではない。 */
    private int holeSlot = -1;
    /** 戻って探すとき、前の画面の直前に挟む位置。 */
    private int gapAnchor = -1;
    /** 今のページから戻す距離。画面が止まっているあいだだけ伸ばす。 */
    private int probeSpan;
    /** この距離の前は、まだ同じページだった。 */
    private boolean probeStayed;
    /** 戻しているページ。 */
    private Bitmap probeBmp;
    /** 一度の移動で越えた画面。隣と確かめるまで残す。 */
    private Bitmap pendingJump;
    /** 終了を開始の隣に置かず、ページを開始側から順に積む。 */
    private boolean pageWalk;
    private final java.util.ArrayList<Bitmap> pageTowardStart = new java.util.ArrayList<>();
    /** 終了のページの画像の中で、終了をタップした行。画像が伸びても、この内容の位置。 */
    private int endTapRow = -1;
    private Bitmap endPage;
    /** ページの列が、開始から終了まで抜けも重なりもなくそろった。 */
    private boolean pagesChecked;
    /** 飛ばしたページを、列に入れられないままにした。 */
    private boolean pageGap;
    /** 渡す帯が、開始画面をすでに一度だけ含んでいる。 */
    private boolean stripsComplete;
    /** 重ならない画面を残したまま、飛ばした画面を戻って探している。 */
    private boolean fillingGap;
    /** 開始まで、区間を飛ばさず戻れた。 */
    private boolean chainClosed;
    /** 重ならなかった画面。捨てずに持っておく。 */
    private Bitmap apartBmp;
    private int[] apartSlots = new int[0];
    private int[] apartTops = new int[0];
    private int[] apartBots = new int[0];
    /** その画面の直前にあった画面。戻ってここへ着くまで先へ進まない。 */
    private Bitmap gapPrevBmp;
    /** 次に読む塊を、この位置の区間として挟む。負なら通常の対応。 */
    private int forcedAt = -1;
    private boolean openGapAfter;
    /** 撮影で戻る向き。-1 は開始側、1 は終了側。0 はまだ置かない。 */
    private int captureStep;
    /** 今の画面は、直前の画面と内容が違う。 */
    private boolean captureMoved;
    /** 高さが同じ別のページが、同じ位置に見えているだけ。 */
    private boolean rejectStillPlace;
    /** 開始の画面で対応した区間。開始へ戻ったとき、ここに戻す。 */
    private int[] startSlots = new int[0];
    private boolean pendingEnd;
    private int pendingN;
    private int pendingIndex = -1;
    private int pendingRowCount = -1;
    private int[] pendingTops = new int[0];
    private int[] pendingBots = new int[0];
    private String[] pendingKeys = new String[0];
    private int[] pendingRows = new int[0];
    private int[] pendingChild = new int[0];
    private String[] shotPlan;
    private int[] shotHeights;
    private int shotStartBlock = -1;
    private int[] shotLastTops = new int[0];
    private int[] shotLastBots = new int[0];
    private int[] shotLastSlots = new int[0];
    private boolean shotPlanByChild;
    private boolean haveShotPlan;
    private int[] contentTops = new int[0];
    private int[] contentBottoms = new int[0];
    private int contentPlanPage = -1;
    private int pageStep;
    private int pageHeld = -1;
    /** sectionPrev の、この行から下はもう画像に入っている。画面の高さなら、まだ1行も入っていない。 */
    private int savedFromRow;
    private boolean pageLowerIsEnd;
    private int[] pageRoute = new int[0];
    /** 経路の各ページの内容を残したか。先頭は開始タップの画面なので、ここには含めない。 */
    private boolean[] routeCaptured = new boolean[0];
    /** 開始より後の各ページの画面。印ではなく、そのページの画像。 */
    private Bitmap[] pageShots;
    /** 1 は重なりを測って閉じた。2 は上端の行が隣に無いと確かめて閉じた。 */
    private int[] pageHow;
    /** そのページを、上から下まで抜けなく残したか。閉じ方の印とは別。 */
    private boolean[] pageFull;
    /** そのページの切れ端が、すべて測った重なりで足されているか。 */
    private boolean[] pageMeasured;
    /** 今のページの中で、測れない移動があった。 */
    private boolean heldTorn;
    /** 今のページの中で、測って足した移動の回数。 */
    private int heldMoves;
    /** このページに入ったとき、測った境から始まっている。 */
    private boolean heldFromBottom;
    /** 開始ページに、開始タップの画面より手前から入った。その間も残す。 */
    private boolean startNeedsBridge;
    /** その続きが、測った境で開始タップの画面まで届いた。 */
    private boolean bridgeReachedStart;
    private int routePos;
    private int scrollAtStart = -1;
    private int scrollAtEnd = -1;
    private int coveredFrom;
    private int filledTo;
    private boolean coverDown;
    private int docStart;
    private int docEnd;
    private int pageBottomStart;
    private int stepBudget;
    private int stepFailures;
    private Bitmap sectionStartBmp;
    private int[] sectionStartSig;
    private int sectionToken;
    private int sectionSteps;
    private int[] sectionEndSig;
    private Bitmap sectionEndBmp;
    private Bitmap sectionPrev;
    private int gestureSpan;
    private final java.util.ArrayList<Bitmap> sectionStrips = new java.util.ArrayList<>();
    /** 開始ページの保存が終わるまで、ページはスクロールさせない。 */
    private boolean anchorPending;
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
        stopWatchingTouches();
        applyRunningState();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED && rangeMode) {
            int fromIndex = event.getFromIndex();
            int scrollY = event.getScrollY();
            int scrollMax = event.getMaxScrollY();
            if (sectionSurveying) surveyTick++;
            // getScrollDeltaY() の -1 は、距離が分からない印。移動量としては足さない。
            int delta = event.getScrollDeltaY();
            boolean known = delta != -1 && delta != 0;
            int from = event.getFromIndex();
            int item = 0;
            if (!known && from >= 0 && notedFrom >= 0 && from != notedFrom) {
                item = from > notedFrom ? 1 : -1;
            }
            if (from >= 0) notedFrom = from;
            if (!known && item == 0) {
                int y = event.getScrollY();
                int max = event.getMaxScrollY();
                if (max > 0 && y >= 0 && y <= max && lastFingerScrollY >= 0 && y != lastFingerScrollY) {
                    item = y > lastFingerScrollY ? 1 : -1;
                    lastFingerDir = item;
                }
                if (max > 0 && y >= 0 && y <= max) lastFingerScrollY = y;
            }
            if (known) lastFingerDir = delta > 0 ? 1 : -1;
            if (sectionSurveying) surveyDelta = known ? Math.abs(delta) : -1;
            if (naturalScroll && rangeEndY < 0) {
                rangeScrolled = true;
                userScrolled = true;
                if (known) fingerTravel += delta > 0 ? 1 : -1;
                else if (item != 0) fingerTravel += item;
                if (visualPlan) {
                    int token = ++fingerTrack;
                    int gen = rangeGen;
                    main.postDelayed(() -> trackFingerPage(gen, token), 160);
                }
            }
        }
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
                        if (naturalScroll && rangeStartY >= 0) armEndPick();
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
        userScrolled = false;
        fingerTravel = 0;
        lastFingerScrollY = Integer.MIN_VALUE;
        notedFrom = -1;
        lastScrollFrom = -1;
        lastScrollCount = -1;
        lastScrollMax = -1;
        contentOffscreen = 0;
        visualPlan = false;
        sectionSigs = new int[0][];
        clearSectionThumbs();
        releaseSurveyFrames();
        surveyNet = 0;
        surveyExtentKnown = false;
        openDown = false;
        openUnverified = false;
        openFlipped = false;
        rawAtStart = Float.NaN;
        rawAtEnd = Float.NaN;
        sectionSpanTop = new int[0][];
        sectionSpanBot = new int[0][];
        sectionSpanCount = new int[0];
        sectionSurveying = false;
        surveyReachedTop = false;
        surveyReachedBottom = false;
        scrollAtStart = -1;
        scrollAtEnd = -1;
        scrollKind = SectionGrid.NONE;
        startKind = SectionGrid.NONE;
        endKind = SectionGrid.NONE;
        sectionPlanKind = SectionGrid.NONE;
        plannedSections = new int[0];
        coverDown = false;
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
        stopWatchingTouches();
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
        // 線を描く前のページを先頭コマにする。線はこのあと出して、出したままにする。
        captureCleanPage(0);
    }

    /** マークを出す前のページを、緑線の入っていない先頭コマとして残す。 */
    private void captureCleanPage(int tries) {
        if (!rangeMode || stitching) {
            setButtonShown(true);
            return;
        }
        final int gen = rangeGen;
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
                        Log.e(TAG, "clean page", ex);
                    } finally {
                        hb.close();
                    }
                    Bitmap keep = bmp;
                    boolean ok = saved;
                    main.post(() -> {
                        if (gen == rangeGen && keep != null) rememberSectionStart(keep);
                        else if (keep != null) keep.recycle();
                        presentRangeStart(gen, ok);
                    });
                });
            }

            @Override
            public void onFailure(int errorCode) {
                main.post(() -> {
                    if (gen == rangeGen && tries < 1
                            && errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        main.postDelayed(() -> captureCleanPage(tries + 1), 450);
                        return;
                    }
                    presentRangeStart(gen, false);
                });
            }
        });
    }

    private void presentRangeStart(int gen, boolean anchored) {
        if (gen != rangeGen || !rangeMode) {
            setButtonShown(true);
            return;
        }
        anchorSaved = anchored;
        sectionReadyMessage();
        if (sectionPlanKind == SectionGrid.PAGE || sectionPlanKind == SectionGrid.PIXEL
                || sectionPlanKind == SectionGrid.LIST) {
            showRangeStart(gen);
            return;
        }
        toast(getString(R.string.toast_range_reading));
        setButtonShown(true);
        beginDocumentSurvey(gen);
    }

    /** 区切りが済んで、開始画面が元のままのときだけ、開始を選べるようにする。 */
    private void showRangeStart(int gen) {
        if (gen != rangeGen || !rangeMode) {
            setButtonShown(true);
            return;
        }
        sectionSurveying = false;
        showMarkLayer(true);
        setButtonShown(true);
        setRangePhase(RANGE_START);
        toast(planToast());
    }

    private String planToast() {
        if (SectionGrid.indexed(sectionPlanKind) && plannedSections.length > 1) {
            return getString(R.string.toast_range_pages, plannedSections.length);
        }
        if (sectionPlanKind == SectionGrid.PIXEL && plannedSections.length > 1) {
            int count = Math.max(0, plannedSections.length - 1);
            return getString(R.string.toast_range_pages, count);
        }
        if (plannedSections.length > 2) {
            return getString(R.string.toast_range_blocks, Math.max(0, plannedSections.length - 1));
        }
        return getString(R.string.toast_range_tap_start);
    }

    /**
     * ページ番号も画素の位置も無い文書を、画面の内容で区切る。
     * 項目番号はページ番号にしない。開始の画像は取り替えない。
     * 印は、今の画面が開始の画像と一致してから出す。
     */
    private void beginDocumentSurvey(int gen) {
        if (sectionStartBmp == null) {
            showRangeStart(gen);
            return;
        }
        sectionSurveying = true;
        visualPlan = false;
        sectionSigs = new int[0][];
        surveyList.clear();
        clearSectionThumbs();
        surveyHere = -1;
        surveyPhase = 0;
        surveyMoves = 0;
        surveyStall = 0;
        surveyProbe = 0;
        surveyProbeSteps = 0;
        seekForward = false;
        seekSteps = 0;
        releaseSurveyFrames();
        if (surveyFar != null) {
            surveyFar.recycle();
            surveyFar = null;
        }
        readSurveyFrame(gen, 0, true);
    }

    private void readSurveyFrame(int gen, int waits, boolean initial) {
        if (gen != rangeGen || !rangeMode || !sectionSurveying) return;
        long heldAt = ProjectionService.heldTime();
        Bitmap frame = ProjectionService.copyHeld();
        if (frame == null && waits < 6) {
            main.postDelayed(() -> readSurveyFrame(gen, waits + 1, initial), 80);
            return;
        }
        if (initial) {
            noteSection(frame, false);
            holdSurveyFrame(frame);
            stepVisualSurvey(gen);
            return;
        }
        if ((frame == null || (surveySeenAt != 0 && heldAt == surveySeenAt)) && waits < 3) {
            if (frame != null) frame.recycle();
            main.postDelayed(() -> readSurveyFrame(gen, waits + 1, false), 40);
            return;
        }
        surveySeenAt = heldAt;
        if (surveyProbe > 0) onProbeFrame(gen, frame);
        else onSurveyFrame(gen, frame);
    }

    private void stepVisualSurvey(int gen) {
        if (gen != rangeGen || !rangeMode || !sectionSurveying) return;
        boolean forward = surveyPhase == 1;
        surveyDelta = -1;
        surveySeenAt = ProjectionService.heldTime();
        boolean acted = ContentSections.scrollOne(getRootInActiveWindow(), forward);
        if (!acted) {
            finishSurveyDirection(gen);
            return;
        }
        main.postDelayed(() -> readSurveyFrame(gen, 0, false), 50);
    }

    private void onSurveyFrame(int gen, Bitmap frame) {
        if (gen != rangeGen || !rangeMode || !sectionSurveying) {
            if (frame != null) frame.recycle();
            return;
        }
        boolean changed = frame != null && surveyLast != null && !samePicture(surveyLast, frame);
        if (frame == null || !changed) surveyStall++;
        else surveyStall = 0;
        if (frame != null && surveyFrame != null && !samePage(surveyFrame, frame)) {
            if (surveyDelta > Math.max(1, rangeScreenH) * 3 / 2) {
                beginProbe(gen, frame);
                return;
            }
            noteSection(frame, surveyPhase == 0);
            holdSurveyFrame(frame);
            surveyStall = 0;
            stepVisualSurvey(gen);
            return;
        }
        if (frame != null) {
            if (surveyLast != null && surveyLast != surveyFrame && surveyLast != sectionStartBmp) {
                surveyLast.recycle();
            }
            surveyLast = frame;
        }
        if (surveyStall >= 2) finishSurveyDirection(gen);
        else stepVisualSurvey(gen);
    }

    /** 1回で前の画面とつながらないところへ飛んだら、短い移動であいだを見る。 */
    private void beginProbe(int gen, Bitmap far) {
        if (surveyFar != null && surveyFar != far && surveyFar != surveyFrame && surveyFar != sectionStartBmp) {
            surveyFar.recycle();
        }
        surveyFar = far;
        surveyProbe = 1;
        surveyProbeSteps = 0;
        surveySpan = Math.max(dp(36), Math.max(1, rangeScreenH) / 4);
        scrollToward(gen, surveyPhase == 0);
    }

    /** 飛んだ先へ向かう。あいだの画面は順に区間へ入れ、飛んだ先も残す。 */
    private void onProbeFrame(int gen, Bitmap frame) {
        if (gen != rangeGen || !rangeMode || !sectionSurveying) {
            if (frame != null && frame != surveyFar) frame.recycle();
            return;
        }
        boolean onAnchor = frame != null && surveyFrame != null
                && (samePage(surveyFrame, frame) || samePicture(surveyFrame, frame));
        boolean onFar = frame != null && surveyFar != null
                && (samePicture(surveyFar, frame) || samePage(surveyFar, frame));
        boolean heldStill = frame == null || (surveyLast != null && samePicture(surveyLast, frame));
        if (onFar && frame != null && surveyFar != null && samePicture(surveyFar, frame)) {
            noteSection(frame, surveyPhase == 0);
            holdSurveyFrame(frame);
            if (surveyFar != null && surveyFar != surveyFrame && surveyFar != frame
                    && surveyFar != sectionStartBmp && !surveyFar.isRecycled()) {
                surveyFar.recycle();
            }
            surveyFar = null;
            surveyProbe = 0;
            surveyStall = 0;
            stepVisualSurvey(gen);
            return;
        }
        if (onFar) {
            if (frame != null && frame != surveyFar && frame != surveyFrame && frame != sectionStartBmp) {
                frame.recycle();
            }
            scrollToward(gen, surveyPhase == 1);
            return;
        }
        if (frame != null && !onAnchor && !heldStill) {
            noteSection(frame, surveyPhase == 0);
            holdSurveyFrame(frame);
            scrollToward(gen, surveyPhase == 1);
            return;
        }
        if (heldStill && surveySpan >= Math.max(1, rangeScreenH)) {
            if (frame != null && surveyFar != null && samePicture(surveyFar, frame)) {
                noteSection(frame, surveyPhase == 0);
                holdSurveyFrame(frame);
                if (surveyFar != frame && surveyFar != surveyFrame && surveyFar != sectionStartBmp
                        && !surveyFar.isRecycled()) {
                    surveyFar.recycle();
                }
                surveyFar = null;
                surveyProbe = 0;
                surveyStall = 0;
                stepVisualSurvey(gen);
                return;
            }
            if (surveyFar != null) noteSection(surveyFar, surveyPhase == 0);
            if (frame != null) {
                noteSection(frame, surveyPhase == 0);
                holdSurveyFrame(frame);
            } else if (frame != null && frame != surveyFar && frame != surveyFrame && frame != sectionStartBmp) {
                frame.recycle();
            }
            if (surveyFar != null && surveyFar != surveyFrame && surveyFar != frame
                    && surveyFar != sectionStartBmp && !surveyFar.isRecycled()) {
                surveyFar.recycle();
            }
            surveyFar = null;
            surveyProbe = 0;
            surveyStall = 0;
            stepVisualSurvey(gen);
            return;
        }
        surveySpan = Math.min(Math.max(1, rangeScreenH), surveySpan + Math.max(dp(24), rangeScreenH / 8));
        if (frame != null && frame != surveyFrame && frame != surveyFar && frame != sectionStartBmp) frame.recycle();
        scrollToward(gen, surveyPhase == 1);
    }

    private void scrollToward(int gen, boolean forward) {
        int span = Math.max(dp(36), surveySpan);
        surveySeenAt = ProjectionService.heldTime();
        scrollBy(forward, span, () -> readSurveyFrame(gen, 0, false));
    }

    /** 文書の端まで見た。先頭から順に区間を置き、そのあと開始画面へ戻る。 */
    private void finishSurveyDirection(int gen) {
        if (surveyPhase == 0) {
            surveyPhase = 1;
            surveyMoves = 0;
            surveyStall = 0;
            if (surveyFrame != null) noteSection(surveyFrame, true);
            else if (sectionStartBmp != null) noteSection(sectionStartBmp, true);
            stepVisualSurvey(gen);
            return;
        }
        seekSteps = 0;
        seekSeenEdge = 0;
        int home = sectionStartBmp == null ? -1 : findSig(ProjectionService.contentSignature(sectionStartBmp));
        if (home >= 0 && surveyHere >= 0) seekForward = surveyHere < home;
        else seekForward = false;
        seekHome(gen);
    }

    /** 上へ戻る途中は先頭へ、下へ進む途中は末尾へ足す。同じ画面は重ねない。 */
    private void noteSection(Bitmap frame, boolean above) {
        if (frame == null) return;
        int[] sig = ProjectionService.contentSignature(frame);
        int have = findSig(sig);
        if (have >= 0) {
            surveyHere = have;
            return;
        }
        Bitmap thumb = sectionThumb(frame);
        if (above) {
            surveyList.add(0, sig);
            sectionThumbs.add(0, thumb);
            surveyHere = 0;
        } else {
            surveyList.add(sig);
            sectionThumbs.add(thumb);
            surveyHere = surveyList.size() - 1;
        }
    }

    private Bitmap sectionThumb(Bitmap frame) {
        int w = 48;
        int h = Math.max(1, frame.getHeight() * w / Math.max(1, frame.getWidth()));
        if (frame.getWidth() == w && frame.getHeight() == h) return frame.copy(Bitmap.Config.ARGB_8888, false);
        return Bitmap.createScaledBitmap(frame, w, h, true);
    }

    private void clearSectionThumbs() {
        for (Bitmap thumb : sectionThumbs) {
            if (thumb != null && !thumb.isRecycled()) thumb.recycle();
        }
        sectionThumbs.clear();
    }

    private int findSig(int[] sig) {
        if (sig == null) return -1;
        for (int i = 0; i < surveyList.size(); i++) {
            int[] have = surveyList.get(i);
            if (have == null || have.length != sig.length) continue;
            int diff = 0;
            for (int p = 0; p < sig.length; p++) {
                if (Math.abs(sig[p] - have[p]) > 14) diff++;
            }
            if (diff < 6) return i;
        }
        return -1;
    }

    private void holdSurveyFrame(Bitmap frame) {
        if (surveyLast != null && surveyLast != surveyFrame && surveyLast != sectionStartBmp) surveyLast.recycle();
        surveyLast = frame;
        if (frame == null) return;
        if (surveyFrame != null && surveyFrame != frame && surveyFrame != sectionStartBmp) surveyFrame.recycle();
        surveyFrame = frame;
    }

    /**
     * 操作の回数ではなく、開始の画像と一致するまで戻す。
     * 一致する前に選択は始めない。戻れないという理由で選択は止めない。
     */
    private void seekHome(int gen) {
        if (gen != rangeGen || !rangeMode || !sectionSurveying) return;
        if (sectionStartBmp == null) return;
        surveySeenAt = 0;
        main.postDelayed(() -> lookHome(gen, 0), 40);
    }

    private void lookHome(int gen, int waits) {
        if (gen != rangeGen || !rangeMode || !sectionSurveying) return;
        long heldAt = ProjectionService.heldTime();
        Bitmap frame = ProjectionService.copyHeld();
        if ((frame == null || (surveySeenAt != 0 && heldAt == surveySeenAt)) && waits < 3) {
            if (frame != null) frame.recycle();
            main.postDelayed(() -> lookHome(gen, waits + 1), 40);
            return;
        }
        surveySeenAt = heldAt;
        if (frame != null && backHome(frame)) {
            int at = matchSection(frame);
            if (at >= 0) contentPlanPage = at;
            frame.recycle();
            adoptVisualPlan();
            showRangeStart(gen);
            return;
        }
        int nudge = frame == null || sectionStartBmp == null ? 0 : homeNudge(frame);
        if (nudge != 0) {
            seekForward = nudge < 0;
            seekSeenEdge = 0;
            if (surveyLast != null && surveyLast != frame && surveyLast != surveyFrame
                    && surveyLast != sectionStartBmp) {
                surveyLast.recycle();
            }
            surveyLast = frame;
            int span = Math.max(1, Math.min(Math.abs(nudge), Math.max(1, rangeScreenH) / 2));
            surveySeenAt = ProjectionService.heldTime();
            scrollBy(seekForward, span, () -> lookHome(gen, 0), true);
            return;
        }
        boolean stuck = seekSteps > 0 && surveyLast != null && (frame == null || samePicture(surveyLast, frame));
        if (stuck) {
            int edge = seekForward ? 1 : -1;
            if (seekSeenEdge != 0 && seekSeenEdge != edge) {
                seekSeenEdge = 0;
                boolean toward = homeIsForward(frame);
                boolean acted = ContentSections.scrollOne(getRootInActiveWindow(), toward);
                if (!acted) acted = ContentSections.scrollOne(getRootInActiveWindow(), !toward);
                if (frame != null && frame != surveyLast && frame != sectionStartBmp) frame.recycle();
                surveySeenAt = ProjectionService.heldTime();
                main.postDelayed(() -> lookHome(gen, 0), acted ? 80 : 160);
                return;
            } else {
                seekSeenEdge = edge;
                seekForward = !seekForward;
            }
        } else if (frame != null) {
            seekSeenEdge = 0;
            seekForward = homeIsForward(frame);
        }
        if (surveyLast != null && surveyLast != frame && surveyLast != surveyFrame && surveyLast != sectionStartBmp) {
            surveyLast.recycle();
        }
        surveyLast = frame;
        seekSteps++;
        int span = Math.max(dp(24), Math.min(dp(80), Math.max(1, rangeScreenH) / 8));
        surveySeenAt = ProjectionService.heldTime();
        scrollBy(seekForward, span, () -> lookHome(gen, 0));
    }

    /** 開始画像と同じ内容で、まだずれている画素。0 なら、この移動では寄せない。 */
    private int homeNudge(Bitmap now) {
        if (now == null || sectionStartBmp == null) return 0;
        if (!samePage(sectionStartBmp, now) && !samePicture(sectionStartBmp, now)) return 0;
        int[] band = buttonBand(sectionStartBmp);
        StitchMath.Shift rel = SectionPages.shift(sectionStartBmp, now, band[0], band[1]);
        if (rel == null || rel.ncc < 0.75 || rel.dy == 0) return 0;
        if (Math.abs(rel.dy) <= 4 || Math.abs(rel.dy) >= rangeScreenH) return 0;
        return rel.dy;
    }

    /** 今の画面が、保存した開始画面そのものか。 */
    private boolean backHome(Bitmap now) {
        if (now == null || sectionStartBmp == null) return false;
        if (picturesMatch(now)) return true;
        if (samePicture(sectionStartBmp, now)) return true;
        if (!samePage(sectionStartBmp, now)) return false;
        int[] band = buttonBand(sectionStartBmp);
        StitchMath.Shift rel = SectionPages.shift(sectionStartBmp, now, band[0], band[1]);
        return rel != null && Math.abs(rel.dy) <= 4 && rel.ncc >= 0.75;
    }

    /** 開始画面が、今の画面より下（文書の後ろ）にあるなら true。 */
    private boolean homeIsForward(Bitmap now) {
        if (now == null || sectionStartBmp == null) return seekForward;
        int[] band = buttonBand(sectionStartBmp);
        StitchMath.Shift rel = SectionPages.shift(sectionStartBmp, now, band[0], band[1]);
        if (rel != null && rel.ncc >= 0.35 && rel.dy != 0) return rel.dy < 0;
        return seekForward;
    }

    private boolean samePicture(Bitmap left, Bitmap right) {
        if (left == null || right == null) return false;
        int[] a = ProjectionService.contentSignature(left);
        int[] b = ProjectionService.contentSignature(right);
        return ProjectionService.samePage(a, b);
    }

    /** 画面の内容で切った区間を、開始から終了までの経路にする。 */
    private void adoptVisualPlan() {
        if (surveyList.isEmpty() && sectionStartBmp != null) noteSection(sectionStartBmp, false);
        sectionSigs = surveyList.toArray(new int[surveyList.size()][]);
        int n = Math.max(1, sectionSigs.length);
        if (sectionSigs.length == 0) {
            plannedSections = new int[]{0};
            n = 1;
        } else {
            plannedSections = SectionGrid.pagesBetween(0, sectionSigs.length - 1);
            n = sectionSigs.length;
        }
        sectionPlanKind = SectionGrid.PAGE;
        sectionPlanMin = 0;
        sectionPlanMax = n - 1;
        visualPlan = true;
        int home = sectionStartBmp == null ? -1 : matchSection(sectionStartBmp);
        contentPlanPage = home >= 0 ? home : 0;
        releaseSurveyFrames();
    }

    private void releaseSurveyFrames() {
        if (surveyLast != null && surveyLast != surveyFrame && surveyLast != sectionStartBmp
                && !surveyLast.isRecycled()) {
            surveyLast.recycle();
        }
        surveyLast = null;
        if (surveyFrame != null && surveyFrame != sectionStartBmp && !surveyFrame.isRecycled()) {
            surveyFrame.recycle();
        }
        surveyFrame = null;
    }

    private int matchSection(Bitmap frame) {
        if (frame == null || sectionSigs == null || sectionSigs.length == 0) return -1;
        int[] sig = ProjectionService.contentSignature(frame);
        int best = -1;
        int bestDiff = 6;
        for (int i = 0; i < sectionSigs.length; i++) {
            int[] have = sectionSigs[i];
            if (have == null || have.length != sig.length) continue;
            int diff = 0;
            for (int p = 0; p < sig.length; p++) {
                if (Math.abs(sig[p] - have[p]) > 14) diff++;
            }
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        if (best >= 0) return best;
        Bitmap live = sectionThumb(frame);
        int closest = -1;
        int closestDist = Integer.MAX_VALUE;
        int along = -1;
        for (int i = 0; i < sectionThumbs.size(); i++) {
            Bitmap thumb = sectionThumbs.get(i);
            if (thumb == null || thumb.isRecycled() || !samePage(thumb, live)) continue;
            int dist = Math.abs(i - Math.max(0, contentPlanPage));
            if (dist < closestDist) {
                closestDist = dist;
                closest = i;
            }
            if (lastFingerDir > 0 && i >= contentPlanPage && (along < 0 || i < along)) along = i;
            if (lastFingerDir < 0 && i <= contentPlanPage && (along < 0 || i > along)) along = i;
        }
        int chosen = lastFingerDir == 0 ? closest : (along >= 0 ? along : closest);
        if (chosen < 0) chosen = nearerSection(live);
        if (live != frame && !live.isRecycled()) live.recycle();
        return chosen;
    }

    /** どの区間ともはっきり重ならないとき、今の区間の隣で、いちばん重なる側。 */
    private int nearerSection(Bitmap live) {
        int best = -1;
        double bestNcc = 0.35;
        for (int i = 0; i < sectionThumbs.size(); i++) {
            Bitmap thumb = sectionThumbs.get(i);
            if (thumb == null || thumb.isRecycled()) continue;
            int[] band = buttonBand(thumb);
            StitchMath.Shift rel = SectionPages.shift(thumb, live, band[0], band[1]);
            if (rel != null && rel.ncc > bestNcc) {
                bestNcc = rel.ncc;
                best = i;
            }
        }
        return best;
    }

    private void trackFingerPage(int gen, int token) {
        if (gen != rangeGen || token != fingerTrack || !visualPlan || !rangeMode) return;
        Bitmap now = ProjectionService.copyHeld();
        if (now == null) return;
        int at = matchSection(now);
        if (at >= 0) contentPlanPage = at;
        now.recycle();
    }

    /**
     * 選択の前に、文書を区間に分ける。
     * ページ番号、または「3 / 50」のような表示は、1ページを1区間にする。
     * 画素の位置がある文書は、読めた先頭から末尾までを画面の高さで区切る。
     * どちらも無いときは、画面の内容が変わるところで区切り、開始画面に戻してから選ぶ。
     */
    private String sectionReadyMessage() {
        android.graphics.Rect bounds = screenBounds();
        ContentSections.Map blocks = ContentSections.read(getRootInActiveWindow(), bounds.width(), rangeScreenH);
        contentTops = blocks.tops;
        contentBottoms = blocks.bottoms;
        ContentSections.Mark mark = ContentSections.mark(getRootInActiveWindow(), rangeScreenH);
        contentOffscreen = blocks.offscreen;
        contentPlanPage = SectionGrid.indexed(mark.kind) ? mark.current : -1;
        plannedHeights = new int[0];
        adoptBlocks(blocks);
        startBlock = -1;
        startKey = null;
        endKey = null;
        sectionPlanMin = mark.min;
        sectionPlanMax = mark.max;
        if (SectionGrid.indexed(mark.kind) && mark.max > mark.min) {
            plannedSections = SectionGrid.pagesBetween(mark.min, mark.max);
            sectionPlanKind = mark.kind;
            return getString(R.string.toast_range_pages, plannedSections.length);
        }
        if (mark.kind == SectionGrid.PIXEL && mark.max > mark.min) {
            plannedSections = SectionGrid.pixelJoints(mark.min, mark.max, Math.max(1, rangeScreenH));
            sectionPlanKind = SectionGrid.PIXEL;
            rememberSectionEdges(plannedSections);
            int count = Math.max(0, plannedSections.length - 1);
            return getString(R.string.toast_range_pages, count);
        }
        int top = Integer.MAX_VALUE;
        int bot = Integer.MIN_VALUE;
        int blockCount = Math.min(contentTops.length, contentBottoms.length);
        for (int i = 0; i < blockCount; i++) {
            if (contentTops[i] < top) top = contentTops[i];
            if (contentBottoms[i] > bot) bot = contentBottoms[i];
        }
        if (blockCount > 1) {
            plannedSections = SectionGrid.blockEdges(0, top, bot, contentTops, contentBottoms);
            plannedHeights = new int[blockCount];
            for (int i = 0; i < blockCount; i++) {
                plannedHeights[i] = contentBottoms[i] - contentTops[i];
            }
            sectionPlanKind = SectionGrid.NONE;
            int count = Math.max(0, plannedSections.length - 1);
            if (count > 1) return getString(R.string.toast_range_blocks, count);
        }
        plannedSections = new int[0];
        plannedHeights = new int[0];
        sectionSpanTop = new int[0][];
        sectionSpanBot = new int[0][];
        sectionSpanCount = new int[0];
        sectionPlanKind = SectionGrid.NONE;
        return getString(R.string.toast_range_tap_start);
    }

    /**
     * 選択の前に、木にある塊を区間にする。
     * 文書の行番号が付いている塊は、その番号の位置に置く。
     * 行数だけ分かって中身が無い枠は足さない。
     */
    private void adoptBlocks(ContentSections.Map blocks) {
        int n = 0;
        if (blocks != null && blocks.tops != null && blocks.bottoms != null && blocks.keys != null) {
            n = Math.min(blocks.tops.length, Math.min(blocks.bottoms.length, blocks.keys.length));
        }
        contentTops = n == 0 || blocks.tops == null ? new int[0] : java.util.Arrays.copyOf(blocks.tops, n);
        contentBottoms = n == 0 || blocks.bottoms == null ? new int[0] : java.util.Arrays.copyOf(blocks.bottoms, n);
        planKeys = n == 0 || blocks.keys == null ? new String[0] : java.util.Arrays.copyOf(blocks.keys, n);
        int[] rows = blocks == null || blocks.rows == null ? new int[0] : blocks.rows;
        int rowCount = blocks == null ? -1 : blocks.rowCount;
        anchorSlot = -1;
        anchorTop = 0;
        anchorPitch = 0;
        planByChild = false;
        pendingEnd = false;
        captureStep = 0;
        captureMoved = false;
        notedFrom = -1;
        // 子の番号は、スクロールしても同じ塊だと確かめられないので、文書の位置にしない。
        if (absoluteRows(rows, n, rowCount)) {
            int max = 0;
            for (int i = 0; i < n; i++) if (rows[i] > max) max = rows[i];
            int total = Math.max(max + 1, rowCount > n ? rowCount : 0);
            if (total > 500) total = max + 1;
            if (total >= 1 && total <= 500) {
                String[] full = new String[total];
                for (int i = 0; i < n; i++) {
                    if (rows[i] < total) full[rows[i]] = planKeys[i];
                }
                planKeys = full;
            }
            lastSlots = new int[n];
            System.arraycopy(rows, 0, lastSlots, 0, n);
        } else {
            lastSlots = new int[n];
            for (int i = 0; i < n; i++) lastSlots[i] = i;
        }
        lastTops = new int[n];
        lastBots = new int[n];
        System.arraycopy(contentTops, 0, lastTops, 0, n);
        System.arraycopy(contentBottoms, 0, lastBots, 0, n);
    }

    private void rememberSectionEdges(int[] edges) {
        plannedSections = edges == null ? new int[0] : edges;
        int slots = Math.max(0, plannedSections.length - 1);
        sectionSpanTop = new int[slots][];
        sectionSpanBot = new int[slots][];
        sectionSpanCount = new int[slots];
        for (int i = 0; i < slots; i++) {
            sectionSpanTop[i] = new int[8];
            sectionSpanBot[i] = new int[8];
        }
    }

    private static Bitmap bitmapFromHardware(HardwareBuffer hb, ColorSpace cs) {
        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs);
        if (hw == null) return null;
        Bitmap copy = hw.copy(Bitmap.Config.ARGB_8888, false);
        hw.recycle();
        return copy;
    }

    private void onRangePoint(float rawY) {
        if (stitching) return;
        int y = Math.round(rawY);
        if (rangePhase == RANGE_START) {
            rangeStartY = y;
            rememberTapBlock(true, y);
            rememberScroll(true);
            // 開始は、このタップのときに見えている内容。開いたときの画面が残っていても取り替える。
            Bitmap held = ProjectionService.copyHeld();
            if (held != null) rememberSectionStart(held);
            if (!anchorSaved) {
                anchorSaved = ProjectionService.saveHeldWithoutStartLine(y, rangeScreenH);
            }
            anchorPending = false;
            needStartFrame = false;
            if (marks != null) {
                marks.setAlpha(1f);
                marks.setStart(y);
            }
            if (markLabel != null) {
                markLabel.setAlpha(1f);
                markLabel.setText(R.string.range_hint_end);
            }
            setButtonShown(true);
            setRangePhase(RANGE_END);
            final int gen = rangeGen;
            main.post(() -> {
                if (gen == rangeGen && rangeMode && rangePhase == RANGE_END && rangeEndY < 0) {
                    releaseForFingerScroll();
                }
            });
            return;
        }
        if (rangePhase == RANGE_END) {
            ProjectionService.setAcceptFrames(false);
            stopWatchingTouches();
            naturalScroll = false;
            naturalGen++;
            rangeEndY = y;
            rememberTapBlock(false, y);
            rememberScroll(false);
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

    /** 開始と終了の線を見せたまま、すでに撮ったページをつなぐ。ここで線もボタンも消さない。 */
    private void scheduleEndPreview() {
        final int token = ++previewToken;
        main.postDelayed(() -> {
            if (token != previewToken || !rangeMode || stitching || rangeEndY < 0) return;
            beginSectionPrint();
        }, MARK_PREVIEW_MS);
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
        clearSectionBitmaps();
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
        stopWatchingTouches();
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
     * 線とボタンは出したまま。終了は、そのページの上のタップ。
     */
    private void releaseForFingerScroll() {
        if (anchorPending) return;
        if (!rangeMode || stitching || rangePhase != RANGE_END || rangeEndY >= 0) return;
        naturalScroll = true;
        capturingScroll = true;
        lastScrollMotion = 0;
        final int gen = ++naturalGen;
        if (marks != null) {
            marks.setAlpha(1f);
            marks.setStart(rangeStartY);
        }
        if (markLabel != null) {
            markLabel.setAlpha(1f);
            markLabel.setText(R.string.range_hint_end);
        }
        setButtonShown(true);
        setMarkTouchable(false);
        ProjectionService.watchForChange();
        ProjectionService.setAcceptFrames(false);
        toast(getString(R.string.toast_range_scroll_button));
        pumpFingerScroll(gen);
    }

    private void pumpFingerScroll(int gen) {
        if (gen != naturalGen || !naturalScroll || !rangeMode || stitching) return;
        if (ProjectionService.consumeContentChange()) {
            rangeScrolled = true;
            userScrolled = true;
            lastScrollMotion = SystemClock.uptimeMillis();
        }
        main.postDelayed(() -> pumpFingerScroll(gen), 80);
    }

    /** 探索モードと、タッチを消費する監視は付けない。残っていたら消す。 */
    private void stopWatchingTouches() {
        clearTouchFlags();
    }

    private void clearTouchFlags() {
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) return;
            boolean exploration = (info.flags & AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) != 0;
            boolean motion = info.getMotionEventSources() != 0;
            if (!exploration && !motion) return;
            info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
            info.setMotionEventSources(0);
            setServiceInfo(info);
        } catch (RuntimeException ex) {
            Log.w(TAG, "stop watching", ex);
        }
    }

    /** スクロールを止め、ページ上の終了位置をそのままタップできるようにする。 */
    private void armEndPick() {
        if (!rangeMode || stitching || rangeStartY < 0) return;
        naturalScroll = false;
        naturalGen++;
        capturingScroll = false;
        ProjectionService.setAcceptFrames(false);
        setMarkTouchable(true);
        if (marks != null) {
            marks.setAlpha(1f);
            marks.setStart(rangeStartY);
        }
        if (markLabel != null) {
            markLabel.setAlpha(1f);
            markLabel.setText(R.string.toast_range_arm_end);
        }
        setButtonShown(true);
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

    private void rememberSectionStart(Bitmap bmp) {
        if (sectionStartBmp != null && sectionStartBmp != bmp) sectionStartBmp.recycle();
        sectionStartBmp = bmp;
        sectionStartSig = ProjectionService.contentSignature(bmp);
    }

    private void clearSectionBitmaps() {
        sectionToken++;
        if (sectionStartBmp != null) {
            sectionStartBmp.recycle();
            sectionStartBmp = null;
        }
        sectionStartSig = null;
        sectionEndSig = null;
        if (sectionEndBmp != null) {
            sectionEndBmp.recycle();
            sectionEndBmp = null;
        }
        if (sectionPrev != null && sectionPrev != sectionStartBmp) {
            sectionPrev.recycle();
            sectionPrev = null;
        }
        sectionPrev = null;
        clearPageWalk();
        releaseGap();
        for (Bitmap b : sectionStrips) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
        sectionStrips.clear();
        if (pageShots != null) {
            for (Bitmap shot : pageShots) {
                if (shot != null && !shot.isRecycled()) shot.recycle();
            }
            pageShots = null;
        }
    }

    /**
     * 選択の前に覚えた区間を、開始タップから終了タップまで1枚にする。
     * ページ番号は画素の行にしない。速い指のスクロールではつながない。
     */
    private void beginSectionPrint() {
        if (stitching) return;
        stitching = true;
        stopWatchingTouches();
        naturalScroll = false;
        naturalGen++;
        setMarkTouchable(false);
        concealVisuals();
        toast(getString(R.string.toast_range_sections));
        setStatus(ButtonAppearance.STATUS_WORKING);
        final int token = ++sectionToken;
        sectionSteps = 0;
        sectionStrips.clear();
        pageRoute = new int[0];
        routeCaptured = new boolean[0];
        pageShots = null;
        pageHow = null;
        main.postDelayed(() -> {
            if (token != sectionToken || !rangeMode) return;
            sectionEndBmp = ProjectionService.copyHeld();
            sectionEndSig = sectionEndBmp == null ? null : ProjectionService.contentSignature(sectionEndBmp);
            if (sectionStartBmp == null || sectionEndBmp == null) {
                abandonSection(token);
                return;
            }
            // スクロール通知が漏れても、画面か位置が違えば1画面の切り抜きにしない。
            if (sameView(sectionEndBmp)) {
                deliverSectionImage(token, true);
                return;
            }
            if (ruledRange() && beginRuled(token)) return;
            beginOpen(token);
        }, 200);
    }

    private void rememberScroll(boolean start) {
        ContentSections.Mark mark = markNow();
        float raw = ContentSections.rawCurrent(getRootInActiveWindow());
        if (start) {
            startKind = mark.kind;
            scrollAtStart = mark.kind == SectionGrid.NONE ? -1 : mark.current;
            rawAtStart = raw;
        } else {
            endKind = mark.kind;
            scrollAtEnd = mark.kind == SectionGrid.NONE ? -1 : mark.current;
            rawAtEnd = raw;
        }
    }

    /** ページ番号の表示を先に使い、無いときは選択前に覚えた列と、今のスクロール位置を使う。 */
    private ContentSections.Mark markNow() {
        ContentSections.Mark mark = ContentSections.mark(getRootInActiveWindow(), rangeScreenH);
        if (mark.kind != SectionGrid.NONE) return mark;
        return livePlanMark();
    }

    private ContentSections.Mark livePlanMark() {
        if (visualPlan && contentPlanPage >= sectionPlanMin && contentPlanPage <= sectionPlanMax) {
            return new ContentSections.Mark(SectionGrid.PAGE, contentPlanPage, sectionPlanMin, sectionPlanMax);
        }
        return new ContentSections.Mark(SectionGrid.NONE, -1, 0, 0);
    }

    /** 開始と終了で読んだ種別で判定する。ページ番号が違うなら同じ画面にしない。 */
    private boolean sameView(Bitmap end) {
        if (ruledRange()) {
            if (!SectionGrid.samePlace(startKind, scrollAtStart, scrollAtEnd)) return false;
            if (SectionGrid.indexed(startKind)) return picturesMatch(end);
            return true;
        }
        return picturesMatch(end);
    }

    private boolean picturesMatch(Bitmap end) {
        if (sectionStartBmp == null || end == null) return false;
        int[] band = buttonBand(sectionStartBmp);
        StitchMath.Shift rel = SectionPages.shift(sectionStartBmp, end, band[0], band[1]);
        return rel != null && rel.unchanged;
    }

    private boolean ruledRange() {
        return startKind != SectionGrid.NONE && startKind == endKind
                && scrollAtStart >= 0 && scrollAtEnd >= 0;
    }

    /**
     * 選択前に覚えた区間で、開始から終了までを足す。
     * ページ番号のときは番号を追い、画素のときだけ行の位置を使う。
     * @return この方法で撮影を始めたとき true
     */
    private boolean beginRuled(int token) {
        if (sectionStartBmp == null || sectionEndBmp == null) return false;
        if (SectionGrid.indexed(startKind) && startKind == sectionPlanKind) {
            return beginPages(token);
        }
        if (startKind != SectionGrid.PIXEL || sectionPlanKind != SectionGrid.PIXEL) return false;
        scrollKind = SectionGrid.PIXEL;
        int h = Math.max(1, rangeScreenH);
        pageBottomStart = SectionGrid.bottom(scrollKind, scrollAtStart, h);
        docStart = SectionGrid.point(scrollKind, scrollAtStart, rangeStartY, h);
        docEnd = SectionGrid.point(scrollKind, scrollAtEnd, rangeEndY, h);
        if (docEnd < docStart) {
            int startTop = SectionGrid.top(scrollKind, scrollAtStart, h);
            if (docEnd >= startTop) {
                deliverSectionImage(token, true);
                return true;
            }
            coverDown = true;
        }
        if (coverDown) {
            int startTop = SectionGrid.top(scrollKind, scrollAtStart, h);
            int endTop = SectionGrid.top(SectionGrid.PIXEL, scrollAtEnd, h);
            int from = Math.max(endTop, docEnd);
            int to = Math.min(endTop + h, startTop);
            if (to > from) placeSections(sectionEndBmp, endTop, from, to, false);
            coveredFrom = endTop;
            filledTo = to > from ? Math.min(startTop, to) : docEnd;
            if (filledTo >= startTop) {
                appendStartCap();
                deliverSectionImage(token, false);
                return true;
            }
            stepBudget = SectionGrid.budget(docStart - coveredFrom, h);
            stepFailures = 0;
            sectionSteps = 0;
            gestureSpan = Math.max(dp(48), h * 35 / 100);
            if (sectionEndBmp != null) holdPrev(sectionEndBmp);
            stepTowardStart(token);
            return true;
        }
        if (docEnd <= pageBottomStart) {
            // 終了タップは開始ページの中にある。終了より下は入れない。
            rangeEndY = docEnd - SectionGrid.top(scrollKind, scrollAtStart, h);
            deliverSectionImage(token, true);
            return true;
        }
        int endTop = SectionGrid.top(scrollKind, scrollAtEnd, h);
        int from = Math.max(endTop, pageBottomStart);
        int to = Math.min(endTop + h, docEnd);
        if (to > from) placeSections(sectionEndBmp, endTop, from, to, false);
        coveredFrom = Math.max(endTop, pageBottomStart);
        if (coveredFrom <= pageBottomStart) {
            deliverSectionImage(token, false);
            return true;
        }
        stepBudget = SectionGrid.budget(coveredFrom - pageBottomStart, h);
        stepFailures = 0;
        sectionSteps = 0;
        gestureSpan = Math.max(dp(48), h * 35 / 100);
        if (sectionEndBmp != null) holdPrev(sectionEndBmp);
        stepTowardStart(token);
        return true;
    }

    /**
     * 覚えてあるページを、終了から開始へ戻しながらつなぐ。
     * 画面全体は足さない。重なりが測れた分だけ足し、ページの中も進んだ分は残す。
     */
    private boolean beginPages(int token) {
        int[] pages = SectionGrid.slicePages(plannedSections, scrollAtStart, scrollAtEnd);
        if (pages.length == 0) return false;
        if (pages.length <= 1 && picturesMatch(sectionEndBmp)) {
            deliverSectionImage(token, true);
            return true;
        }
        scrollKind = startKind;
        heldFromBottom = true;
        startNeedsBridge = false;
        bridgeReachedStart = false;
        pageRoute = pages;
        routeCaptured = new boolean[pages.length];
        pageShots = new Bitmap[pages.length];
        pageHow = new int[pages.length];
        pageFull = new boolean[pages.length];
        pageMeasured = new boolean[pages.length];
        heldTorn = false;
        heldMoves = 0;
        routePos = pages.length - 1;
        pageHeld = scrollAtEnd;
        pageStep = scrollAtEnd > scrollAtStart ? -1 : scrollAtEnd < scrollAtStart ? 1 : 0;
        pageLowerIsEnd = true;
        if (pageStep > 0) coverDown = true;
        holdPrev(sectionEndBmp);
        stepBudget = Math.min(1500, Math.max(80, Math.max(1, pages.length) * 16));
        stepFailures = 0;
        sectionSteps = 0;
        gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
        stepPage(token);
        return true;
    }

    private void stepPage(int token) {
        if (token != sectionToken || !rangeMode) return;
        if (sectionPrev == null) {
            abandonSection(token);
            return;
        }
        if (sectionSteps >= stepBudget) {
            abandonSection(token);
            return;
        }
        sectionSteps++;
        scrollBy(pageStep > 0, gestureSpan, () -> acceptPage(token));
    }

    private void acceptPage(int token) {
        if (token != sectionToken || !rangeMode || sectionPrev == null) return;
        Bitmap earlier = ProjectionService.copyHeld();
        if (earlier != null && visualPlan) {
            int at = matchSection(earlier);
            if (at >= 0) contentPlanPage = at;
        }
        ContentSections.Mark now = markNow();
        if (now.kind != scrollKind || earlier == null) {
            if (earlier != null) earlier.recycle();
            missPage(token);
            return;
        }
        int index = now.current;
        int jumped = index - pageHeld;
        boolean skipped = pageStep < 0 ? jumped < -1 : pageStep > 0 ? jumped > 1 : jumped != 0;
        if (skipped || !onRememberedRoute(index)) {
            earlier.recycle();
            recoverPage(token);
            return;
        }
        StitchMath.Edge edge = pageStep > 0
                ? SectionPages.pageEdge(sectionPrev, earlier)
                : SectionPages.pageEdge(earlier, sectionPrev);
        int h = sectionPrev.getHeight();
        if (!edge.matched && pageStep > 0) {
            StitchMath.Edge rows = SectionPages.exclusive(earlier, sectionPrev);
            if (rows.matched && rows.dy > 4 && rows.dy < earlier.getHeight()) {
                commitLowerTail(earlier, rows.dy, index);
                pageLowerIsEnd = false;
                advanceHeld(index, true);
                if (index == scrollAtStart && tryFinishAtStart(token, earlier, false)) {
                    if (earlier != sectionStartBmp && earlier != sectionEndBmp) earlier.recycle();
                    return;
                }
                int saved = earlier.getHeight() - rows.dy;
                holdPrev(earlier);
                savedFromRow = saved;
                stepFailures = 0;
                gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
                stepPage(token);
                return;
            }
            StitchMath.Edge joint = SectionPages.junction(earlier, sectionPrev);
            if (joint.matched && joint.dy > 4 && joint.dy < earlier.getHeight()) {
                commitLowerTail(earlier, joint.dy, index);
                pageLowerIsEnd = false;
                advanceHeld(index, true);
                if (index == scrollAtStart && tryFinishAtStart(token, earlier, false)) {
                    if (earlier != sectionStartBmp && earlier != sectionEndBmp) earlier.recycle();
                    return;
                }
                int saved = earlier.getHeight() - joint.dy;
                holdPrev(earlier);
                savedFromRow = saved;
                stepFailures = 0;
                gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
                stepPage(token);
                return;
            }
        } else if (!edge.matched) {
            StitchMath.Edge joint = SectionPages.junction(sectionPrev, earlier);
            if (joint.matched && joint.dy > 4 && joint.dy < h) edge = joint;
            else if (!joint.matched) {
                StitchMath.Edge rows = SectionPages.exclusive(sectionPrev, earlier);
                if (rows.matched && rows.dy > 4 && rows.dy < h) edge = rows;
            }
        }
        if (edge.matched && edge.dy > 4 && edge.dy < h) {
            if (startNeedsBridge && pageHeld == scrollAtStart && savedFromRow == 0 && pageStep < 0) {
                prependNewTop(earlier, edge.dy);
            } else {
                boolean committed = commitPageJoin(sectionPrev, edge.dy, true, pageLowerIsEnd);
                boolean stillEnd = pageLowerIsEnd && !committed;
                if (!stillEnd) pageLowerIsEnd = false;
            }
            pageLowerIsEnd = false;
            advanceHeld(index, true);
            if (startNeedsBridge && index == scrollAtStart && onStartScreen(earlier)) {
                bridgeReachedStart = true;
            }
            if (index == scrollAtStart && tryFinishAtStart(token, earlier, false)) {
                if (earlier != sectionStartBmp && earlier != sectionEndBmp) earlier.recycle();
                return;
            }
            holdPrev(earlier);
            if (startNeedsBridge && pageHeld == scrollAtStart && pageStep < 0) savedFromRow = 0;
            stepFailures = 0;
            gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
            stepPage(token);
            return;
        }
        if (startNeedsBridge && index == pageHeld) heldTorn = true;
        if (Math.abs(index - pageHeld) == 1) {
            // 番号が隣へ変わったこと自体が境。重ならないページも、順につなぐ。
            commitNumberedBoundary(sectionPrev, earlier);
            pageLowerIsEnd = false;
            advanceHeld(index, false);
            if (index == scrollAtStart && !onStartScreen(earlier)) {
                startNeedsBridge = true;
                commitArrivedOnHeld(earlier, sectionPrev);
                holdPrev(earlier);
                savedFromRow = 0;
                stepFailures = 0;
                gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
                stepPage(token);
                return;
            }
            if (index == scrollAtStart) {
                if (!tryFinishAtStart(token, earlier, false)) deliverSectionImage(token, false);
                if (earlier != sectionStartBmp && earlier != sectionEndBmp) earlier.recycle();
                return;
            }
            holdPrev(earlier);
            stepFailures = 0;
            gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
            stepPage(token);
            return;
        }
        earlier.recycle();
        scrollBy(pageStep <= 0, gestureSpan, () -> missPage(token));
    }

    /**
     * 隣り合うページの境目を確かめる。
     * 重ならないと閉じたのに境が同じなら、保存しない。
     * 重なりを測って閉じたのに境が残っていれば、その行を下のページから外す。
     * @return 境が矛盾しているとき false
     */
    private boolean trimPageSeams() {
        if (pageShots == null) return true;
        if (!coverDown && pageShots.length > 0 && pageShots[0] != null && sectionStartBmp != null) {
            int shared = SectionPages.sharedEdge(sectionStartBmp, pageShots[0], true);
            if (!dropSharedTop(0, shared)) return false;
        }
        if (coverDown && pageShots.length > 0 && pageShots[0] != null && sectionStartBmp != null) {
            int h = sectionStartBmp.getHeight();
            int tap = rangeScreenH <= 0 ? rangeStartY : rangeStartY * h / Math.max(1, rangeScreenH);
            tap = Math.max(1, Math.min(tap, h));
            Bitmap cap = SectionPages.crop(sectionStartBmp, 0, tap);
            int shared = SectionPages.sharedEdge(pageShots[0], cap, true);
            cap.recycle();
            if (shared > 0) {
                Bitmap old = pageShots[0];
                if (shared >= old.getHeight()) return false;
                pageShots[0] = SectionPages.crop(old, 0, old.getHeight() - shared);
                if (old != pageShots[0]) old.recycle();
            }
        }
        int n = pageShots.length;
        for (int i = 1; i < n; i++) {
            Bitmap upper = coverDown ? pageShots[i] : pageShots[i - 1];
            Bitmap lower = coverDown ? pageShots[i - 1] : pageShots[i];
            if (upper == null || lower == null) continue;
            int shared = SectionPages.sharedEdge(upper, lower, true);
            if (shared <= 0) continue;
            int slot = coverDown ? i - 1 : i;
            if (!dropSharedTop(slot, shared)) return false;
        }
        return true;
    }

    /**
     * 上方向の範囲で、開始画面そのものを離れるときは、開始タップより下を残さない。
     * 開始画面でないフレームは、そのまま返す。
     */
    private Bitmap withoutBelowTap(Bitmap frame, Bitmap crop, int top, int bot) {
        if (!coverDown || frame == null || crop == null || sectionStartBmp == null) return crop;
        if (pageHeld != scrollAtStart) return crop;
        if (frame != sectionStartBmp && !picturesMatch(frame)) return crop;
        int tap = rangeScreenH <= 0 ? rangeStartY : rangeStartY * frame.getHeight() / Math.max(1, rangeScreenH);
        tap = Math.max(0, Math.min(tap, frame.getHeight()));
        if (top >= tap) {
            if (!crop.isRecycled()) crop.recycle();
            return null;
        }
        if (bot <= tap) return crop;
        Bitmap cut = SectionPages.crop(frame, top, tap);
        if (!crop.isRecycled()) crop.recycle();
        return cut;
    }

    /** 下のページの上端から、上のページと重なっている行を外す。全部重なるなら false。 */
    private boolean dropSharedTop(int slot, int shared) {
        if (pageShots == null || slot < 0 || slot >= pageShots.length) return true;
        Bitmap lower = pageShots[slot];
        if (lower == null || shared <= 0) return true;
        if (shared >= lower.getHeight()) return false;
        Bitmap trimmed = SectionPages.crop(lower, shared, lower.getHeight());
        pageShots[slot] = trimmed;
        if (lower != trimmed && !lower.isRecycled()) lower.recycle();
        return true;
    }

    /** いまのページの内容を、経路のそのページとして残す。 */
    private void markPageHeld() {
        if (pageRoute == null || routeCaptured == null) return;
        int n = Math.min(pageRoute.length, routeCaptured.length);
        for (int i = 0; i < n; i++) {
            if (pageRoute[i] == pageHeld) routeCaptured[i] = true;
        }
    }

    /**
     * 開始より後の各ページは、上から下まで残してあること。
     * 閉じ方の印だけでは残したことにしない。
     * 開始ページの続きは、測った重なりだけで足してあるときだけ使う。
     */
    private boolean laterPagesKept() {
        if (pageRoute == null || pageShots == null || pageFull == null) return false;
        int n = Math.min(pageRoute.length, Math.min(pageShots.length, pageFull.length));
        for (int i = 1; i < n; i++) {
            Bitmap shot = pageShots[i];
            if (shot == null || shot.isRecycled() || shot.getHeight() < 1 || !pageFull[i]) return false;
        }
        if (startNeedsBridge) {
            Bitmap bridge = pageShots.length > 0 ? pageShots[0] : null;
            if (bridge == null || bridge.isRecycled() || bridge.getHeight() < 1 || !bridgeReachedStart) {
                return false;
            }
        } else if (pageShots.length > 0 && pageShots[0] != null) {
            boolean measured = pageMeasured != null && pageMeasured.length > 0 && pageMeasured[0];
            if (!pageFull[0] && !measured) return false;
        }
        return true;
    }

    /**
     * 隣の区間へ移るとき、上端まで届いていて、終了以外は下端から始まっていれば残す。
     * 終了区間は、上端から終了タップまでが揃っているときだけ残す。短いことだけでは残さない。
     */
    private void markLeaving(boolean leaveMeasured) {
        if (pageFull == null || pageShots == null || pageRoute == null) return;
        int slot = -1;
        for (int i = 0; i < pageRoute.length; i++) {
            if (pageRoute[i] == pageHeld) {
                slot = i;
                break;
            }
        }
        if (slot < 0 || slot >= pageFull.length || slot >= pageShots.length) return;
        Bitmap shot = pageShots[slot];
        boolean shotOk = shot != null && !shot.isRecycled() && shot.getHeight() >= 1;
        boolean measured = pageMeasured != null && slot < pageMeasured.length && pageMeasured[slot];
        // 隣の番号へ出たことが境。重なりが無くても届いたとする。区間の中に抜けがあるときだけ残さない。
        boolean fromTop = shotOk && !heldTorn && (heldMoves == 0 || measured || leaveMeasured);
        if (!fromTop) {
            pageFull[slot] = false;
            return;
        }
        if (pageHeld == scrollAtEnd) {
            pageFull[slot] = true;
            return;
        }
        pageFull[slot] = heldFromBottom;
    }

    /** ページを移す。隣の番号へ出たとき、その区間の端まで届いたとみなす。 */
    private void advanceHeld(int index, boolean leaveMeasured) {
        if (index == pageHeld) {
            if (leaveMeasured) heldMoves++;
            else heldTorn = true;
            return;
        }
        markPageHeld();
        markLeaving(leaveMeasured);
        heldFromBottom = true;
        heldTorn = false;
        heldMoves = 0;
        if (routePos > 0) routePos--;
        pageHeld = index;
    }

    /** 指定したページの分として、切った画像を上から下へ残す。 */
    private void putPagePiece(int page, Bitmap crop, boolean prepend, int how) {
        if (!SectionGrid.indexed(scrollKind) || crop == null || pageShots == null || pageRoute == null) return;
        int slot = -1;
        for (int i = 0; i < pageRoute.length; i++) {
            if (pageRoute[i] == page) {
                slot = i;
                break;
            }
        }
        if (slot < 0 || slot >= pageShots.length) return;
        Bitmap copy = crop.copy(Bitmap.Config.ARGB_8888, false);
        if (copy == null) return;
        Bitmap prev = pageShots[slot];
        if (prev == null) {
            pageShots[slot] = copy;
            if (pageHow != null && slot < pageHow.length) pageHow[slot] = how;
            if (pageMeasured != null && slot < pageMeasured.length) pageMeasured[slot] = how == 1;
            return;
        }
        if (how != 1) heldTorn = true;
        if (pageMeasured != null && slot < pageMeasured.length && how != 1) pageMeasured[slot] = false;
        if (pageFull != null && slot < pageFull.length && how != 1) pageFull[slot] = false;
        if (pageHow != null && slot < pageHow.length) {
            if (how != 1) pageHow[slot] = 0;
            else if (pageHow[slot] != 2) pageHow[slot] = 1;
        }
        Bitmap top = prepend ? copy : prev;
        Bitmap bottom = prepend ? prev : copy;
        Bitmap merged = SectionPages.stack(java.util.Arrays.asList(top, bottom));
        if (merged == null) {
            copy.recycle();
            return;
        }
        if (top != prev && top != copy) top.recycle();
        if (bottom != prev && bottom != copy) bottom.recycle();
        if (prev != merged) prev.recycle();
        if (copy != merged && !copy.isRecycled()) copy.recycle();
        pageShots[slot] = merged;
    }

    /** 下の画面の、上の画面に無い行だけを足す。 */
    private void commitLowerTail(Bitmap lower, int dy, int page) {
        if (lower == null) return;
        int h = lower.getHeight();
        int top = Math.max(0, h - dy);
        int bot = h;
        if (bot - top < 1) return;
        if (coverDown && page == scrollAtStart) return;
        Bitmap crop = SectionPages.crop(lower, top, bot);
        sectionStrips.add(crop);
        putPagePiece(page, crop, false, 1);
    }

    /**
     * 番号が隣へ変わった境。重なりがあればその行だけ外し、無ければ区間を順につなぐ。
     */
    private void commitNumberedBoundary(Bitmap leaving, Bitmap arrived) {
        if (leaving == null) return;
        int h = leaving.getHeight();
        int top = 0;
        int bot = pageLowerIsEnd ? Math.max(1, frameEndY(h)) : h;
        if (arrived != null && !arrived.isRecycled()) {
            if (pageStep < 0) {
                top = Math.max(top, SectionPages.sharedEdge(arrived, leaving, true));
            } else {
                int shared = SectionPages.sharedEdge(leaving, arrived, true);
                bot = Math.min(bot, h - shared);
            }
        }
        if (bot - top < 1) return;
        int[] rows = SectionGrid.unsavedRows(h, top, bot, savedFromRow);
        if (rows == null) return;
        Bitmap crop = SectionPages.crop(leaving, rows[0], rows[1]);
        crop = withoutBelowTap(leaving, crop, rows[0], rows[1]);
        if (crop == null) return;
        boolean prepend = pageStep < 0 && !pageLowerIsEnd;
        if (prepend) sectionStrips.add(0, crop);
        else sectionStrips.add(crop);
        putPagePiece(pageHeld, crop, prepend, 1);
        savedFromRow = Math.min(savedFromRow, rows[0]);
    }

    /** 今の画面が、開始タップのとき保存した画面か。 */
    private boolean onStartScreen(Bitmap frame) {
        if (sectionStartBmp == null || frame == null) return false;
        int[] band = buttonBand(sectionStartBmp);
        StitchMath.Shift rel = SectionPages.shift(sectionStartBmp, frame, band[0], band[1]);
        return rel != null && (rel.unchanged || (rel.confident && rel.dy >= 0 && rel.dy < 8));
    }

    /** 重ならない画面を残し、飛ばした画面を戻ってから先へ進む。 */
    private void keepAndReturn(Bitmap earlier, int token) {
        if (gapPrevBmp != null && gapPrevBmp != sectionPrev && gapPrevBmp != sectionStartBmp
                && gapPrevBmp != sectionEndBmp && !gapPrevBmp.isRecycled()) {
            gapPrevBmp.recycle();
        }
        gapPrevBmp = sectionPrev == null ? null : sectionPrev.copy(Bitmap.Config.ARGB_8888, false);
        apartBmp = earlier;
        if (probeBmp != null && probeBmp != earlier && probeBmp != sectionPrev
                && probeBmp != sectionStartBmp && probeBmp != sectionEndBmp && !probeBmp.isRecycled()) {
            probeBmp.recycle();
        }
        probeBmp = earlier.copy(Bitmap.Config.ARGB_8888, false);
        openGapAfter = true;
        forcedAt = frontierAt();
        filePlannedBlocks(earlier);
        apartSlots = lastSlots.clone();
        apartTops = lastTops.clone();
        apartBots = lastBots.clone();
        fillingGap = true;
        probeStayed = false;
        probeSpan = dp(24);
        scrollBy(!openDown, probeSpan, () -> acceptOpen(token));
    }

    /**
     * 今のページから少しずつ戻す。
     * 画面が止まっていた次に見えたページだけを、隣の区間にする。
     * 一度で直前の画面まで着いたときは、あいだが空だったとしない。
     */
    private void followGap(Bitmap earlier, int token) {
        if (sectionSteps >= stepBudget) {
            earlier.recycle();
            abandonSection(token);
            return;
        }
        sectionSteps++;
        boolean onProbe = probeBmp != null && !pictureMoved(probeBmp, earlier);
        boolean atPrev = gapPrevBmp != null && framesLink(gapPrevBmp, earlier);
        if (onProbe) {
            probeStayed = true;
            earlier.recycle();
            int cap = Math.max(1, rangeScreenH) * 40 / 100;
            probeSpan = Math.min(cap, probeSpan + dp(12));
            scrollBy(!openDown, probeSpan, () -> acceptOpen(token));
            return;
        }
        if (atPrev || onStartScreen(earlier)) {
            if (!probeStayed || pendingJump != null) {
                if (!atPrev) holdJump(earlier);
                else earlier.recycle();
                probeSpan = Math.max(dp(16), probeSpan / 2);
                scrollBy(openDown, probeSpan, () -> acceptOpen(token));
                return;
            }
            earlier.recycle();
            finishProbe(token);
            return;
        }
        if (!probeStayed) {
            holdJump(earlier);
            probeSpan = Math.max(dp(16), probeSpan / 2);
            scrollBy(openDown, probeSpan, () -> acceptOpen(token));
            return;
        }
        if (pendingJump != null && framesLink(pendingJump, earlier)) {
            if (pendingJump != earlier && pendingJump != sectionPrev && pendingJump != sectionStartBmp
                    && pendingJump != sectionEndBmp && !pendingJump.isRecycled()) {
                pendingJump.recycle();
            }
            pendingJump = null;
        }
        fileGapPage(earlier);
        if (probeBmp != null && probeBmp != apartBmp && probeBmp != sectionPrev
                && probeBmp != sectionStartBmp && probeBmp != sectionEndBmp && !probeBmp.isRecycled()) {
            probeBmp.recycle();
        }
        probeBmp = earlier;
        probeStayed = false;
        probeSpan = dp(24);
        scrollBy(!openDown, probeSpan, () -> acceptOpen(token));
    }

    /** 確かめずに越えた画面は、捨てずに持っておく。隣とはまだ決めない。 */
    private void holdJump(Bitmap frame) {
        if (pendingJump != null && pendingJump != frame && !pendingJump.isRecycled()) {
            if (pageWalk) pageTowardStart.add(0, pendingJump);
            else if (pendingJump != sectionPrev && pendingJump != sectionStartBmp
                    && pendingJump != sectionEndBmp) pendingJump.recycle();
        }
        pendingJump = frame;
    }

    private void fileGapPage(Bitmap frame) {
        if (gapAnchor < 0 || onStartScreen(frame)) return;
        forcedAt = gapAnchor;
        captureMoved = false;
        filePlannedBlocks(frame);
    }

    /** 隣だと確かめられたので、残してある画面から開始の方へ進む。 */
    private void finishProbe(int token) {
        fillingGap = false;
        gapAnchor = -1;
        probeStayed = false;
        if (gapPrevBmp != null && gapPrevBmp != sectionPrev && gapPrevBmp != sectionStartBmp
                && gapPrevBmp != sectionEndBmp && !gapPrevBmp.isRecycled()) {
            gapPrevBmp.recycle();
        }
        gapPrevBmp = null;
        Bitmap next = apartBmp;
        apartBmp = null;
        stepFailures = 0;
        if (apartSlots.length > 0) {
            lastSlots = apartSlots.clone();
            lastTops = apartTops.clone();
            lastBots = apartBots.clone();
        }
        if (next != null && onStartScreen(next)) {
            holdPrev(next);
            chainClosed = true;
            noteJoined();
            if (!blockRangeFilled()) abandonSection(token);
            else deliverBlockRange(token);
            return;
        }
        if (next != null) holdPrev(next);
        if (probeBmp != null && probeBmp != sectionPrev && probeBmp != next
                && probeBmp != sectionStartBmp && probeBmp != sectionEndBmp && !probeBmp.isRecycled()) {
            probeBmp.recycle();
        }
        probeBmp = null;
        stepOpen(token);
    }

    private void finishAtStart(Bitmap earlier, int token) {
        if (pendingJump != null) {
            earlier.recycle();
            probeStayed = false;
            probeSpan = dp(24);
            fillingGap = true;
            scrollBy(!openDown, probeSpan, () -> acceptOpen(token));
            return;
        }
        chainClosed = true;
        noteJoined();
        if (!blockRangeFilled()) {
            earlier.recycle();
            abandonSection(token);
            return;
        }
        deliverBlockRange(token);
        if (earlier != sectionStartBmp && earlier != sectionEndBmp && earlier != sectionPrev) earlier.recycle();
    }

    private int frontierAt() {
        if (lastSlots.length == 0) return Math.max(0, holeSlot + 1);
        if (captureStep > 0) return lastSlots[lastSlots.length - 1] + 1;
        return lastSlots[0];
    }

    private void releaseGap() {
        if (apartBmp != null && apartBmp != sectionPrev && apartBmp != sectionStartBmp
                && apartBmp != sectionEndBmp && !apartBmp.isRecycled()) {
            apartBmp.recycle();
        }
        apartBmp = null;
        if (gapPrevBmp != null && gapPrevBmp != sectionPrev && gapPrevBmp != sectionStartBmp
                && gapPrevBmp != sectionEndBmp && !gapPrevBmp.isRecycled()) {
            gapPrevBmp.recycle();
        }
        gapPrevBmp = null;
        if (pendingJump != null && pendingJump != sectionPrev && pendingJump != sectionStartBmp
                && pendingJump != sectionEndBmp && !pendingJump.isRecycled()) {
            pendingJump.recycle();
        }
        pendingJump = null;
        fillingGap = false;
        gapAnchor = -1;
    }

    /** 前の画面と、画素が重なっている。 */
    private boolean framesLink(Bitmap prev, Bitmap next) {
        if (prev == null || next == null) return false;
        if (!pictureMoved(prev, next)) return true;
        int[] band = buttonBand(prev);
        StitchMath.Shift rel = SectionPages.shift(prev, next, band[0], band[1]);
        return rel != null && (rel.confident || StitchMath.usableJoin(rel));
    }

    /** 二つの画面の内容が違う。通知の距離は見ない。 */
    private boolean pictureMoved(Bitmap left, Bitmap right) {
        if (left == null || right == null) return false;
        int[] band = buttonBand(left);
        StitchMath.Shift rel = SectionPages.shift(left, right, band[0], band[1]);
        if (rel == null) return true;
        return !(rel.unchanged || (rel.confident && Math.abs(rel.dy) < 8));
    }

    /** 開始ページに入った画面を、そのページの分として残す。開始タップの画面そのものは入れない。 */
    private void commitArrivedOnHeld(Bitmap arrived, Bitmap leaving) {
        if (arrived == null || onStartScreen(arrived)) return;
        int h = arrived.getHeight();
        int top = 0;
        int bot = h;
        if (leaving != null && !leaving.isRecycled()) {
            if (pageStep < 0) bot = h - SectionPages.sharedEdge(arrived, leaving, true);
            else top = SectionPages.sharedEdge(leaving, arrived, true);
        }
        if (bot - top < 1) return;
        Bitmap crop = SectionPages.crop(arrived, top, bot);
        boolean prepend = pageStep > 0;
        if (prepend) sectionStrips.add(0, crop);
        else sectionStrips.add(crop);
        putPagePiece(pageHeld, crop, prepend, 1);
    }

    /** すでに残した画面の次に、上へ出た新しい行だけを足す。同じ画面の下側は足さない。 */
    private void prependNewTop(Bitmap arrived, int dy) {
        if (arrived == null || dy <= 4 || dy >= arrived.getHeight()) return;
        Bitmap crop = SectionPages.crop(arrived, 0, dy);
        sectionStrips.add(0, crop);
        putPagePiece(pageHeld, crop, true, 1);
    }

    private void prepareBlockCapture() {
        blockShots = null;
        blockSeenTop = null;
        blockSeenBot = null;
        blockGap = null;
        if (planKeys.length < 1 || startBlock < 0 || endBlock < 0) return;
        if (startBlock >= planKeys.length || endBlock >= planKeys.length) return;
        blockShots = new Bitmap[planKeys.length];
        blockSeenTop = new boolean[planKeys.length];
        blockSeenBot = new boolean[planKeys.length];
        blockGap = new boolean[planKeys.length];
    }

    /** 文言が同じ塊を、今見えている範囲だけ足す。画面より高くても、見える分からつなぐ。 */
    private void filePlannedBlocks(Bitmap frame) {
        if (blockShots == null || frame == null) return;
        android.graphics.Rect bounds = screenBounds();
        ContentSections.Map map = ContentSections.read(getRootInActiveWindow(), bounds.width(), rangeScreenH);
        int n = Math.min(map.tops.length, Math.min(map.bottoms.length, map.keys.length));
        int[] slots;
        if (forcedAt >= 0) {
            int at = forcedAt;
            forcedAt = -1;
            slots = insertRun(at, map.keys, n, map.tops, map.bottoms);
            if (openGapAfter) {
                gapAnchor = at + n;
                openGapAfter = false;
            }
        } else if (onStartScreen(frame) && startSlots.length == n && !fillingGap) {
            slots = startSlots;
        } else if (captureMoved && sectionPrev != null && !onStartScreen(frame)) {
            slots = assignMoved(frame, map, n);
            if (stepSkipped || slots == null) return;
        } else {
            slots = alignBlocks(map.keys, map.tops, map.bottoms, map.rows, map.rowCount, map.index, n, false);
        }
        int fh = frame.getHeight();
        int screen = Math.max(1, rangeScreenH);
        int lo = Math.min(startBlock, endBlock);
        int hi = Math.max(startBlock, endBlock);
        boolean endBelow = endBlock >= startBlock;
        for (int i = 0; i < n; i++) {
            int slot = slots[i];
            if (slot < 0 || slot >= blockShots.length) continue;
            if (slot < lo || slot > hi) continue;
            int top = map.tops[i];
            int bot = map.bottoms[i];
            int visTop = Math.max(0, top);
            int visBot = Math.min(screen, bot);
            visTop = clipTapTop(slot, top, visTop, endBelow);
            visBot = clipTapBot(slot, top, visBot, endBelow);
            if (visBot - visTop < 8) continue;
            int y0 = visTop * fh / screen;
            int y1 = visBot * fh / screen;
            y0 = Math.max(0, Math.min(y0, fh - 1));
            y1 = Math.max(y0 + 1, Math.min(y1, fh));
            Bitmap crop = SectionPages.crop(frame, y0, y1);
            if (blockShots[slot] == null) {
                blockShots[slot] = crop;
                if (top >= 0) blockSeenTop[slot] = true;
                if (bot <= screen) blockSeenBot[slot] = true;
            } else {
                Bitmap merged = extendShot(blockShots[slot], crop);
                if (merged == null) {
                    blockGap[slot] = true;
                } else {
                    blockShots[slot] = merged;
                    if (top >= 0) blockSeenTop[slot] = true;
                    if (bot <= screen) blockSeenBot[slot] = true;
                }
            }
        }
    }

    /** 開始タップより上と、終了タップより下を、塊の中から外す。 */
    private int clipTapTop(int slot, int blockTop, int visTop, boolean endBelow) {
        if (slot == startBlock && !endBelow && startTapOff >= 0) return visTop;
        if (slot == endBlock && endBelow && endTapOff >= 0) return visTop;
        if (slot == startBlock && endBelow && startTapOff >= 0) {
            return Math.max(visTop, blockTop + startTapOff);
        }
        if (slot == endBlock && !endBelow && endTapOff >= 0) {
            return Math.max(visTop, blockTop + endTapOff);
        }
        return visTop;
    }

    private int clipTapBot(int slot, int blockTop, int visBot, boolean endBelow) {
        if (slot == startBlock && endBelow) return visBot;
        if (slot == endBlock && !endBelow) return visBot;
        if (slot == startBlock && !endBelow && startTapOff >= 0) {
            return Math.min(visBot, blockTop + startTapOff);
        }
        if (slot == endBlock && endBelow && endTapOff >= 0) {
            return Math.min(visBot, blockTop + endTapOff);
        }
        return visBot;
    }

    /** 重なりが測れたときだけ、高い塊の続きを足す。測れなければ、今の分は足さない。 */
    private Bitmap extendShot(Bitmap prev, Bitmap next) {
        if (prev == null) return next;
        if (next == null) return prev;
        int below = SectionPages.sharedEdge(prev, next, true);
        if (below >= next.getHeight()) {
            next.recycle();
            return prev;
        }
        if (below > 0) {
            Bitmap extra = SectionPages.crop(next, below, next.getHeight());
            next.recycle();
            Bitmap merged = SectionPages.stack(java.util.Arrays.asList(prev, extra));
            if (extra != merged && !extra.isRecycled()) extra.recycle();
            if (prev != merged && !prev.isRecycled()) prev.recycle();
            return merged == null ? prev : merged;
        }
        int above = SectionPages.sharedEdge(next, prev, true);
        if (above >= next.getHeight()) {
            next.recycle();
            return prev;
        }
        if (above > 0) {
            Bitmap extra = SectionPages.crop(next, 0, next.getHeight() - above);
            next.recycle();
            Bitmap merged = SectionPages.stack(java.util.Arrays.asList(extra, prev));
            if (extra != merged && !extra.isRecycled()) extra.recycle();
            if (prev != merged && !prev.isRecycled()) prev.recycle();
            return merged == null ? prev : merged;
        }
        next.recycle();
        return null;
    }

    private boolean blockRangeFilled() {
        if (!rangeJoined) return false;
        if (blockShots == null || startBlock < 0 || endBlock < 0) return false;
        int lo = Math.min(startBlock, endBlock);
        int hi = Math.max(startBlock, endBlock);
        if (hi >= blockShots.length) return false;
        int screen = Math.max(1, rangeScreenH);
        for (int i = lo; i <= hi; i++) {
            if (blockShots[i] == null || blockGap == null || blockGap[i]) return false;
            if (i == startBlock) {
                boolean needTop = endBlock >= startBlock;
                if (needTop ? !blockSeenTop[i] : !blockSeenBot[i]) return false;
                continue;
            }
            if (i == endBlock) {
                boolean needBot = endBlock >= startBlock;
                if (needBot ? !blockSeenBot[i] : !blockSeenTop[i]) return false;
                continue;
            }
            if (!blockSeenTop[i] || !blockSeenBot[i]) return false;
        }
        return true;
    }

    private void deliverBlockRange(int token) {
        int step = endBlock >= startBlock ? 1 : -1;
        sectionStrips.clear();
        for (int i = startBlock; i != endBlock + step; i += step) {
            if (blockShots[i] != null) sectionStrips.add(blockShots[i]);
        }
        blockShots = null;
        coverDown = true;
        deliverSectionImage(token, false);
    }

    private void rememberTapBlock(boolean start, int y) {
        android.graphics.Rect bounds = screenBounds();
        ContentSections.Map map = ContentSections.read(getRootInActiveWindow(), bounds.width(), rangeScreenH);
        int index = blockIndex(map.tops, map.bottoms, y);
        if (index < 0 || map.keys == null || index >= map.keys.length) {
            if (start) {
                startBlock = -1;
                startKey = null;
            } else {
                pendingEnd = true;
                pendingN = 0;
                pendingIndex = -1;
                endBlock = -1;
                endKey = null;
            }
            return;
        }
        int n = Math.min(map.tops.length, Math.min(map.bottoms.length, map.keys.length));
        rejectStillPlace = false;
        if (!start && sectionStartBmp != null) {
            Bitmap now = ProjectionService.copyHeld();
            rejectStillPlace = pictureMoved(sectionStartBmp, now);
            if (now != null && now != sectionStartBmp) now.recycle();
        }
        int[] slots = alignBlocks(map.keys, map.tops, map.bottoms, map.rows, map.rowCount, map.index, n, !start);
        rejectStillPlace = false;
        if (index >= slots.length || slots[index] < 0) {
            if (start) {
                startBlock = -1;
                startKey = null;
            } else {
                holdPending(map, n, index);
                endBlock = -1;
                endKey = null;
            }
            return;
        }
        int slot = slots[index];
        int off = y - map.tops[index];
        if (start) {
            startBlock = slot;
            startKey = slot < planKeys.length ? planKeys[slot] : null;
            startTapOff = off;
            startSlots = java.util.Arrays.copyOf(slots, slots.length);
            pendingEnd = false;
            if (slots.length > 0 && slots[0] >= 0 && map.tops.length > 0) {
                anchorSlot = slots[0];
                anchorTop = map.tops[0];
                anchorPitch = SectionGrid.uniformPitch(map.tops, map.bottoms, n);
            }
        } else {
            endBlock = slot;
            endKey = slot < planKeys.length ? planKeys[slot] : null;
            endTapOff = off;
            pendingEnd = false;
        }
    }

    /** 距離が分からない終了の画面。開始の隣としては、あいだをつなぐまで保存しない。 */
    private void holdPending(ContentSections.Map map, int n, int index) {
        pendingEnd = n > 0;
        pendingN = n;
        pendingIndex = index;
        pendingRowCount = map == null ? -1 : map.rowCount;
        pendingTops = n > 0 && map.tops != null ? java.util.Arrays.copyOf(map.tops, n) : new int[0];
        pendingBots = n > 0 && map.bottoms != null ? java.util.Arrays.copyOf(map.bottoms, n) : new int[0];
        pendingKeys = n > 0 && map.keys != null ? java.util.Arrays.copyOf(map.keys, n) : new String[0];
        pendingRows = n > 0 && map.rows != null ? java.util.Arrays.copyOf(map.rows, n) : new int[0];
        pendingChild = n > 0 && map.index != null ? java.util.Arrays.copyOf(map.index, n) : new int[0];
    }

    /**
     * 今の並びを、文書の順の区間へ対応させる。
     * 行番号があるときだけ、その番号にする。子の番号は、同じ塊だと確かめられないので使わない。
     * 位置が一つに決まらない塊を、新しい区間にはしない。
     */
    private int[] alignBlocks(String[] keys, int[] tops, int[] bots, int[] rows, int rowCount,
                              int[] child, int n, boolean useTravel) {
        int[] slots = new int[Math.max(0, n)];
        for (int i = 0; i < slots.length; i++) slots[i] = -1;
        int[] byRow = alignByRow(rows, keys, n, rowCount);
        if (byRow != null) {
            rememberPlace(tops, bots, byRow, n);
            return byRow;
        }
        int[] byChild = alignByChild(child, keys, n);
        if (byChild != null) {
            rememberPlace(tops, bots, byChild, n);
            return byChild;
        }
        int origin = findOrigin(keys, n);
        boolean fromPlace = false;
        if (origin == Integer.MIN_VALUE) {
            origin = findOriginByPlace(tops, bots, n);
            fromPlace = origin != Integer.MIN_VALUE;
        }
        if (fromPlace && (rejectStillPlace || captureMoved) && Math.abs(lastPlaceShift) <= 48) {
            // 高さが同じ別の塊が、同じ画面位置に並んでいるだけ。
            origin = Integer.MIN_VALUE;
        }
        if (origin == Integer.MIN_VALUE && !useTravel && anchorSlot < 0 && n > 0 && lastSlots.length == n) {
            origin = lastSlots[0];
        }
        if (origin == Integer.MIN_VALUE || n < 1 || origin < -400 || origin > 500) return slots;
        if (origin < 0) {
            int add = -origin;
            if (planKeys.length + add > 500) return slots;
            for (int k = 0; k < add; k++) insertSection(0, null);
            if (anchorSlot >= 0) anchorSlot += add;
            origin = 0;
        }
        if (origin + n > 500) return slots;
        while (planKeys.length < origin + n) insertSection(planKeys.length, null);
        for (int i = 0; i < n; i++) {
            String key = keys != null && i < keys.length ? keys[i] : null;
            int planAt = origin + i;
            if (planAt >= 0 && planAt < planKeys.length
                    && (isEmpty(planKeys[planAt]) || sameSlot(planKeys[planAt], key))) {
                slots[i] = planAt;
                if (!isEmpty(key) && isEmpty(planKeys[planAt])) planKeys[planAt] = key;
            } else {
                int at = planAt < 0 ? 0 : Math.min(planAt, planKeys.length);
                slots[i] = insertSection(at, key);
                origin = slots[i] - i;
            }
        }
        rememberPlace(tops, bots, slots, n);
        return slots;
    }

    /**
     * 前の画面と重なるときだけ、同じ塊は同じ区間にし、新しく見えた端の塊だけを隣に足す。
     * 前の塊が一つも残らない移動は、より短い移動で画面が止まっていたときだけ隣の1区間にする。
     * それ以外は飛ばしているので、隣にはしない。
     */
    private int[] assignMoved(Bitmap frame, ContentSections.Map map, int n) {
        stepSkipped = false;
        if (n < 1 || lastSlots.length == 0) {
            stepSkipped = true;
            return null;
        }
        int[] band = buttonBand(sectionPrev);
        StitchMath.Shift rel = SectionPages.shift(sectionPrev, frame, band[0], band[1]);
        boolean overlap = rel != null && (rel.unchanged || rel.confident || StitchMath.usableJoin(rel));
        if (!overlap) {
            // 呼び出し側が、この画面を残してから戻る。ここでは捨てない。
            stepSkipped = true;
            return null;
        }
        int dy = rel.unchanged ? 0 : rel.dy * Math.max(1, rangeScreenH) / Math.max(1, frame.getHeight());
        int[] forward = matchShifted(map.tops, map.bottoms, n, dy, 64);
        int[] backward = matchShifted(map.tops, map.bottoms, n, -dy, 64);
        int[] slots = matchedCount(forward) >= matchedCount(backward) ? forward : backward;
        int reveal = slots == forward ? dy : -dy;
        if (matchedCount(slots) == 0) {
            slots = matchShifted(map.tops, map.bottoms, n, reveal, Math.max(64, rangeScreenH / 5));
        }
        if (matchedCount(slots) == 0) {
            stepSkipped = true;
            return null;
        }
        addRevealedEdge(slots, map, n, reveal);
        rememberKnown(map.tops, map.bottoms, slots, n);
        return slots;
    }

    private int[] matchShifted(int[] tops, int[] bots, int n, int dy, int tolerance) {
        int[] slots = new int[Math.max(0, n)];
        for (int i = 0; i < slots.length; i++) slots[i] = -1;
        if (tops == null || bots == null || lastSlots.length == 0) return slots;
        int prev = Math.min(lastSlots.length, Math.min(lastTops.length, lastBots.length));
        boolean[] used = new boolean[prev];
        int limit = Math.min(n, Math.min(tops.length, bots.length));
        for (int i = 0; i < limit; i++) {
            int best = -1;
            int bestDist = tolerance + 1;
            int height = bots[i] - tops[i];
            for (int j = 0; j < prev; j++) {
                if (used[j]) continue;
                int dist = Math.abs(tops[i] - (lastTops[j] + dy));
                if (dist > tolerance) continue;
                int other = lastBots[j] - lastTops[j];
                if (Math.abs(height - other) > Math.max(48, Math.abs(other) / 3)) continue;
                if (dist < bestDist) {
                    bestDist = dist;
                    best = j;
                }
            }
            if (best >= 0) {
                used[best] = true;
                slots[i] = lastSlots[best];
            }
        }
        return slots;
    }

    private static int matchedCount(int[] slots) {
        int n = 0;
        if (slots == null) return 0;
        for (int slot : slots) if (slot >= 0) n++;
        return n;
    }

    /** 対応できた塊だけを、次の画面の位置として覚える。 */
    private void rememberKnown(int[] tops, int[] bots, int[] slots, int n) {
        int count = matchedCount(slots);
        if (count < 1 || tops == null || bots == null) return;
        int[] order = new int[count];
        int w = 0;
        int limit = Math.min(n, Math.min(slots.length, Math.min(tops.length, bots.length)));
        for (int i = 0; i < limit; i++) if (slots[i] >= 0) order[w++] = i;
        for (int a = 0; a < w; a++) {
            for (int b = a + 1; b < w; b++) {
                if (tops[order[b]] < tops[order[a]]) {
                    int swap = order[a];
                    order[a] = order[b];
                    order[b] = swap;
                }
            }
        }
        lastTops = new int[w];
        lastBots = new int[w];
        lastSlots = new int[w];
        for (int i = 0; i < w; i++) {
            lastTops[i] = tops[order[i]];
            lastBots[i] = bots[order[i]];
            lastSlots[i] = slots[order[i]];
        }
    }

    /** 重なりの外に出た塊だけを、対応できた塊の隣の新しい区間にする。 */
    private void addRevealedEdge(int[] slots, ContentSections.Map map, int n, int shift) {
        int screen = Math.max(1, rangeScreenH);
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int slot : slots) {
            if (slot < 0) continue;
            if (slot < low) low = slot;
            if (slot > high) high = slot;
        }
        if (low == Integer.MAX_VALUE) return;
        int[] order = new int[n];
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (slots[i] >= 0 || i >= map.tops.length || i >= map.bottoms.length) continue;
            int center = (map.tops[i] + map.bottoms[i]) / 2;
            boolean entered = shift > 8 ? center < shift : shift < -8 && center > screen + shift;
            if (entered) order[count++] = i;
        }
        for (int a = 0; a < count; a++) {
            for (int b = a + 1; b < count; b++) {
                if (map.tops[order[b]] < map.tops[order[a]]) {
                    int swap = order[a];
                    order[a] = order[b];
                    order[b] = swap;
                }
            }
        }
        int at = shift >= 0 ? low : high + 1;
        for (int k = 0; k < count; k++) {
            int i = order[k];
            String key = map.keys != null && i < map.keys.length ? map.keys[i] : null;
            int slot = insertSection(at, key);
            for (int s = 0; s < slots.length; s++) if (slots[s] >= at) slots[s]++;
            slots[i] = slot;
            at++;
        }
    }

    /** 子の番号が文書の順のとき、今見えている子をその区間にする。 */
    private int[] alignByChild(int[] child, String[] keys, int n) {
        if (!planByChild || child == null || n < 1 || child.length < n) return null;
        int max = 0;
        for (int i = 0; i < n; i++) {
            if (child[i] < 0 || child[i] > 500) return null;
            if (child[i] > max) max = child[i];
            for (int j = 0; j < i; j++) {
                if (child[j] == child[i]) return null;
            }
        }
        while (planKeys.length <= max) {
            if (planKeys.length >= 500) return null;
            insertSection(planKeys.length, null);
        }
        int[] slots = new int[n];
        for (int i = 0; i < n; i++) {
            slots[i] = child[i];
            String key = keys != null && i < keys.length ? keys[i] : null;
            if (!isEmpty(key) && isEmpty(planKeys[child[i]])) planKeys[child[i]] = key;
        }
        return slots;
    }

    /**
     * 前の画面の隣に、今の塊を文書の順で挟む。
     * 進むときは直前の末尾の次、戻るときは直前の先頭の位置。
     */
    private int[] insertRun(int at, String[] keys, int n, int[] tops, int[] bots) {
        int[] slots = new int[Math.max(0, n)];
        for (int i = 0; i < slots.length; i++) slots[i] = -1;
        if (n < 1 || at < 0 || at > 500 || planKeys.length + n > 500) return slots;
        for (int i = 0; i < n; i++) {
            String key = keys != null && i < keys.length ? keys[i] : null;
            slots[i] = insertSection(at + i, key);
        }
        rememberPlace(tops, bots, slots, n);
        return slots;
    }

    /**
     * 一覧が文書の行番号を教えているとき、その番号の区間にする。
     * 今見えている順の 0 番にはしない。
     */
    private int[] alignByRow(int[] rows, String[] keys, int n, int rowCount) {
        if (!absoluteRows(rows, n, rowCount)) return null;
        int max = 0;
        for (int i = 0; i < n; i++) if (rows[i] > max) max = rows[i];
        if (max >= 500) return null;
        while (planKeys.length <= max) {
            if (planKeys.length >= 500) return null;
            insertSection(planKeys.length, null);
        }
        int[] slots = new int[n];
        for (int i = 0; i < n; i++) {
            slots[i] = rows[i];
            String key = keys != null && i < keys.length ? keys[i] : null;
            if (!isEmpty(key) && isEmpty(planKeys[rows[i]])) planKeys[rows[i]] = key;
        }
        return slots;
    }

    /** 文書全体の行数があるか、先頭が 0 でない行番号だけを、文書の位置として使う。 */
    private static boolean absoluteRows(int[] rows, int n, int rowCount) {
        if (rows == null || n < 1 || rows.length < n) return false;
        int min = Integer.MAX_VALUE;
        int max = -1;
        for (int i = 0; i < n; i++) {
            if (rows[i] < 0 || rows[i] > 500) return false;
            if (rows[i] < min) min = rows[i];
            if (rows[i] > max) max = rows[i];
            for (int j = 0; j < i; j++) {
                if (rows[j] == rows[i]) return false;
            }
        }
        if (rowCount > n && rowCount <= 500) return true;
        return min > 0 && max <= 500;
    }

    /**
     * 文言が無いとき、前の画面とまだ重なっている塊だけを、同じ区間にする。
     * 高さが同じ別の塊は、ずれが一つに決まらないので対応させない。
     */
    private int findOriginByPlace(int[] tops, int[] bots, int n) {
        if (lastSlots.length == 0 || n == 0 || tops == null || bots == null) return Integer.MIN_VALUE;
        int bestScore = 0;
        int bestOrigin = Integer.MIN_VALUE;
        int bestShift = Integer.MIN_VALUE;
        int limit = Math.min(n, Math.min(tops.length, bots.length));
        int prev = Math.min(lastSlots.length, Math.min(lastTops.length, lastBots.length));
        for (int i = 0; i < limit; i++) {
            for (int j = 0; j < prev; j++) {
                if (!heightClose(bots[i] - tops[i], lastBots[j] - lastTops[j])) continue;
                int shift = tops[i] - lastTops[j];
                int score = 0;
                int impliedOrigin = Integer.MIN_VALUE;
                boolean consistent = true;
                for (int a = 0; a < limit; a++) {
                    int b = j + (a - i);
                    if (b < 0 || b >= prev) continue;
                    if (!heightClose(bots[a] - tops[a], lastBots[b] - lastTops[b])) continue;
                    if (Math.abs((tops[a] - lastTops[b]) - shift) > 48) continue;
                    if (!onlyPartner(tops, bots, prev, a, b, shift)) {
                        consistent = false;
                        break;
                    }
                    score++;
                    int implied = lastSlots[b] - a;
                    if (impliedOrigin == Integer.MIN_VALUE) impliedOrigin = implied;
                    else if (impliedOrigin != implied) consistent = false;
                }
                if (consistent && impliedOrigin != Integer.MIN_VALUE && score > bestScore) {
                    bestScore = score;
                    bestOrigin = impliedOrigin;
                    bestShift = shift;
                }
            }
        }
        if (limit > 1 && bestScore < 2) {
            lastPlaceShift = Integer.MIN_VALUE;
            return Integer.MIN_VALUE;
        }
        if (bestScore < 1) {
            lastPlaceShift = Integer.MIN_VALUE;
            return Integer.MIN_VALUE;
        }
        lastPlaceShift = bestShift;
        return bestOrigin;
    }

    /** このずれで重なる前の塊が一つだけか。高さが同じ隣の塊は含めない。 */
    private boolean onlyPartner(int[] tops, int[] bots, int prev, int a, int b, int shift) {
        for (int other = 0; other < prev; other++) {
            if (other == b) continue;
            if (!heightClose(bots[a] - tops[a], lastBots[other] - lastTops[other])) continue;
            if (Math.abs((tops[a] - lastTops[other]) - shift) <= 48) return false;
        }
        return true;
    }

    private void rememberPlace(int[] tops, int[] bots, int[] slots, int n) {
        int limit = Math.min(n, Math.min(tops.length, Math.min(bots.length, slots.length)));
        lastTops = new int[limit];
        lastBots = new int[limit];
        lastSlots = new int[limit];
        System.arraycopy(tops, 0, lastTops, 0, limit);
        System.arraycopy(bots, 0, lastBots, 0, limit);
        System.arraycopy(slots, 0, lastSlots, 0, limit);
    }

    private static boolean heightClose(int left, int right) {
        return Math.abs(left - right) <= 24;
    }

    /** 文言のある塊が、文書のどの位置から並んでいるか。見えている先頭は文書の先頭ではない。 */
    private int findOrigin(String[] keys, int n) {
        int bestOrigin = Integer.MIN_VALUE;
        int bestScore = 0;
        for (int i = 0; i < n; i++) {
            String key = i < keys.length ? keys[i] : null;
            if (isEmpty(key)) continue;
            for (int p = 0; p < planKeys.length; p++) {
                if (!sameText(planKeys[p], key)) continue;
                int origin = p - i;
                int score = 0;
                for (int j = 0; j < n; j++) {
                    int at = origin + j;
                    if (at < 0 || at >= planKeys.length) continue;
                    String other = j < keys.length ? keys[j] : null;
                    if (isEmpty(other)) continue;
                    if (sameText(planKeys[at], other)) score++;
                }
                if (score > bestScore) {
                    bestScore = score;
                    bestOrigin = origin;
                }
            }
        }
        return bestScore > 0 ? bestOrigin : Integer.MIN_VALUE;
    }

    /** 文言の無い塊は、隣の塊と同じにしない。同じ位置の空きだけを同じ区間にする。 */
    private static boolean sameSlot(String plan, String seen) {
        if (isEmpty(plan) || isEmpty(seen)) return isEmpty(plan) && isEmpty(seen);
        return plan.equals(seen);
    }

    private static boolean isEmpty(String text) {
        return text == null || text.length() == 0;
    }

    private static boolean sameText(String left, String right) {
        boolean leftEmpty = left == null || left.length() == 0;
        boolean rightEmpty = right == null || right.length() == 0;
        if (leftEmpty || rightEmpty) return leftEmpty && rightEmpty;
        return left.equals(right);
    }

    /** 選択前に見えていなかった塊を、今の位置の区間として足す。 */
    private int insertSection(int at, String key) {
        int n = planKeys.length;
        if (at < 0) at = 0;
        if (at > n) at = n;
        String[] keys = new String[n + 1];
        System.arraycopy(planKeys, 0, keys, 0, at);
        keys[at] = key;
        System.arraycopy(planKeys, at, keys, at + 1, n - at);
        planKeys = keys;
        int[] heights = new int[n + 1];
        int heightCount = Math.min(plannedHeights.length, n);
        System.arraycopy(plannedHeights, 0, heights, 0, Math.min(at, heightCount));
        if (heightCount > at) {
            System.arraycopy(plannedHeights, at, heights, at + 1, heightCount - at);
        }
        heights[at] = rangeScreenH + 1;
        plannedHeights = heights;
        if (blockShots != null) {
            Bitmap[] shots = new Bitmap[n + 1];
            boolean[] top = new boolean[n + 1];
            boolean[] bot = new boolean[n + 1];
            boolean[] gap = new boolean[n + 1];
            System.arraycopy(blockShots, 0, shots, 0, at);
            System.arraycopy(blockShots, at, shots, at + 1, n - at);
            System.arraycopy(blockSeenTop, 0, top, 0, at);
            System.arraycopy(blockSeenTop, at, top, at + 1, n - at);
            System.arraycopy(blockSeenBot, 0, bot, 0, at);
            System.arraycopy(blockSeenBot, at, bot, at + 1, n - at);
            System.arraycopy(blockGap, 0, gap, 0, at);
            System.arraycopy(blockGap, at, gap, at + 1, n - at);
            blockShots = shots;
            blockSeenTop = top;
            blockSeenBot = bot;
            blockGap = gap;
        }
        if (startBlock >= at) startBlock++;
        if (endBlock >= at) endBlock++;
        if (holeSlot >= at) holeSlot++;
        if (gapAnchor >= at) gapAnchor++;
        for (int i = 0; i < lastSlots.length; i++) if (lastSlots[i] >= at) lastSlots[i]++;
        for (int i = 0; i < apartSlots.length; i++) if (apartSlots[i] >= at) apartSlots[i]++;
        return at;
    }

    /** 開始と終了のあいだに残した空きを消す。そろったときだけ。 */
    private void closeHole() {
        if (holeSlot < 0 || holeSlot >= planKeys.length) {
            holeSlot = -1;
            return;
        }
        int at = holeSlot;
        int n = planKeys.length;
        String[] keys = new String[n - 1];
        System.arraycopy(planKeys, 0, keys, 0, at);
        System.arraycopy(planKeys, at + 1, keys, at, n - at - 1);
        planKeys = keys;
        if (plannedHeights != null && plannedHeights.length == n) {
            int[] heights = new int[n - 1];
            System.arraycopy(plannedHeights, 0, heights, 0, at);
            System.arraycopy(plannedHeights, at + 1, heights, at, n - at - 1);
            plannedHeights = heights;
        }
        if (blockShots != null && blockShots.length == n) {
            if (blockShots[at] != null && !blockShots[at].isRecycled()) blockShots[at].recycle();
            Bitmap[] shots = new Bitmap[n - 1];
            boolean[] top = new boolean[n - 1];
            boolean[] bot = new boolean[n - 1];
            boolean[] gap = new boolean[n - 1];
            System.arraycopy(blockShots, 0, shots, 0, at);
            System.arraycopy(blockShots, at + 1, shots, at, n - at - 1);
            System.arraycopy(blockSeenTop, 0, top, 0, at);
            System.arraycopy(blockSeenTop, at + 1, top, at, n - at - 1);
            System.arraycopy(blockSeenBot, 0, bot, 0, at);
            System.arraycopy(blockSeenBot, at + 1, bot, at, n - at - 1);
            System.arraycopy(blockGap, 0, gap, 0, at);
            System.arraycopy(blockGap, at + 1, gap, at, n - at - 1);
            blockShots = shots;
            blockSeenTop = top;
            blockSeenBot = bot;
            blockGap = gap;
        }
        if (startBlock > at) startBlock--;
        if (endBlock > at) endBlock--;
        for (int i = 0; i < lastSlots.length; i++) if (lastSlots[i] > at) lastSlots[i]--;
        holeSlot = -1;
    }

    private static int blockIndex(int[] tops, int[] bots, int y) {
        if (tops == null || bots == null) return -1;
        int n = Math.min(tops.length, bots.length);
        for (int i = 0; i < n; i++) {
            if (y >= tops[i] && y < bots[i]) return i;
        }
        return -1;
    }

    /** 前回と同じ移動にならない量。測れなかった画面は、丸ごと足さずにこの量で測り直す。 */
    private int nextGesture(int tried) {
        int screen = Math.max(1, rangeScreenH);
        int[] fraction = {22, 28, 16, 40, 18, 30};
        int span = Math.max(dp(48), screen * fraction[Math.floorMod(stepFailures, fraction.length)] / 100);
        if (span == tried) span = Math.max(dp(36), span - dp(8));
        return span;
    }

    /** @return 終了画面を足し終えたとき true。終了タップが上の画面へ移ったときは false。 */
    private boolean commitPageJoin(Bitmap lower, int dy, boolean overlapped, boolean lowerIsEnd) {
        if (lower == null) return !lowerIsEnd;
        int h = lower.getHeight();
        int endY = lowerIsEnd ? frameEndY(h) : h;
        int[] rows = SectionSpan.joinedRows(h, dy, true, endY, lowerIsEnd);
        if (rows == null) return !lowerIsEnd;
        if (lowerIsEnd && overlapped && rows[0] == rows[1]) {
            rangeEndY = Math.round((endY + Math.max(dy, 0)) * rangeScreenH / (float) Math.max(1, h));
            return false;
        }
        int top = rows[0];
        int bot = Math.min(rows[1], savedFromRow);
        if (bot <= top) return true;
        Bitmap crop = SectionPages.crop(lower, top, bot);
        boolean prepend = !(lowerIsEnd || pageStep > 0);
        crop = withoutBelowTap(lower, crop, top, bot);
        if (crop == null) return true;
        if (prepend) sectionStrips.add(0, crop);
        else sectionStrips.add(crop);
        putPagePiece(pageHeld, crop, prepend, 1);
        savedFromRow = Math.min(savedFromRow, top);
        return true;
    }

    private boolean tryFinishAtStart(int token, Bitmap frame, boolean lowerIsEnd) {
        if (sectionStartBmp == null || frame == null) return false;
        int h = frame.getHeight();
        int[] band = buttonBand(sectionStartBmp);
        StitchMath.Shift rel = SectionPages.shift(sectionStartBmp, frame, band[0], band[1]);
        if (rel != null && (rel.unchanged || (rel.confident && rel.dy >= 0 && rel.dy < 8))) {
            if (coverDown) appendStartCap();
            deliverSectionImage(token, lowerIsEnd && !coverDown);
            return true;
        }
        if (SectionSpan.verifiedSeam(h, rel == null ? 0 : rel.dy, rel != null && rel.confident) == null) {
            return false;
        }
        if (lowerIsEnd && !coverDown) {
            int endY = frameEndY(h);
            if (rel.dy + endY <= h) {
                rangeEndY = Math.round((rel.dy + endY) * rangeScreenH / (float) Math.max(1, h));
                sectionStrips.clear();
                deliverSectionImage(token, true);
                return true;
            }
        }
        if (!coverDown) {
            int[] rows = SectionSpan.joinedRows(h, rel.dy, true, lowerIsEnd ? frameEndY(h) : h, lowerIsEnd);
            if (rows != null && rows[1] > rows[0]) {
                Bitmap crop = SectionPages.crop(frame, rows[0], rows[1]);
                putPagePiece(scrollAtStart, crop, true, 1);
                if (lowerIsEnd) sectionStrips.add(crop);
                else sectionStrips.add(0, crop);
            }
        }
        if (coverDown) appendStartCap();
        deliverSectionImage(token, false);
        return true;
    }

    /** 上方向の範囲では、開始タップまでを画像の下端にする。 */
    private void appendStartCap() {
        if (sectionStartBmp == null) return;
        int h = sectionStartBmp.getHeight();
        int tap = rangeScreenH <= 0 ? rangeStartY : rangeStartY * h / Math.max(1, rangeScreenH);
        tap = Math.max(1, Math.min(tap, h));
        sectionStrips.add(SectionPages.crop(sectionStartBmp, 0, tap));
    }

    private void recoverPage(int token) {
        stepFailures++;
        int h = Math.max(1, rangeScreenH);
        gestureSpan = Math.max(dp(48), h * 20 / 100);
        scrollBy(pageStep <= 0, gestureSpan, () -> acceptPage(token));
    }

    private void missPage(int token) {
        stepFailures++;
        int h = Math.max(1, rangeScreenH);
        int[] fraction = {35, 28, 22, 16, 40, 18};
        gestureSpan = Math.max(dp(48), h * fraction[stepFailures % fraction.length] / 100);
        stepPage(token);
    }

    /** 選択前に覚えたページの並びの、今の区間かその隣だけを通す。 */
    private boolean onRememberedRoute(int index) {
        if (index == pageHeld) return rememberedPage(index);
        if (routePos <= 0 || pageRoute.length == 0) return false;
        if (index != pageRoute[routePos - 1]) return false;
        return rememberedPage(index);
    }

    /** 選択前に覚えたページ番号の範囲だけを区間として認める。 */
    private boolean rememberedPage(int index) {
        if (!SectionGrid.indexed(sectionPlanKind)) return true;
        return index >= sectionPlanMin && index <= sectionPlanMax;
    }

    /** 画素の位置だけを見て、終了から開始画面の下端まで戻る。 */
    private void stepTowardStart(int token) {
        if (token != sectionToken || !rangeMode) return;
        if (!coverDown && coveredFrom <= pageBottomStart) {
            deliverSectionImage(token, false);
            return;
        }
        if (coverDown && filledTo >= pageBottomStart - Math.max(1, rangeScreenH)) {
            appendStartCap();
            deliverSectionImage(token, false);
            return;
        }
        if (sectionSteps >= stepBudget) {
            abandonSection(token);
            return;
        }
        sectionSteps++;
        scrollBy(coverDown, gestureSpan, () -> acceptUp(token));
    }

    private void acceptUp(int token) {
        if (token != sectionToken || !rangeMode) return;
        ContentSections.Mark now = markNow();
        Bitmap earlier = ProjectionService.copyHeld();
        int h = Math.max(1, rangeScreenH);
        if (now.kind != scrollKind || earlier == null) {
            if (earlier != null) earlier.recycle();
            missUp(token);
            return;
        }
        int newTop = SectionGrid.top(scrollKind, now.current, h);
        if (!coverDown) {
            if (newTop >= coveredFrom - 4 || newTop + h < coveredFrom - 2) {
                earlier.recycle();
                undoSpan(token);
                return;
            }
            int docTo = coveredFrom;
            int docFrom = Math.max(newTop, pageBottomStart);
            placeSections(earlier, newTop, docFrom, docTo, true);
            coveredFrom = docFrom;
        } else {
            int frameBot = newTop + h;
            if (frameBot <= filledTo + 4 || newTop > filledTo + 2) {
                earlier.recycle();
                undoSpan(token);
                return;
            }
            int startTop = pageBottomStart - h;
            int docFrom = Math.max(filledTo, docEnd);
            int docTo = Math.min(frameBot, startTop);
            placeSections(earlier, newTop, docFrom, docTo, false);
            filledTo = Math.max(filledTo, docTo);
        }
        holdPrev(earlier);
        stepFailures = 0;
        gestureSpan = Math.max(dp(48), h * 35 / 100);
        stepTowardStart(token);
    }

    /** 画素の範囲で、開始と終了のあいだに抜けが残っていないか。 */
    private boolean pixelSpanSolid() {
        int h = Math.max(1, rangeScreenH);
        if (coverDown) {
            int startTop = pageBottomStart - h;
            return SectionGrid.rangeSolid(
                    sectionSpanTop, sectionSpanBot, sectionSpanCount, docEnd, startTop);
        }
        return SectionGrid.rangeSolid(
                sectionSpanTop, sectionSpanBot, sectionSpanCount, pageBottomStart, docEnd);
    }

    /** 覚えた境目で分けて、まだ覆っていない行だけ足す。 */
    private void placeSections(Bitmap frame, int frameTop, int docFrom, int docTo, boolean prepend) {
        int[][] pieces = SectionGrid.takeUncovered(
                plannedSections, sectionSpanTop, sectionSpanBot, sectionSpanCount, docFrom, docTo);
        if (prepend) {
            for (int i = pieces.length - 1; i >= 0; i--) {
                addFrameRows(frame, pieces[i][0] - frameTop, pieces[i][1] - frameTop, true);
            }
            return;
        }
        for (int[] piece : pieces) {
            addFrameRows(frame, piece[0] - frameTop, piece[1] - frameTop, false);
        }
    }

    /** 進みすぎたときは戻して、短い移動でもう一度測る。 */
    private void undoSpan(int token) {
        stepFailures++;
        int screen = Math.max(1, rangeScreenH);
        int[] fraction = {28, 22, 16, 35, 18, 40};
        gestureSpan = Math.max(dp(48), screen * fraction[stepFailures % fraction.length] / 100);
        scrollBy(!coverDown, gestureSpan, () -> stepTowardStart(token));
    }

    private void missUp(int token) {
        stepFailures++;
        int h = Math.max(1, rangeScreenH);
        int[] fraction = {35, 28, 22, 16, 40, 18};
        gestureSpan = Math.max(dp(48), h * fraction[stepFailures % fraction.length] / 100);
        stepTowardStart(token);
    }

    private void addFrameRows(Bitmap frame, int topPx, int botPx, boolean prepend) {
        if (frame == null || botPx - topPx < 1 || rangeScreenH <= 0) return;
        if (botPx <= 0 || topPx >= rangeScreenH) return;
        int fh = frame.getHeight();
        int top = topPx * fh / rangeScreenH;
        int bot = botPx * fh / rangeScreenH;
        top = Math.max(0, Math.min(top, fh - 1));
        bot = Math.max(top + 1, Math.min(bot, fh));
        Bitmap crop = SectionPages.crop(frame, top, bot);
        if (prepend) sectionStrips.add(0, crop);
        else sectionStrips.add(crop);
    }

    /** 終了を挟む前の区間。向きを折り返すとき、ここへ戻してから反対側へ置き直す。 */
    private void rememberShotPlan() {
        shotPlan = planKeys.clone();
        shotHeights = plannedHeights == null ? new int[0] : plannedHeights.clone();
        shotStartBlock = startBlock;
        shotLastTops = lastTops.clone();
        shotLastBots = lastBots.clone();
        shotLastSlots = lastSlots.clone();
        shotPlanByChild = planByChild;
        haveShotPlan = true;
    }

    private void restoreShotPlan() {
        if (!haveShotPlan || shotPlan == null) return;
        planKeys = shotPlan.clone();
        plannedHeights = shotHeights == null ? new int[0] : shotHeights.clone();
        startBlock = shotStartBlock;
        endBlock = -1;
        lastTops = shotLastTops.clone();
        lastBots = shotLastBots.clone();
        lastSlots = shotLastSlots.clone();
        planByChild = shotPlanByChild;
    }

    /**
     * 終了の画面を、開始の区間とは別の端として置く。
     * あいだを埋めるまでは、この2つが隣でも保存しない。
     */
    private void commitPendingEnd() {
        if (!pendingEnd) return;
        if (sectionStartBmp != null && sectionEndBmp != null
                && (pendingN < 1 || pictureMoved(sectionStartBmp, sectionEndBmp))) {
            pageWalk = true;
            endBlock = -1;
            endKey = null;
            pageTowardStart.clear();
            Bitmap end = sectionEndBmp.copy(Bitmap.Config.ARGB_8888, false);
            endPage = end;
            endTapRow = tapOnScreen(end.getHeight(), rangeEndY);
            pageTowardStart.add(end);
            return;
        }
        if (pendingN < 1 || lastSlots.length == 0 || captureStep == 0) return;
        int at = captureStep < 0 ? lastSlots[lastSlots.length - 1] + 1 : lastSlots[0];
        int[] slots = insertRun(at, pendingKeys, pendingN, pendingTops, pendingBots);
        if (pendingIndex < 0 || pendingIndex >= slots.length || slots[pendingIndex] < 0) return;
        endBlock = slots[pendingIndex];
        endKey = endBlock < planKeys.length ? planKeys[endBlock] : null;
    }

    /** 開始と終了の画像が重なるか、1ページずつ戻って開始へ着いたか。空きを消したことは使わない。 */
    private void noteJoined() {
        boolean meet = sectionStartBmp != null && sectionEndBmp != null
                && !pictureMoved(sectionStartBmp, sectionEndBmp);
        rangeJoined = meet || (chainClosed && pendingJump == null);
    }

    /**
     * ページ番号も画素の位置も無いとき、終了から開始の向きへ戻る。
     * 重なりが測れた行だけ足す。上端が隣に無いだけでは足さない。届かなければ保存しない。
     */
    private void beginOpen(int token) {
        scrollKind = SectionGrid.NONE;
        pageLowerIsEnd = true;
        int sense = openSense();
        openUnverified = sense == 0;
        openFlipped = false;
        openDown = sense > 0;
        coverDown = openDown;
        pageStep = openDown ? 1 : -1;
        // 戻る向き。終了が下なら上へ戻るので -1。通知の距離は使わない。
        captureStep = openDown ? 1 : -1;
        holeSlot = -1;
        gapAnchor = -1;
        fillingGap = false;
        chainClosed = false;
        pageWalk = false;
        pageGap = false;
        pagesChecked = false;
        stripsComplete = false;
        clearPageWalk();
        releaseGap();
        stepSkipped = false;
        noteJoined();
        rememberShotPlan();
        if (pendingEnd) commitPendingEnd();
        holdPrev(sectionEndBmp);
        if (pageWalk) {
            if (probeBmp != null && probeBmp != sectionPrev && probeBmp != sectionStartBmp
                    && probeBmp != sectionEndBmp && !probeBmp.isRecycled()) {
                probeBmp.recycle();
            }
            probeBmp = sectionEndBmp.copy(Bitmap.Config.ARGB_8888, false);
            probeSpan = dp(36);
            probeStayed = false;
            chainClosed = false;
            stepBudget = SectionGrid.budget(0, Math.max(1, rangeScreenH));
            stepFailures = 0;
            sectionSteps = 0;
            scrollBy(openDown, probeSpan, () -> acceptOpen(token));
            return;
        }
        prepareBlockCapture();
        captureMoved = false;
        rejectStillPlace = false;
        if (blockShots != null && sectionEndBmp != null) filePlannedBlocks(sectionEndBmp);
        stepBudget = SectionGrid.budget(0, Math.max(1, rangeScreenH));
        stepFailures = 0;
        sectionSteps = 0;
        gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
        stepOpen(token);
    }

    /**
     * 終了が開始より上なら 1、下なら -1、まだ分からなければ 0。
     * 分からないときに、下だと決めない。
     */
    private int openSense() {
        if (!Float.isNaN(rawAtStart) && !Float.isNaN(rawAtEnd)) {
            if (rawAtEnd < rawAtStart - 0.5f) return 1;
            if (rawAtEnd > rawAtStart + 0.5f) return -1;
        }
        if (fingerTravel < 0) return 1;
        if (fingerTravel > 0) return -1;
        if (sectionStartBmp == null || sectionEndBmp == null) return 0;
        int[] band = buttonBand(sectionStartBmp);
        StitchMath.Shift rel = SectionPages.shift(sectionStartBmp, sectionEndBmp, band[0], band[1]);
        if (rel != null && rel.confident && rel.dy < 0) return 1;
        if (rel != null && rel.confident && rel.dy > 4) return -1;
        return 0;
    }

    private void stepOpen(int token) {
        if (token != sectionToken || !rangeMode) return;
        if (pageWalk) {
            if (chainClosed && pendingJump == null) {
                deliverPages(token);
                return;
            }
            scrollBy(openDown, Math.max(dp(36), probeSpan), () -> acceptOpen(token));
            return;
        }
        if (sectionPrev == null || sectionStartBmp == null) {
            abandonSection(token);
            return;
        }
        sectionStartBmp = fitBitmap(sectionStartBmp, sectionPrev.getWidth(), sectionPrev.getHeight());
        int[] band = buttonBand(sectionStartBmp);
        StitchMath.Shift rel = SectionPages.shift(sectionStartBmp, sectionPrev, band[0], band[1]);
        if (rel != null && (rel.unchanged || (rel.confident && rel.dy >= 0 && rel.dy < 8))) {
            if (blockShots != null) {
                boolean meet = sectionEndBmp != null && !pictureMoved(sectionStartBmp, sectionEndBmp);
                if (!(chainClosed || meet)) {
                    probeSpan = Math.max(dp(24), probeSpan);
                    probeStayed = false;
                    fillingGap = true;
                    if (gapPrevBmp == null && sectionPrev != null) {
                        gapPrevBmp = sectionPrev.copy(Bitmap.Config.ARGB_8888, false);
                    }
                    scrollBy(!openDown, probeSpan, () -> acceptOpen(token));
                    return;
                }
                chainClosed = true;
                noteJoined();
                filePlannedBlocks(sectionPrev);
                if (!blockRangeFilled()) {
                    abandonSection(token);
                    return;
                }
                deliverBlockRange(token);
                return;
            }
            if (openDown) appendStartCap();
            deliverSectionImage(token, pageLowerIsEnd && !openDown);
            return;
        }
        if (sectionSteps >= stepBudget) {
            abandonSection(token);
            return;
        }
        sectionSteps++;
        scrollBy(openDown, gestureSpan, () -> acceptOpen(token));
    }

    /**
     * 同じページの中の動きは、前のページと画素がつながる。
     * 最短の移動で画素が全くつながらなければ、隣のページである。
     */
    private void acceptPageWalk(Bitmap earlier, int token) {
        if (sectionSteps >= stepBudget) {
            earlier.recycle();
            abandonSection(token);
            return;
        }
        sectionSteps++;
        boolean same = probeBmp != null && samePage(probeBmp, earlier);
        int min = dp(36);
        boolean onePage = probeSpan <= min + dp(8);
        if (same || onStartScreen(earlier)) {
            if (same) extendHead(earlier);
            if (onStartScreen(earlier)) {
                if (pendingJump != null) placeJump();
                if (pendingJump != null || !pagesSolid()) {
                    earlier.recycle();
                    abandonSection(token);
                    return;
                }
                chainClosed = true;
                pagesChecked = true;
                deliverPages(token);
                return;
            }
            if (probeBmp != null && probeBmp != earlier && probeBmp != sectionPrev
                    && probeBmp != sectionStartBmp && probeBmp != sectionEndBmp && !probeBmp.isRecycled()) {
                probeBmp.recycle();
            }
            probeBmp = earlier;
            probeStayed = true;
            int cap = Math.max(1, rangeScreenH) * 40 / 100;
            probeSpan = Math.min(cap, Math.max(min, probeSpan + dp(12)));
            scrollBy(openDown, probeSpan, () -> acceptOpen(token));
            return;
        }
        if (!onePage) {
            holdJump(earlier);
            probeSpan = min;
            scrollBy(!openDown, probeSpan, () -> acceptOpen(token));
            return;
        }
        if (pendingJump != null && !samePage(pendingJump, earlier)) {
            pageTowardStart.add(0, pendingJump);
            pendingJump = null;
            pageTowardStart.add(1, earlier.copy(Bitmap.Config.ARGB_8888, false));
            if (probeBmp != null && probeBmp != earlier && probeBmp != sectionPrev
                    && probeBmp != sectionStartBmp && probeBmp != sectionEndBmp && !probeBmp.isRecycled()) {
                probeBmp.recycle();
            }
            probeBmp = earlier;
            probeStayed = false;
            probeSpan = min;
            scrollBy(openDown, probeSpan, () -> acceptOpen(token));
            return;
        }
        if (pendingJump != null) {
            if (pendingJump != earlier && !pendingJump.isRecycled()) pendingJump.recycle();
            pendingJump = null;
        }
        if (onStartScreen(earlier)) {
            earlier.recycle();
            if (pendingJump != null || !pagesSolid()) {
                abandonSection(token);
                return;
            }
            chainClosed = true;
            pagesChecked = true;
            deliverPages(token);
            return;
        }
        pageTowardStart.add(0, earlier.copy(Bitmap.Config.ARGB_8888, false));
        if (probeBmp != null && probeBmp != earlier && probeBmp != sectionPrev
                && probeBmp != sectionStartBmp && probeBmp != sectionEndBmp && !probeBmp.isRecycled()) {
            probeBmp.recycle();
        }
        probeBmp = earlier;
        probeStayed = false;
        probeSpan = min;
        scrollBy(openDown, probeSpan, () -> acceptOpen(token));
    }

    /** 飛ばした先のページを、今のページより終了側へ入れる。消して終わらない。 */
    private void placeJump() {
        if (pendingJump == null || pendingJump.isRecycled()) {
            pendingJump = null;
            return;
        }
        pageTowardStart.add(Math.min(1, pageTowardStart.size()), pendingJump);
        pendingJump = null;
    }

    /** 同じページの続きだけを、今のページの画像に足す。新しい区間にはしない。 */
    private void extendHead(Bitmap frame) {
        if (pageTowardStart.isEmpty() || frame == null) return;
        Bitmap head = pageTowardStart.get(0);
        if (head == null || head.isRecycled() || !samePage(head, frame)) return;
        boolean end = head == endPage;
        int oldH = head.getHeight();
        int below = SectionPages.sharedEdge(head, frame, true);
        int above = below > 0 ? 0 : SectionPages.sharedEdge(frame, head, true);
        Bitmap copy = head.copy(Bitmap.Config.ARGB_8888, false);
        Bitmap extra = frame.copy(Bitmap.Config.ARGB_8888, false);
        Bitmap grown = extendShot(copy, extra);
        if (grown != null && grown != head) {
            if (end && above > 0 && grown.getHeight() > oldH) endTapRow += grown.getHeight() - oldH;
            if (end) endPage = grown;
            if (head != sectionStartBmp && head != sectionEndBmp && head != sectionPrev && !head.isRecycled()) {
                head.recycle();
            }
            pageTowardStart.set(0, grown);
        } else if (copy != null && copy != head && !copy.isRecycled()) {
            copy.recycle();
        }
    }

    /** 画面上のタップを、そのときの画像の行にする。伸びたあとの高さでは割らない。 */
    private int tapOnScreen(int imageH, int screenY) {
        int row = rangeScreenH <= 0 ? screenY : screenY * imageH / Math.max(1, rangeScreenH);
        if (row < 1) row = 1;
        if (row > imageH) row = imageH;
        return row;
    }

    /** 余白が多くても、少し動いただけなら同じページ。画素が少しでも同じ行なら同じ。 */
    private boolean samePage(Bitmap left, Bitmap right) {
        if (left == null || right == null) return false;
        if (framesLink(left, right)) return true;
        if (SectionPages.sharedEdge(left, right, true) >= 24) return true;
        if (SectionPages.sharedEdge(right, left, true) >= 24) return true;
        int[] band = buttonBand(left);
        StitchMath.Shift rel = SectionPages.shift(left, right, band[0], band[1]);
        if (rel == null) return false;
        int h = Math.max(1, left.getHeight());
        return Math.abs(rel.dy) > 0 && Math.abs(rel.dy) < h / 2 && rel.ncc >= 0.35;
    }

    /** 開始の画面から、あいだのページを順に、終了の画面まで積む。 */
    private void deliverPages(int token) {
        if (!chainClosed || pendingJump != null) {
            abandonSection(token);
            return;
        }
        if (!pagesSolid()) {
            abandonSection(token);
            return;
        }
        sectionStrips.clear();
        boolean endBelow = captureStep < 0;
        stripsComplete = true;
        if (!endBelow) {
            appendPage(pageTowardStart.size() - 1, true);
            for (int i = pageTowardStart.size() - 2; i >= 0; i--) appendPage(i, false);
            appendStart(false);
        } else {
            appendStart(true);
            for (int i = 0; i < pageTowardStart.size(); i++) appendPage(i, i == pageTowardStart.size() - 1);
        }
        deliverSectionImage(token, false);
    }

    /** 開始の画面を、タップの内側だけ一度入れる。終了が下ならタップから下、上なら上端からタップまで。 */
    private void appendStart(boolean fromTapDown) {
        if (sectionStartBmp == null) return;
        int h = sectionStartBmp.getHeight();
        int tap = tapOnScreen(h, rangeStartY);
        if (fromTapDown) {
            if (h - tap >= 1) sectionStrips.add(SectionPages.crop(sectionStartBmp, tap, h));
        } else if (tap > 1) {
            sectionStrips.add(SectionPages.crop(sectionStartBmp, 0, tap));
        }
    }

    /** ページを文書の順の位置へ。最後の終了ページは、覚えたタップ行で切る。 */
    private void appendPage(int index, boolean endCut) {
        if (index < 0 || index >= pageTowardStart.size()) return;
        Bitmap page = pageTowardStart.get(index);
        if (page == null || page.isRecycled()) return;
        Bitmap piece = page;
        if (endCut) {
            int h = page.getHeight();
            int tap = page == endPage && endTapRow > 0 ? endTapRow : tapOnScreen(h, rangeEndY);
            tap = Math.max(1, Math.min(tap, h));
            boolean endBelow = captureStep < 0;
            piece = endBelow ? SectionPages.crop(page, 0, tap) : SectionPages.crop(page, tap, h);
        }
        if (index == 0 && sectionStartBmp != null && samePage(sectionStartBmp, page)) {
            Bitmap extra = pageRest(sectionStartBmp, piece, captureStep < 0);
            if (piece != page && extra != piece && !piece.isRecycled()) piece.recycle();
            if (extra != null) sectionStrips.add(extra);
            return;
        }
        if (endCut) sectionStrips.add(piece);
        else sectionStrips.add(page.copy(Bitmap.Config.ARGB_8888, false));
    }

    /**
     * 開始画面がページ画像のどこに写っているかを、ページの画素のまま探す。
     * 余白や繰り返しだけでは切らない。一致した行は入れず、一致しない続きは残す。
     */
    private Bitmap pageRest(Bitmap start, Bitmap page, boolean pageIsBelow) {
        int w = Math.min(start.getWidth(), page.getWidth());
        int sh = start.getHeight();
        int ph = page.getHeight();
        if (w < 8 || sh < 8 || ph < 8) return null;
        int[] small = new int[w * sh];
        int[] tall = new int[w * ph];
        start.getPixels(small, 0, w, 0, 0, w, sh);
        page.getPixels(tall, 0, w, 0, 0, w, ph);
        int origin = placeStart(small, sh, tall, ph, w);
        if (origin != Integer.MIN_VALUE) return cropRest(page, origin, sh, pageIsBelow);
        return freshRest(page, small, sh, tall, ph, w, pageIsBelow);
    }

    /**
     * コントラストのある行が一つの位置で一致したときだけ、その上端を返す。
     * いちばん差が小さいだけでは返さない。
     */
    private int placeStart(int[] start, int sh, int[] page, int ph, int w) {
        int minOverlap = Math.max(24, Math.min(sh, ph) / 6);
        int originMin = minOverlap - sh;
        int originMax = ph - minOverlap;
        if (originMax < originMin) return Integer.MIN_VALUE;
        int step = Math.max(2, Math.min(sh, ph) / 20);
        int best = Integer.MIN_VALUE;
        double bestMad = 1e9;
        int bestContrast = 0;
        int bestMatched = 0;
        int second = Integer.MIN_VALUE;
        double secondMad = 1e9;
        for (int origin = originMin; origin <= originMax; origin += step) {
            int[] fit = fitOrigin(start, sh, page, ph, w, origin);
            double mad = fit[0] / 100.0;
            if (mad < bestMad) {
                if (best != Integer.MIN_VALUE && Math.abs(origin - best) > 6) {
                    second = best;
                    secondMad = bestMad;
                }
                bestMad = mad;
                best = origin;
                bestContrast = fit[1];
                bestMatched = fit[2];
            } else if (best != Integer.MIN_VALUE && Math.abs(origin - best) > 6 && mad < secondMad) {
                second = origin;
                secondMad = mad;
            }
        }
        if (best == Integer.MIN_VALUE) return Integer.MIN_VALUE;
        int from = Math.max(originMin, best - step);
        int to = Math.min(originMax, best + step);
        for (int origin = from; origin <= to; origin++) {
            int[] fit = fitOrigin(start, sh, page, ph, w, origin);
            double mad = fit[0] / 100.0;
            if (mad < bestMad) {
                bestMad = mad;
                best = origin;
                bestContrast = fit[1];
                bestMatched = fit[2];
            }
        }
        boolean unique = second == Integer.MIN_VALUE || Math.abs(second - best) <= 6 || secondMad >= bestMad + 8;
        if (bestContrast >= 8 && bestMatched * 2 >= bestContrast && bestMad <= 14 && unique) return best;
        return Integer.MIN_VALUE;
    }

    /** @return {mad*100, contrastRows, matchedRows}。余白の行は数えない。 */
    private static int[] fitOrigin(int[] start, int sh, int[] page, int ph, int w, int origin) {
        int row0 = Math.max(0, -origin);
        int row1 = Math.min(sh, ph - origin);
        if (row1 - row0 < 16) return new int[]{25500, 0, 0};
        long sum = 0;
        int contrast = 0;
        int matched = 0;
        int stride = Math.max(1, (row1 - row0) / 24);
        for (int r = row0; r < row1; r += stride) {
            if (rowSpread(start, w, r) < 12) continue;
            int mad = rowPair(start, r, page, origin + r, w);
            contrast++;
            sum += mad;
            if (mad <= 12) matched++;
        }
        int mean = contrast == 0 ? 25500 : (int) (sum * 100 / contrast);
        return new int[]{mean, contrast, matched};
    }

    /**
     * 位置を一つに決められないとき、対応する行が続いた塊だけを開始画面として外す。
     * 別の行にたまたま似ているだけでは落とさない。塊の手前も後ろも残す。
     */
    private Bitmap freshRest(Bitmap page, int[] start, int sh, int[] tall, int ph, int w, boolean pageIsBelow) {
        int step = Math.max(2, Math.min(sh, ph) / 30);
        int originMin = Math.max(24, Math.min(sh, ph) / 6) - sh;
        int originMax = ph - Math.max(24, Math.min(sh, ph) / 6);
        int bestOrigin = Integer.MIN_VALUE;
        int bestRun = 0;
        int secondRun = 0;
        if (originMax >= originMin) {
            for (int origin = originMin; origin <= originMax; origin += step) {
                int run = consecutiveRun(start, sh, tall, ph, w, origin);
                if (run > bestRun) {
                    if (bestOrigin != Integer.MIN_VALUE && Math.abs(origin - bestOrigin) > 6) {
                        secondRun = bestRun;
                    }
                    bestRun = run;
                    bestOrigin = origin;
                } else if (bestOrigin != Integer.MIN_VALUE && Math.abs(origin - bestOrigin) > 6
                        && run > secondRun) {
                    secondRun = run;
                }
            }
        }
        if (bestOrigin != Integer.MIN_VALUE && bestRun > secondRun && bestRun >= 3) {
            Bitmap cut = cropRest(page, bestOrigin, sh, pageIsBelow);
            if (cut != null) return cut;
        }
        if (bestOrigin != Integer.MIN_VALUE) {
            int[] fit = fitOrigin(start, sh, tall, ph, w, bestOrigin);
            if (fit[1] >= 4 && fit[0] <= 1800 && fit[2] * 2 >= fit[1]) {
                Bitmap cut = cropRest(page, bestOrigin, sh, pageIsBelow);
                if (cut != null) return cut;
            }
        }
        return sideRest(page, tall, start, sh, ph, w, pageIsBelow);
    }

    /**
     * 位置が一つに決まらないとき、範囲の側で開始画面と一致しない行だけ残す。
     * 開始画面の行は入れない。続きが無ければ null。
     */
    private Bitmap sideRest(Bitmap page, int[] tall, int[] start, int sh, int ph, int w, boolean pageIsBelow) {
        int extra = Math.max(0, ph - sh);
        int from;
        int to;
        if (extra >= 8) {
            from = pageIsBelow ? ph - extra : 0;
            to = pageIsBelow ? ph : extra;
        } else {
            int changed = 0;
            int edge = pageIsBelow ? ph - 1 : 0;
            int step = pageIsBelow ? -1 : 1;
            for (int y = edge; y >= 0 && y < ph; y += step) {
                if (rowSpread(tall, w, y) < 12) {
                    changed++;
                    continue;
                }
                int bestMad = 255;
                for (int s = 0; s < sh; s += 4) {
                    int mad = rowPair(tall, y, start, s, w);
                    if (mad < bestMad) bestMad = mad;
                }
                if (bestMad <= 14) break;
                changed++;
            }
            if (changed < 8) return null;
            from = pageIsBelow ? ph - changed : 0;
            to = pageIsBelow ? ph : changed;
        }
        int matched = 0;
        int seen = 0;
        int blank = 0;
        for (int y = from; y < to; y += 2) {
            if (rowSpread(tall, w, y) < 12) {
                blank++;
                continue;
            }
            seen++;
            int bestMad = 255;
            for (int s = 0; s < sh; s += 4) {
                int mad = rowPair(tall, y, start, s, w);
                if (mad < bestMad) bestMad = mad;
            }
            if (bestMad <= 14) matched++;
        }
        if (seen >= 4 && matched * 2 >= seen) return null;
        if (seen < 4 && blank < 4) return null;
        return SectionPages.crop(page, from, to);
    }

    /** 同じずれで、コントラストのある行が何行続いたか。別の行への似せは数えない。 */
    private static int consecutiveRun(int[] start, int sh, int[] page, int ph, int w, int origin) {
        int row0 = Math.max(0, -origin);
        int row1 = Math.min(sh, ph - origin);
        int best = 0;
        int run = 0;
        for (int r = row0; r < row1; r += 2) {
            if (rowSpread(start, w, r) < 12) continue;
            int py = origin + r;
            if (py < 0 || py >= ph) {
                run = 0;
                continue;
            }
            if (rowPair(start, r, page, py, w) <= 14) {
                run++;
                if (run > best) best = run;
            } else {
                run = 0;
            }
        }
        return best;
    }

    private Bitmap cropRest(Bitmap page, int origin, int sh, boolean pageIsBelow) {
        int ph = page.getHeight();
        if (pageIsBelow) {
            int from = origin + sh;
            if (from < 0) from = 0;
            if (from >= ph) return null;
            return SectionPages.crop(page, from, ph);
        }
        int to = Math.min(ph, origin);
        if (to <= 0) return null;
        return SectionPages.crop(page, 0, to);
    }

    private static int rowSpread(int[] px, int w, int y) {
        if (y < 0) return 0;
        int base = y * w;
        if (base < 0 || base + w > px.length) return 0;
        long sum = 0;
        int n = 0;
        for (int x = 0; x < w; x += 8) {
            sum += (px[base + x] >> 16) & 255;
            n++;
        }
        if (n == 0) return 0;
        int mean = (int) (sum / n);
        long dev = 0;
        for (int x = 0; x < w; x += 8) {
            dev += Math.abs(((px[base + x] >> 16) & 255) - mean);
        }
        return (int) (dev / n);
    }

    private static int rowPair(int[] a, int ay, int[] b, int by, int w) {
        if (ay < 0 || by < 0) return 255;
        int aa = ay * w;
        int bb = by * w;
        if (aa < 0 || bb < 0 || aa + w > a.length || bb + w > b.length) return 255;
        long sum = 0;
        int n = 0;
        for (int x = 0; x < w; x += 8) {
            int ca = (a[aa + x] >> 16) & 255;
            int cb = (b[bb + x] >> 16) & 255;
            sum += Math.abs(ca - cb);
            n++;
        }
        return n == 0 ? 255 : (int) (sum / n);
    }

    /** となりどうしが同じページなら一つにする。抜けたページや、まだ置いていない越境があればそろっていない。 */
    private boolean pagesSolid() {
        if (pendingJump != null || pageTowardStart.isEmpty()) return false;
        for (int i = 0; i < pageTowardStart.size() - 1; ) {
            Bitmap left = pageTowardStart.get(i);
            Bitmap right = pageTowardStart.get(i + 1);
            if (left == null || right == null || !samePage(left, right)) {
                i++;
                continue;
            }
            int oldEndH = right == endPage ? right.getHeight() : left == endPage ? left.getHeight() : 0;
            boolean endOnRight = right == endPage;
            boolean endOnLeft = left == endPage;
            int addedAbove = 0;
            if (endOnRight) addedAbove = SectionPages.sharedEdge(left, right, true);
            else if (endOnLeft) addedAbove = SectionPages.sharedEdge(right, left, true);
            Bitmap grown = extendShot(left.copy(Bitmap.Config.ARGB_8888, false),
                    right.copy(Bitmap.Config.ARGB_8888, false));
            if (grown != null) {
                if (addedAbove > 0 && grown.getHeight() > oldEndH) {
                    endTapRow += grown.getHeight() - oldEndH;
                }
                pageTowardStart.set(i, grown);
                pageTowardStart.remove(i + 1);
                if (left == endPage || right == endPage) endPage = grown;
                if (left != endPage && left != sectionStartBmp && left != sectionEndBmp
                        && left != sectionPrev && !left.isRecycled()) left.recycle();
                if (right != endPage && right != sectionStartBmp && right != sectionEndBmp
                        && right != sectionPrev && !right.isRecycled()) right.recycle();
                continue;
            }
            i++;
        }
        return !pageTowardStart.isEmpty();
    }

    private void clearPageWalk() {
        for (Bitmap page : pageTowardStart) {
            if (page != null && page != sectionStartBmp && page != sectionEndBmp
                    && page != sectionPrev && !page.isRecycled()) {
                page.recycle();
            }
        }
        pageTowardStart.clear();
        endPage = null;
        endTapRow = -1;
    }

    private void acceptOpen(int token) {
        if (token != sectionToken || !rangeMode || sectionPrev == null) return;
        Bitmap earlier = ProjectionService.copyHeld();
        if (earlier == null) {
            stepFailures++;
            if (stepFailures >= 6) abandonSection(token);
            else stepOpen(token);
            return;
        }
        if (pageWalk) {
            acceptPageWalk(earlier, token);
            return;
        }
        if (blockShots != null) {
            if (fillingGap) {
                followGap(earlier, token);
                return;
            }
            captureMoved = pictureMoved(sectionPrev, earlier);
            if (!captureMoved) {
                earlier.recycle();
                stepFailures++;
                if (stepFailures >= 8) {
                    if (openUnverified && !openFlipped) turnOpenAround(token);
                    else abandonSection(token);
                } else {
                    stepOpen(token);
                }
                return;
            }
            filePlannedBlocks(earlier);
            captureMoved = false;
            if (stepSkipped || !framesLink(sectionPrev, earlier)) {
                stepSkipped = false;
                keepAndReturn(earlier, token);
                return;
            }
            stepFailures = 0;
            if (onStartScreen(earlier)) {
                finishAtStart(earlier, token);
                return;
            }
            holdPrev(earlier);
            stepOpen(token);
            return;
        }
        int h = sectionPrev.getHeight();
        int[] band = buttonBand(sectionPrev);
        StitchMath.Shift moved = SectionPages.shift(sectionPrev, earlier, band[0], band[1]);
        if (moved != null && moved.unchanged) {
            earlier.recycle();
            if (openUnverified && !openFlipped) {
                turnOpenAround(token);
                return;
            }
            stepFailures++;
            if (stepFailures >= 6) abandonSection(token);
            else stepOpen(token);
            return;
        }
        StitchMath.Edge edge = openDown
                ? SectionPages.pageEdge(sectionPrev, earlier)
                : SectionPages.pageEdge(earlier, sectionPrev);
        if (!edge.matched && openDown) {
            StitchMath.Edge joint = SectionPages.junction(earlier, sectionPrev);
            if (joint.matched && joint.dy > 4 && joint.dy < earlier.getHeight()) {
                commitLowerTail(earlier, joint.dy, pageHeld);
                pageLowerIsEnd = false;
                int saved = earlier.getHeight() - joint.dy;
                holdPrev(earlier);
                savedFromRow = saved;
                stepFailures = 0;
                gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
                stepOpen(token);
                return;
            }
        } else if (!edge.matched) {
            StitchMath.Edge joint = SectionPages.junction(sectionPrev, earlier);
            if (joint.matched && joint.dy > 4 && joint.dy < h) edge = joint;
        }
        if (edge.matched && edge.dy > 4 && edge.dy < h) {
            commitPageJoin(sectionPrev, edge.dy, true, pageLowerIsEnd);
            pageLowerIsEnd = false;
            holdPrev(earlier);
            stepFailures = 0;
            gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
            stepOpen(token);
            return;
        }
        earlier.recycle();
        stepFailures++;
        int tried = gestureSpan;
        gestureSpan = nextGesture(tried);
        scrollBy(!openDown, tried, () -> stepOpen(token));
    }

    /** その向きへは進めないので、反対へ折り返す。反対側で足した帯は捨てる。 */
    private void turnOpenAround(int token) {
        openFlipped = true;
        openDown = !openDown;
        coverDown = openDown;
        pageStep = openDown ? 1 : -1;
        captureStep = openDown ? 1 : -1;
        holeSlot = -1;
        gapAnchor = -1;
        fillingGap = false;
        chainClosed = false;
        releaseGap();
        stepSkipped = false;
        restoreShotPlan();
        if (pendingEnd) commitPendingEnd();
        noteJoined();
        prepareBlockCapture();
        captureMoved = false;
        rejectStillPlace = false;
        if (blockShots != null && sectionEndBmp != null) filePlannedBlocks(sectionEndBmp);
        for (Bitmap strip : sectionStrips) {
            if (strip != null && !strip.isRecycled()) strip.recycle();
        }
        sectionStrips.clear();
        pageLowerIsEnd = true;
        holdPrev(sectionEndBmp);
        stepFailures = 0;
        gestureSpan = Math.max(dp(48), Math.max(1, rangeScreenH) * 35 / 100);
        stepOpen(token);
    }

    private int frameEndY(int frameH) {
        if (rangeEndY < 0 || rangeScreenH <= 0) return frameH - 1;
        return Math.max(0, Math.min(frameH, rangeEndY * frameH / rangeScreenH));
    }

    private void abandonSection(int token) {
        if (token != sectionToken) return;
        clearSectionBitmaps();
        rangeRestart(getString(R.string.toast_range_incomplete));
    }

    private Bitmap fitBitmap(Bitmap src, int w, int h) {
        if (src == null || w <= 0 || h <= 0) return src;
        if (src.getWidth() == w && src.getHeight() == h) return src;
        Bitmap scaled = Bitmap.createScaledBitmap(src, w, h, true);
        if (scaled != src) src.recycle();
        return scaled;
    }

    private void holdPrev(Bitmap next) {
        if (sectionPrev != null && sectionPrev != sectionStartBmp
                && sectionPrev != sectionEndBmp && sectionPrev != next) {
            sectionPrev.recycle();
        }
        sectionPrev = next;
        savedFromRow = next == null ? 0 : next.getHeight();
    }

    private int[] buttonBand(Bitmap bmp) {
        if (bmp == null || lp == null || rangeScreenH <= 0) return new int[]{0, 0};
        int top = lp.y * bmp.getHeight() / rangeScreenH;
        int bot = (lp.y + Math.max(1, lp.height)) * bmp.getHeight() / rangeScreenH;
        top = Math.max(0, Math.min(top, bmp.getHeight()));
        bot = Math.max(top, Math.min(bot, bmp.getHeight()));
        return new int[]{top, bot};
    }

    private void scrollBy(boolean down, int span, Runnable after) {
        scrollBy(down, span, after, false);
    }

    /** exact のときは、細かいずれを寄せるために dp(36) まで引き上げない。 */
    private void scrollBy(boolean down, int span, Runnable after, boolean exact) {
        android.graphics.Rect b = screenBounds();
        int travel = exact
                ? Math.max(1, Math.min(span, b.height() * 70 / 100))
                : Math.max(dp(36), Math.min(span, b.height() * 70 / 100));
        int x = Math.max(1, b.width() / 2);
        int y0 = down ? b.height() * 3 / 4 : b.height() / 4;
        int y1 = down ? y0 - travel : y0 + travel;
        if (!exact) y1 = Math.max(dp(40), Math.min(b.height() - dp(40), y1));
        else y1 = Math.max(1, Math.min(b.height() - 1, y1));
        Path path = new Path();
        path.moveTo(x, y0);
        path.lineTo(x, y1);
        int duration = exact ? Math.max(90, Math.min(280, travel * 10)) : 460;
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, duration))
                .build();
        boolean started = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                main.postDelayed(after, 320);
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                main.post(after);
            }
        }, null);
        if (!started) main.post(after);
    }

    private void deliverSectionImage(int token, boolean sameScreen) {
        if (token != sectionToken) return;
        if (scrollKind == SectionGrid.PIXEL && !sameScreen && !pixelSpanSolid()) {
            abandonSection(token);
            return;
        }
        if (SectionGrid.indexed(scrollKind) && pageRoute.length > 1) {
            if (!trimPageSeams() || !laterPagesKept()) {
                abandonSection(token);
                return;
            }
        }
        final Bitmap start = sectionStartBmp;
        final int startY = sectionStartBmp == null || rangeScreenH <= 0
                ? rangeStartY
                : rangeStartY * sectionStartBmp.getHeight() / Math.max(1, rangeScreenH);
        final int endY = sectionStartBmp == null || rangeScreenH <= 0
                ? rangeEndY
                : rangeEndY * sectionStartBmp.getHeight() / Math.max(1, rangeScreenH);
        final java.util.ArrayList<Bitmap> strips = new java.util.ArrayList<>();
        if (SectionGrid.indexed(scrollKind) && pageShots != null && pageRoute.length > 1) {
            if (coverDown) {
                for (int i = pageShots.length - 1; i >= 0; i--) {
                    if (pageShots[i] != null) strips.add(pageShots[i]);
                }
                if (sectionStartBmp != null) {
                    int h = sectionStartBmp.getHeight();
                    int tap = rangeScreenH <= 0 ? rangeStartY : rangeStartY * h / Math.max(1, rangeScreenH);
                    tap = Math.max(1, Math.min(tap, h));
                    strips.add(SectionPages.crop(sectionStartBmp, 0, tap));
                }
            } else {
                for (int i = 0; i < pageShots.length; i++) {
                    if (pageShots[i] != null) strips.add(pageShots[i]);
                }
            }
            for (Bitmap strip : sectionStrips) {
                if (strip != null && !strip.isRecycled()) strip.recycle();
            }
            sectionStrips.clear();
            pageShots = null;
            pageHow = null;
            pageFull = null;
            pageMeasured = null;
        } else {
            strips.addAll(sectionStrips);
            sectionStrips.clear();
        }
        final String pkg = rangePkg;
        final int gen = rangeGen;
        final boolean upward = coverDown;
        final boolean ready = stripsComplete;
        io.execute(() -> {
            Bitmap out = null;
            File file = null;
            try {
                out = upward || ready
                        ? SectionPages.stack(strips)
                        : SectionPages.join(start, startY, strips, sameScreen, endY, null, null);
                if (out != null) file = writePng(out);
            } catch (Throwable ex) {
                Log.e(TAG, "section save", ex);
            } finally {
                if (out != null) out.recycle();
                for (Bitmap b : strips) {
                    if (b != null && !b.isRecycled()) b.recycle();
                }
            }
            File saved = file;
            main.post(() -> {
                clearSectionBitmaps();
                if (gen != rangeGen) {
                    if (saved != null) saved.delete();
                    setButtonShown(true);
                    return;
                }
                if (saved == null) {
                    rangeRestart(getString(R.string.toast_range_empty));
                    return;
                }
                rangeMode = false;
                limitStop = false;
                busy = true;
                stitching = false;
                setButtonShown(true);
                setStatus(ButtonAppearance.STATUS_WORKING);
                afterSaved(saved, pkg);
            });
        });
    }

    private void finishLongRange() {
        if (stitching) return;
        stitching = true;
        stopWatchingTouches();
        ProjectionService.setAcceptFrames(false);
        revealVisuals();
        toast(getString(R.string.toast_range_stitching));
        setStatus(ButtonAppearance.STATUS_WORKING);
        ProjectionService.Recording rec = ProjectionService.stopRecording();
        final int startY = rangeStartY;
        final int endY = rangeEndY;
        final boolean haveEnd = endY >= 0 && !limitStop;
        final boolean scrolled = rangeScrolled;
        final int screenH = rec.screenH > 0 ? rec.screenH : rangeScreenH;
        final String pkg = rangePkg;
        final int gen = rangeGen;
        hideMarkLayer();
        io.execute(() -> {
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
        userScrolled = false;
        fingerTravel = 0;
        lastFingerScrollY = Integer.MIN_VALUE;
        notedFrom = -1;
        openDown = false;
        openUnverified = false;
        openFlipped = false;
        sectionSurveying = false;
        startKind = SectionGrid.NONE;
        endKind = SectionGrid.NONE;
        following = false;
        followLifted = false;
        needStartFrame = false;
        anchorSaved = false;
        anchorPending = false;
        stopWatchingTouches();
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
        setStatus(ButtonAppearance.STATUS_IDLE);
        if (!ProjectionService.startRecording(new File(getCacheDir(), "range"))) {
            toast(getString(R.string.toast_range_denied));
            cancelRange(false);
            return;
        }
        ProjectionService.setAcceptFrames(false);
        captureCleanPage(0);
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
