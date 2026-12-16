package com.screenclip.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;

/** フローティングボタンとプレビューで共通の見た目。 */
final class ButtonAppearance {
    static final int SHAPE_CIRCLE = 0;
    static final int SHAPE_ROUNDED = 1;
    static final int SHAPE_PILL = 2;
    static final int SHAPE_OUTLINE = 3;
    static final int SHAPE_MINIMAL = 4;
    static final int SHAPE_COUNT = 5;

    static final int ICON_FRAME = 0;
    static final int ICON_DOT = 1;
    static final int ICON_CAMERA = 2;
    static final int ICON_NONE = 3;
    static final int ICON_COUNT = 4;

    static final int SIZE_MIN_DP = 40;
    static final int SIZE_MAX_DP = 84;
    static final int ALPHA_MIN = 40;
    static final int ALPHA_MAX = 100;

    static final int STATUS_IDLE = 0;
    static final int STATUS_RECORDING = 1;
    static final int STATUS_WORKING = 2;
    static final int STATUS_SENDING = 3;
    static final int STATUS_OK = 4;
    static final int STATUS_BAD = 5;

    /** 不透明色と、後半 2 つは半透明。透明度スライダーはビュー全体にさらにかかる。 */
    static final int[] COLORS = {
            0xFF1E2A38,
            0xFF1565C0,
            0xFF00897B,
            0xFFEF6C00,
            0xFFC62828,
            0xFF6A1B9A,
            0xFFFFFFFF,
            0xFF212121,
            0x80232F3E,
            0x80FFFFFF,
    };

    private static final int[] ICONS = {
            R.drawable.ic_shot,
            R.drawable.ic_dot,
            R.drawable.ic_camera,
            0,
    };

    static final int[] SHAPE_LABELS = {
            R.string.shape_circle,
            R.string.shape_rounded,
            R.string.shape_pill,
            R.string.shape_outline,
            R.string.shape_minimal,
    };

    static final int[] ICON_LABELS = {
            R.string.icon_frame,
            R.string.icon_dot,
            R.string.icon_camera,
            R.string.icon_none,
    };

    private ButtonAppearance() {
    }

    static int colorIndex(SharedPreferences p) {
        return clamp(p.getInt(Prefs.KEY_BTN_COLOR, 0), 0, COLORS.length - 1);
    }

    static int sizeDp(SharedPreferences p) {
        return clamp(p.getInt(Prefs.KEY_BTN_SIZE, 56), SIZE_MIN_DP, SIZE_MAX_DP);
    }

    static int alphaPercent(SharedPreferences p) {
        return clamp(p.getInt(Prefs.KEY_BTN_ALPHA, 85), ALPHA_MIN, ALPHA_MAX);
    }

    static int shape(SharedPreferences p) {
        return clamp(p.getInt(Prefs.KEY_BTN_SHAPE, SHAPE_CIRCLE), 0, SHAPE_COUNT - 1);
    }

    static int icon(SharedPreferences p) {
        return clamp(p.getInt(Prefs.KEY_BTN_ICON, ICON_FRAME), 0, ICON_COUNT - 1);
    }

    static int heightPx(Context c, SharedPreferences p) {
        return Math.round(sizeDp(p) * c.getResources().getDisplayMetrics().density);
    }

    static int widthPx(Context c, SharedPreferences p) {
        int h = heightPx(c, p);
        return shape(p) == SHAPE_PILL ? Math.round(h * 1.65f) : h;
    }

