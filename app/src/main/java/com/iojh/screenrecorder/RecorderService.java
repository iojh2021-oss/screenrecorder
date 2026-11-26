package com.iojh.screenrecorder;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class RecorderService extends Service {
    public static final String ACTION_SHOW = "show", ACTION_START = "start", ACTION_EXIT = "exit";
    private static final String CHANNEL = "rec";

    private WindowManager wm;
    private LinearLayout root, menu;
    private TextView bubble;
    private Button btnRec;
    private WindowManager.LayoutParams lp;

    private MediaProjection projection;
    private VirtualDisplay display;
    private MediaRecorder recorder;
    private ParcelFileDescriptor pfd;
    private Uri outUri;
    private boolean recording = false;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        String a = in == null ? ACTION_SHOW : in.getAction();
        if (ACTION_EXIT.equals(a)) {
            stopRecording();
            removeOverlay();
            stopSelf();
            return START_NOT_STICKY;
        }
        startFg(recording);
        if (ACTION_START.equals(a) && in != null) {
            startRecording(in.getIntExtra("code", 0), in.<Intent>getParcelableExtra("data"));
        }
        if (root == null) showOverlay();
        return START_NOT_STICKY;
    }

    // ---------- foreground notification ----------
    private void startFg(boolean forRecording) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Screen recorder",
                NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(forRecording ? "در حال ضبط صفحه" : "دکمه ضبط فعال است")
                .setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 34) {
            int type = forRecording
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                      | (hasMic() ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0)
                    : ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            startForeground(1, n, type);
        } else if (forRecording) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    | (Build.VERSION.SDK_INT >= 30 && hasMic() ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0);
            startForeground(1, n, type);
        } else {
            startForeground(1, n);
        }
    }

    private boolean hasMic() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    // ---------- floating overlay ----------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void showOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);

        bubble = new TextView(this);
        bubble.setText("●");
        bubble.setTextColor(Color.WHITE);
        bubble.setTextSize(22);
        bubble.setGravity(Gravity.CENTER);
        setBubbleColor(Color.parseColor("#E53935"));
        root.addView(bubble, new LinearLayout.LayoutParams(dp(52), dp(52)));

        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.HORIZONTAL);
        menu.setPadding(dp(6), 0, dp(6), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#E6222222"));
        bg.setCornerRadius(dp(26));
        menu.setBackground(bg);
        btnRec = new Button(this);
        btnRec.setText("ضبط");
        btnRec.setOnClickListener(v -> { toggleMenu(); if (recording) stopRecording(); else requestCapture(); });
        Button exit = new Button(this);
        exit.setText("خروج");
        exit.setOnClickListener(v -> startService(new Intent(this, RecorderService.class).setAction(ACTION_EXIT)));
        menu.addView(btnRec);
        menu.addView(exit);
        menu.setVisibility(View.GONE);
        root.addView(menu);

        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(8);
        lp.y = dp(200);
        wm.addView(root, lp);

        bubble.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy; int sx, sy; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = lp.x; sy = lp.y; dx = e.getRawX(); dy = e.getRawY(); moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        float mx = e.getRawX() - dx, my = e.getRawY() - dy;
                        if (Math.abs(mx) > dp(6) || Math.abs(my) > dp(6)) moved = true;
                        if (moved) { lp.x = sx + (int) mx; lp.y = sy + (int) my; wm.updateViewLayout(root, lp); }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) toggleMenu();
                        return true;
                }
                return false;
            }
        });
    }

    private void setBubbleColor(int c) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(c);
        g.setStroke(dp(2), Color.WHITE);
        bubble.setBackground(g);
    }

    private void toggleMenu() {
        boolean show = menu.getVisibility() != View.VISIBLE;
        btnRec.setText(recording ? "توقف" : "ضبط");
        menu.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) root.post(() -> {
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            int over = lp.x + root.getWidth() - dm.widthPixels;
            if (over > 0) { lp.x -= over; wm.updateViewLayout(root, lp); }
        });
    }

    private void removeOverlay() {
        if (root != null) { try { wm.removeView(root); } catch (Exception ignored) {} root = null; }
    }

    private void requestCapture() {
        startActivity(new Intent(this, CaptureActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    // ---------- recording ----------
    private void startRecording(int code, Intent data) {
        if (recording || data == null) return;
        try {
            startFg(true);
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(code, data);
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { main.post(RecorderService.this::stopRecording); }
            }, main);

            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            int w = dm.widthPixels & ~1, h = dm.heightPixels & ~1;
            boolean audio = hasMic();

            // Save into the phone's video gallery: Movies/ScreenRecorder (MediaStore)
            String name = "Screen_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
            cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            cv.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ScreenRecorder");
            cv.put(MediaStore.Video.Media.IS_PENDING, 1);
            ContentResolver cr = getContentResolver();
            outUri = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
            pfd = cr.openFileDescriptor(outUri, "w");

            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
            if (audio) recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            if (audio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioEncodingBitRate(128000);
                recorder.setAudioSamplingRate(44100);
            }
            recorder.setVideoSize(w, h);
            recorder.setVideoFrameRate(30);
            recorder.setVideoEncodingBitRate((int) Math.max(4_000_000L, Math.min(16_000_000L, (long) w * h * 4)));
            recorder.setOutputFile(pfd.getFileDescriptor());
            recorder.prepare();

            display = projection.createVirtualDisplay("rec", w, h, dm.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, recorder.getSurface(), null, main);
            recorder.start();
            recording = true;
            setBubbleColor(Color.parseColor("#43A047"));
            Toast.makeText(this, "ضبط شروع شد", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "خطا در شروع ضبط: " + e.getMessage(), Toast.LENGTH_LONG).show();
            recording = true; // force cleanup path
            stopRecording();
        }
    }

    private void stopRecording() {
        if (!recording) return;
        recording = false;
        boolean ok = true;
        try { recorder.stop(); } catch (Exception e) { ok = false; }
        try { recorder.release(); } catch (Exception ignored) {}
        try { if (display != null) display.release(); } catch (Exception ignored) {}
        try { if (projection != null) projection.stop(); } catch (Exception ignored) {}
        try { if (pfd != null) pfd.close(); } catch (Exception ignored) {}
        recorder = null; display = null; projection = null; pfd = null;
        if (outUri != null) {
            if (ok) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Video.Media.IS_PENDING, 0);
                getContentResolver().update(outUri, cv, null, null);
                Toast.makeText(this, "ویدیو در گالری (Movies/ScreenRecorder) ذخیره شد", Toast.LENGTH_LONG).show();
            } else {
                getContentResolver().delete(outUri, null, null);
                Toast.makeText(this, "ضبط خیلی کوتاه بود یا خطا رخ داد", Toast.LENGTH_SHORT).show();
            }
            outUri = null;
        }
        if (bubble != null) setBubbleColor(Color.parseColor("#E53935"));
        if (root != null) startFg(false);
    }

    @Override public void onDestroy() { stopRecording(); removeOverlay(); super.onDestroy(); }
}
