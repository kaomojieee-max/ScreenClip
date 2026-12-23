package com.screenclip.app;

/** 測った移動量だけを足す。指の長さから行数は決めない。 */
final class SectionSpan {
    private SectionSpan() {
    }

    static final int SEAM_UNCERTAIN = 0;
    static final int SEAM_OVERLAP = 1;

    /**
     * 探索範囲の中で重なりが確定したときだけ OVERLAP。
     * 相関が低いだけでは、重なっていないことにはしない。
     * 探索は画面の約75%までなので、それより大きいずれは確定しない。
     */
    static int seamKind(boolean confident, double ncc, int dy, int frameH) {
        if (verifiedSeam(frameH, dy, confident) == null) return SEAM_UNCERTAIN;
        return SEAM_OVERLAP;
    }

    /** 重なりが探索範囲の内側で確定した行。確定しなければ null。画面全体は返さない。 */
    static int[] verifiedSeam(int frameH, int dy, boolean confident) {
        if (!confident || frameH <= 1) return null;
        int limit = frameH * 70 / 100;
        if (dy <= 4 || dy > limit) return null;
        return new int[]{frameH - dy, frameH};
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

    /** 見えている内容の上端から下端。内容が無ければ画面全体。 */
    static int[] contentWindow(int frameH, int[] tops, int[] bottoms) {
        if (frameH <= 1) return null;
        if (tops == null || bottoms == null || tops.length == 0) return new int[]{0, frameH};
        int top = frameH;
        int bot = 0;
        int n = Math.min(tops.length, bottoms.length);
        for (int i = 0; i < n; i++) {
            int a = Math.max(0, Math.min(tops[i], frameH));
            int b = Math.max(0, Math.min(bottoms[i], frameH));
            if (b - a < 8) continue;
            if (a < top) top = a;
            if (b > bot) bot = b;
        }
        if (bot - top < 8) return new int[]{0, frameH};
        return new int[]{top, bot};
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
