package com.screenclip.app;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

/** 選択の前に、今の画面の内容を範囲として読む。スクロールはしない。 */
final class ContentSections {
    static final class Map {
        final int blocks;
        final int scrollPages;

        Map(int blocks, int scrollPages) {
            this.blocks = blocks;
            this.scrollPages = scrollPages;
        }
    }

    private ContentSections() {
    }

    static Map read(AccessibilityNodeInfo root, int screenW, int screenH) {
        if (root == null || screenH <= 0) return new Map(0, 0);
        int[] budget = new int[]{120};
        AccessibilityNodeInfo scroll = findScroll(root, 0, budget);
        int pages = 0;
        int blocks = 0;
        if (scroll != null) {
            pages = pagesOf(scroll, screenH);
            blocks = countBlocks(scroll, screenW, screenH);
            if (scroll != root) scroll.recycle();
        }
        root.recycle();
        return new Map(Math.max(blocks, scroll == null ? 0 : 1), pages);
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

    private static int pagesOf(AccessibilityNodeInfo node, int screenH) {
        AccessibilityNodeInfo.RangeInfo info = node.getRangeInfo();
        if (info == null) return 0;
        float span = info.getMax() - info.getMin();
        if (span <= 1.5f) return 0;
        if (info.getType() == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT && span > 1f && span <= 500f) {
            return Math.round(span);
        }
        if (span > screenH * 0.5f) {
            int cell = Math.max(1, screenH * 7 / 10);
            return (int) Math.ceil(span / cell);
        }
        return 0;
    }

    private static int countBlocks(AccessibilityNodeInfo scroll, int screenW, int screenH) {
        int count = Math.min(scroll.getChildCount(), 24);
        int blocks = 0;
        int lastBottom = -10000;
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = scroll.getChild(i);
            if (child == null) continue;
            Rect rect = new Rect();
            child.getBoundsInScreen(rect);
            child.recycle();
            if (rect.height() < 32 || rect.bottom <= 0 || rect.top >= screenH) continue;
            if (rect.width() < screenW / 5) continue;
            if (rect.top <= lastBottom + 8) {
                lastBottom = Math.max(lastBottom, rect.bottom);
                continue;
            }
            blocks++;
            lastBottom = rect.bottom;
        }
        return blocks;
    }
}
