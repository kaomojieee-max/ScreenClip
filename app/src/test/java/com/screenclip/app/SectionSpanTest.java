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
        int[][] pieces = SectionSpan.startPieces(1000, 100, new int[]{0, 400}, new int[]{400, 900});
        expect(pieces.length == 3 && pieces[0][0] == 100 && pieces[0][1] == 400
                && pieces[1][0] == 400 && pieces[1][1] == 900
                && pieces[2][0] == 900 && pieces[2][1] == 1000, "blocks cut the start page");
        int[] overlap = SectionSpan.joinedRows(1000, 300, true, 1000, false);
        expect(overlap != null && overlap[0] == 700 && overlap[1] == 1000, "overlap is not pasted twice");
        int[] endCut = SectionSpan.joinedRows(1000, 300, true, 900, true);
        expect(endCut != null && endCut[0] == 700 && endCut[1] == 900, "end tap drops the rows below it");
        int[] inOverlap = SectionSpan.joinedRows(1000, 300, true, 100, true);
        expect(inOverlap != null && inOverlap[0] == inOverlap[1], "end inside the overlap adds nothing");
        expect(SectionSpan.joinedRows(1000, 0, false, 400, true) == null, "an unmeasured screen is not pasted whole");
        expect(SectionSpan.seamKind(false, 0.10, 0, 1000) == SectionSpan.SEAM_UNCERTAIN, "a low correlation is not proof of a gap");
        expect(SectionSpan.verifiedSeam(1000, 800, true) == null, "a shift past the search window is not a seam");
        expect(SectionSpan.seamKind(true, 0.95, 300, 1000) == SectionSpan.SEAM_OVERLAP, "a measured overlap");
        int[] seam = SectionSpan.verifiedSeam(1000, 300, true);
        expect(seam != null && seam[0] == 700 && seam[1] == 1000, "verified seam is only the new rows");
        int[] tallA = SectionSpan.joinedRows(1000, 400, true, 1000, false);
        int[] tallB = SectionSpan.joinedRows(1000, 400, true, 1000, false);
        expect(tallA != null && tallB != null
                && (tallA[1] - tallA[0]) + (tallB[1] - tallB[0]) == 800, "a tall page keeps both steps");
        int[] window = SectionSpan.contentWindow(1000, new int[]{120, 400}, new int[]{360, 900});
        expect(window != null && window[0] == 120 && window[1] == 900, "visible blocks are the section");
        int[] same = SectionSpan.sameScreen(1000, 100, 400);
        expect(same[0] == 100 && same[1] == 400, "same screen");
        System.out.println("SectionSpanTest ok");
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
