package com.screenclip.app;

/** 画面の高さを等間隔に区切る。画像の重なりは測らない。 */
final class SectionSpan {
    private SectionSpan() {
    }

    /** 1区間で新しく見える行数。画面の約7割。 */
    static int cellRows(int frameH) {
        if (frameH <= 1) return 1;
        return Math.max(1, frameH * 7 / 10);
    }

    /** 開始タップから、その画面の下端まで。 */
    static int[] startPiece(int frameH, int startY) {
        int y = clamp(startY, 0, Math.max(0, frameH - 1));
        int bot = frameH;
        if (bot - y < 8) y = Math.max(0, bot - 8);
        return new int[]{y, bot};
    }

    /** 下へ1区間進んだ画面の、新しく見えた下側。 */
    static int[] newStrip(int frameH) {
        int span = cellRows(frameH);
        return new int[]{frameH - span, frameH};
    }

    /** 終了画面の、新しい下側のうち終了タップまで。 */
    static int[] endPiece(int frameH, int endY) {
        int span = cellRows(frameH);
        int top = frameH - span;
        int bot = clamp(endY, top + 1, frameH);
        return new int[]{top, bot};
    }

    /** 同じ画面の2点のあいだ。 */
    static int[] sameScreen(int frameH, int startY, int endY) {
        int a = clamp(Math.min(startY, endY), 0, Math.max(0, frameH - 2));
        int b = clamp(Math.max(startY, endY), a + 1, frameH);
        if (b - a < 8) b = Math.min(frameH, a + 8);
        return new int[]{a, b};
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
