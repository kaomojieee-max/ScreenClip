package com.screenclip.app;

/** 開始タップと終了タップのあいだだけを残す。スクロールの有無で切り方が変わる。 */
final class RangeSpan {
    private RangeSpan() {
    }

    /** @return {top, bottom} in panorama pixels, bottom exclusive. */
    static int[] rows(int panoramaH, int frameH, int startY, int endY, boolean scrolled) {
        if (panoramaH <= 1 || frameH <= 1) return new int[]{0, Math.max(1, panoramaH)};
        if (!scrolled) {
            int a = clamp(Math.min(startY, endY), 0, frameH - 2);
            int b = clamp(Math.max(startY, endY), a + 1, frameH);
            if (b - a < 8) b = Math.min(frameH, a + 8);
            return new int[]{a, b};
        }
        int top = clamp(startY, 0, panoramaH - 2);
        int dropTail = clamp(frameH - endY, 0, panoramaH - top - 1);
        int bottom = panoramaH - dropTail;
        if (bottom <= top) bottom = Math.min(panoramaH, top + 1);
        return new int[]{top, bottom};
    }

    /** 同じ画面の2点は、スクロール扱いでもコマが2枚未満なら1枚を切る。 */
    static boolean useSingleCrop(boolean scrolled, int frameCount) {
        return !scrolled || frameCount < 2;
    }

    /**
     * 今見えている画面を開始と終了のあいだで切るのは、スクロールしていないときだけ。
     * スクロールしたあとにそう切ると、開始が1ページから5ページへ移ったようになる。
     */
    static boolean cropLatestScreen(boolean scrolled, boolean panoramaGrew, int frameCount) {
        if (scrolled) return false;
        return !panoramaGrew || frameCount < 2;
    }

    /** この移動量ならタップ。それより大きければスクロール。 */
    static boolean isTap(float dx, float dy, float slopPx) {
        return dx * dx + dy * dy <= slopPx * slopPx;
    }

    static float tapSlopPx(float systemSlopPx, float minPx) {
        return Math.max(systemSlopPx, minPx);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
