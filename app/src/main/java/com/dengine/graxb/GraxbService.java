package com.dengine.graxb;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class GraxbService extends Service {
    static final String ACTION_START = "graxb.START";
    static final String ACTION_TOGGLE = "graxb.TOGGLE";
    static final String ACTION_SHOT = "graxb.SHOT";
    static final String ACTION_QUIT = "graxb.QUIT";
    static final String EXTRA_CODE = "code";
    static final String EXTRA_DATA = "data";
    private static final String CHANNEL = "graxb";

    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaProjection projection;
    private VirtualDisplay vd;
    private int vdW, vdH;
    private Recorder recorder;
    private Surface recSurface;
    private boolean shotBusy;

    // UI
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private LinearLayout root, menu;
    private TextView bubble, btnRec;
    private boolean menuOpen;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACTION_START.equals(a)) {
            startForeground(1, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            if (projection == null) setupProjection(intent.getIntExtra(EXTRA_CODE, 0),
                    (Intent) intent.getParcelableExtra(EXTRA_DATA));
        } else if (ACTION_TOGGLE.equals(a)) toggleRecording();
        else if (ACTION_SHOT.equals(a)) takeScreenshot();
        else if (ACTION_QUIT.equals(a)) stopSelf();
        return START_NOT_STICKY;
    }

    private void setupProjection(int code, Intent data) {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(code, data);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(GraxbService.this::stopSelf); }
        }, main);
        int[] real = realSize();
        vdW = real[0];
        vdH = real[1];
        vd = projection.createVirtualDisplay("Graxb", vdW, vdH, real[2],
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, null);
        buildBubble();
    }

    private int[] realSize() {
        DisplayMetrics dm = new DisplayMetrics();
        ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
        return new int[]{dm.widthPixels, dm.heightPixels, dm.densityDpi};
    }

    // ---------------- grabación ----------------
    private void toggleRecording() {
        if (recorder == null) startRecording(); else stopRecording();
    }

    private void startRecording() {
        if (vd == null || recorder != null) return;
        int[] real = realSize();
        QualityProfile q = QualityProfile.auto(this);
        int[] sz = q.outputSize(real[0], real[1]);
        Recorder r = new Recorder(this, projection, q, sz[0], sz[1]);
        try {
            vd.resize(sz[0], sz[1], Math.max(120, real[2] * sz[0] / real[0]));
            vdW = sz[0];
            vdH = sz[1];
            recSurface = r.prepare();
            vd.setSurface(recSurface);
            r.start();
            recorder = r;
            toast(r.hasAudio() ? "Grabando con audio del dispositivo" : "Grabando (sin audio interno)");
        } catch (Exception e) {
            r.abort();
            vd.setSurface(null);
            toast("No se pudo iniciar: " + e.getMessage());
        }
        updateUi();
    }

    private void stopRecording() {
        final Recorder r = recorder;
        if (r == null) return;
        recorder = null;
        if (vd != null) vd.setSurface(null);
        recSurface = null;
        updateUi();
        new Thread(() -> {
            Uri u = r.stop();
            toast(u != null ? "Video guardado en Movies/Graxb" : "No se guardó el video");
        }, "graxb-stop").start();
    }

    // ---------------- captura ----------------
    private void takeScreenshot() {
        if (vd == null || shotBusy) return;
        shotBusy = true;
        if (recorder == null) {
            int[] real = realSize();
            vdW = real[0];
            vdH = real[1];
            vd.resize(vdW, vdH, real[2]);
        }
        final int w = vdW, h = vdH;
        final ImageReader ir = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        final boolean[] done = {false};
        final Runnable finish = () -> {
            if (vd != null) vd.setSurface(recorder != null ? recSurface : null);
            ir.close();
            shotBusy = false;
        };
        ir.setOnImageAvailableListener(r -> {
            if (done[0]) return;
            Image img = r.acquireLatestImage();
            if (img == null) return;
            done[0] = true;
            Bitmap bmp;
            try {
                Image.Plane p = img.getPlanes()[0];
                ByteBuffer b = p.getBuffer();
                int ps = p.getPixelStride(), rs = p.getRowStride();
                Bitmap full = Bitmap.createBitmap(rs / ps, h, Bitmap.Config.ARGB_8888);
                full.copyPixelsFromBuffer(b);
                bmp = Bitmap.createBitmap(full, 0, 0, w, h);
            } finally {
                img.close();
            }
            finish.run();
            final Bitmap out = bmp;
            new Thread(() -> saveBitmap(out), "graxb-shot").start();
        }, main);
        vd.setSurface(ir.getSurface());
        main.postDelayed(() -> {
            if (!done[0]) {
                done[0] = true;
                finish.run();
                toast("No se pudo tomar la captura");
            }
        }, 1500);
    }

    private void saveBitmap(Bitmap bmp) {
        try {
            String name = "Graxb_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".png";
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Graxb");
            cv.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            try (OutputStream os = getContentResolver().openOutputStream(u)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
            }
            cv.clear();
            cv.put(MediaStore.Images.Media.IS_PENDING, 0);
            getContentResolver().update(u, cv, null, null);
            toast("Captura guardada en Pictures/Graxb");
        } catch (Exception e) {
            toast("Error al guardar captura");
        } finally {
            bmp.recycle();
        }
    }

    // ---------------- bolita ----------------
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView circle(String text, int color, int sizeDp, int textSp) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(textSp);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setStroke(dp(2), Color.WHITE);
        t.setBackground(g);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        p.topMargin = dp(6);
        t.setLayoutParams(p);
        return t;
    }

    private void buildBubble() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        bubble = circle("G", 0xFF7C3AED, 50, 20);
        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setGravity(Gravity.CENTER_HORIZONTAL);
        menu.setVisibility(View.GONE);

        btnRec = circle("●", 0xFFDC2626, 44, 18);
        TextView btnShot = circle("📷", 0xFF2563EB, 44, 16);
        TextView btnQuit = circle("✕", 0xFF52525B, 44, 16);
        btnRec.setOnClickListener(v -> { toggleRecording(); setMenu(false); });
        btnShot.setOnClickListener(v -> { setMenu(false); main.postDelayed(this::takeScreenshot, 250); });
        btnQuit.setOnClickListener(v -> stopSelf());
        menu.addView(btnRec);
        menu.addView(btnShot);
        menu.addView(btnQuit);
        root.addView(bubble);
        root.addView(menu);

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(12);
        lp.y = dp(120);

        bubble.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy;
            int sx, sy;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        dx = e.getRawX(); dy = e.getRawY(); sx = lp.x; sy = lp.y; moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getRawX() - dx) > dp(6) || Math.abs(e.getRawY() - dy) > dp(6)) moved = true;
                        if (moved) {
                            lp.x = sx + (int) (e.getRawX() - dx);
                            lp.y = sy + (int) (e.getRawY() - dy);
                            wm.updateViewLayout(root, lp);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) setMenu(!menuOpen);
                        return true;
                }
                return false;
            }
        });
        wm.addView(root, lp);
        updateUi();
    }

    private void setMenu(boolean open) {
        menuOpen = open;
        menu.setVisibility(open ? View.VISIBLE : View.GONE);
        int maxY = realSize()[1] - dp(220);
        if (open && lp.y > maxY) lp.y = Math.max(0, maxY);
        wm.updateViewLayout(root, lp);
        updateUi();
    }

    private void updateUi() {
        main.post(() -> {
            if (bubble == null) return;
            boolean rec = recorder != null;
            ((GradientDrawable) bubble.getBackground()).setColor(rec ? 0xFFDC2626 : 0xFF7C3AED);
            bubble.setText(rec ? "REC" : "G");
            bubble.setTextSize(rec ? 11 : 20);
            // Durante la grabación la bolita se vuelve casi transparente para estorbar menos
            root.setAlpha(rec && !menuOpen ? 0.35f : 1f);
            btnRec.setText(rec ? "■" : "●");
        });
    }

    // ---------------- notificación ----------------
    private Notification buildNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Graxb", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Graxb activo")
                .setContentText("Usa la bolita o estos botones")
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Grabar / Parar", pi(ACTION_TOGGLE, 1)).build())
                .addAction(new Notification.Action.Builder(null, "Captura", pi(ACTION_SHOT, 2)).build())
                .addAction(new Notification.Action.Builder(null, "Cerrar", pi(ACTION_QUIT, 3)).build());
        return b.build();
    }

    private PendingIntent pi(String action, int code) {
        Intent i = new Intent(this, GraxbService.class).setAction(action);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(getApplicationContext(), s, Toast.LENGTH_SHORT).show());
    }

    @Override
    public void onDestroy() {
        final Recorder r = recorder;
        recorder = null;
        if (vd != null) { vd.setSurface(null); }
        if (r != null) new Thread(r::stop).start();
        if (wm != null && root != null) try { wm.removeView(root); } catch (Exception ignored) { }
        if (vd != null) { vd.release(); vd = null; }
        if (projection != null) { try { projection.stop(); } catch (Exception ignored) { } projection = null; }
        super.onDestroy();
    }
}
