package com.screenclip.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 録画中に貯めたフレームを、止めてからまとめて 1 枚の縦長画像にする。
 * ステータスバーやナビゲーションバー、固定ヘッダーはスクロール部分から外し、
 * ボタンが写った行は、ボタンが写っていないフレームがあればそちらを使う。
 */
final class RangeAssembler {
    private static final String TAG = "ScreenClip";
    private static final int STEP_Y = 2;
    private static final int COLS = 48;
    private static final int MAX_HEIGHT = 16000;

    static final class Shot {
        final File file;
        final boolean clean;
        int doc;
        int header = -1;
        int footer = -1;

        Shot(File file, boolean clean) {
            this.file = file;
            this.clean = clean;
        }
    }

    private static final class Sample {
        final byte[] lum;
        final int rows;

        Sample(byte[] lum, int rows) {
            this.lum = lum;
            this.rows = rows;
        }
    }

    private RangeAssembler() {
    }

    static Bitmap assemble(List<Shot> shots, Rect button) {
        List<Shot> frames = new ArrayList<>();
        for (Shot s : shots) {
            if (s.file != null && s.file.isFile() && s.file.length() > 0) frames.add(s);
        }
        if (frames.isEmpty()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(frames.get(0).file.getAbsolutePath(), bounds);
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        if (w <= 0 || h <= 0) return null;

        int btnTop = 0;
        int btnBot = 0;
        if (button != null && button.width() > 0 && button.height() > 0) {
            btnTop = Math.max(0, button.top);
            btnBot = Math.min(h, button.bottom);
        }

        List<Shot> kept = new ArrayList<>();
        Sample prev = null;
        int doc = 0;
        int header = Math.round(h * 0.06f);
        int footer = Math.round(h * 0.05f);
        for (int i = 0; i < frames.size(); i++) {
            Bitmap bmp = decode(frames.get(i).file, w, h);
            if (bmp == null) continue;
            Sample sample = sample(bmp);
            bmp.recycle();
            if (prev == null) {
                frames.get(i).doc = 0;
                kept.add(frames.get(i));
                prev = sample;
                continue;
            }
            ScrollAlign.Shift shift = ScrollAlign.findShift(
                    prev.lum, sample.lum, COLS, Math.min(prev.rows, sample.rows), STEP_Y, btnTop, btnBot);
            if (shift.headerPx > 0) header = shift.headerPx;
            if (shift.footerPx > 0) footer = shift.footerPx;
            if (shift.unchanged || !shift.confident) {
                Log.i(TAG, "skip frame " + i + " unchanged=" + shift.unchanged + " dy=" + shift.dy);
                continue;
            }
            doc += shift.dy;
            frames.get(i).doc = doc;
            kept.add(frames.get(i));
            prev = sample;
            Log.i(TAG, "keep frame " + i + " dy=" + shift.dy + " doc=" + doc);
        }
        if (kept.isEmpty()) return null;

        header = Math.max(0, Math.min(header, h / 3));
        footer = Math.max(0, Math.min(footer, h / 4));
        int contentH = Math.max(1, h - header - footer);
        int minDoc = kept.get(0).doc;
        int maxEnd = kept.get(0).doc + contentH;
        for (Shot s : kept) {
            if (s.doc < minDoc) minDoc = s.doc;
            if (s.doc + contentH > maxEnd) maxEnd = s.doc + contentH;
        }
        for (Shot s : kept) s.doc -= minDoc;
        int span = maxEnd - minDoc;
        if (header + span + footer > MAX_HEIGHT) {
            span = MAX_HEIGHT - header - footer;
        }
        if (span < 1) return null;

        Bitmap out;
        try {
            out = Bitmap.createBitmap(w, header + span + footer, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "oom", e);
            return null;
        }
        Canvas canvas = new Canvas(out);
        Shot base = firstClean(kept);
        blit(canvas, base, new Rect(0, 0, w, header), new Rect(0, 0, w, header));
        int y = 0;
        Bitmap hold = null;
        Shot holdShot = null;
        while (y < span) {
            Shot pick = longest(kept, y, span, contentH, header, btnTop, btnBot, true);
            if (pick == null) pick = longest(kept, y, span, contentH, header, btnTop, btnBot, false);
            if (pick == null) break;
            int len = run(pick, y, span, contentH, header, btnTop, btnBot, pick.clean);
            if (len < 1) len = 1;
            int srcY = header + (y - pick.doc);
            if (srcY < 0) {
                len += srcY;
                y -= srcY;
                srcY = 0;
            }
            if (srcY + len > h - footer) len = h - footer - srcY;
            if (len < 1) {
                y += 1;
                continue;
            }
            if (holdShot != pick) {
                if (hold != null) hold.recycle();
                hold = decode(pick.file, w, h);
                holdShot = pick;
            }
            if (hold == null) {
                y += len;
                continue;
            }
            int dstY = header + y;
            canvas.drawBitmap(hold, new Rect(0, srcY, w, srcY + len),
                    new Rect(0, dstY, w, dstY + len), null);
            y += len;
        }
        if (hold != null) hold.recycle();
        Shot tail = kept.get(kept.size() - 1);
        int footTop = header + span;
        blit(canvas, tail, new Rect(0, h - footer, w, h), new Rect(0, footTop, w, footTop + footer));
        return out;
    }

    private static Shot firstClean(List<Shot> kept) {
        for (Shot s : kept) if (s.clean) return s;
        return kept.get(0);
    }

    private static Shot longest(List<Shot> kept, int y, int span, int contentH, int header,
                                int btnTop, int btnBot, boolean requireClean) {
        Shot best = null;
        int bestLen = 0;
        for (Shot s : kept) {
            if (requireClean && !s.clean && overlapsButton(s, y, header, btnTop, btnBot)) continue;
            if (y < s.doc || y >= s.doc + contentH) continue;
            int len = run(s, y, span, contentH, header, btnTop, btnBot, s.clean);
            if (len > bestLen) {
                bestLen = len;
                best = s;
            }
        }
        return best;
    }

    private static int run(Shot s, int y, int span, int contentH, int header,
                           int btnTop, int btnBot, boolean ignoreButton) {
        int max = Math.min(span - y, s.doc + contentH - y);
        int len = 0;
        while (len < max) {
            int screenY = header + (y + len - s.doc);
            if (!ignoreButton && screenY >= btnTop && screenY < btnBot && btnBot > btnTop) break;
            len++;
        }
        return len;
    }

    private static boolean overlapsButton(Shot s, int y, int header, int btnTop, int btnBot) {
        if (s.clean || btnBot <= btnTop) return false;
        int screenY = header + (y - s.doc);
        return screenY >= btnTop && screenY < btnBot;
    }

    private static void blit(Canvas canvas, Shot shot, Rect src, Rect dst) {
        if (src.height() <= 0 || dst.height() <= 0) return;
        Bitmap bmp = decode(shot.file, dst.width(), src.bottom);
        if (bmp == null) return;
        canvas.drawBitmap(bmp, src, dst, null);
        bmp.recycle();
    }

    private static Sample sample(Bitmap bmp) {
        int h = bmp.getHeight();
        int rows = Math.max(1, h / STEP_Y);
        byte[] lum = new byte[rows * COLS];
        int w = bmp.getWidth();
        int[] row = new int[w];
        int stepX = Math.max(1, w / COLS);
        for (int ry = 0; ry < rows; ry++) {
            int y = Math.min(h - 1, ry * STEP_Y);
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            int i = ry * COLS;
            for (int c = 0; c < COLS; c++) {
                int p = row[Math.min(c * stepX, w - 1)];
                int l = (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 6 + (p & 255)) / 10;
                lum[i + c] = (byte) l;
            }
        }
        return new Sample(lum, rows);
    }

    private static Bitmap decode(File file, int w, int h) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), o);
        if (bmp == null) return null;
        if (bmp.getWidth() == w && (h <= 0 || bmp.getHeight() == h || h < bmp.getHeight())) {
            return bmp;
        }
        if (bmp.getWidth() != w) {
            int nh = Math.max(1, Math.round(bmp.getHeight() * (w / (float) bmp.getWidth())));
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, w, nh, true);
            if (scaled != bmp) bmp.recycle();
            return scaled;
        }
        return bmp;
    }
}
