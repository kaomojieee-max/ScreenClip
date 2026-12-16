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
        expect(RangeSpan.isTap(3, 4, 8), "small move is a tap");
        expect(!RangeSpan.isTap(30, 0, 20), "drag is not a tap");
        expect(RangeSpan.tapSlopPx(8, 20) == 20, "slop floor");
        expect(RangeSpan.useSingleCrop(false, 3), "same screen ignores extra frames");
        expect(RangeSpan.useSingleCrop(true, 1), "one frame stays a crop");
        expect(!RangeSpan.useSingleCrop(true, 2), "two scrolled frames can stitch");
        expect(!RangeSpan.cropLatestScreen(true, true, 8), "scrolled image keeps the first page");
        expect(!RangeSpan.cropLatestScreen(true, false, 1), "one later frame is not the start");
        expect(RangeSpan.cropLatestScreen(false, false, 1), "same screen still crops between the taps");
        expect(!RangeSpan.cropLatestScreen(false, true, 3), "a taller image is not a single screen");
        System.out.println("RangeSpanTest ok");
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
