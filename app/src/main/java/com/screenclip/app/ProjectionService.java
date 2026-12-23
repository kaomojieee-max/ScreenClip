package com.screenclip.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 範囲撮影のあいだ画面を収録する。同意ダイアログはボタンが表示されているあいだ一度だけで、
 * 収録用の前景サービスを止めない限り聞き直さない。
 */
public class ProjectionService extends Service {
    static final String EXTRA_CODE = "code";
    static final String EXTRA_DATA = "data";

    private static final String TAG = "ScreenClip";
    private static final String CHANNEL = "projection";
    private static final int NOTE_ID = 41;
    private static final int MAX_FRAMES = 700;
    private static final long MIN_GAP_MS = 80;
    /** 50画面分をメモリに載せるため、横は640に落とす。 */
    private static final int MAX_WIDTH = 640;

    interface Listener {
        void onReady();

        void onDenied();

        void onStopped();

        void onLimit();
    }

    static final class Recording {
        final List<RangeAssembler.Shot> shots = new ArrayList<>();
        int width;
        int height;
        int screenW;
        int screenH;
    }

    private static final Object LOCK = new Object();
    private static ProjectionService instance;
    private static Listener listener;

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private Handler handler;
    private int capW;
    private int capH;
    private int screenW;
    private int screenH;
    private volatile boolean recording;
    private volatile boolean acceptFrames;
    private volatile boolean hideOccluder = true;
    private final List<RangeAssembler.Shot> shots = new ArrayList<>();
    private long lastSave;
    private int saved;
    private boolean limitTold;
    /** 画面が止まって次のバッファが来なくても、直前の画面を残す。 */
    private Bitmap held;
    private long heldAt;
    private long heldFlushedAt;
    private boolean watchContent;
    private int[] baselineSig;
    private boolean contentChanged;
    /** 線を消しているあいだに届いた画面だけを、終了コマとして保存してよい。 */
    private volatile boolean captureClean;
    private boolean heldClean;

    static void setListener(Listener l) {
        listener = l;
    }

    static boolean isReady() {
        ProjectionService s = instance;
        return s != null && s.projection != null && s.reader != null;
    }

