package com.dengine.graxb;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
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
    private static final int REQ_PERMS = 1, REQ_OVERLAY = 2, REQ_PROJECTION = 3;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setBackgroundColor(0xFF120A2A);
        l.setPadding(48, 48, 48, 48);

        TextView title = new TextView(this);
        title.setText("Graxb");
        title.setTextColor(Color.WHITE);
        title.setTextSize(36);
        title.setGravity(Gravity.CENTER);

        QualityProfile q = QualityProfile.auto(this);
        TextView info = new TextView(this);
        info.setText("Grabador ligero para FNF V-Slice\n\nCalidad automática:\n" + q.describe()
                + "\n\nVideo en Movies/Graxb\nCapturas en Pictures/Graxb");
        info.setTextColor(0xFFC4B5FD);
        info.setTextSize(16);
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, 32, 0, 48);

        Button go = new Button(this);
        go.setText("Activar Graxb");
        go.setOnClickListener(v -> step1());

        l.addView(title);
        l.addView(info);
        l.addView(go);
        setContentView(l);
    }

    private void step1() {
        String[] perms = Build.VERSION.SDK_INT >= 33
                ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                : new String[]{Manifest.permission.RECORD_AUDIO};
        requestPermissions(perms, REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        super.onRequestPermissionsResult(code, p, r);
        step2();
    }

    private void step2() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Permite 'Mostrar sobre otras apps' para Graxb", Toast.LENGTH_LONG).show();
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())), REQ_OVERLAY);
        } else step3();
    }

    private void step3() {
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(m.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_OVERLAY) {
            if (Settings.canDrawOverlays(this)) step3();
            else Toast.makeText(this, "Sin ese permiso no puede mostrarse la bolita", Toast.LENGTH_LONG).show();
        } else if (req == REQ_PROJECTION) {
            if (res == RESULT_OK && data != null) {
                Intent i = new Intent(this, GraxbService.class).setAction(GraxbService.ACTION_START)
                        .putExtra(GraxbService.EXTRA_CODE, res)
                        .putExtra(GraxbService.EXTRA_DATA, data);
                startForegroundService(i);
                finish();
            }
        }
    }
}
