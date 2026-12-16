package com.screenclip.app;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

/** 画面収録の同意ダイアログだけを出す。許可すると収録サービスが動き続ける。 */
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
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("asked", asked);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ && resultCode == RESULT_OK && data != null) {
            Intent svc = new Intent(this, ProjectionService.class);
            svc.putExtra(ProjectionService.EXTRA_CODE, resultCode);
            svc.putExtra(ProjectionService.EXTRA_DATA, data);
            startForegroundService(svc);
        } else {
            ProjectionService.notifyDenied();
        }
        finish();
    }
}