    static void requestConsent(Context context) {
        Intent i = new Intent(context, CaptureConsentActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        context.startActivity(i);
    }

    static void notifyDenied() {
        Listener l = listener;
        if (l != null) l.onDenied();
    }

    static boolean startRecording(File dir) {
        ProjectionService s = instance;
        if (s == null || s.reader == null) return false;
        return s.begin(dir);
    }

    /** false のあいだは、線が見えているコマを保存しない。最新の画面は捨てずに残す。 */
    static void setAcceptFrames(boolean accept) {
        ProjectionService s = instance;
        if (s != null) s.acceptFrames = accept;
    }

    /** 直近のバッファの時刻。まだ一枚も来ていなければ 0。 */
    static long heldTime() {
        ProjectionService s = instance;
        return s == null ? 0 : s.heldAt;
    }

    /**
     * いま残している画面を1コマとして保存する。
     * 画面が止まって新しいバッファが来ないときでも、直前の画面を使える。
     */
    static boolean saveHeldFrame() {
        ProjectionService s = instance;
        if (s == null) return false;
        return s.flushHeld();
    }

    /** いま映っている画面の複製。収録中でなくても、最新バッファがあれば返す。 */
    static Bitmap copyHeld() {
        ProjectionService s = instance;
        if (s == null) return null;
        synchronized (LOCK) {
            if (s.held == null) return null;
            return s.held.copy(Bitmap.Config.ARGB_8888, false);
        }
    }

    static int[] contentSignature(Bitmap bmp) {
        return signature(bmp);
    }

    /** 同じ画面か。速いスクロールのつなぎには使わない。 */
    static boolean samePage(int[] a, int[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        int n = 0;
        for (int i = 0; i < a.length; i++) {
            if (Math.abs(a[i] - b[i]) > 14) n++;
        }
        return n < 6;
    }

    /**
     * 開始タップの瞬間のページを、収録の先頭コマとして固定する。
     * このあとスクロールして足すコマは、このページの後ろにだけ並ぶ。
     */
    static boolean saveAnchor(Bitmap bmp) {
        ProjectionService s = instance;
        if (s == null || bmp == null) return false;
        Bitmap use = bmp;
        Bitmap scaled = null;
        if (s.capW > 0 && s.capH > 0 && (bmp.getWidth() != s.capW || bmp.getHeight() != s.capH)) {
            scaled = Bitmap.createScaledBitmap(bmp, s.capW, s.capH, true);
            if (scaled != null) use = scaled;
        }
        boolean wrote = s.writeShot(use, true, true);
        if (scaled != null && scaled != bmp) scaled.recycle();
        if (!wrote) return false;
        synchronized (LOCK) {
            int n = s.shots.size();
            if (n > 1) {
                RangeAssembler.Shot anchor = s.shots.remove(n - 1);
                s.shots.add(0, anchor);
            }
        }
        return true;
    }

    /** 線が写っていないと分かっている画面だけ保存する。線が見えている画面は捨てる。 */
    static boolean saveHeldIfClean() {
        ProjectionService s = instance;
        if (s == null) return false;
        synchronized (LOCK) {
            if (!s.heldClean) return false;
        }
        return s.flushHeld();
    }

    /**
     * 開始の緑線が写っていなければ保存する。
     * 線を描いたあとのバッファは、開始コマにしない。
     */
    static boolean saveHeldWithoutStartLine(int screenY, int screenH) {
        ProjectionService s = instance;
        if (s == null) return false;
        return s.flushHeldIfNoStartLine(screenY, screenH);
    }

    static void setCaptureClean(boolean clean) {
        ProjectionService s = instance;
        if (s != null) s.captureClean = clean;
    }

    /** このあと届く画面が、呼び出し時点と違えば contentDidChange が true。 */
    static void watchForChange() {
        ProjectionService s = instance;
        if (s == null) return;
        synchronized (LOCK) {
            s.watchContent = true;
            s.contentChanged = false;
            s.baselineSig = null;
        }
    }

    static boolean contentDidChange() {
        ProjectionService s = instance;
        if (s == null) return false;
        synchronized (LOCK) {
            return s.contentChanged;
        }
    }

    /** 変化を一度だけ取り出す。次のコマを新しい基準にする。 */
    static boolean consumeContentChange() {
        ProjectionService s = instance;
        if (s == null) return false;
        synchronized (LOCK) {
            boolean changed = s.contentChanged;
            s.contentChanged = false;
            if (changed) s.baselineSig = null;
            return changed;
        }
    }

    static void endWatch() {
        ProjectionService s = instance;
        if (s == null) return;
        synchronized (LOCK) {
            s.watchContent = false;
        }
    }

    static void setHideOccluder(boolean hide) {
        ProjectionService s = instance;
        if (s != null) s.hideOccluder = hide;
    }

    static Recording stopRecording() {
        ProjectionService s = instance;
        if (s == null) return new Recording();
        return s.end();
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, ProjectionService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        thread = new HandlerThread("screenclip-capture");
        thread.start();
        handler = new Handler(thread.getLooper());
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL,
                getString(R.string.proj_channel), NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        promote();
        if (projection == null && intent != null && intent.hasExtra(EXTRA_DATA)) {
            int code = intent.getIntExtra(EXTRA_CODE, 0);
            Intent data = readData(intent);
            if (data != null) openProjection(code, data);
        }
        return START_NOT_STICKY;
    }

    private void promote() {
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.proj_text))
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTE_ID, n);
        }
    }

    private void openProjection(int code, Intent data) {
        try {
            MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
            projection = mpm.getMediaProjection(code, data);
            if (projection == null) {
                notifyDenied();
                stopSelf();
                return;
            }
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    Listener l = listener;
                    if (l != null) l.onStopped();
                    releaseDisplay();
                }
            }, handler);
            if (!openDisplay()) {
                notifyDenied();
                stopSelf();
                return;
            }
            Listener l = listener;
            if (l != null) l.onReady();
        } catch (RuntimeException e) {
            Log.e(TAG, "projection failed", e);
            notifyDenied();
            stopSelf();
        }
    }

    private boolean openDisplay() {
        WindowManager wm = getSystemService(WindowManager.class);
        android.graphics.Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        screenW = Math.max(1, bounds.width());
        screenH = Math.max(1, bounds.height());
        capW = screenW;
        capH = screenH;
        if (capW > MAX_WIDTH) {
            capH = Math.max(1, capH * MAX_WIDTH / capW);
            capW = MAX_WIDTH;
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int dpi = Math.max(1, Math.round(dm.densityDpi * (capW / (float) screenW)));
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(this::onImage, handler);
        display = projection.createVirtualDisplay("ScreenClip",
                capW, capH, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, handler);
        return display != null;
    }

    private void onImage(ImageReader r) {
        Image image = null;
        try {
            image = r.acquireLatestImage();
        } catch (RuntimeException e) {
            return;
        }
        if (image == null) return;
        try {
            if (!recording || saved >= MAX_FRAMES) {
                if (recording && saved >= MAX_FRAMES && !limitTold) {
                    limitTold = true;
                    Listener l = listener;
                    if (l != null) l.onLimit();
                }
                return;
            }
            Bitmap bmp = toBitmap(image);
            if (bmp == null) return;
            if (isBlank(bmp)) {
                bmp.recycle();
                return;
            }
            remember(bmp);
            if (acceptFrames) writeShot(bmp, hideOccluder, false);
            bmp.recycle();
        } finally {
            image.close();
        }
    }

    private boolean begin(File dir) {
        if (dir.exists()) {
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
        } else if (!dir.mkdirs()) {
            return false;
        }
        synchronized (LOCK) {
            shots.clear();
            saved = 0;
            lastSave = 0;
            limitTold = false;
            hideOccluder = true;
            acceptFrames = false;
            recording = true;
            if (held != null) held.recycle();
            held = null;
            heldAt = 0;
            heldFlushedAt = 0;
            watchContent = false;
            baselineSig = null;
            contentChanged = false;
            captureClean = false;
            heldClean = false;
        }
        return true;
    }

    private Recording end() {
        Recording out = new Recording();
        out.width = capW;
        out.height = capH;
        out.screenW = screenW;
        out.screenH = screenH;
        synchronized (LOCK) {
            recording = false;
            watchContent = false;
            out.shots.addAll(shots);
            shots.clear();
            saved = 0;
            if (held != null) held.recycle();
            held = null;
            heldAt = 0;
        }
        return out;
    }

    /** 画面が動いていなくても、あとから保存できるよう最新の1枚を残す。 */
    private void remember(Bitmap src) {
        Bitmap copy = src.copy(Bitmap.Config.ARGB_8888, false);
        if (copy == null) return;
        int[] sig = signature(copy);
        boolean clean = captureClean;
        synchronized (LOCK) {
            if (held != null) held.recycle();
            held = copy;
            heldAt = SystemClock.uptimeMillis();
            heldClean = clean;
            if (watchContent && baselineSig == null) baselineSig = sig;
            else if (watchContent && differs(baselineSig, sig)) contentChanged = true;
        }
    }

    private boolean flushHeld() {
        Bitmap copy;
        long at;
        synchronized (LOCK) {
            if (!recording || held == null || heldAt == 0 || heldAt == heldFlushedAt) return false;
            copy = held.copy(Bitmap.Config.ARGB_8888, false);
            at = heldAt;
        }
        if (copy == null) return false;
        boolean wrote = writeShot(copy, true, true);
        copy.recycle();
        if (wrote) {
            synchronized (LOCK) {
                heldFlushedAt = at;
            }
        }
        return wrote;
    }

    private boolean flushHeldIfNoStartLine(int screenY, int screenH) {
        Bitmap copy;
        long at;
        synchronized (LOCK) {
            if (!recording || held == null || heldAt == 0 || heldAt == heldFlushedAt) return false;
            if (showsStartLine(held, screenY, screenH > 0 ? screenH : this.screenH)) return false;
            copy = held.copy(Bitmap.Config.ARGB_8888, false);
            at = heldAt;
        }
        if (copy == null) return false;
        boolean wrote = writeShot(copy, true, true);
        copy.recycle();
        if (wrote) {
            synchronized (LOCK) {
                heldFlushedAt = at;
            }
        }
        return wrote;
    }

    /** 開始マーカーの緑（#2E7D32）が、その高さに横一線で入っている。 */
    private static boolean showsStartLine(Bitmap bmp, int screenY, int screenH) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 1 || h <= 1 || screenY < 0) return false;
        int y = screenH > 0 ? screenY * h / screenH : screenY;
        int samples = 0;
        int hits = 0;
        for (int dy = -2; dy <= 2; dy++) {
            int row = y + dy;
            if (row < 0 || row >= h) continue;
            for (int x = w / 12; x < w - w / 12; x += Math.max(1, w / 24)) {
                int p = bmp.getPixel(x, row);
                int r = (p >> 16) & 255;
                int g = (p >> 8) & 255;
                int b = p & 255;
                samples++;
                if (Math.abs(r - 0x2E) < 40 && Math.abs(g - 0x7D) < 40 && Math.abs(b - 0x32) < 40
                        && g > r && g > b) {
                    hits++;
                }
            }
        }
        return samples > 0 && hits * 100 / samples >= 35;
    }

    private boolean writeShot(Bitmap bmp, boolean clean, boolean force) {
        File dir = recordDir();
        File file;
        synchronized (LOCK) {
            if (!recording || saved >= MAX_FRAMES) return false;
            long now = SystemClock.uptimeMillis();
            if (!force && saved > 0 && now - lastSave < MIN_GAP_MS) return false;
            file = new File(dir, String.format(java.util.Locale.US, "f_%04d.jpg", saved));
            saved++;
            lastSave = now;
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                return false;
            }
            out.flush();
            out.getFD().sync();
        } catch (Exception e) {
            Log.e(TAG, "frame save", e);
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return false;
        }
        synchronized (LOCK) {
            if (!recording) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                return false;
            }
            shots.add(new RangeAssembler.Shot(file, clean));
        }
        return true;
    }

    /** 中央付近の明るさ。線1本や時計では動かず、スクロールでは動く。 */
    private static int[] signature(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] sig = new int[48];
        if (w <= 1 || h <= 1) return sig;
        int y0 = h / 8;
        int y1 = h - h / 10;
        int x0 = w / 10;
        int x1 = w - w / 10;
        int i = 0;
        for (int row = 0; row < 6; row++) {
            int y = y0 + (y1 - y0) * row / 5;
            for (int col = 0; col < 8; col++) {
                int x = x0 + (x1 - x0) * col / 7;
                int p = bmp.getPixel(x, y);
                sig[i++] = (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 4 + (p & 255)) / 8;
            }
        }
        return sig;
    }

    private static boolean differs(int[] a, int[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        int n = 0;
        for (int i = 0; i < a.length; i++) {
            if (Math.abs(a[i] - b[i]) > 18) n++;
        }
        return n >= 16;
    }

    private File recordDir() {
        return new File(getCacheDir(), "range");
    }

    /** アプリ切替の真っ黒なコマ。暗いだけの画面は、明るさのばらつきで残す。 */
    private static boolean isBlank(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 1 || h <= 1) return true;
        int stepX = Math.max(1, w / 24);
        int stepY = Math.max(1, h / 24);
        int n = 0;
        int dark = 0;
        int min = 255;
        int max = 0;
        for (int y = stepY / 2; y < h; y += stepY) {
            for (int x = stepX / 2; x < w; x += stepX) {
                int p = bmp.getPixel(x, y);
                int lum = (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 4 + (p & 255)) / 8;
                if (lum < 12) dark++;
                if (lum < min) min = lum;
                if (lum > max) max = lum;
                n++;
            }
        }
        return n > 0 && dark * 100 / n >= 97 && (max - min) < 8;
    }

    private static Bitmap toBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int pixelStride = Math.max(1, plane.getPixelStride());
        int rowStride = plane.getRowStride();
        int width = image.getWidth();
        int height = image.getHeight();
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        int[] pixels = new int[width];
        byte[] row = new byte[rowStride];
        buf.rewind();
        for (int y = 0; y < height; y++) {
            int need = Math.min(rowStride, buf.remaining());
            if (need <= 0) break;
            buf.get(row, 0, need);
            for (int x = 0; x < width; x++) {
                int i = x * pixelStride;
                if (i + 2 >= need) break;
                int r = row[i] & 0xff;
                int g = row[i + 1] & 0xff;
                int b = row[i + 2] & 0xff;
                int a = pixelStride > 3 && i + 3 < need ? row[i + 3] & 0xff : 255;
                pixels[x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
            bmp.setPixels(pixels, 0, width, 0, y, width, 1);
        }
        return bmp;
    }

    private static Intent readData(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(EXTRA_DATA, Intent.class);
        }
        return intent.getParcelableExtra(EXTRA_DATA);
    }

    private void releaseDisplay() {
        recording = false;
        if (display != null) {
            display.release();
            display = null;
        }
        if (reader != null) {
            reader.setOnImageAvailableListener(null, null);
            reader.close();
            reader = null;
        }
        MediaProjection p = projection;
        projection = null;
        if (p != null) {
            try {
                p.stop();
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void onDestroy() {
        releaseDisplay();
        if (thread != null) thread.quitSafely();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
