package com.dengine.graxb;

import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.projection.MediaProjection;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** H.264 (hardware, superficie directa) + AAC con audio interno -> MP4 en Movies/Graxb. */
class Recorder {
    private static final String TAG = "Graxb";
    private static final int SR = 44100;

    private final Context ctx;
    private final QualityProfile q;
    private final MediaProjection projection;
    private final int w, h;

    private MediaCodec vEnc, aEnc;
    private Surface inSurface;
    private AudioRecord audioRecord;
    private MediaMuxer muxer;
    private ParcelFileDescriptor pfd;
    private Uri uri;

    private volatile boolean running;
    private boolean audioOn;
    private int vTrack = -1, aTrack = -1;
    private boolean muxStarted;
    private final Object lock = new Object();
    private final List<Object[]> pending = new ArrayList<>();
    private long baseUs;
    private Thread vThread, aThread;

    Recorder(Context ctx, MediaProjection p, QualityProfile q, int w, int h) {
        this.ctx = ctx;
        this.projection = p;
        this.q = q;
        this.w = w;
        this.h = h;
    }

    boolean hasAudio() { return audioOn; }

    Surface prepare() throws Exception {
        vEnc = createVideoEncoder();
        inSurface = vEnc.createInputSurface();
        audioOn = prepareAudio();

        String name = "Graxb_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
        cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        cv.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Graxb");
        cv.put(MediaStore.Video.Media.IS_PENDING, 1);
        uri = ctx.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
        pfd = ctx.getContentResolver().openFileDescriptor(uri, "w");
        muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        baseUs = System.nanoTime() / 1000;
        return inSurface;
    }

