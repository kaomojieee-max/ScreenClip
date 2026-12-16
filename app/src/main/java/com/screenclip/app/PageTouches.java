package com.screenclip.app;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.TouchInteractionController;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;

/**
 * 指のジェスチャーをサービスが受け取るので、座標は画面上の本物の位置。
 * 指が動いたら、その進行中のジェスチャーをページへ渡す。離したタップだけ終了位置にする。
 * API 33 未満では読み込まない。
 */
final class PageTouches implements TouchInteractionController.Callback {
    private static final String TAG = "ScreenClip";

    private final ClipService host;
    private final TouchInteractionController controller;
    private float downX;
    private float downY;
    private boolean moved;
    private boolean active;

    private PageTouches(ClipService host, TouchInteractionController controller) {
        this.host = host;
        this.controller = controller;
    }

    static PageTouches attach(ClipService host) {
        host.clearTouchFlags();
        setExploration(host, true);
        TouchInteractionController controller =
                host.getTouchInteractionController(Display.DEFAULT_DISPLAY);
        PageTouches taps = new PageTouches(host, controller);
        controller.registerCallback(host.getMainExecutor(), taps);
        taps.active = true;
        return taps;
    }

    void resume() {
        setExploration(host, true);
        active = true;
    }

    void pause() {
        active = false;
        moved = false;
        setExploration(host, false);
    }

    private static void setExploration(ClipService host, boolean on) {
        AccessibilityServiceInfo info = host.getServiceInfo();
        if (info == null) return;
        if (on) info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
        else info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE;
        if (info.getMotionEventSources() != 0) info.setMotionEventSources(0);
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
        int action = event.getActionMasked();
        float x = event.getRawX();
        float y = event.getRawY();
        if (!active || !host.endTapOpen()) {
            delegate();
            return;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            downX = x;
            downY = y;
            moved = host.fingerDownOnButton(x, y);
            if (moved) delegate();
            return;
        }
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (!RangeSpan.isTap(x - downX, y - downY, host.touchSlopPx())) {
                moved = true;
                delegate();
            }
            return;
        }
        if (action == MotionEvent.ACTION_UP && !moved) {
            host.deliverEndTap(y);
        }
    }

    @Override
    public void onStateChanged(int state) {
        if (active && moved && state == TouchInteractionController.STATE_TOUCH_INTERACTING) {
            delegate();
        }
    }
}
