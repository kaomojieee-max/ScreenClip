package com.screenclip.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** 処理中に出す、三つの点が順番に浮かぶ表示。 */
public class TypingDotsView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float phase;

    public TypingDotsView(Context context) {
        this(context, null);
    }

    public TypingDotsView(Context context, AttributeSet attrs) {
        super(context, attrs);
        paint.setColor(0xFFFFFFFF);
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setDotColor(int color) {
        paint.setColor(color);
        invalidate();
    }

    void setPhase(float phase) {
        this.phase = phase;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float diameter = Math.min(w, h) * 0.22f;
        float gap = diameter * 0.42f;
        float total = diameter * 3f + gap * 2f;
        float left = (w - total) / 2f;
        float baseY = h / 2f;
        for (int i = 0; i < 3; i++) {
            float wave = wave(phase - i * 0.18f);
            paint.setAlpha(70 + Math.round(185f * wave));
            float r = diameter * (0.38f + 0.14f * wave);
            float cx = left + diameter / 2f + i * (diameter + gap);
            float cy = baseY - wave * diameter * 0.55f;
            canvas.drawCircle(cx, cy, r, paint);
        }
    }

    /** 0..1 の位相を、点が一度だけ持ち上がる波にする。 */
    private static float wave(float phase) {
        float p = phase - (float) Math.floor(phase);
        if (p > 0.55f) return 0f;
        return (float) Math.sin(p / 0.55f * Math.PI);
    }
}
