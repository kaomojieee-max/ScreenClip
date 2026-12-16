package com.screenclip.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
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
            if (tape.frames() >= 2) {
                Built stacked = stackFromStart(shots, startY, endY, screenH, haveEnd);
                if (stacked.bitmap != null) return stacked;
            }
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

    /**
     * 位置合わせができなくても、先頭は開始タップのページのまま、
     * そのあとのコマを順に足して1枚にする。最後の画面だけにはしない。
     */
    private static Built stackFromStart(List<Shot> shots, int startY, int endY,
                                        int screenH, boolean haveEnd) {
        Bitmap head = null;
        java.util.ArrayList<Bitmap> parts = new java.util.ArrayList<>();
        int w = 0;
        int h = 0;
        int count = 0;
        boolean capped = false;
        try {
            for (Shot shot : shots) {
                if (shot == null || shot.file == null || !shot.file.isFile()) continue;
                Bitmap bmp = BitmapFactory.decodeFile(shot.file.getAbsolutePath());
                if (bmp == null) continue;
                count++;
                if (head == null) {
                    w = bmp.getWidth();
                    h = bmp.getHeight();
                    int sy = Math.max(0, Math.min(scale(startY, screenH, h), Math.max(0, h - 2)));
                    int rows = Math.max(1, h - sy);
                    head = Bitmap.createBitmap(bmp, 0, sy, w, rows);
                    if (head != bmp) bmp.recycle();
                    continue;
                }
                if (bmp.getWidth() != w || bmp.getHeight() != h) {
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp, w, h, true);
                    if (scaled != bmp) bmp.recycle();
                    bmp = scaled;
                }
                int top = h / 2;
                Bitmap slice = Bitmap.createBitmap(bmp, 0, top, w, h - top);
                if (slice != bmp) bmp.recycle();
                parts.add(slice);
                int used = head.getHeight();
                for (Bitmap part : parts) used += part.getHeight();
                if (used > 12000) {
                    capped = true;
                    break;
                }
            }
            if (head == null) return new Built(null, true, false, count);
            if (haveEnd && !parts.isEmpty() && h > 0) {
                Bitmap last = parts.remove(parts.size() - 1);
                int ey = scale(endY, screenH, h);
                int keep = ey - h / 2;
                if (keep < 8) keep = Math.min(last.getHeight(), 8);
                else keep = Math.min(keep, last.getHeight());
                Bitmap cut = keep >= last.getHeight()
                        ? last
                        : Bitmap.createBitmap(last, 0, 0, last.getWidth(), keep);
                if (cut != last) last.recycle();
                parts.add(cut);
            }
            int total = head.getHeight();
            for (Bitmap part : parts) total += part.getHeight();
            Bitmap out = Bitmap.createBitmap(w, total, Bitmap.Config.RGB_565);
            Canvas canvas = new Canvas(out);
            int y = 0;
            canvas.drawBitmap(head, 0, y, null);
            y += head.getHeight();
            head.recycle();
            head = null;
            for (Bitmap part : parts) {
                canvas.drawBitmap(part, 0, y, null);
                y += part.getHeight();
                part.recycle();
            }
            parts.clear();
            return new Built(out, false, capped, count);
        } catch (OutOfMemoryError e) {
            return new Built(null, false, true, count);
        } finally {
            if (head != null && !head.isRecycled()) head.recycle();
            for (Bitmap part : parts) {
                if (part != null && !part.isRecycled()) part.recycle();
            }
        }
    }

    private static int scale(int screenY, int screenH, int frameH) {
        if (screenH <= 0 || frameH <= 1) return 0;
        long y = (long) screenY * frameH / screenH;
        if (y < 0) return 0;
        if (y > frameH - 1) return frameH - 1;
        return (int) y;
    }
}
