package com.screenclip.app;

/**
 * スクショを保存したあと、URLを開いて貼るまでの判断。Android に依存しない。
 * 撮影中の画面が閲覧専用でも、開き先に着く前は移動を止めない。
 */
final class SendFlow {
    enum Decision {
        WAIT,
        FAIL_OPEN,
        PASTE,
        STOP_VIEW_ONLY,
        FAIL_NO_INPUT
    }

    private SendFlow() {
    }

    /** ファイルが書けて、URLを開く設定で、URLが空でないときだけ遷移する。 */
    static boolean mayOpen(boolean fileSaved, boolean copyOnly, boolean urlEmpty) {
        return fileSaved && !copyOnly && !urlEmpty;
    }

    /**
     * @param destinationViewOnly 開き先に着いたあとのページが閲覧専用か。着く前の値は無視する。
     */
    static Decision afterOpen(boolean arrived, boolean openFailed, boolean hasComposer,
                              boolean destinationViewOnly, boolean timedOut) {
        if (!arrived) {
            if (openFailed || timedOut) return Decision.FAIL_OPEN;
            return Decision.WAIT;
        }
        if (hasComposer) return Decision.PASTE;
        if (destinationViewOnly) return Decision.STOP_VIEW_ONLY;
        if (timedOut) return Decision.FAIL_NO_INPUT;
        return Decision.WAIT;
    }
}
