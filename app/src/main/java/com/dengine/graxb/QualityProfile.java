package com.dengine.graxb;

import android.app.ActivityManager;
import android.content.Context;

/** Elige automáticamente resolución / FPS / bitrate según el hardware. */
class QualityProfile {
    final String tier;
    final int shortSide;     // lado corto de la grabación en px
    final int fps;
    final int videoBitrate;  // bps
    final int audioBitrate = 128_000;

    private QualityProfile(String tier, int shortSide, int fps, int videoBitrate) {
        this.tier = tier;
        this.shortSide = shortSide;
        this.fps = fps;
        this.videoBitrate = videoBitrate;
    }

    static QualityProfile auto(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        long ramMb = mi.totalMem / (1024 * 1024);
        int cores = Runtime.getRuntime().availableProcessors();

        boolean low = am.isLowRamDevice() || ramMb <= 3600 || cores <= 4;
        boolean high = ramMb >= 7000 && cores >= 8;

        if (low)  return new QualityProfile("Gama baja", 540, 30, 2_500_000);
        if (high) return new QualityProfile("Gama alta", 1080, 60, 12_000_000);
        return new QualityProfile("Gama media", 720, 30, 5_000_000);
    }

    /** Tamaño de salida (múltiplos de 16) manteniendo la proporción de la pantalla. */
    int[] outputSize(int realW, int realH) {
        int shortReal = Math.min(realW, realH);
        float s = Math.min(1f, (float) shortSide / shortReal);
        int w = Math.max(16, Math.round(realW * s / 16f) * 16);
        int h = Math.max(16, Math.round(realH * s / 16f) * 16);
        return new int[]{w, h};
    }

    String describe() {
        return tier + " · " + shortSide + "p · " + fps + " FPS · "
                + String.format(java.util.Locale.US, "%.1f", videoBitrate / 1_000_000f) + " Mbps";
    }
}
