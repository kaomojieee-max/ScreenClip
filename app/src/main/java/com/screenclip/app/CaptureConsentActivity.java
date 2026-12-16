package com.screenclip.app;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;

/**
 * 画面収録の同意ダイアログだけを出す。許可すると収録サービスが動き続ける。
 * Android 14 以降は画面全体だけを提示する。「アプリ1つ」だと、そのアプリを離れた瞬間に
 * 収録が止まり、切り替えた先の画面は真っ黒になる。
 * Android 11〜13 のダイアログに単一アプリの選択肢はなく、画面全体を事前選択する API もない。
 */
public class CaptureConsentActivity extends Activity {
    private static final int REQ = 1;
    private boolean asked;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            asked = savedInstanceState.getBoolean("asked");
        }
        if (!asked) {
            asked = true;
            MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
            Intent intent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                MediaProjectionConfig config = MediaProjectionConfig.createConfigForDefaultDisplay();
                intent = mpm.createScreenCaptureIntent(config);
            } else {
                intent = mpm.createScreenCaptureIntent();
            }
            startActivityForResult(intent, REQ);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("asked", asked);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        boolean granted = requestCode == REQ && resultCode == RESULT_OK && data != null;
        // この画面はアプリ本体とは別タスク。後ろへ下げてから閉じると、許可前のページに戻る。
        moveTaskToBack(true);
        if (granted) {
            Intent svc = new Intent(this, ProjectionService.class);
            svc.putExtra(ProjectionService.EXTRA_CODE, resultCode);
            svc.putExtra(ProjectionService.EXTRA_DATA, data);
            startForegroundService(svc);
        } else if (requestCode == REQ) {
            ProjectionService.notifyDenied();
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
