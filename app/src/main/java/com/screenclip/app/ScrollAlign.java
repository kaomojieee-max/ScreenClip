package com.screenclip.app;

/**
 * 連続スクショの重なり検出。Android のクラスに依存しないので、ずらした画像で確認できる。
 * 輝度グリッドは行優先。1 行は画面上の stepY ピクセルに相当する。
 */
final class ScrollAlign {
    static final int SKIP = 0;
    static final int APPEND = 1;
    static final int PREPEND = 2;
    static final int NEW_PAGE = 3;

    /** ほぼ同じ画素とみなす平均輝度差。 */
    private static final int IDENTICAL = 8;
    /** 固定ヘッダー／フッターの行とみなす差。 */
    private static final int FIXED_ROW = 14;
    /** スクロールとして採用する最大の差。これより大きいと重なり不明。 */
    private static final int MATCH = 22;

    static final class Decision {
        final int kind;
        /** APPEND / PREPEND のとき、新しく足すピクセル数。NEW_PAGE のときは中身の高さ。 */
        final int pixels;
        final int headerPx;
        final int footerPx;

        Decision(int kind, int pixels, int headerPx, int footerPx) {
            this.kind = kind;
            this.pixels = pixels;
            this.headerPx = headerPx;
            this.footerPx = footerPx;
        }
    }

    private static final class Match {
        final int shift;
        final int score;

        Match(int shift, int score) {
            this.shift = shift;
            this.score = score;
        }
    }

    private ScrollAlign() {
    }

    static Decision decide(int[] prev, int[] next, int cols, int heightPx, int stepY) {
        if (cols < 1 || stepY < 1 || heightPx < stepY * 8) {
            return new Decision(NEW_PAGE, Math.max(0, heightPx), 0, 0);
        }
        int rows = Math.min(heightPx / stepY, Math.min(prev.length / cols, next.length / cols));
        if (rows < 8) return new Decision(NEW_PAGE, heightPx, 0, 0);

        int same = avgDiff(prev, next, cols, 0, 0, rows);
        if (same <= IDENTICAL) return new Decision(SKIP, 0, 0, 0);

        int headerRows = fixedRun(prev, next, cols, rows, true);
        int footerRows = fixedRun(prev, next, cols, rows, false);
        int middle = rows - headerRows - footerRows;
        if (middle < rows * 0.35f) {
            headerRows = Math.round(rows * 0.06f);
            footerRows = Math.round(rows * 0.05f);
        }
        int top = headerRows;
        int bottom = rows - footerRows;

        Match down = best(prev, next, cols, top, bottom);
        Match up = best(next, prev, cols, top, bottom);

        int headerPx = headerRows * stepY;
        int footerPx = footerRows * stepY;
        headerPx = Math.min(headerPx, heightPx / 3);
        footerPx = Math.min(footerPx, heightPx / 4);

        if (down.score <= up.score && down.score <= MATCH && down.shift >= 1) {
            return new Decision(APPEND, down.shift * stepY, headerPx, footerPx);
        }
        if (up.score <= MATCH && up.shift >= 1) {
            return new Decision(PREPEND, up.shift * stepY, headerPx, footerPx);
        }
        if (same <= FIXED_ROW) return new Decision(SKIP, 0, headerPx, footerPx);
        int content = Math.max(0, heightPx - headerPx - footerPx);
        return new Decision(NEW_PAGE, content, headerPx, footerPx);
    }

    /** newer[y] が older[y+shift] に最も近くなる shift（内容が上へ動いた量）を探す。 */
    private static Match best(int[] older, int[] newer, int cols, int top, int bottom) {
        int band = bottom - top;
        int maxShift = (int) (band * 0.85f);
        Match best = new Match(0, 255);
        if (maxShift < 1) return best;
        int coarse = band > 80 ? 2 : 1;
        int hint = 0;
        int hintScore = 255;
        for (int shift = 1; shift <= maxShift; shift += coarse) {
            int nRows = band - shift;
            if (nRows < 4) break;
            int score = avgDiff(older, newer, cols, top + shift, top, nRows);
            if (score < hintScore) {
                hintScore = score;
                hint = shift;
            }
        }
        if (hint == 0) return best;
        int from = Math.max(1, hint - coarse);
        int to = Math.min(maxShift, hint + coarse);
        for (int shift = from; shift <= to; shift++) {
            int nRows = band - shift;
            if (nRows < 4) break;
            int score = avgDiff(older, newer, cols, top + shift, top, nRows);
            if (score < best.score) best = new Match(shift, score);
        }
        return best;
    }

    /** 上端または下端から、同じ位置の行が何行続くか。 */
    private static int fixedRun(int[] prev, int[] next, int cols, int rows, boolean top) {
        int max = Math.max(1, rows / 5);
        int matched = 0;
        for (int i = 0; i < max; i++) {
            int y = top ? i : rows - 1 - i;
            if (avgDiff(prev, next, cols, y, y, 1) > FIXED_ROW) break;
            matched++;
        }
        return matched >= 2 ? matched : 0;
    }

