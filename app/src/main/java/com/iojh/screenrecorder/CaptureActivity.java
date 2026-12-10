package com.iojh.screenrecorder;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * Transparent activity. Asks for screen-capture consent when needed; it also keeps the app
 * in the foreground while a recording (which may use the microphone) is being started.
 */
public class CaptureActivity extends Activity {
    static final String EXTRA_ACTION = "what", EXTRA_NEED_CONSENT = "consent";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) return; // recreated while the system dialog is open
        if (!getIntent().getBooleanExtra(EXTRA_NEED_CONSENT, true)) {
            send(new Intent(this, RecorderService.class));
            new Handler(Looper.getMainLooper()).postDelayed(this::finish, 300);
            return;
        }
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        Intent ask = Build.VERSION.SDK_INT >= 34
                ? m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : m.createScreenCaptureIntent();
        startActivityForResult(ask, 100);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res == RESULT_OK && data != null) {
            send(new Intent(this, RecorderService.class).putExtra("code", res).putExtra("data", data));
        } else {
            Toast.makeText(this, "اجازه ضبط صفحه داده نشد", Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    private void send(Intent i) {
        startForegroundService(i.setAction(getIntent().getStringExtra(EXTRA_ACTION)));
    }
}
