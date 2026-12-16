package com.screenclip.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;

import java.util.List;

/** 区間画像を上から順に足す。足す高さは、測った移動量だけ。 */
final class SectionPages {
    private SectionPages() {
    }

    static Bitmap join(Bitmap start, int startY, List<Bitmap> strips, boolean sameScreen, int endY,
                       int[] blockTops, int[] blockBottoms) {
        if (start == null || start.getWidth() <= 0 || start.getHeight() <= 0) return null;
        int w = start.getWidth();
        int h = start.getHeight();
        if (sameScreen) {
            int[] rows = SectionSpan.sameScreen(h, startY, endY);
            return crop(start, rows[0], rows[1]);
        }
        int[][] heads = SectionSpan.startPieces(h, startY, blockTops, blockBottoms);
        Bitmap head = crop(start, heads[0][0], heads[0][1]);
        int total = 0;
        Bitmap[] headParts = new Bitmap[heads.length];
        for (int i = 0; i < heads.length; i++) {
            headParts[i] = i == 0 ? head : crop(start, heads[i][0], heads[i][1]);
            total += headParts[i].getHeight();
        }
        int extras = strips == null ? 0 : strips.size();
        Bitmap[] parts = new Bitmap[extras];
        for (int i = 0; i < extras; i++) {
            Bitmap src = strips.get(i);
            if (src == null) continue;
            if (src.getWidth() != w) {
                int nh = Math.max(1, src.getHeight() * w / src.getWidth());
                Bitmap scaled = Bitmap.createScaledBitmap(src, w, nh, true);
                parts[i] = scaled;
            } else {
                parts[i] = src;
            }
            total += parts[i].getHeight();
        }
        int[] fitted = SectionGrid.fitCanvas(w, Math.max(1, total), SectionGrid.MAX_PIXELS, SectionGrid.MAX_EDGE);
        int outW = fitted[0];
        int outH = Math.max(1, fitted[1]);
        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(out);
        int drawn = 0;
        int consumed = 0;
        for (Bitmap piece : headParts) {
            if (piece == null) continue;
            consumed += piece.getHeight();
            drawn = paintPiece(canvas, piece, total, consumed, drawn, outW, outH);
            if (piece != start) piece.recycle();
        }
        for (Bitmap part : parts) {
            if (part == null) continue;
            consumed += part.getHeight();
            drawn = paintPiece(canvas, part, total, consumed, drawn, outW, outH);
            boolean borrowed = strips != null && strips.contains(part);
            if (!borrowed) part.recycle();
        }
        return out;
    }

    /** 上から順に重ねる。開始画面の下側を先頭にはしない。 */
    static Bitmap stack(java.util.List<Bitmap> strips) {
        if (strips == null || strips.isEmpty()) return null;
        Bitmap first = null;
        int total = 0;
        int w = 0;
        for (Bitmap src : strips) {
            if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) continue;
            if (first == null) {
                first = src;
                w = src.getWidth();
            }
            total += src.getWidth() == w ? src.getHeight()
                    : Math.max(1, src.getHeight() * w / src.getWidth());
        }
        if (first == null || w <= 0 || total <= 0) return null;
        int[] fitted = SectionGrid.fitCanvas(w, total, SectionGrid.MAX_PIXELS, SectionGrid.MAX_EDGE);
        Bitmap out = Bitmap.createBitmap(fitted[0], Math.max(1, fitted[1]), Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(out);
        int drawn = 0;
        int consumed = 0;
        for (Bitmap src : strips) {
            if (src == null) continue;
            int sh = src.getWidth() == w ? src.getHeight() : Math.max(1, src.getHeight() * w / src.getWidth());
            consumed += sh;
            Bitmap piece = src.getWidth() == w ? src : Bitmap.createScaledBitmap(src, w, sh, true);
            drawn = paintPiece(canvas, piece, total, consumed, drawn, fitted[0], out.getHeight());
            if (piece != src) piece.recycle();
        }
        return out;
    }

    /** 帯を縮めて置く。下の帯は捨てない。 */
    private static int paintPiece(Canvas canvas, Bitmap piece, int total, int consumed,
                                  int drawn, int outW, int outH) {
        int next = total <= 0 ? outH : (int) Math.round(consumed * (outH / (float) total));
        if (next > outH) next = outH;
        if (next <= drawn) next = Math.min(outH, drawn + 1);
        int dh = next - drawn;
        if (dh < 1) return drawn;
        Bitmap scaled = piece;
        Bitmap copy = null;
        if (piece.getWidth() != outW || piece.getHeight() != dh) {
            copy = Bitmap.createScaledBitmap(piece, Math.max(1, outW), dh, true);
            scaled = copy;
        }
        canvas.drawBitmap(scaled, 0, drawn, null);
        if (copy != null && copy != piece) copy.recycle();
        return next;
    }

