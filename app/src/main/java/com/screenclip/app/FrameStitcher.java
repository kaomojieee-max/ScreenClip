package com.screenclip.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.Log;

/**
 * スクロールしながら撮った画面を、重なりを除いて 1 枚の縦長画像にする。
 * 呼び出しは単一スレッドから行う。add に渡した Bitmap の所有権はこちらに移る。
 */
final class FrameStitcher {
    private static final String TAG = "ScreenClip";
    static final int MAX_WIDTH = 1080;
    static final int MAX_HEIGHT = 16000;
    private static final int MAX_FRAMES = 40;
    private static final int STEP_Y = 4;

    private Bitmap result;
    private Bitmap previous;
    private boolean chromeReady;
    private int keptHeader;
    private volatile int frames;
    private volatile boolean limitReached;

    int frameCount() {
        return frames;
    }

    boolean limitReached() {
        return limitReached;
    }

    /** @return このフレームを結果に使ったら true（同一画面は false） */
    boolean add(Bitmap incoming) {
        if (limitReached || incoming == null) {
            recycle(incoming);
            return false;
        }
        Bitmap frame = fitWidth(incoming, MAX_WIDTH);
        if (previous == null) {
            previous = frame;
            result = frame.copy(Bitmap.Config.ARGB_8888, false);
            frames = 1;
            chromeReady = false;
            return true;
        }
        if (frame.getWidth() != previous.getWidth()) {
            int nh = Math.max(1, Math.round(frame.getHeight()
                    * (previous.getWidth() / (float) frame.getWidth())));
            Bitmap scaled = Bitmap.createScaledBitmap(frame, previous.getWidth(), nh, true);
            if (scaled != frame) recycle(frame);
            frame = scaled;
        }
        int w = previous.getWidth();
        int h = Math.min(previous.getHeight(), frame.getHeight());
        int x0 = w / 5;
        int x1 = Math.max(x0 + 1, w * 4 / 5);
        int stepX = Math.max(2, (x1 - x0) / 36);
        int[] g0 = lumGrid(previous, h, STEP_Y, x0, x1, stepX);
        int[] g1 = lumGrid(frame, h, STEP_Y, x0, x1, stepX);
        int cols = 0;
        for (int x = x0; x < x1; x += stepX) cols++;
        ScrollAlign.Decision d = ScrollAlign.decide(g0, g1, Math.max(1, cols), h, STEP_Y);
        Log.i(TAG, "stitch kind=" + d.kind + " px=" + d.pixels
                + " header=" + d.headerPx + " footer=" + d.footerPx);
        if (d.kind == ScrollAlign.SKIP || d.pixels < STEP_Y) {
            recycle(frame);
            return false;
        }
        if (frames >= MAX_FRAMES) {
            limitReached = true;
            recycle(frame);
            return false;
        }
        try {
            ensureChromeCropped(d.footerPx, d.headerPx);
            int beforeH = result.getHeight();
            Bitmap grown = grow(frame, d);
            if (grown == null) {
                limitReached = true;
                recycle(frame);
                return false;
            }
            if (grown == result && grown.getHeight() == beforeH) {
                recycle(frame);
                return false;
            }
            if (grown != result) {
                recycle(result);
                result = grown;
            }
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "stitch oom", e);
            limitReached = true;
            recycle(frame);
            return false;
        }
        recycle(previous);
        previous = frame;
        frames++;
        return true;
    }

    /** 結果の Bitmap を返し、内部参照は手放す。呼び出し側が recycle する。 */
    Bitmap finish() {
        Bitmap done = result;
        result = null;
        recycle(previous);
        previous = null;
        chromeReady = false;
        return done;
    }

    void clear() {
        recycle(result);
        recycle(previous);
        result = null;
        previous = null;
        frames = 0;
        chromeReady = false;
        keptHeader = 0;
        limitReached = false;
    }

    private void ensureChromeCropped(int footerPx, int headerPx) {
        if (chromeReady || result == null) {
            chromeReady = true;
            return;
        }
        keptHeader = Math.max(0, Math.min(headerPx, result.getHeight() / 3));
        int footer = Math.max(0, Math.min(footerPx, result.getHeight() / 4));
        if (footer > 0 && result.getHeight() - footer > keptHeader + 8) {
            Bitmap cropped = crop(result, 0, result.getHeight() - footer);
            recycle(result);
            result = cropped;
        }
        chromeReady = true;
    }

    private Bitmap grow(Bitmap frame, ScrollAlign.Decision d) {
        int w = result.getWidth();
        int fh = frame.getHeight();
        int footer = Math.min(d.footerPx, fh / 4);
        int header = Math.min(Math.max(d.headerPx, keptHeader), fh / 3);
        int srcY;
        int srcH;
        if (d.kind == ScrollAlign.NEW_PAGE) {
            srcY = header;
            srcH = Math.max(0, fh - header - footer);
        } else if (d.kind == ScrollAlign.PREPEND) {
            srcY = header;
            srcH = Math.min(d.pixels, Math.max(0, fh - header - footer));
        } else {
            srcH = Math.min(d.pixels, Math.max(0, fh - header - footer));
            srcY = fh - footer - srcH;
            if (srcY < header) {
                srcH -= (header - srcY);
                srcY = header;
            }
        }
        if (srcH < STEP_Y || srcY < 0 || srcY + srcH > fh) return result;
        int newH = result.getHeight() + srcH;
        if (newH > MAX_HEIGHT) return null;
        Bitmap grown = Bitmap.createBitmap(w, newH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(grown);
        Rect src = new Rect(0, srcY, Math.min(w, frame.getWidth()), srcY + srcH);
        if (d.kind == ScrollAlign.PREPEND) {
            int top = Math.min(keptHeader, result.getHeight());
            canvas.drawBitmap(result, new Rect(0, 0, w, top), new Rect(0, 0, w, top), null);
            canvas.drawBitmap(frame, src, new Rect(0, top, w, top + srcH), null);
            canvas.drawBitmap(result,
                    new Rect(0, top, w, result.getHeight()),
                    new Rect(0, top + srcH, w, newH), null);
        } else {
            canvas.drawBitmap(result, 0, 0, null);
            canvas.drawBitmap(frame, src,
                    new Rect(0, result.getHeight(), w, newH), null);
        }
        return grown;
    }

    private static Bitmap crop(Bitmap src, int top, int bottom) {
        int h = Math.max(1, bottom - top);
        Bitmap out = Bitmap.createBitmap(src.getWidth(), h, Bitmap.Config.ARGB_8888);
        new Canvas(out).drawBitmap(src,
                new Rect(0, top, src.getWidth(), bottom),
                new Rect(0, 0, src.getWidth(), h), null);
        return out;
    }

    private static Bitmap fitWidth(Bitmap src, int maxW) {
        if (src.getWidth() <= maxW) return src;
        int nh = Math.max(1, Math.round(src.getHeight() * (maxW / (float) src.getWidth())));
        Bitmap out = Bitmap.createScaledBitmap(src, maxW, nh, true);
        if (out != src) recycle(src);
        return out;
    }

    private static int[] lumGrid(Bitmap bmp, int h, int stepY, int x0, int x1, int stepX) {
        int cols = 0;
        for (int x = x0; x < x1; x += stepX) cols++;
        if (cols < 1) cols = 1;
        int rows = Math.max(1, h / stepY);
        int[] grid = new int[rows * cols];
        int w = bmp.getWidth();
        int[] row = new int[w];
        for (int ry = 0; ry < rows; ry++) {
            int y = ry * stepY;
            if (y >= bmp.getHeight()) break;
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            int i = 0;
            for (int x = x0; x < x1 && i < cols; x += stepX) {
                int p = row[Math.min(x, w - 1)];
                int lum = (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 6 + (p & 255)) / 10;
                grid[ry * cols + i] = lum;
                i++;
            }
        }
        return grid;
    }

    private static void recycle(Bitmap b) {
        if (b != null && !b.isRecycled()) b.recycle();
    }
}
