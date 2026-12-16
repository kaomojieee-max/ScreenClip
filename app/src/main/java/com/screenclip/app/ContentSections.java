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
        /** スクロールしても同じ塊だと分かる文言。空なら追えない。 */
        final String[] keys;
        /** 一覧が教える行番号。無ければ -1。見える順の番号ではない。 */
        final int[] rows;
        /** 一覧全体の行数。未知なら -1。 */
        final int rowCount;
        /** 親の中での子の番号。画面に並んだ順ではない。 */
        final int[] index;
        /** 画面の外にある塊。文書の続きが木に入っている。 */
        final int offscreen;

        Map(int blocks, int scrollPages, int[] tops, int[] bottoms, String[] keys, int[] rows, int rowCount,
            int[] index, int offscreen) {
            this.blocks = blocks;
            this.scrollPages = scrollPages;
            this.tops = tops;
            this.bottoms = bottoms;
            this.keys = keys == null ? new String[0] : keys;
            this.rows = rows == null ? new int[0] : rows;
            this.rowCount = rowCount;
            this.index = index == null ? new int[0] : index;
            this.offscreen = offscreen;
        }
    }

    private ContentSections() {
    }

    static Map read(AccessibilityNodeInfo root, int screenW, int screenH) {
        if (root == null || screenH <= 0) {
            return new Map(0, 0, new int[0], new int[0], new String[0], new int[0], -1, new int[0], 0);
        }
        int[] budget = new int[]{120};
        AccessibilityNodeInfo scroll = findScroll(root, 0, budget);
        int pages = 0;
        int[] tops = new int[0];
        int[] bottoms = new int[0];
        String[] keys = new String[0];
        int[] rows = new int[0];
        int[] index = new int[0];
        int rowCount = -1;
        int offscreen = 0;
        if (scroll != null) {
            pages = pagesOf(scroll, screenH);
            AccessibilityNodeInfo.CollectionInfo columns = scroll.getCollectionInfo();
            if (columns != null && columns.getRowCount() > 1 && columns.getRowCount() <= 500) {
                rowCount = columns.getRowCount();
            }
            Blocks blocks = collectBlocks(scroll, screenW, screenH);
            if (scroll != root) {
                Blocks wider = collectBlocks(root, screenW, screenH);
                if (wider.offscreen > blocks.offscreen) {
                    blocks = wider;
                }
                scroll.recycle();
            }
            tops = blocks.tops;
            bottoms = blocks.bottoms;
            keys = blocks.keys;
            rows = blocks.rows;
            index = blocks.index;
            offscreen = blocks.offscreen;
        }
        root.recycle();
        return new Map(tops.length, pages, tops, bottoms, keys, rows, rowCount, index, offscreen);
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
                else {
                    int[] items = itemSpan(info);
                    if (items != null) mark = new Mark(SectionGrid.LIST, items[2], items[0], items[1]);
                }
            }
            if (scroll != root) scroll.recycle();
        }
        if (mark.kind == SectionGrid.NONE) {
            int[] label = new int[]{0, 0};
            int[] labelBudget = new int[]{160};
            findPageLabel(root, label, labelBudget, 0);
            if (label[1] >= 2 && label[0] >= 1 && label[0] <= label[1]) {
                mark = new Mark(SectionGrid.PAGE, label[0], 1, label[1]);
            }
        }
        root.recycle();
        return mark;
    }

    /**
     * 画面に出ている「3 / 50」や「page 3 of 50」を、文書のページ数として読む。
     * 日付のような 12/16 は、区切りの前後に空白が無いのでページにしない。
     */
    private static void findPageLabel(AccessibilityNodeInfo node, int[] best, int[] budget, int depth) {
        if (node == null || depth > 8 || budget[0] <= 0 || best[1] >= 500) return;
        budget[0]--;
        considerPageLabel(node.getText(), best);
        considerPageLabel(node.getContentDescription(), best);
        int count = Math.min(node.getChildCount(), 12);
        for (int i = 0; i < count && budget[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            findPageLabel(child, best, budget, depth + 1);
            child.recycle();
        }
    }

    private static void considerPageLabel(CharSequence raw, int[] best) {
        if (raw == null) return;
        String text = raw.toString().trim();
        if (text.length() < 3 || text.length() > 48) return;
        int current = -1;
        int total = -1;
        int of = indexOfIgnoreCase(text, " of ");
        if (of > 0) {
            current = trailingInt(text, of);
            total = leadingInt(text, of + 4);
        } else {
            int sep = text.indexOf(" / ");
            if (sep < 0) sep = text.indexOf(" ／ ");
            if (sep > 0) {
                current = trailingInt(text, sep);
                total = leadingInt(text, sep + 3);
            } else if (containsPageWord(text)) {
                sep = text.indexOf('/');
                if (sep < 0) sep = text.indexOf('／');
                if (sep > 0) {
                    current = trailingInt(text, sep);
                    total = leadingInt(text, sep + 1);
                }
            }
        }
        if (current < 1 || total < 2 || current > total || total > 500) return;
        if (total > best[1]) {
            best[0] = current;
            best[1] = total;
        }
    }

    private static boolean containsPageWord(String text) {
        String lower = text.toLowerCase();
        return lower.contains("page") || text.contains("ページ");
    }

    private static int indexOfIgnoreCase(String text, String part) {
        return text.toLowerCase().indexOf(part);
    }

    private static int trailingInt(String text, int end) {
        int i = end - 1;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) i--;
        int start = i;
        while (start >= 0 && Character.isDigit(text.charAt(start))) start--;
        if (start == i) return -1;
        try {
            return Integer.parseInt(text.substring(start + 1, i + 1));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static int leadingInt(String text, int start) {
        int i = start;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
        int end = i;
        while (end < text.length() && Character.isDigit(text.charAt(end))) end++;
        if (end == i) return -1;
        try {
            return Integer.parseInt(text.substring(i, end));
        } catch (NumberFormatException ex) {
            return -1;
        }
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
     * 項目番号が読める一覧は、1項目を1区間にする。ページ番号にはしない。
     * 今の項目が読めないときは、0番に決めない。
     * @return {min, max, current}。取れなければ null。
     */
    private static int[] itemSpan(AccessibilityNodeInfo.RangeInfo info) {
        if (info == null || info.getType() != SectionGrid.RANGE_INT) return null;
        int min = Math.round(info.getMin());
        int max = Math.round(info.getMax());
        int current = Math.round(info.getCurrent());
        int span = max - min;
        if (span < 1 || span > 500) return null;
        if (current < min || current > max) return null;
        return new int[]{min, max, current};
    }

    private static int pagesOf(AccessibilityNodeInfo node, int screenH) {
        AccessibilityNodeInfo.RangeInfo info = node.getRangeInfo();
        if (info == null) return 0;
        float span = info.getMax() - info.getMin();
        boolean collection = node.getCollectionInfo() != null;
        int kind = SectionGrid.kindFor(info.getType(), span, screenH, collection);
        return SectionGrid.sectionCount(kind, Math.round(info.getMin()), Math.round(info.getMax()), screenH);
    }

    private static final class Blocks {
        final int[] tops;
        final int[] bottoms;
        final String[] keys;
        final int[] rows;
        final int[] index;
        final int offscreen;

        Blocks(int[] tops, int[] bottoms, String[] keys, int[] rows, int[] index, int offscreen) {
            this.tops = tops;
            this.bottoms = bottoms;
            this.keys = keys;
            this.rows = rows == null ? new int[0] : rows;
            this.index = index == null ? new int[0] : index;
            this.offscreen = offscreen;
        }
    }

    private static Blocks collectBlocks(AccessibilityNodeInfo scroll, int screenW, int screenH) {
        int count = Math.min(scroll.getChildCount(), 80);
        int[] tops = new int[count * 4];
        int[] bottoms = new int[count * 4];
        String[] keys = new String[count * 4];
        int[] rows = new int[count * 4];
        int[] index = new int[count * 4];
        int n = 0;
        int offscreen = 0;
        int[] box = new int[]{n, offscreen};
        for (int i = 0; i < count && box[0] < tops.length; i++) {
            AccessibilityNodeInfo child = scroll.getChild(i);
            if (child == null) continue;
            harvest(child, i, screenW, screenH, 0, tops, bottoms, keys, rows, index, box);
            child.recycle();
        }
        n = box[0];
        offscreen = box[1];
        n = sortByTop(tops, bottoms, keys, rows, index, n);
        int[] outTop = new int[n];
        int[] outBot = new int[n];
        String[] outKey = new String[n];
        int[] outRow = new int[n];
        int[] outIndex = new int[n];
        System.arraycopy(tops, 0, outTop, 0, n);
        System.arraycopy(bottoms, 0, outBot, 0, n);
        System.arraycopy(keys, 0, outKey, 0, n);
        System.arraycopy(rows, 0, outRow, 0, n);
        System.arraycopy(index, 0, outIndex, 0, n);
        return new Blocks(outTop, outBot, outKey, outRow, outIndex, offscreen);
    }

    /**
     * 画面の外にすでに置かれている範囲も区間にする。
     * 大きな子が複数ある入れ物は、入れ物ではなくその子を範囲にする。
     * スクロールはしない。
     */
    private static void harvest(AccessibilityNodeInfo node, int parentIndex, int screenW, int screenH,
            int depth, int[] tops, int[] bottoms, String[] keys, int[] rows, int[] index, int[] box) {
        if (node == null || depth > 5 || box[0] >= tops.length) return;
        Rect rect = new Rect();
        node.getBoundsInScreen(rect);
        int kids = node.getChildCount();
        int bigKids = 0;
        int look = Math.min(kids, 40);
        if (depth < 5 && look > 1) {
            for (int i = 0; i < look; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                Rect childRect = new Rect();
                child.getBoundsInScreen(childRect);
                child.recycle();
                if (largeBlock(childRect, screenW, screenH)) bigKids++;
            }
        }
        if (bigKids >= 2) {
            for (int i = 0; i < look && box[0] < tops.length; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                harvest(child, parentIndex, screenW, screenH, depth + 1, tops, bottoms, keys, rows, index, box);
                child.recycle();
            }
            return;
        }
        if (largeBlock(rect, screenW, screenH)) {
            int n = box[0];
            tops[n] = rect.top;
            bottoms[n] = rect.bottom;
            keys[n] = blockKey(node);
            rows[n] = rowIndex(node);
            index[n] = parentIndex;
            if (rect.bottom <= 0 || rect.top >= screenH) box[1]++;
            box[0] = n + 1;
            return;
        }
        for (int i = 0; i < look && box[0] < tops.length; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            harvest(child, parentIndex, screenW, screenH, depth + 1, tops, bottoms, keys, rows, index, box);
            child.recycle();
        }
    }

    private static boolean largeBlock(Rect rect, int screenW, int screenH) {
        if (rect.height() < 32 || rect.width() < Math.max(1, screenW) / 5) return false;
        return rect.bottom >= -screenH * 60 && rect.top <= screenH * 60;
    }

    private static int sortByTop(int[] tops, int[] bottoms, String[] keys, int[] rows, int[] index, int n) {
        for (int i = 1; i < n; i++) {
            int top = tops[i];
            int bottom = bottoms[i];
            String key = keys[i];
            int row = rows[i];
            int at = index[i];
            int j = i;
            while (j > 0 && tops[j - 1] > top) {
                tops[j] = tops[j - 1];
                bottoms[j] = bottoms[j - 1];
                keys[j] = keys[j - 1];
                rows[j] = rows[j - 1];
                index[j] = index[j - 1];
                j--;
            }
            tops[j] = top;
            bottoms[j] = bottom;
            keys[j] = key;
            rows[j] = row;
            index[j] = at;
        }
        int w = 0;
        for (int i = 0; i < n; i++) {
            if (w > 0 && tops[i] <= bottoms[w - 1] + 8) {
                bottoms[w - 1] = Math.max(bottoms[w - 1], bottoms[i]);
                continue;
            }
            tops[w] = tops[i];
            bottoms[w] = bottoms[i];
            keys[w] = keys[i];
            rows[w] = rows[i];
            index[w] = index[i];
            w++;
        }
        return w;
    }

    /** 文書の行番号。見える順の 0 始まりにはしない。無ければ -1。 */
    private static int rowIndex(AccessibilityNodeInfo node) {
        if (node == null) return -1;
        AccessibilityNodeInfo.CollectionItemInfo info = node.getCollectionItemInfo();
        if (info == null) return -1;
        int row = info.getRowIndex();
        return row >= 0 ? row : -1;
    }

    /** 子の並びが変わっても、同じ文言なら同じ区間。 */
    private static String blockKey(AccessibilityNodeInfo node) {
        CharSequence text = node.getText();
        if (text == null || text.length() == 0) text = node.getContentDescription();
        if (text == null || text.length() == 0) {
            StringBuilder joined = new StringBuilder();
            int n = Math.min(node.getChildCount(), 6);
            for (int i = 0; i < n; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                CharSequence part = child.getText();
                if (part == null || part.length() == 0) part = child.getContentDescription();
                child.recycle();
                if (part == null || part.length() == 0) continue;
                if (joined.length() > 0) joined.append('\n');
                joined.append(part);
                if (joined.length() > 80) break;
            }
            text = joined;
        }
        if (text == null) return null;
        String key = text.toString().trim();
        if (key.length() == 0) return null;
        if (key.length() > 120) key = key.substring(0, 120);
        return key;
    }
}
