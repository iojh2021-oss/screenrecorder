package com.iojh.screenrecorder;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(48, 48, 48, 48);
        TextView t = new TextView(this);
        t.setText("ضبط صفحه\nبا زدن «شروع»، دکمه شناور نمایش داده می‌شود.");
        t.setTextSize(18);
        t.setGravity(Gravity.CENTER);
        Button start = new Button(this);
        start.setText("شروع");
        start.setOnClickListener(v -> begin());
        root.addView(t);
        root.addView(start);
        setContentView(root);
    }

    private void begin() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "اجازه نمایش روی سایر برنامه‌ها را فعال کنید", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                || (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED)) {
            String[] p = Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO};
            requestPermissions(p, REQ_PERMS);
            return;
        }
        launch();
    }

    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        super.onRequestPermissionsResult(rc, p, r);
        launch(); // audio is optional: without the mic permission it records video only
    }

    private void launch() {
        if (!Settings.canDrawOverlays(this)) return;
        Intent i = new Intent(this, RecorderService.class).setAction(RecorderService.ACTION_SHOW);
        startForegroundService(i);
        moveTaskToBack(true);
    }
}
