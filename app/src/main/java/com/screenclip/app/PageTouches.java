package com.screenclip.app;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.TouchInteractionController;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;

/**
 * 指が動いているあいだは、そのジェスチャーをページへ渡す。
 * ほとんど動かずに離したときだけ、終了位置のタップにする。
 * 指を離したあとに軌跡を再生しない。API 33 未満では読み込まない。
 */
final class PageTouches implements TouchInteractionController.Callback {
    private static final String TAG = "ScreenClip";

    private final ClipService host;
    private final TouchInteractionController controller;
    private boolean moved;
    private float downX;
    private float downY;

    private PageTouches(ClipService host, TouchInteractionController controller) {
        this.host = host;
        this.controller = controller;
    }

    static PageTouches attach(ClipService host) {
        AccessibilityServiceInfo info = host.getServiceInfo();
        if (info == null) return null;
        info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
        host.setServiceInfo(info);
        try {
            TouchInteractionController controller =
                    host.getTouchInteractionController(Display.DEFAULT_DISPLAY);
            PageTouches taps = new PageTouches(host, controller);
            controller.registerCallback(host.getMainExecutor(), taps);
            return taps;
        } catch (RuntimeException ex) {
            clearExploration(host);
            throw ex;
        }
    }

    void detach() {
        clearExploration(host);
    }

    /** 2回目以降は、登録済みのコールバックを残したまま監視だけ戻す。 */
    void resume() {
        AccessibilityServiceInfo info = host.getServiceInfo();
        if (info == null) return;
        info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
        host.setServiceInfo(info);
    }

    private static void clearExploration(ClipService host) {
        AccessibilityServiceInfo info = host.getServiceInfo();
        if (info == null) return;
        if ((info.flags & AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) == 0) return;
        info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
        host.setServiceInfo(info);
    }

    private void delegate() {
        try {
            if (controller.getState() == TouchInteractionController.STATE_TOUCH_INTERACTING) {
                controller.requestDelegating();
            }
        } catch (RuntimeException ex) {
            Log.w(TAG, "delegate", ex);
        }
    }

    @Override
    public void onMotionEvent(MotionEvent event) {
        if (!host.watchingPageTouches()) {
            delegate();
            return;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = event.getRawX();
            downY = event.getRawY();
            moved = host.buttonContains(downX, downY);
            return;
        }
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_POINTER_DOWN) {
            float slop = host.touchSlopPx();
            float dx = event.getRawX() - downX;
            float dy = event.getRawY() - downY;
            if (!RangeSpan.isTap(dx, dy, slop)) {
                moved = true;
                delegate();
            }
            return;
        }
        if (action == MotionEvent.ACTION_UP && !moved) {
            host.notePageEnd(event.getRawY());
        }
    }

    @Override
    public void onStateChanged(int state) {
        if (state == TouchInteractionController.STATE_TOUCH_INTERACTING && moved) {
            delegate();
        }
    }
}
