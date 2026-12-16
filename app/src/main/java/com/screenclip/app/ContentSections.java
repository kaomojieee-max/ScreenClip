package com.screenclip.app;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

/** 選択の前に、今の画面の内容を範囲として読む。スクロールはしない。 */
final class ContentSections {
    static final class Map {
        final int blocks;
        final int scrollPages;
        final int[] tops;
        final int[] bottoms;

        Map(int blocks, int scrollPages, int[] tops, int[] bottoms) {
            this.blocks = blocks;
            this.scrollPages = scrollPages;
            this.tops = tops;
            this.bottoms = bottoms;
        }
    }

    private ContentSections() {
    }

    static Map read(AccessibilityNodeInfo root, int screenW, int screenH) {
        if (root == null || screenH <= 0) return new Map(0, 0, new int[0], new int[0]);
        int[] budget = new int[]{120};
        AccessibilityNodeInfo scroll = findScroll(root, 0, budget);
        int pages = 0;
        int[] tops = new int[0];
        int[] bottoms = new int[0];
        if (scroll != null) {
            pages = pagesOf(scroll, screenH);
            int[][] blocks = collectBlocks(scroll, screenW, screenH);
            tops = blocks[0];
            bottoms = blocks[1];
            if (scroll != root) scroll.recycle();
        }
        root.recycle();
        return new Map(tops.length, pages, tops, bottoms);
    }

    static final class Mark {
        final int kind;
        final int current;
        final int min;
        final int max;

        Mark(int kind, int current, int min, int max) {
            this.kind = kind;
            this.current = current;
            this.min = min;
            this.max = max;
        }
    }

    /** ページ番号か、画素のスクロール位置。どちらでもなければ NONE。 */
    static Mark mark(AccessibilityNodeInfo root, int screenH) {
        if (root == null || screenH <= 0) return new Mark(SectionGrid.NONE, -1, 0, 0);
        int[] budget = new int[]{80};
        AccessibilityNodeInfo scroll = findScroll(root, 0, budget);
        Mark mark = new Mark(SectionGrid.NONE, -1, 0, 0);
        if (scroll != null) {
            scroll.refresh();
            AccessibilityNodeInfo.RangeInfo info = scroll.getRangeInfo();
            if (info != null) {
                float span = info.getMax() - info.getMin();
                int current = Math.round(info.getCurrent());
                int min = Math.round(info.getMin());
                int max = Math.round(info.getMax());
                boolean collection = scroll.getCollectionInfo() != null;
                int kind = SectionGrid.kindFor(info.getType(), span, screenH, collection);
                if (kind != SectionGrid.NONE) mark = new Mark(kind, current, min, max);
            }
            if (mark.kind == SectionGrid.NONE) {
                int[] extent = layoutExtent(scroll, screenH);
                if (extent != null) mark = new Mark(SectionGrid.PIXEL, extent[2], extent[0], extent[1]);
            }
            if (scroll != root) scroll.recycle();
        }
        root.recycle();
        return mark;
    }

    /** RangeInfo の現在値。無ければ NaN。ページ番号でなくても読む。 */
    static float rawCurrent(AccessibilityNodeInfo root) {
        if (root == null) return Float.NaN;
        int[] budget = new int[]{80};
        AccessibilityNodeInfo scroll = findScroll(root, 0, budget);
        float current = Float.NaN;
        if (scroll != null) {
            scroll.refresh();
            AccessibilityNodeInfo.RangeInfo info = scroll.getRangeInfo();
            if (info != null) current = info.getCurrent();
            if (scroll != root) scroll.recycle();
        }
        root.recycle();
        return current;
    }

    /** スクロール容器を1区間動かす。ページ番号がある文書では1ページ進む。 */
    static boolean scrollOne(AccessibilityNodeInfo root, boolean forward) {
        if (root == null) return false;
        int[] budget = new int[]{80};
        AccessibilityNodeInfo scroll = findScroll(root, 0, budget);
        boolean moved = false;
        if (scroll != null) {
            int action = forward
                    ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
            moved = scroll.performAction(action);
            if (scroll != root) scroll.recycle();
        }
        root.recycle();
        return moved;
    }

