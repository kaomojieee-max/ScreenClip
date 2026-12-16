package com.screenclip.app;

/**
 * スクロール位置を、ページのように並んだ区間の座標にする。
 * 画像に入れる範囲は、開始タップと終了タップの座標で決める。
 */
final class SectionGrid {
    static final int NONE = 0;
    static final int PIXEL = 1;
    static final int PAGE = 2;

    private SectionGrid() {
    }

    static int top(int kind, int current, int screenH) {
        int h = Math.max(1, screenH);
        if (kind == PAGE) return current * h;
        return current;
    }

    static int bottom(int kind, int current, int screenH) {
        return top(kind, current, screenH) + Math.max(1, screenH);
    }

    /** タップした場所の文書上の位置。 */
    static int point(int kind, int current, int tapY, int screenH) {
        int h = Math.max(1, screenH);
        int y = Math.max(0, Math.min(tapY, h));
        return top(kind, current, h) + y;
    }

    /**
     * 上端が frameTop の画面のうち、文書座標 [from, to) に入る行。
     * 終了より下も、開始ページより上も入らない。無ければ null。
     */
    static int[] rows(int frameTop, int frameH, int from, int to) {
        if (frameH <= 0 || to <= from) return null;
        int a = Math.max(frameTop, from);
        int b = Math.min(frameTop + frameH, to);
        if (b - a < 1) return null;
        return new int[]{a - frameTop, b - frameTop};
    }

    /** 新しい画面が、すでに撮った位置まで届かない。飛び越している。 */
    static boolean skipped(int coveredFrom, int newTop, int frameH) {
        return newTop + Math.max(1, frameH) < coveredFrom - 2;
    }

    /**
     * 50画面を、1回の移動が画面の12%でも取り切れる回数。
     * 距離が未知のときは50画面分を見込む。
     */
    static int budget(int distance, int screenH) {
        int screen = Math.max(1, screenH);
        int span = distance > 0 ? distance : screen * 50;
        int cell = Math.max(1, screen * 12 / 100);
        long steps = (long) span / cell + 48;
        if (steps > 700) return 700;
        if (steps < 24) return 24;
        return (int) steps;
    }
}