    /** 状態表示がボタンの形の外にはみ出さないように切り抜く。 */
    static void clipToShape(View v, SharedPreferences p) {
        int shape = shape(p);
        v.setClipToOutline(true);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int w = view.getWidth();
                int h = view.getHeight();
                if (w <= 0 || h <= 0) {
                    outline.setEmpty();
                    return;
                }
                if (shape == SHAPE_ROUNDED) {
                    outline.setRoundRect(0, 0, w, h, h * 0.28f);
                } else if (shape == SHAPE_PILL) {
                    outline.setRoundRect(0, 0, w, h, h / 2f);
                } else {
                    outline.setOval(0, 0, w, h);
                }
            }
        });
    }

    static void apply(ImageView v, Context c, SharedPreferences p, boolean recording) {
        apply(v, c, p, recording ? STATUS_RECORDING : STATUS_IDLE);
    }

    static void apply(ImageView v, Context c, SharedPreferences p, int status) {
        boolean recording = status == STATUS_RECORDING;
        int shape = shape(p);
        int icon = icon(p);
        int h = heightPx(c, p);
        int color = recording ? 0xFFE53935 : COLORS[colorIndex(p)];
        int solid = (color & 0x00FFFFFF) | 0xFF000000;
        boolean light = isLight(solid);
        int iconColor = light ? 0xFF1A1A1A : 0xFFFFFFFF;
        int strokeColor = light ? 0xCC1A1A1A : 0xE6FFFFFF;
        if (recording) {
            iconColor = 0xFFFFFFFF;
            strokeColor = 0xFFFFFFFF;
            solid = 0xFFE53935;
        }

        GradientDrawable d = new GradientDrawable();
        float density = c.getResources().getDisplayMetrics().density;
        int hairline = Math.max(1, Math.round(density));
        int stroke = Math.max(hairline * 2, Math.round(2f * density));
        switch (shape) {
            case SHAPE_ROUNDED:
                d.setShape(GradientDrawable.RECTANGLE);
                d.setCornerRadius(h * 0.28f);
                d.setColor(color);
                d.setStroke(stroke, strokeColor);
                break;
            case SHAPE_PILL:
                d.setShape(GradientDrawable.RECTANGLE);
                d.setCornerRadius(h / 2f);
                d.setColor(color);
                d.setStroke(stroke, strokeColor);
                break;
            case SHAPE_OUTLINE:
                d.setShape(GradientDrawable.OVAL);
                d.setColor((solid & 0x00FFFFFF) | 0x33000000);
                d.setStroke(Math.max(stroke, Math.round(3f * density)), recording ? 0xFFFFFFFF : solid);
                iconColor = recording ? 0xFFFFFFFF : (light ? 0xFF1A1A1A : solid);
                break;
            case SHAPE_MINIMAL:
                d.setShape(GradientDrawable.OVAL);
                d.setColor(Color.TRANSPARENT);
                if (icon == ICON_NONE) {
                    d.setStroke(stroke, recording ? 0xFFFFFFFF : (light ? 0xFF1A1A1A : solid));
                } else {
                    d.setStroke(0, Color.TRANSPARENT);
                }
                iconColor = recording ? 0xFFFFFFFF : (light ? 0xFF1A1A1A : solid);
                break;
            case SHAPE_CIRCLE:
            default:
                d.setShape(GradientDrawable.OVAL);
                d.setColor(color);
                d.setStroke(stroke, strokeColor);
                break;
        }
        int edge = Math.max(1, Math.round(density));
        v.setBackground(new InsetDrawable(d, edge));

        int pad = Math.round(h * (shape == SHAPE_PILL ? 0.18f : 0.22f));
        v.setPadding(pad, pad, pad, pad);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconRes = ICONS[icon];
        if (status == STATUS_SENDING) iconRes = R.drawable.ic_status_up;
        else if (status == STATUS_OK) {
            iconRes = R.drawable.ic_status_check;
            iconColor = 0xFF2E7D32;
        } else if (status == STATUS_BAD) {
            iconRes = R.drawable.ic_status_fail;
            iconColor = 0xFFE53935;
        }
        if (iconRes == 0) {
            v.setImageDrawable(null);
            v.clearColorFilter();
        } else {
            v.setImageResource(iconRes);
            v.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN);
        }
        if (status != STATUS_RECORDING && status != STATUS_WORKING) {
            v.setAlpha(alphaPercent(p) / 100f);
        }
        int desc = R.string.btn_desc;
        if (status == STATUS_RECORDING) desc = R.string.btn_desc_range;
        else if (status == STATUS_WORKING) desc = R.string.btn_desc_work;
        else if (status == STATUS_SENDING) desc = R.string.btn_desc_send;
        v.setContentDescription(c.getString(desc));
    }

    private static boolean isLight(int color) {
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        return (r * 299 + g * 587 + b * 114) / 1000 > 180;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