    private static int avgDiff(int[] a, int[] b, int cols, int rowA, int rowB, int nRows) {
        long sum = 0;
        int n = 0;
        for (int r = 0; r < nRows; r++) {
            int ia = (rowA + r) * cols;
            int ib = (rowB + r) * cols;
            for (int c = 0; c < cols; c++) {
                sum += Math.abs(a[ia + c] - b[ib + c]);
                n++;
            }
        }
        return n == 0 ? 255 : (int) (sum / n);
    }

    /**
     * 新しい画面の内容が、前の画面から何ピクセル上へ動いたか。
     * 正なら下方向へスクロール（下に新しい部分）、負なら逆。
     * ボタンが写っている行は比較から外す。
     */
    static final class Shift {
        final int dy;
        final boolean unchanged;
        final boolean confident;
        final int headerPx;
        final int footerPx;

        Shift(int dy, boolean unchanged, boolean confident, int headerPx, int footerPx) {
            this.dy = dy;
            this.unchanged = unchanged;
            this.confident = confident;
            this.headerPx = headerPx;
            this.footerPx = footerPx;
        }
    }

    static Shift findShift(byte[] prev, byte[] next, int cols, int rows, int stepY,
                           int buttonTopPx, int buttonBottomPx) {
        int headerRows = fixedRunBytes(prev, next, cols, rows, true);
        int footerRows = fixedRunBytes(prev, next, cols, rows, false);
        if (rows - headerRows - footerRows < rows * 0.35f) {
            headerRows = Math.round(rows * 0.06f);
            footerRows = Math.round(rows * 0.05f);
        }
        int top = headerRows;
        int bottom = Math.max(top + 4, rows - footerRows);
        int btnTop = buttonBottomPx > buttonTopPx ? buttonTopPx / stepY : -1;
        int btnBot = buttonBottomPx > buttonTopPx ? (buttonBottomPx + stepY - 1) / stepY : -1;

        int same = scoreAt(prev, next, cols, top, bottom, 0, btnTop, btnBot);
        int maxShift = Math.max(1, (int) ((bottom - top) * 0.85f));
        int bestShift = 0;
        int bestScore = same;
        int coarse = (bottom - top) > 90 ? 2 : 1;
        for (int shift = -maxShift; shift <= maxShift; shift += coarse) {
            if (shift == 0) continue;
            int score = scoreAt(prev, next, cols, top, bottom, shift, btnTop, btnBot);
            if (score < bestScore) {
                bestScore = score;
                bestShift = shift;
            }
        }
        if (bestShift != 0 && coarse > 1) {
            int from = Math.max(-maxShift, bestShift - coarse);
            int to = Math.min(maxShift, bestShift + coarse);
            for (int shift = from; shift <= to; shift++) {
                if (shift == 0) continue;
                int score = scoreAt(prev, next, cols, top, bottom, shift, btnTop, btnBot);
                if (score < bestScore) {
                    bestScore = score;
                    bestShift = shift;
                }
            }
        }
        boolean unchanged = Math.abs(bestShift) <= 1 && same <= IDENTICAL;
        boolean confident = !unchanged && bestShift != 0 && bestScore <= MATCH;
        return new Shift(bestShift * stepY, unchanged, confident,
                headerRows * stepY, footerRows * stepY);
    }

    /** prev[y+shift] と next[y] の平均差。ボタン行は無視。 */
    private static int scoreAt(byte[] prev, byte[] next, int cols, int top, int bottom,
                               int shift, int btnTop, int btnBot) {
        int y0 = top;
        int y1 = bottom;
        if (shift > 0) y1 = bottom - shift;
        else if (shift < 0) y0 = top - shift;
        int nRows = y1 - y0;
        if (nRows < 4) return 255;
        long sum = 0;
        int n = 0;
        for (int r = 0; r < nRows; r++) {
            int ya = y0 + shift + r;
            int yb = y0 + r;
            if (inBand(ya, btnTop, btnBot) || inBand(yb, btnTop, btnBot)) continue;
            int ia = ya * cols;
            int ib = yb * cols;
            for (int c = 0; c < cols; c++) {
                sum += Math.abs((prev[ia + c] & 0xff) - (next[ib + c] & 0xff));
                n++;
            }
        }
        return n < cols * 3 ? 255 : (int) (sum / n);
    }

    private static boolean inBand(int y, int top, int bottom) {
        return top >= 0 && y >= top && y < bottom;
    }

    private static int fixedRunBytes(byte[] prev, byte[] next, int cols, int rows, boolean top) {
        int max = Math.max(1, rows / 5);
        int matched = 0;
        for (int i = 0; i < max; i++) {
            int y = top ? i : rows - 1 - i;
            if (rowDiffBytes(prev, next, cols, y) > FIXED_ROW) break;
            matched++;
        }
        return matched >= 2 ? matched : 0;
    }

    private static int rowDiffBytes(byte[] a, byte[] b, int cols, int y) {
        long sum = 0;
        int ia = y * cols;
        for (int c = 0; c < cols; c++) {
            sum += Math.abs((a[ia + c] & 0xff) - (b[ia + c] & 0xff));
        }
        return (int) (sum / cols);
    }
}
