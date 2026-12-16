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

        int[] upperTex = textured(w, h, 0);
        int[] lowerTex = textured(w, h, 30);
        StitchMath.Edge off = StitchMath.exclusiveBottom(lowerTex, upperTex, w, h);
        expect(off.matched && off.dy == 30 && !off.apart, "rows that left the screen are the seam, dy " + off.dy);
        int[] alien = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int lum = 20 + (x * 37) % 160;
                alien[y * w + x] = 0xff000000 | (lum << 16) | (lum << 8) | lum;
            }
        }
        StitchMath.Edge gone = StitchMath.exclusiveBottom(upperTex, alien, w, h);
        expect(gone.apart && !gone.matched, "a page with no shared row is separate");
        int[] upperMark = marked(w, h, 0);
        int[] shortTop = marked(w, h, h - 10);
        StitchMath.Edge seam = StitchMath.junction(shortTop, upperMark, w, h);
        expect(seam.matched && seam.dy == h - 10 && !seam.apart,
                "a short overlap is the seam, dy " + seam.dy);
        StitchMath.Edge split = StitchMath.junction(upperTex, alien, w, h);
        expect(split.apart && !split.matched, "no shared top edge means the pages do not overlap");

        int overlap = 40;
        int[] above = textured(w, h, 0);
        int[] below = textured(w, h, h - overlap);
        int shared = StitchMath.sharedRows(above, h, below, h, w);
        expect(shared == overlap, "an overlap longer than one row is the long match, k " + shared);
        int[] upOne = new int[w * h];
        int[] loOne = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int plain = 40 + x;
                int rest = 200 - x;
                int mark = 15 + x * 7;
                upOne[y * w + x] = 0xff000000 | (plain << 16) | (plain << 8) | plain;
                loOne[y * w + x] = 0xff000000 | (rest << 16) | (rest << 8) | rest;
                if (y == h - 1) upOne[y * w + x] = 0xff000000 | (mark << 16) | (mark << 8) | mark;
                if (y == 0) loOne[y * w + x] = 0xff000000 | (mark << 16) | (mark << 8) | mark;
            }
        }
        int oneRow = StitchMath.sharedRows(upOne, h, loOne, h, w);
        expect(oneRow == 1, "a single shared row is one row, k " + oneRow);
        int none = StitchMath.sharedRows(above, h, alien, h, w);
        expect(none == 0, "different rows share no edge, k " + none);
        int[] paper = new int[w * h];
        for (int i = 0; i < paper.length; i++) paper[i] = 0xffffffff;
        expect(StitchMath.sharedRows(paper, h, paper, h, w) == 0,
                "a run of blank rows is not a longer overlap");
        int band = 30;
        int[] up = paper.clone();
        int[] lo = paper.clone();
        for (int i = 0; i < band; i++) {
            for (int x = 0; x < w; x++) {
                int v = 20 + (i * 9 + x * 5) % 180;
                int px = 0xff000000 | (v << 16) | (v << 8) | v;
                up[(h - band + i) * w + x] = px;
                lo[i * w + x] = px;
            }
        }
        int banded = StitchMath.sharedRows(up, h, lo, h, w);
        expect(banded == band, "blank rows past the pattern are not part of the overlap, k " + banded);
        System.out.println("EdgeSeamTest ok");
    }

    private static int[] marked(int w, int h, int shift) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int lum = Math.min(250, 15 + x + (y + shift) * 3);
                px[y * w + x] = 0xff000000 | (lum << 16) | (lum << 8) | lum;
            }
        }
        return px;
    }

    private static int[] textured(int w, int h, int shift) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int lum = (x * 13 + (y + shift) * 17) % 180 + 30;
                px[y * w + x] = 0xff000000 | (lum << 16) | (lum << 8) | lum;
            }
        }
        return px;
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
