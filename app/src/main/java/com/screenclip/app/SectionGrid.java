package com.screenclip.app;

/**
 * 選択の前に覚える区間。
 * 画素のスクロール位置だけを画素の行として使う。ページ番号はページの番号のまま扱う。
 */
final class SectionGrid {
    static final int NONE = 0;
    static final int PIXEL = 1;
    static final int PAGE = 2;
    /** 一覧の項目番号。ページ番号とは別で、1項目を1区間にする。 */
    static final int LIST = 3;

    /** RangeInfo の種別。Android の定数と同じ値。 */
    static final int RANGE_INT = 0;
    static final int RANGE_FLOAT = 1;
    static final int RANGE_PERCENT = 2;

    /** 約50画面を1枚に収める。切って成功にはしない。 */
    static final int MAX_PIXELS = 48_000_000;
    static final int MAX_EDGE = 64000;

    private SectionGrid() {
    }

    /**
     * パーセントや一覧の項目番号はページにしない。
     * 画面の高さの半分を超える幅だけ、画素の位置とみなす。
     */
    static int kindFor(int rangeType, float span, int screenH, boolean collection) {
        if (rangeType == RANGE_PERCENT || screenH <= 0 || span <= 0f) return NONE;
        if (span > screenH * 0.5f) return PIXEL;
        if (rangeType == RANGE_INT && !collection && span >= 1.5f && span <= 500f) return PAGE;
        return NONE;
    }

    /** 文書全体を、選択の前に区切った区間の数。画素でない値はページ数のまま数える。 */
    static int sectionCount(int kind, int min, int max, int screenH) {
        if (kind == NONE || max <= min) return 0;
        if (kind == PAGE) return max - min + 1;
        int cell = Math.max(1, screenH);
        int span = max - min;
        return (span + cell - 1) / cell;
    }

    /** ページ番号か一覧の項目番号。どちらも番号のまま区間にする。 */
    static boolean indexed(int kind) {
        return kind == PAGE || kind == LIST;
    }

    /** ページ番号が違うなら、差が 1 でも同じ画面ではない。項目番号も同じ。 */
    static boolean samePlace(int kind, int start, int end) {
        if (indexed(kind)) return start == end;
        if (kind == PIXEL) return Math.abs(end - start) <= 8;
        return false;
    }

