package com.screenclip.app;

/** ページの境目。端が画面のどこにも無いときだけ、重なりが無いとみなす。 */
public class EdgeSeamTest {
    public static void main(String[] args) {
        int w = 24;
        int h = 80;
        int[] upper = rows(w, h, 0);
        int[] lower = rows(w, h, 30);
        StitchMath.Edge found = StitchMath.edge(upper, lower, w, h);
        expect(found.matched && found.dy == 30, "a long shift is still the seam, dy " + found.dy);
        expect(!found.apart, "a real shift is not a separate page");

        int[] barely = rows(w, h, h - 8);
        StitchMath.Edge small = StitchMath.edge(upper, barely, w, h);
        expect(small.matched && small.dy == h - 8 && !small.apart,
                "a short overlap is still the seam, dy " + small.dy);

        int[] other = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int lum = ((x * 17 + y * 29) * 13) % 220 + 15;
                other[y * w + x] = 0xff000000 | (lum << 16) | (lum << 8) | lum;
            }
        }
        StitchMath.Edge apart = StitchMath.edge(upper, other, w, h);
        expect(apart.apart && !apart.matched, "no shared edge means the pages do not overlap");

        int[] blank = new int[w * h];
        int white = 0xffffffff;
        for (int i = 0; i < blank.length; i++) blank[i] = white;
        StitchMath.Edge flat = StitchMath.edge(blank, blank, w, h);
        expect(!flat.apart && !flat.matched, "a blank screen is not proof of a gap");
        System.out.println("EdgeSeamTest ok");
    }

    private static int[] rows(int w, int h, int shift) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            int lum = Math.min(250, 8 + (y + shift) * 3);
            int p = 0xff000000 | (lum << 16) | (lum << 8) | lum;
            for (int x = 0; x < w; x++) px[y * w + x] = p;
        }
        return px;
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
