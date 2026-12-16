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
        // 円の内側に収まる半径。ボタンの大きさ（ユーザー設定）に比例させる。
        float safe = Math.min(w, h) * 0.30f;
        float cx0 = w / 2f;
        float cy0 = h / 2f;
        float diameter = safe * 0.46f;
        float step = diameter * 1.55f;
        float bounce = diameter * 0.42f;
        for (int i = 0; i < 3; i++) {
            float wave = wave(phase - i * 0.18f);
            paint.setAlpha(70 + Math.round(185f * wave));
            float r = diameter * (0.32f + 0.10f * wave);
            float x = cx0 + (i - 1) * step;
            float y = cy0 - wave * bounce;
            float dx = x - cx0;
            float dy = y - cy0;
            float dist = (float) Math.hypot(dx, dy);
            float limit = safe - r;
            if (limit < 1f) limit = 1f;
            if (dist > limit && dist > 0f) {
                float scale = limit / dist;
                x = cx0 + dx * scale;
                y = cy0 + dy * scale;
                r = Math.min(r, limit);
            }
            canvas.drawCircle(x, y, r, paint);
        }
    }

    /** 0..1 の位相を、点が一度だけ持ち上がる波にする。 */
    private static float wave(float phase) {
        float p = phase - (float) Math.floor(phase);
        if (p > 0.55f) return 0f;
        return (float) Math.sin(p / 0.55f * Math.PI);
    }
}