    private MediaCodec createVideoEncoder() throws Exception {
        Exception last = null;
        int[] modes = {MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR};
        for (int mode : modes) {
            MediaCodec c = null;
            try {
                MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                f.setInteger(MediaFormat.KEY_BIT_RATE, q.videoBitrate);
                f.setInteger(MediaFormat.KEY_FRAME_RATE, q.fps);
                f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
                f.setInteger(MediaFormat.KEY_BITRATE_MODE, mode);
                f.setInteger(MediaFormat.KEY_PRIORITY, 0);              // tiempo real
                f.setInteger(MediaFormat.KEY_OPERATING_RATE, q.fps);
                f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200_000L);
                try { f.setFloat("max-fps-to-encoder", q.fps); } catch (Throwable ignored) { }
                c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                return c;
            } catch (Exception e) {
                last = e;
                if (c != null) try { c.release(); } catch (Exception ignored) { }
            }
        }
        throw last;
    }

    private boolean prepareAudio() {
        try {
            if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) return false;
            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            AudioFormat af = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SR)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();
            int min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            audioRecord = new AudioRecord.Builder()
                    .setAudioFormat(af)
                    .setBufferSizeInBytes(Math.max(min * 2, 16384))
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("AudioRecord");

            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SR, 2);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, q.audioBitrate);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            aEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            aEnc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Audio interno no disponible", e);
            if (audioRecord != null) try { audioRecord.release(); } catch (Exception ignored) { }
            if (aEnc != null) try { aEnc.release(); } catch (Exception ignored) { }
            audioRecord = null;
            aEnc = null;
            return false;
        }
    }

    void start() {
        running = true;
        vEnc.start();
        vThread = new Thread(this::videoLoop, "graxb-video");
        vThread.start();
        if (audioOn) {
            aEnc.start();
            audioRecord.startRecording();
            aThread = new Thread(this::audioLoop, "graxb-audio");
            aThread.start();
        }
    }

    // ---------------- video ----------------
    private void videoLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_VIDEO);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (true) {
                int idx = vEnc.dequeueOutputBuffer(info, 10_000);
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    onFormat(true, vEnc.getOutputFormat());
                } else if (idx >= 0) {
                    ByteBuffer buf = vEnc.getOutputBuffer(idx);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                    if (info.size > 0 && buf != null) {
                        info.presentationTimeUs = Math.max(0, info.presentationTimeUs - baseUs);
                        write(true, buf, info);
                    }
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    vEnc.releaseOutputBuffer(idx, false);
                    if (eos) break;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "video loop", e);
        }
    }

    // ---------------- audio ----------------
    private void audioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        byte[] chunk = new byte[4096];
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long totalFrames = 0, startUs = -1;
        boolean sentEos = false;
        try {
            while (!sentEos) {
                boolean stopping = !running;
                int n = stopping ? 0 : audioRecord.read(chunk, 0, chunk.length);
                long pts = 0;
                if (!stopping && n > 0) {
                    int frames = n / 4;
                    if (startUs < 0) {
                        startUs = Math.max(0, System.nanoTime() / 1000 - frames * 1_000_000L / SR - baseUs);
                    }
                    pts = startUs + totalFrames * 1_000_000L / SR;
                    totalFrames += frames;
                }
                int in = aEnc.dequeueInputBuffer(10_000);
                if (in >= 0) {
                    if (stopping) {
                        long endPts = startUs < 0 ? 0 : startUs + totalFrames * 1_000_000L / SR;
                        aEnc.queueInputBuffer(in, 0, 0, endPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        sentEos = true;
                    } else if (n > 0) {
                        ByteBuffer ib = aEnc.getInputBuffer(in);
                        ib.clear();
                        ib.put(chunk, 0, n);
                        aEnc.queueInputBuffer(in, 0, n, pts, 0);
                    } else {
                        aEnc.queueInputBuffer(in, 0, 0, 0, 0);
                    }
                }
                drainAudio(info, 0);
            }
            while (!drainAudio(info, 10_000)) { /* hasta EOS */ }
        } catch (Exception e) {
            Log.e(TAG, "audio loop", e);
        }
    }

    /** @return true si se vio EOS */
    private boolean drainAudio(MediaCodec.BufferInfo info, long timeoutUs) {
        while (true) {
            int idx = aEnc.dequeueOutputBuffer(info, timeoutUs);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return false;
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                onFormat(false, aEnc.getOutputFormat());
            } else if (idx >= 0) {
                ByteBuffer buf = aEnc.getOutputBuffer(idx);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size > 0 && buf != null) write(false, buf, info);
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                aEnc.releaseOutputBuffer(idx, false);
                if (eos) return true;
            }
        }
    }

    // ---------------- muxer ----------------
    private void onFormat(boolean video, MediaFormat fmt) {
        synchronized (lock) {
            if (video) vTrack = muxer.addTrack(fmt); else aTrack = muxer.addTrack(fmt);
            if (vTrack >= 0 && (!audioOn || aTrack >= 0) && !muxStarted) {
                muxer.start();
                muxStarted = true;
                for (Object[] p : pending) {
                    muxer.writeSampleData((Boolean) p[0] ? vTrack : aTrack, (ByteBuffer) p[1], (MediaCodec.BufferInfo) p[2]);
                }
                pending.clear();
            }
        }
    }

    private void write(boolean video, ByteBuffer buf, MediaCodec.BufferInfo info) {
        synchronized (lock) {
            if (!muxStarted) {
                ByteBuffer c = ByteBuffer.allocate(info.size);
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                c.put(buf);
                c.flip();
                MediaCodec.BufferInfo ci = new MediaCodec.BufferInfo();
                ci.set(0, info.size, info.presentationTimeUs, info.flags);
                pending.add(new Object[]{video, c, ci});
                return;
            }
            try {
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                muxer.writeSampleData(video ? vTrack : aTrack, buf, info);
            } catch (Exception e) {
                Log.w(TAG, "write sample", e);
            }
        }
    }

    // ---------------- stop ----------------
    /** Bloqueante: llamar desde un hilo secundario. */
    Uri stop() {
        running = false;
        try { vEnc.signalEndOfInputStream(); } catch (Exception ignored) { }
        try { if (vThread != null) vThread.join(4000); } catch (InterruptedException ignored) { }
        try { if (aThread != null) aThread.join(4000); } catch (InterruptedException ignored) { }
        if (audioRecord != null) try { audioRecord.stop(); audioRecord.release(); } catch (Exception ignored) { }
        try { vEnc.stop(); } catch (Exception ignored) { }
        try { vEnc.release(); } catch (Exception ignored) { }
        if (aEnc != null) {
            try { aEnc.stop(); } catch (Exception ignored) { }
            try { aEnc.release(); } catch (Exception ignored) { }
        }
        if (inSurface != null) inSurface.release();

        boolean ok = false;
        synchronized (lock) {
            try {
                if (muxStarted) { muxer.stop(); ok = true; }
            } catch (Exception e) {
                Log.w(TAG, "muxer stop", e);
            }
            try { muxer.release(); } catch (Exception ignored) { }
        }
        try { pfd.close(); } catch (Exception ignored) { }

        if (ok) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Video.Media.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, cv, null, null);
            return uri;
        }
        ctx.getContentResolver().delete(uri, null, null);
        return null;
    }

    /** Cancela una grabación que no llegó a iniciar. */
    void abort() {
        try { if (vEnc != null) vEnc.release(); } catch (Exception ignored) { }
        try { if (aEnc != null) aEnc.release(); } catch (Exception ignored) { }
        try { if (audioRecord != null) audioRecord.release(); } catch (Exception ignored) { }
        try { if (inSurface != null) inSurface.release(); } catch (Exception ignored) { }
        try { if (muxer != null) muxer.release(); } catch (Exception ignored) { }
        try { if (pfd != null) pfd.close(); } catch (Exception ignored) { }
        try { if (uri != null) ctx.getContentResolver().delete(uri, null, null); } catch (Exception ignored) { }
    }
}
