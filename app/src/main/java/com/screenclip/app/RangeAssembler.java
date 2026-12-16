package com.screenclip.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/** 保存したフレームを順に読み、StitchMath で 1 枚の縦長画像にする。 */
final class RangeAssembler {
    static final class Shot {
        final File file;
        final boolean clean;

        Shot(File file, boolean clean) {
            this.file = file;
            this.clean = clean;
        }
    }

    private RangeAssembler() {
    }

    static Bitmap assemble(List<Shot> shots, Rect button) {
        StitchMath.Session session = new StitchMath.Session();
        int w = 0;
        int h = 0;
        int btnTop = 0;
        int btnBot = 0;
        for (Shot shot : shots) {
            if (shot.file == null || !shot.file.isFile()) continue;
            Bitmap bmp = BitmapFactory.decodeFile(shot.file.getAbsolutePath());
            if (bmp == null) continue;
            if (w == 0) {
                w = bmp.getWidth();
                h = bmp.getHeight();
                if (button != null) {
                    btnTop = Math.max(0, button.top);
                    btnBot = Math.min(h, button.bottom);
                }
            } else if (bmp.getWidth() != w || bmp.getHeight() != h) {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, w, h, true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            int[] px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            bmp.recycle();
            session.add(px, w, h, shot.clean, btnTop, btnBot);
        }
        StitchMath.Panorama panorama = session.finish();
        if (panorama.height <= 0 || panorama.pixels.length == 0) return null;
        try {
            Bitmap out = Bitmap.createBitmap(panorama.width, panorama.height, Bitmap.Config.ARGB_8888);
            out.setPixels(panorama.pixels, 0, panorama.width, 0, 0, panorama.width, panorama.height);
            return out;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    static final class Built {
        final Bitmap bitmap;
        final boolean gap;
        final boolean capped;
        final int frames;

        Built(Bitmap bitmap, boolean gap, boolean capped, int frames) {
            this.bitmap = bitmap;
            this.gap = gap;
            this.capped = capped;
            this.frames = frames;
        }
    }

    /**
     * 保存済み JPEG を1枚ずつつなぐ。リストの先頭は、開始をタップしたときのページ。
     * スクロールしたあとは、その先頭ページの開始位置から、あとから足したページを通って終了までを残す。
     * 今見えている画面だけを切り直して、開始を後ろのページへ移すことはしない。
     * 途中が飛ぶときは画像を作らない。
     */
    static Built build(List<Shot> shots, int startY, int endY, int screenH,
                       boolean scrolled, boolean haveEnd) {
        StitchMath.Tape tape = new StitchMath.Tape();
        for (Shot shot : shots) {
            if (shot == null || shot.file == null || !shot.file.isFile()) continue;
            Bitmap bmp = BitmapFactory.decodeFile(shot.file.getAbsolutePath());
            if (bmp == null) continue;
            if (tape.started() && (bmp.getWidth() != tape.width() || bmp.getHeight() != tape.frameH())) {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, tape.width(), tape.frameH(), true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int[] px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            bmp.recycle();
            eraseGreenRows(px, w, h);
            int line = scale(startY, screenH, h);
            int bandTop = line < 0 ? 0 : Math.max(0, line - 8);
            int bandBot = line < 0 ? 0 : Math.min(h, line + 8);
            tape.add(px, w, h, shot.clean, bandTop, bandBot);
        }
        if (!tape.started()) return new Built(null, false, false, 0);
        int fh = tape.frameH();
        int ph = tape.panoramaHeight();
        boolean grew = ph > fh + 8;
        // 先頭コマは開始タップのページ。伸びたパノラマは、途中の1枚が外れてもそこから切らない。
        // スクロールしたのに先頭から伸びていないときだけ、最後の画面へ開始を移さず作り直す。
        if (scrolled && !grew) {
            return new Built(null, true, tape.capped(), tape.frames());
        }
        if (tape.hasGap() && !grew) {
            return new Built(null, true, tape.capped(), tape.frames());
        }
        int sy = scale(startY, screenH, fh);
        int ey = scale(haveEnd ? endY : fh - 1, screenH, fh);
        int top;
        int bottom;
        if (RangeSpan.cropLatestScreen(scrolled, grew, tape.frames())) {
            int[] rows = RangeSpan.rows(fh, fh, sy, ey, false);
            top = rows[0];
            bottom = rows[1];
        } else if (tape.capped() || !haveEnd) {
            top = Math.max(0, Math.min(sy, Math.max(0, ph - 2)));
            bottom = ph;
        } else {
            int[] rows = RangeSpan.rows(ph, fh, sy, ey, true);
            top = rows[0];
            bottom = rows[1];
        }
        try {
            return new Built(bitmapOf(tape, top, bottom), false, tape.capped() || !haveEnd, tape.frames());
        } catch (OutOfMemoryError e) {
            tape.markCapped();
            int mid = top + Math.max(1, (bottom - top) / 2);
            try {
                return new Built(bitmapOf(tape, top, mid), false, true, tape.frames());
            } catch (OutOfMemoryError again) {
                return new Built(null, false, true, tape.frames());
            }
        }
    }

    private static Bitmap bitmapOf(StitchMath.Tape tape, int top, int bottom) {
        short[] px = tape.crop(top, bottom);
        int w = tape.width();
        int h = w <= 0 ? 0 : px.length / w;
        if (w <= 0 || h <= 0) return null;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        ByteBuffer buf = ByteBuffer.allocate(px.length * 2);
        buf.order(ByteOrder.nativeOrder());
        buf.asShortBuffer().put(px);
        buf.rewind();
        bmp.copyPixelsFromBuffer(buf);
        return bmp;
    }

    /** 画面上の緑の開始線は見えるまま、保存画像には焼き込まない。 */
    private static void eraseGreenRows(int[] px, int w, int h) {
        int step = Math.max(1, w / 24);
        for (int y = 0; y < h; y++) {
            int samples = 0;
            int hits = 0;
            for (int x = w / 12; x < w - w / 12; x += step) {
                samples++;
                if (isStartGreen(px[y * w + x])) hits++;
            }
            if (samples == 0 || hits * 100 / samples < 35) continue;
            int src = y > 0 ? y - 1 : y + 1;
            if (src < 0 || src >= h) continue;
            System.arraycopy(px, src * w, px, y * w, w);
        }
    }

    private static boolean isStartGreen(int p) {
        int r = (p >> 16) & 255;
        int g = (p >> 8) & 255;
        int b = p & 255;
        return Math.abs(r - 0x2E) < 40 && Math.abs(g - 0x7D) < 40 && Math.abs(b - 0x32) < 40
                && g > r && g > b;
    }

    private static int scale(int screenY, int screenH, int frameH) {
        if (screenH <= 0 || frameH <= 1) return 0;
        long y = (long) screenY * frameH / screenH;
        if (y < 0) return 0;
        if (y > frameH - 1) return frameH - 1;
        return (int) y;
    }
}
