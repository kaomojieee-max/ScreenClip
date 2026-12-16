package com.screenclip.app;

public class SectionSpanTest {
    public static void main(String[] args) {
        expect(SectionSpan.cellRows(1000) == 700, "cell");
        int[] start = SectionSpan.startPiece(1000, 200);
        expect(start[0] == 200 && start[1] == 1000, "start piece");
        int[] strip = SectionSpan.newStrip(1000);
        expect(strip[0] == 300 && strip[1] == 1000, "new strip");
        int[] end = SectionSpan.endPiece(1000, 800);
        expect(end[0] == 300 && end[1] == 800, "end piece");
        int[] same = SectionSpan.sameScreen(1000, 100, 400);
        expect(same[0] == 100 && same[1] == 400, "same");
        System.out.println("SectionSpanTest ok");
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