    private static AccessibilityNodeInfo findScroll(AccessibilityNodeInfo node, int depth, int[] budget) {
        if (node == null || depth > 8 || budget[0] <= 0) return null;
        budget[0]--;
        if (node.isScrollable()) return AccessibilityNodeInfo.obtain(node);
        int count = Math.min(node.getChildCount(), 12);
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findScroll(child, depth + 1, budget);
            child.recycle();
            if (found != null) return found;
        }
        return null;
    }

    /**
     * 範囲の数値が無いとき、子の配置から文書の高さだけを読む。スクロールはしない。
     * 画面の中に並んでいる子だけなら、文書全体とはみなさない。
     * @return {min, max, current}。取れなければ null。
     */
    private static int[] layoutExtent(AccessibilityNodeInfo scroll, int screenH) {
        int count = scroll.getChildCount();
        if (count <= 0 || screenH <= 0) return null;
        Rect host = new Rect();
        scroll.getBoundsInScreen(host);
        if (host.height() < 1) return null;
        int minTop = Integer.MAX_VALUE;
        int maxBot = Integer.MIN_VALUE;
        int current = Integer.MIN_VALUE;
        int[] indexes = new int[]{0, count - 1};
        for (int index : indexes) {
            AccessibilityNodeInfo child = scroll.getChild(index);
            if (child == null) continue;
            Rect parent = new Rect();
            Rect screen = new Rect();
            child.getBoundsInParent(parent);
            child.getBoundsInScreen(screen);
            child.recycle();
            if (parent.height() < 32) continue;
            if (parent.top < minTop) minTop = parent.top;
            if (parent.bottom > maxBot) maxBot = parent.bottom;
            if (screen.height() > 0 && screen.bottom > host.top && screen.top < host.bottom) {
                current = parent.top - (screen.top - host.top);
            }
        }
        if (minTop == Integer.MAX_VALUE || maxBot - minTop <= screenH) return null;
        if (current == Integer.MIN_VALUE) current = minTop;
        if (current < minTop) current = minTop;
        if (current > maxBot) current = maxBot;
        return new int[]{minTop, maxBot, current};
    }

    private static int pagesOf(AccessibilityNodeInfo node, int screenH) {
        AccessibilityNodeInfo.RangeInfo info = node.getRangeInfo();
        if (info == null) return 0;
        float span = info.getMax() - info.getMin();
        boolean collection = node.getCollectionInfo() != null;
        int kind = SectionGrid.kindFor(info.getType(), span, screenH, collection);
        return SectionGrid.sectionCount(kind, Math.round(info.getMin()), Math.round(info.getMax()), screenH);
    }

    private static int[][] collectBlocks(AccessibilityNodeInfo scroll, int screenW, int screenH) {
        int count = Math.min(scroll.getChildCount(), 48);
        int[] tops = new int[count];
        int[] bottoms = new int[count];
        int n = 0;
        int lastBottom = -100000;
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = scroll.getChild(i);
            if (child == null) continue;
            Rect rect = new Rect();
            child.getBoundsInScreen(rect);
            child.recycle();
            if (rect.height() < 32 || rect.width() < Math.max(1, screenW) / 5) continue;
            if (rect.bottom < -screenH * 20 || rect.top > screenH * 20) continue;
            int top = rect.top;
            int bottom = rect.bottom;
            if (top <= lastBottom + 8) {
                if (n > 0) bottoms[n - 1] = Math.max(bottoms[n - 1], bottom);
                lastBottom = Math.max(lastBottom, bottom);
                continue;
            }
            tops[n] = top;
            bottoms[n] = bottom;
            n++;
            lastBottom = bottom;
        }
        int[] outTop = new int[n];
        int[] outBot = new int[n];
        System.arraycopy(tops, 0, outTop, 0, n);
        System.arraycopy(bottoms, 0, outBot, 0, n);
        return new int[][]{outTop, outBot};
    }
}
