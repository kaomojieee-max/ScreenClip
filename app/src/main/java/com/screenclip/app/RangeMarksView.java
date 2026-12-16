package com.screenclip.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** 開始と終了の位置を画面上に線で示す。撮影の直前は描画だけ消し、窓は残す。 */
final class RangeMarksView extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int startY = -1;
    private int endY = -1;
    private boolean startAbove;

    RangeMarksView(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        line.setStrokeWidth(dp(3));
        label.setColor(0xFFFFFFFF);
        label.setTextSize(dp(14));
        label.setFakeBoldText(true);
        labelBg.setColor(0xF21C1C1E);
    }

    void setStart(int screenY) {
        startY = screenY;
        invalidate();
    }

    void setEnd(int screenY) {
        endY = screenY;
        invalidate();
    }

    void clearEnd() {
        endY = -1;
        invalidate();
    }

    void clearAll() {
        startY = -1;
        endY = -1;
        startAbove = false;
        invalidate();
    }

    void setStartAbove(boolean above) {
        if (startAbove == above) return;
        startAbove = above;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        int origin = loc[1];
        int start = startY < 0 ? -1 : startY - origin;
        int end = endY < 0 ? -1 : endY - origin;
        if (startAbove && startY >= 0) start = 0;
        if (start >= 0 && end >= 0) {
            int top = Math.max(0, Math.min(start, end));
            int bot = Math.min(h, Math.max(start, end));
            if (bot > top) {
                fill.setColor(0x553A7BD5);
                canvas.drawRect(0, top, w, bot, fill);
            }
        }
        if (startAbove && startY >= 0) {
            drawLabel(canvas, dp(12), dp(96), "開始は上");
        } else if (start >= 0) {
            drawRule(canvas, w, start, 0xFF2E7D32, "開始");
        }
        if (end >= 0) drawRule(canvas, w, end, 0xFFEF6C00, "終了");
    }

    private void drawRule(Canvas canvas, int w, int y, int color, String text) {
        if (y < 0 || y > getHeight()) return;
        line.setColor(color);
        canvas.drawLine(0, y, w, y, line);
        drawLabel(canvas, dp(12), y - dp(28), text);
    }

    private void drawLabel(Canvas canvas, float x, float y, String text) {
        float pad = dp(6);
        float tw = label.measureText(text);
        float th = label.getTextSize();
        float top = Math.max(0, y);
        canvas.drawRoundRect(x, top, x + tw + pad * 2, top + th + pad * 2, dp(8), dp(8), labelBg);
        canvas.drawText(text, x + pad, top + th + pad * 0.2f, label);
    }

    private float dp(int v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
