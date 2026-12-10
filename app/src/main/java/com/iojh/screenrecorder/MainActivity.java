package com.iojh.screenrecorder;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1, REQ_DIR_SHOT = 2, REQ_DIR_VIDEO = 3;

    private TextView shotPath, videoPath;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setPadding(dp(16), dp(24), dp(16), dp(24));

        root.addView(text("اسکرین‌شات و ضبط صفحه", 22, Color.WHITE));
        root.addView(text("کاملاً آفلاین. این برنامه مجوز اینترنت ندارد.", 14, Color.parseColor("#9E9E9E")));

        root.addView(button("▶  روشن کردن دکمه شناور", "#E53935", v -> begin()));
        root.addView(button("■  خاموش کردن دکمه شناور", "#424242",
                v -> stopService(new Intent(this, RecorderService.class))));

        root.addView(button("🔋  جلوگیری از بسته شدن (باتری ← بدون محدودیت)", "#424242",
                v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())))));

        LinearLayout shot = card("📷  محل ذخیره اسکرین‌شات");
        shotPath = folderRows(shot, Storage.DIR_SHOT, REQ_DIR_SHOT);
        root.addView(shot);

        LinearLayout video = card("🎬  محل ذخیره ویدیو");
        videoPath = folderRows(video, Storage.DIR_VIDEO, REQ_DIR_VIDEO);
        Switch audio = new Switch(this);
        audio.setText("ضبط صدا با میکروفون");
        audio.setChecked(Storage.prefs(this).getBoolean(Storage.AUDIO, true));
        audio.setOnCheckedChangeListener((v, on) ->
                Storage.prefs(this).edit().putBoolean(Storage.AUDIO, on).apply());
        video.addView(audio);
        root.addView(video);

        root.addView(button("🖼  باز کردن آخرین فایل", "#424242", v -> openLast()));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#121212"));
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        shotPath.setText(Storage.label(this, Storage.DIR_SHOT));
        videoPath.setText(Storage.label(this, Storage.DIR_VIDEO));
    }

    // ---------- UI helpers ----------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private GradientDrawable rounded(String color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(color));
        g.setCornerRadius(dp(14));
        return g;
    }

    private Button button(String label, String color, View.OnClickListener l) {
        Button x = new Button(this);
        x.setText(label);
        x.setAllCaps(false);
        x.setTextColor(Color.WHITE);
        x.setBackground(rounded(color));
        x.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(52));
        p.topMargin = dp(10);
        x.setLayoutParams(p);
        return x;
    }

    private LinearLayout card(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        c.setBackground(rounded("#1E1E1E"));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(16);
        c.setLayoutParams(p);
        c.addView(text(title, 16, Color.WHITE));
        return c;
    }

    private TextView folderRows(LinearLayout card, String key, int req) {
        TextView path = text("", 14, Color.parseColor("#80CBC4"));
        path.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        card.addView(path);
        card.addView(button("📁  انتخاب پوشه", "#00695C", v -> pickFolder(req)));
        card.addView(button("بازگشت به پوشه پیش‌فرض", "#333333", v -> {
            release(key);
            Storage.prefs(this).edit().remove(key).apply();
            refresh();
        }));
        return path;
    }

    // ---------- folder picker ----------
    private void pickFolder(int req) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            toast("انتخابگر پوشه در این گوشی پیدا نشد");
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req != REQ_DIR_SHOT && req != REQ_DIR_VIDEO) return;
        String key = req == REQ_DIR_SHOT ? Storage.DIR_SHOT : Storage.DIR_VIDEO;
        Uri tree = data.getData();
        release(key);
        getContentResolver().takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        Storage.prefs(this).edit().putString(key, tree.toString()).apply();
        refresh();
    }

    /** Gives back access to the previous folder, unless the other setting still uses it. */
    private void release(String key) {
        String old = Storage.prefs(this).getString(key, null);
        String other = Storage.prefs(this).getString(
                Storage.DIR_SHOT.equals(key) ? Storage.DIR_VIDEO : Storage.DIR_SHOT, null);
        if (old == null || old.equals(other)) return;
        try {
            getContentResolver().releasePersistableUriPermission(Uri.parse(old),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {
        }
    }

    private void openLast() {
        Uri u = Storage.last(this);
        if (u == null) {
            toast("هنوز فایلی ذخیره نشده");
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(u, Storage.lastMime(this))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (Exception e) {
            toast("فایل باز نشد");
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------- start ----------
    private void begin() {
        if (!Settings.canDrawOverlays(this)) {
            toast("اجازه «نمایش روی سایر برنامه‌ها» را فعال کنید و دوباره دکمه را بزنید");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        boolean needMic = Storage.prefs(this).getBoolean(Storage.AUDIO, true)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED;
        boolean needNotify = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
        if (needMic && needNotify) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS);
        } else if (needMic) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
        } else if (needNotify) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS);
        } else {
            launch();
        }
    }

    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        super.onRequestPermissionsResult(rc, p, r);
        launch(); // both are optional: without the mic the video has no sound
    }

    private void launch() {
        if (!Settings.canDrawOverlays(this)) return;
        startForegroundService(new Intent(this, RecorderService.class).setAction(RecorderService.ACTION_SHOW));
        moveTaskToBack(true);
    }
}
