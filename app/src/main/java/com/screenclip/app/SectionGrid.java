package com.screenclip.app;

/**
 * 選択の前に覚える区間。
 * 画素のスクロール位置だけを画素の行として使う。ページ番号はページの番号のまま扱う。
 */
final class SectionGrid {
    static final int NONE = 0;
    static final int PIXEL = 1;
    static final int PAGE = 2;

    /** RangeInfo の種別。Android の定数と同じ値。 */
    static final int RANGE_INT = 0;
    static final int RANGE_FLOAT = 1;
    static final int RANGE_PERCENT = 2;

    /** 約50画面を1枚に収める。切って成功にはしない。 */
    static final int MAX_PIXELS = 48_000_000;
    static final int MAX_EDGE = 64000;

    private SectionGrid() {
    }

    /**
     * パーセントや一覧の項目番号はページにしない。
     * 画面の高さの半分を超える幅だけ、画素の位置とみなす。
     */
    static int kindFor(int rangeType, float span, int screenH, boolean collection) {
        if (rangeType == RANGE_PERCENT || screenH <= 0 || span <= 0f) return NONE;
        if (span > screenH * 0.5f) return PIXEL;
        if (rangeType == RANGE_INT && !collection && span >= 1.5f && span <= 500f) return PAGE;
        return NONE;
    }

    /** 文書全体を、選択の前に区切った区間の数。画素でない値はページ数のまま数える。 */
    static int sectionCount(int kind, int min, int max, int screenH) {
        if (kind == NONE || max <= min) return 0;
        if (kind == PAGE) return max - min + 1;
        int cell = Math.max(1, screenH);
        int span = max - min;
        return (span + cell - 1) / cell;
    }

    /** ページ番号が違うなら、差が 1 でも同じ画面ではない。 */
    static boolean samePlace(int kind, int start, int end) {
        if (kind == PAGE) return start == end;
        if (kind == PIXEL) return Math.abs(end - start) <= 8;
        return false;
    }

    /** 開始ページから終了ページまで。先頭は開始、末尾は終了。 */
    static int[] pagesBetween(int startPage, int endPage) {
        int n = Math.abs(endPage - startPage) + 1;
        int[] pages = new int[n];
        int step = endPage >= startPage ? 1 : -1;
        for (int i = 0; i < n; i++) pages[i] = startPage + step * i;
        return pages;
    }

    static int top(int kind, int current, int screenH) {
        if (kind != PIXEL) return -1;
        return current;
    }

    static int bottom(int kind, int current, int screenH) {
        int origin = top(kind, current, screenH);
        if (origin < 0) return -1;
        return origin + Math.max(1, screenH);
    }

    static int point(int kind, int current, int tapY, int screenH) {
        int origin = top(kind, current, screenH);
        if (origin < 0) return -1;
        int h = Math.max(1, screenH);
        int y = Math.max(0, Math.min(tapY, h));
        return origin + y;
    }

    static int[] rows(int frameTop, int frameH, int from, int to) {
        if (frameTop < 0 || frameH <= 0 || to <= from) return null;
        int a = Math.max(frameTop, from);
        int b = Math.min(frameTop + frameH, to);
        if (b - a < 1) return null;
        return new int[]{a - frameTop, b - frameTop};
    }

    static boolean skipped(int coveredFrom, int newTop, int frameH) {
        if (newTop < 0 || coveredFrom < 0) return true;
        return newTop + Math.max(1, frameH) < coveredFrom - 2;
    }

    static int budget(int distance, int screenH) {
        int screen = Math.max(1, screenH);
        int span = distance > 0 ? distance : screen * 50;
        int cell = Math.max(1, screen * 12 / 100);
        long steps = (long) span / cell + 48;
        if (steps > 700) return 700;
        if (steps < 24) return 24;
        return (int) steps;
    }

    /**
     * 全体が入る大きさに縮める。下の帯を捨てて高さを止めない。
     * @return {width, height}
     */
    static int[] fitCanvas(int width, int height, int maxPixels, int maxEdge) {
        int w = Math.max(1, width);
        int h = Math.max(1, height);
        int edge = Math.max(1, maxEdge);
        int pixels = Math.max(1, maxPixels);
        if (h > edge) {
            w = (int) Math.max(1, (long) w * edge / h);
            h = edge;
        }
        if (w > edge) {
            h = (int) Math.max(1, (long) h * edge / w);
            w = edge;
        }
        long area = (long) w * h;
        if (area > pixels) {
            double scale = Math.sqrt((double) pixels / (double) area);
            w = Math.max(1, (int) Math.floor(w * scale));
            h = Math.max(1, (int) Math.floor(h * scale));
        }
        return new int[]{w, h};
    }
}
