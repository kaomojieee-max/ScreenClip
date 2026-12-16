package com.screenclip.app;

/** 測った移動量だけを足す。指の長さから行数は決めない。 */
final class SectionSpan {
    private SectionSpan() {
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
