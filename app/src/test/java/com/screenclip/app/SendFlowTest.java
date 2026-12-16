package com.screenclip.app;

/** 保存前には開かない。撮影元の閲覧専用では移動を止めない。 */
public class SendFlowTest {
    public static void main(String[] args) {
        expect(!SendFlow.mayOpen(false, false, false), "unsaved");
        expect(!SendFlow.mayOpen(true, true, false), "copy only");
        expect(!SendFlow.mayOpen(true, false, true), "empty url");
        expect(SendFlow.mayOpen(true, false, false), "open");

        expect(SendFlow.afterOpen(false, false, false, true, false) == SendFlow.Decision.WAIT,
                "source view-only must not block");
        expect(SendFlow.afterOpen(false, true, false, true, false) == SendFlow.Decision.FAIL_OPEN,
                "open failed");
        expect(SendFlow.afterOpen(false, false, false, false, true) == SendFlow.Decision.FAIL_OPEN,
                "never arrived");
        expect(SendFlow.afterOpen(true, false, true, true, false) == SendFlow.Decision.PASTE,
                "composer wins over view-only text");
        expect(SendFlow.afterOpen(true, false, false, true, false) == SendFlow.Decision.STOP_VIEW_ONLY,
                "destination view-only");
        expect(SendFlow.afterOpen(true, false, false, false, true) == SendFlow.Decision.FAIL_NO_INPUT,
                "no composer");
        expect(SendFlow.afterOpen(true, false, false, false, false) == SendFlow.Decision.WAIT,
                "still loading");
        System.out.println("SendFlowTest ok");
    }

    private static void expect(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
