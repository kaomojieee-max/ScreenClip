package com.screenclip.app;

public class RangeSpanTest {
    public static void main(String[] args) {
        int[] same = RangeSpan.rows(1000, 1000, 200, 700, false);
        expect(same[0] == 200 && same[1] == 700, "same " + same[0] + "," + same[1]);
        int[] flipped = RangeSpan.rows(1000, 1000, 700, 200, false);
        expect(flipped[0] == 200 && flipped[1] == 700, "flip");
        int[] scrolled = RangeSpan.rows(2500, 1000, 300, 800, true);
        expect(scrolled[0] == 300, "top " + scrolled[0]);
        expect(scrolled[1] == 2500 - (1000 - 800), "bottom " + scrolled[1]);
        System.out.println("RangeSpanTest ok");
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
