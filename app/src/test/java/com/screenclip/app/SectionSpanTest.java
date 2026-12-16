package com.screenclip.app;

public class SectionSpanTest {
    public static void main(String[] args) {
        int[] strip = SectionSpan.appendedRows(1000, 200);
        expect(strip != null && strip[0] == 800 && strip[1] == 1000, "measured strip");
        expect(SectionSpan.appendedRows(1000, 900) == null, "too far is not a section");
        expect(SectionSpan.appendedRows(1000, 2) == null, "too small");
        int[] end = SectionSpan.endRows(1000, 200, 900);
        expect(end[0] == 800 && end[1] == 900 && end[2] == 0, "end inside the new rows");
        int[] high = SectionSpan.endRows(1000, 200, 100);
        expect(high[0] == 0 && high[1] == 0 && high[2] == 700, "end in the upper overlap trims the previous section");
        int[] same = SectionSpan.sameScreen(1000, 100, 400);
        expect(same[0] == 100 && same[1] == 400, "same screen");
        System.out.println("SectionSpanTest ok");
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
