package com.screenclip.app;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 画面の部品（入力欄・送信ボタン）を探すための補助。 */
final class NodeFinder {
    private static final int MAX_DEPTH = 80;
    private static final int MAX_NODES = 4000;

    /** ブラウザのアドレスバー等、チャット入力欄ではない入力欄のID。 */
    private static final String[] NOT_COMPOSER_IDS = {
            "url_bar", "location_bar", "search_box", "omnibox", "address", "toolbar", "find_in_page"
    };
    private static final String[] SEND_WORDS = {"送信", "send", "submit"};
    private static final String[] NOT_SEND_WORDS = {"feedback", "フィードバック", "送信中", "sending", "sender", "共有", "share"};

    private interface Test {
        boolean ok(AccessibilityNodeInfo n);
    }

    private static void collect(AccessibilityNodeInfo n, Test t, List<AccessibilityNodeInfo> out,
                                int depth, int[] count) {
        if (n == null || depth > MAX_DEPTH || count[0]++ > MAX_NODES) return;
        if (t.ok(n)) out.add(n);
        int c = n.getChildCount();
        for (int i = 0; i < c; i++) {
            collect(n.getChild(i), t, out, depth + 1, count);
        }
    }

    private static List<AccessibilityNodeInfo> all(AccessibilityNodeInfo root, Test t) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        collect(root, t, out, 0, new int[]{0});
        return out;
    }

    private static String lower(CharSequence s) {
        return s == null ? "" : s.toString().toLowerCase(Locale.ROOT);
    }

    private static String idTail(AccessibilityNodeInfo n) {
        String id = n.getViewIdResourceName();
        if (id == null) return "";
        int slash = id.lastIndexOf('/');
        return lower(slash >= 0 ? id.substring(slash + 1) : id);
    }

    /** 画面の一番下にある入力欄（＝チャットの入力欄）を返す。 */
    static AccessibilityNodeInfo findComposer(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> edits = all(root, n -> {
            if (!n.isEditable() || !n.isVisibleToUser()) return false;
            String id = idTail(n);
            for (String bad : NOT_COMPOSER_IDS) if (id.contains(bad)) return false;
            return true;
        });
        AccessibilityNodeInfo best = null;
        Rect r = new Rect();
        int bestBottom = Integer.MIN_VALUE;
        for (AccessibilityNodeInfo n : edits) {
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) continue;
            if (r.bottom > bestBottom) {
                bestBottom = r.bottom;
                best = n;
            }
        }
        return best;
    }

    /** 入力欄のすぐ近くにある、押せる状態の「送信」ボタンを返す。 */
    static AccessibilityNodeInfo findSendButton(AccessibilityNodeInfo root, Rect composer, int margin) {
        List<AccessibilityNodeInfo> cands = all(root, n -> n.isVisibleToUser() && looksLikeSend(n));
        AccessibilityNodeInfo best = null;
        Rect r = new Rect();
        int bestScore = Integer.MIN_VALUE;
        for (AccessibilityNodeInfo n : cands) {
            if (!isPressable(n)) continue;
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) continue;
            boolean near = r.bottom >= composer.top - margin && r.top <= composer.bottom + margin;
            if (!near) continue;
            int score = r.bottom * 4 + r.right; // 下側・右側を優先
            if (score > bestScore) {
                bestScore = score;
                best = n;
            }
        }
        return best;
    }

    private static boolean looksLikeSend(AccessibilityNodeInfo n) {
        String s = lower(n.getContentDescription()) + " " + lower(n.getText()) + " " + idTail(n);
        for (String bad : NOT_SEND_WORDS) if (s.contains(bad)) return false;
        for (String w : SEND_WORDS) if (s.contains(w)) return true;
        return false;
    }

    /** 自分か近い親がクリック可能で、かつ有効（グレーアウトしていない）か。 */
    private static boolean isPressable(AccessibilityNodeInfo n) {
        if (!n.isEnabled()) return false;
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 4 && cur != null; i++) {
            if (cur.isClickable()) return cur.isEnabled();
            cur = cur.getParent();
        }
        return false;
    }

    static boolean click(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 4 && cur != null; i++) {
            if (cur.isClickable()) return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            cur = cur.getParent();
        }
        return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    /**
     * 画像ではなく「content://…」の文字列として貼られていたら、その文字を消して true を返す。
     */
    static boolean removeUriText(AccessibilityNodeInfo edit) {
        CharSequence t = edit.getText();
        if (t == null) return false;
        String s = t.toString();
        // 自分のスクショのURI（content://<パッケージ名>.shots/shot_…）だけを対象にする
        if (!s.contains("content://") || !s.contains(".shots/shot_")) return false;
        String cleaned = s.replaceAll("content://\\S+", "").trim();
        edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, ChatSender.setTextArgs(cleaned));
        return true;
    }

    private NodeFinder() {
    }
}
