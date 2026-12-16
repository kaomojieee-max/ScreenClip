package com.screenclip.app;

/** 測った移動量だけを足す。指の長さから行数は決めない。 */
final class SectionSpan {
    private SectionSpan() {
    }

    static final int SEAM_UNCERTAIN = 0;
    static final int SEAM_OVERLAP = 1;
    static final int SEAM_SEPARATE = 2;

    /**
     * 重なりが測れたときだけ OVERLAP。相関がとても低いときだけ SEPARATE。
     * 測れなかっただけなら UNCERTAIN で、画面全体は足さない。
     */
    static int seamKind(boolean confident, double ncc, int dy, int frameH) {
        if (frameH <= 1) return SEAM_UNCERTAIN;
        if (dy > 4 && dy < frameH && (confident || ncc >= 0.55)) return SEAM_OVERLAP;
        if (!confident && ncc >= 0 && ncc < 0.30) return SEAM_SEPARATE;
        return SEAM_UNCERTAIN;
    }

    /** 重なりが測れたとき、下の画面の新しい行だけ。測れていなければ null。 */
    static int[] joinedRows(int frameH, int dy, boolean overlapped, int endY, boolean isEnd) {
        if (!overlapped || frameH <= 1 || dy <= 4 || dy >= frameH) return null;
        int top = frameH - dy;
        int bot = frameH;
        if (isEnd) {
            int tap = Math.max(0, Math.min(Math.max(endY, 0), frameH));
            if (tap <= top) return new int[]{top, top};
            bot = tap;
        }
        if (bot <= top) return null;
        return new int[]{top, bot};
    }

    /** 重なっていないと確かめられたときだけ、上端から足す。終了タップより下は入れない。 */
    static int[] separateRows(int frameH, int endY, boolean isEnd) {
        if (frameH <= 1) return null;
        int bot = frameH;
        if (isEnd) bot = Math.max(0, Math.min(Math.max(endY, 0), frameH));
        if (bot <= 0) return new int[]{0, 0};
        return new int[]{0, bot};
    }

    /** 下へ dy 行進んだとき、次の画面で新しく見えた行。使えない移動なら null。 */
    static int[] appendedRows(int frameH, int dy) {
        if (frameH <= 1 || dy <= 4 || dy >= frameH * 85 / 100) return null;
        return new int[]{frameH - dy, frameH};
    }

    /**
     * 終了画面で、新しい行のうち終了タップまで。
     * @return {top, bottom, trimPrevious}. bottom==top なら足さない。
     *         trimPrevious は、終了が重なり側にあるとき直前の帯から削る行数。
     */
    static int[] endRows(int frameH, int dy, int endY) {
        int[] added = appendedRows(frameH, dy);
        if (added == null) return new int[]{0, 0, 0};
        int tap = Math.max(0, Math.min(endY, frameH));
        if (tap <= added[0]) return new int[]{0, 0, added[0] - tap};
        return new int[]{added[0], tap, 0};
    }

    /**
     * 開始タップから画面下端までを、把握した範囲の境界で分ける。
     * 境界のあいだも捨てない。範囲が無ければ1枚。
     */
    static int[][] startPieces(int frameH, int startY, int[] tops, int[] bottoms) {
        int[] whole = startPiece(frameH, startY);
        if (tops == null || bottoms == null || tops.length == 0) return new int[][]{whole};
        int[] marks = new int[tops.length + 2];
        int n = 0;
        marks[n++] = whole[0];
        for (int i = 0; i < tops.length && i < bottoms.length; i++) {
            int edge = bottoms[i];
            if (edge > marks[n - 1] && edge < whole[1]) marks[n++] = edge;
        }
        marks[n++] = whole[1];
        int[][] pieces = new int[n - 1][];
        for (int i = 0; i < n - 1; i++) pieces[i] = new int[]{marks[i], marks[i + 1]};
        return pieces;
    }

    /** 開始タップから、その画面の下端まで。 */
    static int[] startPiece(int frameH, int startY) {
        int y = Math.max(0, Math.min(startY, Math.max(0, frameH - 1)));
        int bot = frameH;
        if (bot - y < 8) y = Math.max(0, bot - 8);
        return new int[]{y, bot};
    }

    /** 同じ画面の2点のあいだ。 */
    static int[] sameScreen(int frameH, int startY, int endY) {
        int a = Math.max(0, Math.min(Math.min(startY, endY), Math.max(0, frameH - 2)));
        int b = Math.max(a + 1, Math.min(Math.max(startY, endY), frameH));
        if (b - a < 8) b = Math.min(frameH, a + 8);
        return new int[]{a, b};
    }
}
