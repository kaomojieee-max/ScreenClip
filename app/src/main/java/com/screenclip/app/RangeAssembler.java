package com.screenclip.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;

import java.io.File;
import java.util.List;

/** 保存したフレームを順に読み、StitchMath で 1 枚の縦長画像にする。 */
final class RangeAssembler {
    static final class Shot {
        final File file;
        final boolean clean;

        Shot(File file, boolean clean) {
            this.file = file;
            this.clean = clean;
        }
    }

    private RangeAssembler() {
    }

    static Bitmap assemble(List<Shot> shots, Rect button) {
        StitchMath.Session session = new StitchMath.Session();
        int w = 0;
        int h = 0;
        int btnTop = 0;
        int btnBot = 0;
        for (Shot shot : shots) {
            if (shot.file == null || !shot.file.isFile()) continue;
            Bitmap bmp = BitmapFactory.decodeFile(shot.file.getAbsolutePath());
            if (bmp == null) continue;
            if (w == 0) {
                w = bmp.getWidth();
                h = bmp.getHeight();
                if (button != null) {
                    btnTop = Math.max(0, button.top);
                    btnBot = Math.min(h, button.bottom);
                }
            } else if (bmp.getWidth() != w || bmp.getHeight() != h) {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, w, h, true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            int[] px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            bmp.recycle();
            session.add(px, w, h, shot.clean, btnTop, btnBot);
        }
        StitchMath.Panorama panorama = session.finish();
        if (panorama.height <= 0 || panorama.pixels.length == 0) return null;
        try {
            Bitmap out = Bitmap.createBitmap(panorama.width, panorama.height, Bitmap.Config.ARGB_8888);
            out.setPixels(panorama.pixels, 0, panorama.width, 0, 0, panorama.width, panorama.height);
            return out;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }
}
