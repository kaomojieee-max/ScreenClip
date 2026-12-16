package com.screenclip.app;

/** 縦にずらした人工フレームが、1枚の長い画像になる。 */
public class StitchMathTest {
    public static void main(String[] args) {
        int w = 48;
        int h = 36;
        int[] a = frame(w, h, 0);
        int[] b = frame(w, h, 6);
        int[] c = frame(w, h, 12);
        StitchMath.Shift shift = StitchMath.measure(a, b, w, h, 0, 0);
        expect(shift.confident && shift.dy == 6, "dy=" + shift.dy + " ncc=" + shift.ncc);
        StitchMath.Panorama one = StitchMath.stitch(new int[][]{a}, w, h, null, 0, 0);
        expect(one.height > 0 && one.height <= h, "single height " + one.height);
        StitchMath.Panorama stitched = StitchMath.stitch(new int[][]{a, b, c}, w, h, null, 0, 0);
        expect(stitched.height > h, "stitched height " + stitched.height);
        expect(sameRow(stitched.pixels, stitched.width, stitched.header, a, w, 0), "header kept");
        StitchMath.Panorama dup = StitchMath.stitch(new int[][]{a, a}, w, h, null, 0, 0);
        expect(dup.height == one.height, "unchanged frame not appended " + dup.height);
        StitchMath.Session gap = new StitchMath.Session();
        gap.add(a, w, h, true, 0, 0);
        int[] noise = new int[w * h];
        for (int i = 0; i < noise.length; i++) noise[i] = 0xFF000000 | (i * 17);
        gap.add(noise, w, h, true, 0, 0);
        expect(gap.hasGap(), "unrelated frame is a gap");
        StitchMath.Session smooth = new StitchMath.Session();
        smooth.add(a, w, h, true, 0, 0);
        smooth.add(b, w, h, true, 0, 0);
        expect(!smooth.hasGap(), "overlap is not a gap");
        StitchMath.Tape tape = new StitchMath.Tape();
        tape.add(a, w, h, true, 0, 0);
        tape.add(b, w, h, true, 0, 0);
        tape.add(c, w, h, true, 0, 0);
        expect(!tape.hasGap() && !tape.capped(), "tape overlap");
        expect(tape.panoramaHeight() > h, "tape height " + tape.panoramaHeight());
        StitchMath.Tape held = new StitchMath.Tape();
        held.add(a, w, h, true, 0, 0);
        held.add(a, w, h, true, 0, 0);
        expect(!held.hasGap() && held.panoramaHeight() == h, "tape unchanged " + held.panoramaHeight());
        StitchMath.Tape missed = new StitchMath.Tape();
        missed.add(a, w, h, true, 0, 0);
        missed.add(noise, w, h, true, 0, 0);
        expect(!missed.hasGap() && missed.panoramaHeight() == h, "noise does not replace the start");
        StitchMath.Tape recover = new StitchMath.Tape();
        recover.add(a, w, h, true, 0, 0);
        recover.add(noise, w, h, true, 0, 0);
        recover.add(b, w, h, true, 0, 0);
        expect(!recover.hasGap() && recover.panoramaHeight() > h, "later page still joins the start");
        StitchMath.Tape limited = new StitchMath.Tape(w * 8);
        limited.add(a, w, h, true, 0, 0);
        limited.add(b, w, h, true, 0, 0);
        expect(limited.capped(), "tape hits the pixel cap");
        System.out.println("StitchMathTest ok");
    }

    private static int[] frame(int w, int h, int scroll) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            int world = y + scroll;
            for (int x = 0; x < w; x++) {
                int r = (world * 13 + x * 7) & 255;
                int g = (world * 5 + x * 3) & 255;
                int b = (world * 9 + 40) & 255;
                px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return px;
    }

    private static boolean sameRow(int[] panorama, int pw, int y, int[] frame, int fw, int fy) {
        if (y < 0 || y * pw + fw > panorama.length) return false;
        for (int x = 0; x < fw; x++) {
            if (panorama[y * pw + x] != frame[fy * fw + x]) return false;
        }
        return true;
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
