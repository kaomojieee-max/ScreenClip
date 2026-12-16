package com.screenclip.app;

public class SectionGridTest {
    public static void main(String[] args) {
        int h = 1000;
        int docEnd = SectionGrid.point(SectionGrid.PIXEL, 400, 80, h);
        int startBottom = SectionGrid.bottom(SectionGrid.PIXEL, 0, h);
        expect(docEnd == 480 && docEnd <= startBottom, "end still on the start page");
        int cropBottom = docEnd - SectionGrid.top(SectionGrid.PIXEL, 0, h);
        expect(cropBottom == 480, "crop stops at the end tap, not the bottom of the screen");

        int startPage = 1;
        int endPage = 50;
        int startY = 100;
        int endY = 400;
        int startDoc = SectionGrid.point(SectionGrid.PAGE, startPage, startY, h);
        int endDoc = SectionGrid.point(SectionGrid.PAGE, endPage, endY, h);
        int pageBottom = SectionGrid.bottom(SectionGrid.PAGE, startPage, h);
        int covered = SectionGrid.top(SectionGrid.PAGE, endPage, h);
        int[] tail = SectionGrid.rows(covered, h, pageBottom, endDoc);
        expect(tail != null && tail[0] == 0 && tail[1] == endY, "end page stops at the tap");
        int total = tail[1] - tail[0];
        for (int page = endPage - 1; page >= startPage + 1; page--) {
            int newTop = SectionGrid.top(SectionGrid.PAGE, page, h);
            expect(!SectionGrid.skipped(covered, newTop, h), "page " + page + " reaches the previous one");
            int[] rows = SectionGrid.rows(newTop, h, Math.max(newTop, pageBottom), covered);
            expect(rows != null && rows[1] - rows[0] == h, "full middle page " + page);
            total += rows[1] - rows[0];
            covered = Math.max(newTop, pageBottom);
        }
        total += pageBottom - startDoc;
        expect(covered == pageBottom, "stopped at the start page");
        expect(total == endDoc - startDoc, "pages 1 through 50 make one image, height " + total);
        expect(SectionGrid.skipped(50000, 47000, h), "jumping three pages is a gap");
        int distance = SectionGrid.top(SectionGrid.PAGE, endPage, h) - pageBottom;
        expect(SectionGrid.budget(distance, h) > (endPage - startPage), "50 pages fit in the step budget");
        expect(SectionGrid.budget(0, h) >= SectionGrid.budget(h * 50, h) - 1
                || SectionGrid.budget(0, h) >= 400, "unknown length still allows about 50 screens");
        System.out.println("SectionGridTest ok");
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
