package com.iojh.screenrecorder;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.ByteBuffer;

/**
 * Owns the floating button and one screen-capture session. Android 14+ allows a single
 * VirtualDisplay per consent, so screenshots and video share it by swapping its surface.
 */
public class RecorderService extends Service {
    static final String ACTION_SHOW = "show", ACTION_SHOT = "shot", ACTION_RECORD = "record",
            ACTION_EXIT = "exit";
    private static final String CHANNEL = "rec";

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread io;
    private Handler ioHandler;

    private WindowManager wm;
    private LinearLayout root, menu;
    private TextView bubble, btnRec;
    private WindowManager.LayoutParams lp;

    private MediaProjection projection;
    private VirtualDisplay display;

    private MediaRecorder recorder;
    private ParcelFileDescriptor pfd;
    private Storage.Target video;
    private boolean recording, shooting;
    private ImageReader reader;
    private Runnable shotTimeout, shotNudge;
    private View nudge;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        io = new HandlerThread("shot-io");
        io.start();
        ioHandler = new Handler(io.getLooper());
    }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        // A null intent means Android restarted the service: just bring the button back.
        String a = in == null || in.getAction() == null ? ACTION_SHOW : in.getAction();
        if (ACTION_EXIT.equals(a)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Intent data = in == null ? null : in.<Intent>getParcelableExtra("data");
        boolean newConsent = data != null;
        // Android 14+: the mediaProjection foreground type must be active before getMediaProjection().
        startFg(newConsent || projection != null, ACTION_RECORD.equals(a) || recording);
        if (!android.provider.Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (root == null) showOverlay();
        if (newConsent) openSession(in.getIntExtra("code", 0), data);
        if (projection != null) {
            if (ACTION_RECORD.equals(a)) startRecording();
            // after the consent dialog, give it time to disappear before capturing
            else if (ACTION_SHOT.equals(a)) takeShot(newConsent ? 800 : 350);
        }
        return START_STICKY;
    }


    // ---------- foreground notification ----------
    private void startFg(boolean projecting, boolean forRecording) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Screen recorder",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent exit = PendingIntent.getService(this, 1,
                new Intent(this, RecorderService.class).setAction(ACTION_EXIT), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(forRecording && projecting ? "در حال ضبط صفحه" : "دکمه شناور فعال است")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "خاموش کردن", exit).build())
                .setOngoing(true).build();

        if (!projecting) {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(1, n);
            }
            return;
        }
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        if (forRecording && useMic() && Build.VERSION.SDK_INT >= 30) {
            try {
                startForeground(1, n, type | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
                return;
            } catch (SecurityException ignored) {
                // microphone not allowed right now: continue without that type
            }
        }
        startForeground(1, n, type);
    }

    private boolean useMic() {
        return Storage.prefs(this).getBoolean(Storage.AUDIO, true)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    // ---------- capture session ----------
    private DisplayMetrics screen() {
        DisplayMetrics dm = new DisplayMetrics();
        getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(dm);
        return dm;
    }

    private void openSession(int code, Intent data) {
        closeSession();
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(code, data);
            final MediaProjection mine = projection;
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() {
                    // The system ended it (screen lock, status bar chip, ...). The button stays.
                    if (projection != mine) return;
                    closeSession();
                    startFg(false, false);
                }
            }, main);
            DisplayMetrics dm = screen();
            display = projection.createVirtualDisplay("capture", dm.widthPixels & ~1, dm.heightPixels & ~1,
                    dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, main);
        } catch (Exception e) {
            toast("خطا در شروع دسترسی به صفحه: " + e.getMessage());
            closeSession();
            startFg(false, false);
        }
    }

    private void closeSession() {
        stopRecording();
        endShot();
        if (display != null) { display.release(); display = null; }
        MediaProjection p = projection;
        projection = null;
        if (p != null) p.stop();
    }

    // ---------- screenshot ----------
    private void takeShot(int delay) {
        if (shooting || display == null) return;
        shooting = true;
        root.setVisibility(View.INVISIBLE); // the button must not appear in the picture
        main.postDelayed(this::grabFrame, delay);
    }

    private void grabFrame() {
        if (!shooting || display == null) { endShot(); return; }
        try {
            DisplayMetrics dm = screen();
            int w = dm.widthPixels & ~1, h = dm.heightPixels & ~1;
            if (recording) { // keep the video size; only borrow the surface for one frame
                w = recW;
                h = recH;
            } else {
                display.resize(w, h, dm.densityDpi);
            }
            final int fw = w, fh = h;
            final ImageReader r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            reader = r;
            final boolean[] got = {false};
            r.setOnImageAvailableListener(x -> {
                if (got[0]) return;
                try (Image img = x.acquireLatestImage()) {
                    if (img == null) return;
                    got[0] = true;
                    Bitmap bmp = toBitmap(img, fw, fh);
                    main.post(this::endShot);
                    save(bmp);
                } catch (Exception e) {
                    main.post(() -> { endShot(); toast("خطا در گرفتن عکس"); });
                }
            }, ioHandler);
            shotTimeout = () -> { endShot(); toast("عکس گرفته نشد، دوباره امتحان کنید"); };
            main.postDelayed(shotTimeout, 3000);
            display.setSurface(r.getSurface());
            // A completely still screen may produce no frame; redraw something to force one.
            shotNudge = this::addNudge;
            main.postDelayed(shotNudge, 500);
        } catch (Exception e) {
            endShot();
            toast("خطا در گرفتن عکس: " + e.getMessage());
        }
    }

    private void endShot() {
        if (!shooting) return;
        shooting = false;
        if (shotNudge != null) { main.removeCallbacks(shotNudge); shotNudge = null; }
        if (nudge != null) { wm.removeView(nudge); nudge = null; }
        if (shotTimeout != null) { main.removeCallbacks(shotTimeout); shotTimeout = null; }
        if (display != null) display.setSurface(recording ? recorder.getSurface() : null);
        if (reader != null) {
            final ImageReader r = reader;
            reader = null;
            ioHandler.post(r::close); // close on the thread that reads from it
        }
        if (root != null) root.setVisibility(View.VISIBLE);
    }

    /** An all-but-invisible 1px window. */
    private void addNudge() {
        if (!shooting || nudge != null) return;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        View v = new View(this);
        v.setBackgroundColor(Color.argb(1, 0, 0, 0));
        wm.addView(v, p);
        nudge = v;
    }

    private static Bitmap toBitmap(Image img, int w, int h) {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int rowWidth = plane.getRowStride() / plane.getPixelStride(); // rows may be padded
        Bitmap full = Bitmap.createBitmap(rowWidth, h, Bitmap.Config.ARGB_8888);
        full.copyPixelsFromBuffer(buf);
        return rowWidth == w ? full : Bitmap.createBitmap(full, 0, 0, w, h);
    }

    /** Runs on the io thread. */
    private void save(Bitmap bmp) {
        Storage.Target t = null;
        boolean ok = false;
        try {
            t = Storage.create(this, Storage.DIR_SHOT);
            try (OutputStream out = getContentResolver().openOutputStream(t.uri)) {
                ok = bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        } catch (Exception ignored) {
        }
        if (t != null) Storage.finish(this, t, ok);
        final String msg = ok ? "اسکرین‌شات ذخیره شد: " + t.where : "ذخیره عکس ناموفق بود";
        main.post(() -> toast(msg));
    }

    // ---------- recording ----------
    private int recW, recH;
    private Exception lastError;
    private boolean recAudio;

    private void startRecording() {
        if (recording || display == null) return;
        endShot();
        try {
            DisplayMetrics dm = screen();
            int fullW = dm.widthPixels & ~1, fullH = dm.heightPixels & ~1;
            // Fallback size for encoders that cannot handle the full screen: long side <= 1280.
            float scale = Math.min(1f, 1280f / Math.max(fullW, fullH));
            int smallW = ((int) (fullW * scale)) & ~15, smallH = ((int) (fullH * scale)) & ~15;
            boolean mic = useMic();

            video = Storage.create(this, Storage.DIR_VIDEO);
            Exception failure = null;
            if (!tryRecord(fullW, fullH, dm.densityDpi, mic)
                    && !tryRecord(smallW, smallH, dm.densityDpi, mic)
                    && !(mic && tryRecord(smallW, smallH, dm.densityDpi, false))) {
                failure = lastError;
            }
            if (failure != null) throw failure;
            recording = true;
            setBubble(true);
            if (mic && !recAudio) toast("میکروفون در دسترس نبود؛ ضبط بدون صدا است");
        } catch (Exception e) {
            releaseRecorder();
            if (video != null) {
                Storage.finish(this, video, false);
                video = null;
            }
            toast("خطا در شروع ضبط: " + e.getMessage());
            startFg(projection != null, false);
        }
    }

    private boolean tryRecord(int w, int h, int dpi, boolean audio) {
        try {
            pfd = getContentResolver().openFileDescriptor(video.uri, "rwt");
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
            recorder.setVideoEncodingBitRate(
                    (int) Math.max(4_000_000L, Math.min(16_000_000L, (long) w * h * 4)));
            recorder.setOutputFile(pfd.getFileDescriptor());
            recorder.setOnErrorListener((r, what, extra) -> {
                stopRecording();
                startFg(projection != null, false);
            });
            recorder.prepare();
            display.resize(w, h, dpi);
            display.setSurface(recorder.getSurface());
            recorder.start();
            recW = w;
            recH = h;
            recAudio = audio;
            return true;
        } catch (Exception e) {
            lastError = e;
            releaseRecorder();
            return false;
        }
    }

    private void releaseRecorder() {
        if (display != null) display.setSurface(null);
        if (recorder != null) {
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
        }
        if (pfd != null) {
            try { pfd.close(); } catch (Exception ignored) {}
            pfd = null;
        }
    }

    private void stopRecording() {
        if (!recording) return;
        endShot();
        recording = false;
        boolean ok = true;
        try { recorder.stop(); } catch (Exception e) { ok = false; }
        releaseRecorder();
        if (video != null) {
            Storage.finish(this, video, ok);
            toast(ok ? "ویدیو ذخیره شد: " + video.where : "ضبط خیلی کوتاه بود یا خطا رخ داد");
            video = null;
        }
        if (bubble != null) setBubble(false);
    }

    // ---------- floating button ----------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable oval(String color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(Color.parseColor(color));
        g.setStroke(dp(2), Color.WHITE);
        return g;
    }

    private TextView round(String label, int sizeDp) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(20);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        t.setLayoutParams(p);
        return t;
    }

    private TextView item(String label, String desc, Runnable action) {
        TextView t = round(label, 46);
        t.setBackground(oval("#333333"));
        t.setContentDescription(desc);
        t.setOnClickListener(v -> {
            menu.setVisibility(View.GONE);
            action.run();
        });
        menu.addView(t);
        return t;
    }

    private void showOverlay() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);

        bubble = round("●", 52);
        root.addView(bubble);
        setBubble(recording);

        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.HORIZONTAL);
        menu.setPadding(dp(4), dp(2), dp(4), dp(2));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#E6111111"));
        bg.setCornerRadius(dp(28));
        menu.setBackground(bg);
        item("📷", "اسکرین‌شات", () -> request(ACTION_SHOT));
        btnRec = item("🎬", "ضبط ویدیو", () -> {
            if (recording) {
                stopRecording();
                startFg(projection != null, false);
            } else {
                request(ACTION_RECORD);
            }
        });
        item("⚙", "تنظیمات", () -> startActivity(
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        item("✕", "خروج", this::stopSelf);
        menu.setVisibility(View.GONE);
        root.addView(menu);

        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(8);
        lp.y = dp(200);
        wm.addView(root, lp);

        bubble.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy;
            int sx, sy;
            boolean moved;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = lp.x; sy = lp.y; dx = e.getRawX(); dy = e.getRawY(); moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float mx = e.getRawX() - dx, my = e.getRawY() - dy;
                        if (Math.abs(mx) > dp(8) || Math.abs(my) > dp(8)) moved = true;
                        if (moved) {
                            // START gravity is on the right in RTL system languages
                            boolean rtl = getResources().getConfiguration().getLayoutDirection()
                                    == View.LAYOUT_DIRECTION_RTL;
                            lp.x = Math.max(0, sx + (int) (rtl ? -mx : mx));
                            lp.y = Math.max(0, sy + (int) my);
                            wm.updateViewLayout(root, lp);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) toggleMenu();
                        return true;
                }
                return false;
            }
        });
    }

    private void toggleMenu() {
        boolean show = menu.getVisibility() != View.VISIBLE;
        btnRec.setText(recording ? "⏹" : "🎬");
        menu.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void setBubble(boolean rec) {
        bubble.setBackground(oval(rec ? "#43A047" : "#E53935"));
    }

    private void request(String action) {
        // A screenshot with an open session needs no activity at all.
        if (ACTION_SHOT.equals(action) && projection != null) {
            takeShot(350);
            return;
        }
        startActivity(new Intent(this, CaptureActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra(CaptureActivity.EXTRA_ACTION, action)
                .putExtra(CaptureActivity.EXTRA_NEED_CONSENT, projection == null));
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (root == null) return;
        DisplayMetrics dm = screen();
        lp.x = Math.min(lp.x, Math.max(0, dm.widthPixels - dp(60)));
        lp.y = Math.min(lp.y, Math.max(0, dm.heightPixels - dp(110)));
        wm.updateViewLayout(root, lp);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    @Override public void onDestroy() {
        closeSession();
        if (root != null) {
            wm.removeView(root);
            root = null;
        }
        io.quitSafely();
        super.onDestroy();
    }
}