    static StitchMath.Shift shift(Bitmap prev, Bitmap next, int btnTop, int btnBot) {
        if (prev == null || next == null) return null;
        Bitmap fitted = next;
        Bitmap scaled = null;
        if (next.getWidth() != prev.getWidth() || next.getHeight() != prev.getHeight()) {
            scaled = Bitmap.createScaledBitmap(next, prev.getWidth(), prev.getHeight(), true);
            fitted = scaled;
        }
        int w = prev.getWidth();
        int h = prev.getHeight();
        int[] a = new int[w * h];
        int[] b = new int[w * h];
        prev.getPixels(a, 0, w, 0, 0, w, h);
        fitted.getPixels(b, 0, w, 0, 0, w, h);
        if (scaled != null && scaled != next) scaled.recycle();
        return StitchMath.measure(a, b, w, h, btnTop, btnBot);
    }

    static StitchMath.Edge pageEdge(Bitmap prev, Bitmap next) {
        if (prev == null || next == null) return new StitchMath.Edge(0, false, false);
        Bitmap fitted = next;
        Bitmap scaled = null;
        if (next.getWidth() != prev.getWidth() || next.getHeight() != prev.getHeight()) {
            scaled = Bitmap.createScaledBitmap(next, prev.getWidth(), prev.getHeight(), true);
            fitted = scaled;
        }
        int w = prev.getWidth();
        int h = prev.getHeight();
        int[] a = new int[w * h];
        int[] b = new int[w * h];
        prev.getPixels(a, 0, w, 0, 0, w, h);
        fitted.getPixels(b, 0, w, 0, 0, w, h);
        if (scaled != null && scaled != next) scaled.recycle();
        return StitchMath.edge(a, b, w, h);
    }

    /** lower の下側で、upper に写っていない行。 */
    static StitchMath.Edge exclusive(Bitmap lower, Bitmap upper) {
        if (lower == null || upper == null) return new StitchMath.Edge(0, false, false);
        Bitmap fitted = upper;
        Bitmap scaled = null;
        if (upper.getWidth() != lower.getWidth() || upper.getHeight() != lower.getHeight()) {
            scaled = Bitmap.createScaledBitmap(upper, lower.getWidth(), lower.getHeight(), true);
            fitted = scaled;
        }
        int w = lower.getWidth();
        int h = lower.getHeight();
        int[] a = new int[w * h];
        int[] b = new int[w * h];
        lower.getPixels(a, 0, w, 0, 0, w, h);
        fitted.getPixels(b, 0, w, 0, 0, w, h);
        if (scaled != null && scaled != upper) scaled.recycle();
        return StitchMath.exclusiveBottom(a, b, w, h);
    }

    /** lower の上端が upper にあるか。小さい重なりも、上端だけで見る。 */
    static StitchMath.Edge junction(Bitmap lower, Bitmap upper) {
        if (lower == null || upper == null) return new StitchMath.Edge(0, false, false);
        Bitmap fitted = upper;
        Bitmap scaled = null;
        if (upper.getWidth() != lower.getWidth() || upper.getHeight() != lower.getHeight()) {
            scaled = Bitmap.createScaledBitmap(upper, lower.getWidth(), lower.getHeight(), true);
            fitted = scaled;
        }
        int w = lower.getWidth();
        int h = lower.getHeight();
        int[] a = new int[w * h];
        int[] b = new int[w * h];
        lower.getPixels(a, 0, w, 0, 0, w, h);
        fitted.getPixels(b, 0, w, 0, 0, w, h);
        if (scaled != null && scaled != upper) scaled.recycle();
        return StitchMath.junction(a, b, w, h);
    }

    static boolean usableDown(StitchMath.Shift shift, int frameH) {
        return shift != null && shift.confident && SectionSpan.appendedRows(frameH, shift.dy) != null;
    }

    /**
     * すでに足した帯と、これから足す画面が端で何行重なるか。
     * 重なりの候補 k ごとに、その k に対応する行どうしを比べる。
     * 1行の比較が外れても、そこで止めない。合う最も長い k を返す。
     */
    static int sharedEdge(Bitmap frame, Bitmap strip, boolean frameIsAbove) {
        if (frame == null || strip == null || frame.isRecycled() || strip.isRecycled()) return 0;
        int w = Math.min(frame.getWidth(), strip.getWidth());
        int frameH = frame.getHeight();
        int stripH = strip.getHeight();
        if (w < 8 || frameH < 1 || stripH < 1) return 0;
        int[] framePx = new int[w * frameH];
        int[] stripPx = new int[w * stripH];
        frame.getPixels(framePx, 0, w, 0, 0, w, frameH);
        strip.getPixels(stripPx, 0, w, 0, 0, w, stripH);
        if (frameIsAbove) return StitchMath.sharedRows(framePx, frameH, stripPx, stripH, w);
        return StitchMath.sharedRows(stripPx, stripH, framePx, frameH, w);
    }

    static Bitmap crop(Bitmap src, int top, int bottom) {
        int h = src.getHeight();
        int y = Math.max(0, Math.min(top, h - 1));
        int bot = Math.max(y + 1, Math.min(bottom, h));
        return Bitmap.createBitmap(src, 0, y, src.getWidth(), bot - y);
    }
}