    /** 覚えてあるページ列から、開始と終了のあいだだけを取り出す。列に無い番号は使わない。 */
    static int[] slicePages(int[] pages, int start, int end) {
        if (pages == null || pages.length == 0) return new int[0];
        int a = -1;
        int b = -1;
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == start) a = i;
            if (pages[i] == end) b = i;
        }
        if (a < 0 || b < 0) return new int[0];
        int n = Math.abs(b - a) + 1;
        int[] out = new int[n];
        int step = b >= a ? 1 : -1;
        for (int i = 0; i < n; i++) out[i] = pages[a + step * i];
        return out;
    }

    /** 画素の区間の境目。min から max まで、画面の高さごと。 */
    static int[] pixelJoints(int min, int max, int screenH) {
        int count = sectionCount(PIXEL, min, max, screenH);
        if (count <= 0) return new int[0];
        int cell = Math.max(1, screenH);
        int[] edges = new int[count + 1];
        for (int i = 0; i < count; i++) edges[i] = min + i * cell;
        edges[count] = Math.max(edges[count - 1] + 1, max);
        return edges;
    }

    /**
     * 内容の塊の上下を、文書の位置に置いた境目。
     * 同じ幅では切らない。塊が無ければ区間は作らない。
     */
    static int[] blockEdges(int origin, int min, int max, int[] tops, int[] bottoms) {
        if (max <= min || tops == null || bottoms == null || tops.length == 0) return new int[0];
        int n = Math.min(tops.length, bottoms.length);
        int[] raw = new int[n * 2 + 2];
        int count = 0;
        raw[count++] = min;
        boolean any = false;
        for (int i = 0; i < n; i++) {
            int a = origin + tops[i];
            int b = origin + bottoms[i];
            if (b < a) {
                int swap = a;
                a = b;
                b = swap;
            }
            if (b - a < 8) continue;
            any = true;
            if (a > min && a < max) raw[count++] = a;
            if (b > min && b < max) raw[count++] = b;
        }
        if (!any) return new int[0];
        raw[count++] = max;
        java.util.Arrays.sort(raw, 0, count);
        int w = 0;
        for (int i = 0; i < count; i++) {
            if (w > 0 && raw[i] == raw[w - 1]) continue;
            raw[w++] = raw[i];
        }
        if (w < 2) return new int[0];
        int[] edges = new int[w];
        System.arraycopy(raw, 0, edges, 0, w);
        return edges;
    }

    /**
     * すでに [savedFrom, frameH) を足してある画面の、まだ足していない行。
     * 足し終えているときは null。
     */
    static int[] unsavedRows(int frameH, int contentTop, int contentBot, int savedFrom) {
        if (frameH <= 1) return null;
        int top = Math.max(0, Math.min(contentTop, frameH - 1));
        int bot = Math.max(0, Math.min(contentBot, frameH));
        int saved = Math.max(0, Math.min(savedFrom, frameH));
        int keepBot = Math.min(bot, saved);
        if (keepBot - top < 1) return null;
        return new int[]{top, keepBot};
    }

    /** 二つの境目を、重複なく昇順にまとめる。 */
    static int[] mergeEdges(int[] left, int[] right) {
        int n = (left == null ? 0 : left.length) + (right == null ? 0 : right.length);
        if (n == 0) return new int[0];
        int[] raw = new int[n];
        int count = 0;
        if (left != null) {
            for (int edge : left) raw[count++] = edge;
        }
        if (right != null) {
            for (int edge : right) raw[count++] = edge;
        }
        java.util.Arrays.sort(raw, 0, count);
        int w = 0;
        for (int i = 0; i < count; i++) {
            if (w > 0 && raw[i] == raw[w - 1]) continue;
            raw[w++] = raw[i];
        }
        int[] edges = new int[w];
        System.arraycopy(raw, 0, edges, 0, w);
        return edges;
    }

    /**
     * まだ覆っていない行だけを返す。区間の中の覆いは、離れたまま複数持てる。
     * 0..400 と 600..1000 を足しても、400..600 は覆ったことにしない。
     * 下側を先に足しても、あとから上側は捨てない。重なる行は返さない。
     */
    static int[][] takeUncovered(int[] edges, int[][] spanTop, int[][] spanBot, int[] spanCount,
                                 int docFrom, int docTo) {
        if (docTo - docFrom < 1) return new int[0][];
        if (edges == null || edges.length < 2 || spanTop == null || spanBot == null || spanCount == null) {
            return new int[][]{new int[]{docFrom, docTo}};
        }
        int slots = Math.min(edges.length - 1, spanCount.length);
        int[][] tmp = new int[Math.max(1, slots * 4)][];
        int n = 0;
        for (int i = 0; i < slots; i++) {
            int a = Math.max(docFrom, edges[i]);
            int b = Math.min(docTo, edges[i + 1]);
            if (b - a < 1 || spanTop[i] == null) continue;
            int before = n;
            int cursor = a;
            int count = Math.max(0, spanCount[i]);
            for (int s = 0; s < count; s++) {
                int st = spanTop[i][s];
                int sb = spanBot[i][s];
                if (sb <= cursor) continue;
                if (st >= b) break;
                int cut = Math.min(st, b);
                if (cut - cursor >= 1 && n < tmp.length) tmp[n++] = new int[]{cursor, cut};
                cursor = Math.max(cursor, sb);
            }
            if (b - cursor >= 1 && n < tmp.length) tmp[n++] = new int[]{cursor, b};
            for (int p = before; p < n; p++) rememberSpan(spanTop, spanBot, spanCount, i, tmp[p][0], tmp[p][1]);
        }
        int[][] out = new int[n][];
        System.arraycopy(tmp, 0, out, 0, n);
        return out;
    }

    /** 触れている覆いだけを一つにする。離れた穴は埋めない。 */
    private static void rememberSpan(int[][] spanTop, int[][] spanBot, int[] spanCount,
                                    int slot, int from, int to) {
        if (to - from < 1 || spanTop[slot] == null) return;
        int cap = spanTop[slot].length;
        int count = spanCount[slot];
        for (int s = 0; s < count; s++) {
            if (to < spanTop[slot][s] || from > spanBot[slot][s]) continue;
            spanTop[slot][s] = Math.min(spanTop[slot][s], from);
            spanBot[slot][s] = Math.max(spanBot[slot][s], to);
            compactSpans(spanTop[slot], spanBot[slot], spanCount, slot);
            return;
        }
        if (count >= cap) {
            int bigger = Math.max(4, cap * 2);
            int[] grownTop = new int[bigger];
            int[] grownBot = new int[bigger];
            System.arraycopy(spanTop[slot], 0, grownTop, 0, cap);
            System.arraycopy(spanBot[slot], 0, grownBot, 0, cap);
            spanTop[slot] = grownTop;
            spanBot[slot] = grownBot;
            cap = bigger;
        }
        int at = count;
        for (int s = 0; s < count; s++) {
            if (from < spanTop[slot][s]) {
                at = s;
                break;
            }
        }
        for (int s = count; s > at; s--) {
            spanTop[slot][s] = spanTop[slot][s - 1];
            spanBot[slot][s] = spanBot[slot][s - 1];
        }
        spanTop[slot][at] = from;
        spanBot[slot][at] = to;
        spanCount[slot] = count + 1;
    }

    private static void compactSpans(int[] top, int[] bot, int[] spanCount, int slot) {
        int count = spanCount[slot];
        int w = 0;
        for (int s = 0; s < count; s++) {
            if (w > 0 && top[s] <= bot[w - 1]) {
                bot[w - 1] = Math.max(bot[w - 1], bot[s]);
                top[w - 1] = Math.min(top[w - 1], top[s]);
            } else {
                top[w] = top[s];
                bot[w] = bot[s];
                w++;
            }
        }
        spanCount[slot] = w;
    }

    /**
     * [docFrom, docTo) を、覚えた境目で分ける。境目のあいだは捨てない。
     * 境目が無ければ、その範囲を1枚にする。
     */
    static int[][] sectionPieces(int[] edges, int docFrom, int docTo) {
        if (docTo - docFrom < 1) return new int[0][];
        if (edges == null || edges.length < 2) return new int[][]{new int[]{docFrom, docTo}};
        int[] marks = new int[edges.length + 2];
        int n = 0;
        marks[n++] = docFrom;
        for (int edge : edges) {
            if (edge > marks[n - 1] && edge < docTo) marks[n++] = edge;
        }
        marks[n++] = docTo;
        int[][] out = new int[n - 1][];
        for (int i = 0; i < n - 1; i++) out[i] = new int[]{marks[i], marks[i + 1]};
        return out;
    }

    /**
     * 覚えた境目のあいだで、1画面より小さく動いた分だけを返す。
     * 1画面以上の移動は、あいだに写っていない内容があり得るので足さない。
     * @return 上の画面の行 {top, bottom}。使えなければ null。
     */
    /**
     * 画面上の行を、文書座標 [keepFrom, keepTo) に入る分だけ残す。
     * 開始画像に既にある行と、開始タップより上は keep の外に置く。
     */
    static int[] clipToDocument(int frameTop, int rowTop, int rowBot, int keepFrom, int keepTo) {
        if (rowBot <= rowTop || keepTo <= keepFrom) return null;
        int a = Math.max(rowTop, keepFrom - frameTop);
        int b = Math.min(rowBot, keepTo - frameTop);
        if (b - a < 1) return null;
        return new int[]{a, b};
    }

    static int[] offsetSeam(int[] joints, int coveredFrom, int newTop, int frameH) {
        if (joints == null || joints.length < 2 || frameH <= 1) return null;
        if (!insidePlan(joints, coveredFrom) || !insidePlan(joints, newTop)) return null;
        int dy = coveredFrom - newTop;
        if (dy <= 4 || dy >= frameH) return null;
        return new int[]{0, dy};
    }

    static boolean insidePlan(int[] joints, int pos) {
        if (joints == null || joints.length < 2) return false;
        int lo = Math.min(joints[0], joints[joints.length - 1]);
        int hi = Math.max(joints[0], joints[joints.length - 1]);
        return pos >= lo - 2 && pos <= hi + 2;
    }

    /** 開始ページから終了ページまで。先頭は開始、末尾は終了。 */
    static int[] pagesBetween(int startPage, int endPage) {
        int n = Math.abs(endPage - startPage) + 1;
        int[] pages = new int[n];
        int step = endPage >= startPage ? 1 : -1;
        for (int i = 0; i < n; i++) pages[i] = startPage + step * i;
        return pages;
    }

    static int top(int kind, int current, int screenH) {
        if (kind != PIXEL) return -1;
        return current;
    }

    static int bottom(int kind, int current, int screenH) {
        int origin = top(kind, current, screenH);
        if (origin < 0) return -1;
        return origin + Math.max(1, screenH);
    }

    static int point(int kind, int current, int tapY, int screenH) {
        int origin = top(kind, current, screenH);
        if (origin < 0) return -1;
        int h = Math.max(1, screenH);
        int y = Math.max(0, Math.min(tapY, h));
        return origin + y;
    }

    static int[] rows(int frameTop, int frameH, int from, int to) {
        if (frameTop < 0 || frameH <= 0 || to <= from) return null;
        int a = Math.max(frameTop, from);
        int b = Math.min(frameTop + frameH, to);
        if (b - a < 1) return null;
        return new int[]{a - frameTop, b - frameTop};
    }

    static boolean skipped(int coveredFrom, int newTop, int frameH) {
        if (newTop < 0 || coveredFrom < 0) return true;
        return newTop + Math.max(1, frameH) < coveredFrom - 2;
    }

    /**
     * [from, to) が、重ならず抜けのない一続きで覆われているか。
     * 0..400 と 600..1000 だけでは、0..1000 は覆っていない。
     */
    static boolean rangeSolid(int[][] spanTop, int[][] spanBot, int[] spanCount, int from, int to) {
        if (to - from < 1) return true;
        if (spanTop == null || spanBot == null || spanCount == null) return false;
        int slots = Math.min(spanTop.length, Math.min(spanBot.length, spanCount.length));
        int[] starts = new int[16];
        int[] ends = new int[16];
        int n = 0;
        for (int i = 0; i < slots; i++) {
            if (spanTop[i] == null || spanBot[i] == null) continue;
            int count = Math.max(0, spanCount[i]);
            int m = Math.min(count, Math.min(spanTop[i].length, spanBot[i].length));
            for (int s = 0; s < m; s++) {
                int a = Math.max(from, spanTop[i][s]);
                int b = Math.min(to, spanBot[i][s]);
                if (b - a < 1) continue;
                if (n >= starts.length) {
                    starts = java.util.Arrays.copyOf(starts, Math.max(16, n * 2));
                    ends = java.util.Arrays.copyOf(ends, starts.length);
                }
                starts[n] = a;
                ends[n] = b;
                n++;
            }
        }
        if (n == 0) return false;
        for (int i = 1; i < n; i++) {
            int as = starts[i];
            int be = ends[i];
            int j = i;
            while (j > 0 && starts[j - 1] > as) {
                starts[j] = starts[j - 1];
                ends[j] = ends[j - 1];
                j--;
            }
            starts[j] = as;
            ends[j] = be;
        }
        int cursor = from;
        for (int i = 0; i < n; i++) {
            if (starts[i] > cursor) return false;
            if (ends[i] > cursor) cursor = ends[i];
        }
        return cursor >= to;
    }

    static int budget(int distance, int screenH) {
        int screen = Math.max(1, screenH);
        int span = distance > 0 ? distance : screen * 50;
        int cell = Math.max(1, screen * 12 / 100);
        long steps = (long) span / cell + 48;
        if (steps > 700) return 700;
        if (steps < 24) return 24;
        return (int) steps;
    }

    /**
     * 全体が入る大きさに縮める。下の帯を捨てて高さを止めない。
     * @return {width, height}
     */
    static int[] fitCanvas(int width, int height, int maxPixels, int maxEdge) {
        int w = Math.max(1, width);
        int h = Math.max(1, height);
        int edge = Math.max(1, maxEdge);
        int pixels = Math.max(1, maxPixels);
        if (h > edge) {
            w = (int) Math.max(1, (long) w * edge / h);
            h = edge;
        }
        if (w > edge) {
            h = (int) Math.max(1, (long) h * edge / w);
            w = edge;
        }
        long area = (long) w * h;
        if (area > pixels) {
            double scale = Math.sqrt((double) pixels / (double) area);
            w = Math.max(1, (int) Math.floor(w * scale));
            h = Math.max(1, (int) Math.floor(h * scale));
        }
        return new int[]{w, h};
    }

    /**
     * 並びの高さが揃っているときの、その一段の高さ。
     * 高さが揃っていなければ 0。1つだけなら、その塊の高さ。
     */
    static int uniformPitch(int[] tops, int[] bots, int n) {
        if (tops == null || bots == null || n < 1) return 0;
        int limit = Math.min(n, Math.min(tops.length, bots.length));
        if (limit < 1) return 0;
        if (limit == 1) {
            int height = bots[0] - tops[0];
            return height >= 32 ? height : 0;
        }
        int gap = tops[1] - tops[0];
        if (gap < 16) return 0;
        int slack = Math.max(24, gap / 5);
        for (int i = 0; i < limit - 1; i++) {
            int step = tops[i + 1] - tops[i];
            if (step < 16 || Math.abs(step - gap) > slack) return 0;
        }
        int heightSlack = Math.max(48, gap / 3);
        for (int i = 0; i < limit; i++) {
            int height = bots[i] - tops[i];
            if (height < 32 || Math.abs(height - gap) > heightSlack) return 0;
        }
        return gap;
    }

    /**
     * 開始の先頭の塊から、指が travel だけ動いたあとの、今の塊の番号。
     * 画面の上の位置が同じでも、距離のぶんだけ後の区間になる。
     */
    static int uniformSlot(int anchorSlot, int anchorTop, int pitch, int travel, int blockTop) {
        if (pitch < 1 || anchorSlot < 0) return -1;
        return anchorSlot + (int) Math.round((blockTop - anchorTop + (double) travel) / (double) pitch);
    }
}
