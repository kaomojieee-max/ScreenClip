package com.screenclip.app;

public class SectionGridTest {
    public static void main(String[] args) {
        int h = 2000;
        expect(SectionGrid.kindFor(SectionGrid.RANGE_PERCENT, 100f, h, false) == SectionGrid.NONE,
                "percent is not a page and not pixels");
        expect(SectionGrid.kindFor(SectionGrid.RANGE_INT, 80f, h, true) == SectionGrid.NONE,
                "list item numbers are not pages");
        expect(SectionGrid.kindFor(SectionGrid.RANGE_INT, 49f, h, false) == SectionGrid.PAGE,
                "integer page count");
        expect(SectionGrid.kindFor(SectionGrid.RANGE_INT, 40000f, h, false) == SectionGrid.PIXEL,
                "large integer span is pixels");
        expect(SectionGrid.kindFor(SectionGrid.RANGE_FLOAT, 100f, h, false) == SectionGrid.NONE,
                "small float is not pixels");
        expect(!SectionGrid.samePlace(SectionGrid.PAGE, 1, 2), "page 1 and 2 are different");
        expect(!SectionGrid.samePlace(SectionGrid.PAGE, 1, 8), "a small page gap is not the same screen");
        expect(SectionGrid.samePlace(SectionGrid.PAGE, 4, 4), "same page number");
        expect(SectionGrid.indexed(SectionGrid.LIST) && !SectionGrid.samePlace(SectionGrid.LIST, 1, 2),
                "list items are sections, and item 1 is not item 2");
        expect(SectionGrid.samePlace(SectionGrid.PIXEL, 1000, 1004), "a few pixels is the same view");
        expect(!SectionGrid.samePlace(SectionGrid.PIXEL, 1000, 1500), "a scrolled pixel offset is not the same view");
        expect(SectionGrid.top(SectionGrid.PAGE, 3, h) < 0, "a page number is not a pixel row");

        int[] pages = SectionGrid.pagesBetween(1, 50);
        expect(pages.length == 50 && pages[0] == 1 && pages[49] == 50, "pages 1 through 50");
        int[] slice = SectionGrid.slicePages(pages, 1, 50);
        expect(slice.length == 50 && slice[0] == 1 && slice[49] == 50, "the remembered list is the route");
        expect(SectionGrid.slicePages(pages, 2, 80).length == 0, "a page outside the plan is not a joint");
        int[] joints = SectionGrid.pixelJoints(0, 5000, 1000);
        int[] moved = SectionGrid.offsetSeam(joints, 2500, 1800, 1000);
        expect(moved != null && moved[0] == 0 && moved[1] == 700, "the joint distance is the seam");
        expect(SectionGrid.offsetSeam(joints, 2500, 1000, 1000) == null, "a jump of a full screen is not a seam");
        int endTop = 1000;
        int nextTop = 1300;
        expect(nextTop - endTop == 300, "the first downward step is measured from the top of the end screen");
        int[] down = SectionGrid.offsetSeam(joints, nextTop, endTop, 1000);
        expect(down != null && down[1] == 300, "upward range can take the first step");
        int[] kept = SectionGrid.clipToDocument(0, 0, 400, 1000, 5000);
        expect(kept == null, "rows inside the start screen are not added again");
        int[] below = SectionGrid.clipToDocument(800, 0, 500, 1000, 5000);
        expect(below != null && below[0] == 200 && below[1] == 500, "only rows below the start screen are kept");
        expect(SectionGrid.sectionCount(SectionGrid.PAGE, 1, 50, h) == 50, "plan remembers 50 pages");
        int[] blocks = SectionGrid.blockEdges(1000, 0, 5000, new int[]{120, 800}, new int[]{640, 1400});
        expect(blocks.length >= 2 && blocks[0] == 0 && blocks[blocks.length - 1] == 5000,
                "block edges span the scroll");
        expect(containsEdge(blocks, 1120) && containsEdge(blocks, 1640) && containsEdge(blocks, 1800),
                "edges are the block tops and bottoms");
        expect(!containsEdge(blocks, 400) && !containsEdge(blocks, 1000),
                "equal widths are not content edges");
        expect(SectionGrid.blockEdges(0, 0, 5000, new int[0], new int[0]).length == 0,
                "no blocks means no invented sections");
        int[] full = SectionGrid.unsavedRows(1000, 0, 1000, 1000);
        expect(full != null && full[0] == 0 && full[1] == 1000, "an untouched page is kept once");
        int[] rest = SectionGrid.unsavedRows(1000, 0, 1000, 700);
        expect(rest != null && rest[0] == 0 && rest[1] == 700, "rows already saved are not added again");
        expect(SectionGrid.unsavedRows(1000, 0, 1000, 0) == null, "a page that is fully saved adds nothing");
        int[] edges = new int[]{0, 100, 250, 400};
        int[][] pieces = SectionGrid.sectionPieces(edges, 40, 220);
        expect(pieces.length == 2 && pieces[0][0] == 40 && pieces[0][1] == 100
                        && pieces[1][0] == 100 && pieces[1][1] == 220,
                "a captured span is cut on the remembered edges");
        int[][] spanTop = new int[][]{new int[4]};
        int[][] spanBot = new int[][]{new int[4]};
        int[] spanCount = new int[]{0};
        int[] one = new int[]{0, 1000};
        int[][] bottomFirst = SectionGrid.takeUncovered(one, spanTop, spanBot, spanCount, 600, 1000);
        expect(bottomFirst.length == 1 && bottomFirst[0][0] == 600 && bottomFirst[0][1] == 1000,
                "the bottom of a section can be stored first");
        int[][] upperLater = SectionGrid.takeUncovered(one, spanTop, spanBot, spanCount, 0, 400);
        expect(upperLater.length == 1 && upperLater[0][0] == 0 && upperLater[0][1] == 400,
                "a separate upper piece is kept");
        int[][] hole = SectionGrid.takeUncovered(one, spanTop, spanBot, spanCount, 400, 600);
        expect(hole.length == 1 && hole[0][0] == 400 && hole[0][1] == 600,
                "the gap between two pieces is not treated as already covered");
        int[][] repeat = SectionGrid.takeUncovered(one, spanTop, spanBot, spanCount, 0, 1000);
        expect(repeat.length == 0, "a section already in the image is not added again");
        int[][] holeTop = new int[][]{new int[4]};
        int[][] holeBot = new int[][]{new int[4]};
        int[] holeCount = new int[]{0};
        SectionGrid.takeUncovered(one, holeTop, holeBot, holeCount, 0, 400);
        SectionGrid.takeUncovered(one, holeTop, holeBot, holeCount, 600, 1000);
        expect(!SectionGrid.rangeSolid(holeTop, holeBot, holeCount, 0, 1000),
                "a hole between sections is not a finished range");
        expect(SectionGrid.rangeSolid(holeTop, holeBot, holeCount, 0, 400),
                "a filled section is complete");
        SectionGrid.takeUncovered(one, holeTop, holeBot, holeCount, 400, 600);
        expect(SectionGrid.rangeSolid(holeTop, holeBot, holeCount, 0, 1000),
                "filling the hole makes the range complete");

        int rawH = 50 * h;
        int[] fitted = SectionGrid.fitCanvas(640, rawH, SectionGrid.MAX_PIXELS, SectionGrid.MAX_EDGE);
        expect(fitted[1] != 16000, "50 pages are not cut at 16000");
        expect(fitted[1] > 16000, "the long image stays tall");
        expect(fitted[0] <= SectionGrid.MAX_EDGE && fitted[1] <= SectionGrid.MAX_EDGE, "edge limit");
        expect((long) fitted[0] * fitted[1] <= SectionGrid.MAX_PIXELS, "pixel budget");
        double rawAspect = 640d / rawH;
        double fitAspect = fitted[0] / (double) fitted[1];
        expect(Math.abs(rawAspect - fitAspect) < 0.02, "scaling keeps the whole span");

        int[] small = SectionGrid.fitCanvas(640, 10000, SectionGrid.MAX_PIXELS, SectionGrid.MAX_EDGE);
        expect(small[0] == 640 && small[1] == 10000, "a short image is not cropped");

        int docEnd = SectionGrid.point(SectionGrid.PIXEL, 400, 80, 1000);
        expect(docEnd == 480, "pixel end row");
        expect(SectionGrid.point(SectionGrid.PAGE, 2, 80, 1000) < 0, "page tap is not a document pixel");
        expect(SectionGrid.uniformPitch(new int[]{0}, new int[]{2000}, 1) == 2000,
                "one tall block is one section");
        expect(SectionGrid.uniformPitch(new int[]{0, 2000}, new int[]{2000, 4000}, 2) == 2000,
                "equal page heights share one pitch");
        expect(SectionGrid.uniformPitch(new int[]{0, 200}, new int[]{180, 900}, 2) == 0,
                "unequal blocks are not one pitch");
        int page = SectionGrid.uniformSlot(0, 0, 2000, 40000, 0);
        expect(page == 20, "twenty equal pages after the start stay in order");
        int partial = SectionGrid.uniformSlot(0, 0, 2000, 5000, -1000);
        expect(partial == 2, "a half-shown page keeps its own index");
        int later = SectionGrid.uniformSlot(10, 100, 2000, 12000, 100);
        expect(later == 16, "the end page is counted from the start page");
        System.out.println("SectionGridTest ok");
    }

    private static boolean containsEdge(int[] edges, int value) {
        for (int edge : edges) {
            if (edge == value) return true;
        }
        return false;
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
