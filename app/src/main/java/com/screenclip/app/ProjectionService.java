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

    static void setListener(Listener l) {
        listener = l;
    }

    static boolean isReady() {
        ProjectionService s = instance;
        return s != null && s.projection != null && s.reader != null;
    }

    static void requestConsent(Context context) {
        Intent i = new Intent(context, CaptureConsentActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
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

    /** false のあいだは、線が見えているコマを保存しない。 */
    static void setAcceptFrames(boolean accept) {
        ProjectionService s = instance;
        if (s != null) s.acceptFrames = accept;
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
            if (!acceptFrames) return;
            long now = SystemClock.uptimeMillis();
            if (saved > 0 && now - lastSave < MIN_GAP_MS) return;
            boolean clean = hideOccluder;
            Bitmap bmp = toBitmap(image);
            if (bmp == null) return;
            if (isBlank(bmp)) {
                bmp.recycle();
                return;
            }
            File dir = recordDir();
            File file = new File(dir, String.format(java.util.Locale.US, "f_%04d.jpg", saved));
            try (FileOutputStream out = new FileOutputStream(file)) {
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                    return;
                }
                out.flush();
                out.getFD().sync();
            } catch (Exception e) {
                Log.e(TAG, "frame save", e);
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                return;
            } finally {
                bmp.recycle();
            }
            synchronized (LOCK) {
                if (!recording) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                    return;
                }
                shots.add(new RangeAssembler.Shot(file, clean));
                saved++;
                lastSave = now;
            }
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
            out.shots.addAll(shots);
            shots.clear();
            saved = 0;
        }
        return out;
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
