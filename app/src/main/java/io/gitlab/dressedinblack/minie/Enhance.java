package io.gitlab.dressedinblack.minie;

import android.content.res.AssetManager;
import android.util.Log;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.CLAHE;
import org.opencv.imgproc.Imgproc;

import java.util.Arrays;

/**
 * Live display pipeline, mirroring thermal_viewer.py's _norm_display:
 * counts -> grey (smoothed percentile stretch) -> EMA -> CLAHE (with bilateral
 * denoise) -> SuperIR -> unsharp (unsharp runs at 96px when SuperIR is off).
 *
 * <p>Raw mode skips every correction and returns the plain normalised frame.
 */
final class Enhance {

    private static final String TAG = "MiniE/Enh";
    private static final float ALPHA = 0.35f;

    private final AssetManager assets;
    private final boolean cv;
    private final Mat src;
    private final Mat blur;
    private final Mat dst;
    private final CLAHE clahe;

    private volatile float[] ema;
    private volatile boolean emaSeeded;
    private volatile float smLo, smHi;
    private volatile boolean smSeeded;
    private Mat srSrc, srBlur, srDst;
    private int srSize;
    private SuperRes sr2, sr4;
    private volatile boolean sr2Failed, sr4Failed, released;

    /** Defaults: auto-level, Sharp on, SuperIR 2x. */
    volatile boolean smooth;
    volatile boolean claheOn;
    volatile boolean sharp = true;
    volatile int scale = 2;
    volatile boolean raw;
    /** Manual fixed count range for level/span; false = auto 1st-99th percentile stretch. */
    volatile boolean levelLocked;
    volatile int levelLo, levelHi;
    private volatile String srError;

    Enhance(AssetManager assets) {
        this.assets = assets;
        boolean ok = true;
        try {
            System.loadLibrary("opencv_java4");
        } catch (Throwable t) {
            ok = false;
            Log.w(TAG, "OpenCV unavailable: " + t);
        }
        cv = ok;
        src = ok ? new Mat(MinieFrame.H, MinieFrame.W, CvType.CV_8UC1) : null;
        blur = ok ? new Mat(MinieFrame.H, MinieFrame.W, CvType.CV_8UC1) : null;
        dst = ok ? new Mat(MinieFrame.H, MinieFrame.W, CvType.CV_8UC1) : null;
        clahe = ok ? Imgproc.createCLAHE(2.0, new Size(8, 8)) : null;
    }

    // Lock-free on purpose: UI toggles call this while a frame is processing;
    // a dropped reset only leaves one stale EMA frame, never a blocked UI.
    void reset() {
        ema = null;
        emaSeeded = false;
        smSeeded = false;
        srError = null;
        sr2Failed = sr4Failed = false;
    }

    /** Fix the display count range (level/span). Pass locked=false to return to auto. */
    void setLevelSpan(boolean locked, int lo, int hi) {
        levelLocked = locked && hi > lo;
        levelLo = lo;
        levelHi = hi;
    }

    String srError() {
        return srError;
    }

    /** Releases the native Mats and nets; call after the pipeline stops. */
    synchronized void close() {
        released = true;
        if (src != null) src.release();
        if (blur != null) blur.release();
        if (dst != null) dst.release();
        if (sr2 != null) { sr2.close(); sr2 = null; }
        if (sr4 != null) { sr4.close(); sr4 = null; }
        if (srSrc != null) { srSrc.release(); srBlur.release(); srDst.release(); }
    }

    /** False when OpenCV could not load; only the pure-Java stages still work. */
    boolean available() {
        return cv;
    }

    synchronized byte[] process(MinieFrame f) {
        if (released || raw) return gray(f);
        byte[] g = levelLocked && levelHi > levelLo ? stretch(f, levelLo, levelHi) : stretchSmoothed(f);
        if (smooth) g = ema(g);
        // CLAHE amplifies sensor noise; SuperIR alone does not need the hotspot-smearing prefilter.
        if (cv && claheOn) g = denoise(g);
        if (claheOn && cv) g = applyClahe(g);
        // One Sharp stage, at the resolution that matters: before SR when it is off,
        // on the upscaled image when it is on (sharpening 96px first is diluted by SR).
        if (scale > 1 && cv) {
            g = upscale(g);
            if (sharp) g = unsharpSr(g);
        } else if (sharp && cv) {
            g = unsharp(g);
        }
        return g;
    }

    /** Percentile stretch (1st/99th of the counts), then rounding instead of truncation. */
    static byte[] gray(MinieFrame f) {
        int[] sorted = f.counts.clone();
        Arrays.sort(sorted);
        return stretch(f, percentile(sorted, 0.01f), percentile(sorted, 0.99f));
    }

    static byte[] stretch(MinieFrame f, int lo, int hi) {
        byte[] g = new byte[MinieFrame.COUNTS];
        int span = hi - lo;
        if (span <= 0) {
            return g;
        }
        for (int i = 0; i < g.length; i++) {
            float v = (f.counts[i] - lo) * 255f / span;
            int r = (int) Math.round(v);
            g[i] = (byte) Math.max(0, Math.min(255, r));
        }
        return g;
    }

    // Instantaneous percentiles pump brightness as the scene moves; expand the
    // range at once (fast attack) but shrink it slowly (release) to steady it.
    private byte[] stretchSmoothed(MinieFrame f) {
        int[] sorted = f.counts.clone();
        Arrays.sort(sorted);
        float lo = percentile(sorted, 0.01f);
        float hi = percentile(sorted, 0.99f);
        if (!smSeeded) {
            smLo = lo;
            smHi = hi;
            smSeeded = true;
        } else {
            smLo = lo < smLo ? lo : smLo * 0.85f + lo * 0.15f;
            smHi = hi > smHi ? hi : smHi * 0.85f + hi * 0.15f;
        }
        return stretch(f, Math.round(smLo), Math.round(smHi));
    }

    private byte[] denoise(byte[] g) {
        src.put(0, 0, g);
        Imgproc.bilateralFilter(src, blur, 5, 25, 5);
        byte[] out = new byte[g.length];
        blur.get(0, 0, out);
        return out;
    }

    private static int percentile(int[] sorted, float q) {
        int idx = (int) Math.floor(q * (sorted.length - 1));
        return sorted[Math.max(0, Math.min(sorted.length - 1, idx))];
    }

    private byte[] ema(byte[] g) {
        float[] e = ema;
        if (e == null) { e = new float[g.length]; ema = e; }
        boolean seeded = emaSeeded;
        byte[] out = new byte[g.length];
        for (int i = 0; i < g.length; i++) {
            e[i] = seeded ? e[i] * (1f - ALPHA) + (g[i] & 0xFF) * ALPHA : (g[i] & 0xFF);
            out[i] = (byte) Math.min(255, Math.round(e[i]));
        }
        emaSeeded = true;
        return out;
    }

    private byte[] applyClahe(byte[] g) {
        src.put(0, 0, g);
        clahe.apply(src, dst);
        byte[] out = new byte[g.length];
        dst.get(0, 0, out);
        return out;
    }

    /** Mild unsharp at SR resolution; the 96px Mats cannot be reused there. */
    private byte[] unsharpSr(byte[] g) {
        int size = (int) Math.round(Math.sqrt(g.length));
        if (size != srSize) {
            if (srSrc != null) {
                srSrc.release();
                srBlur.release();
                srDst.release();
            }
            srSrc = new Mat(size, size, CvType.CV_8UC1);
            srBlur = new Mat(size, size, CvType.CV_8UC1);
            srDst = new Mat(size, size, CvType.CV_8UC1);
            srSize = size;
        }
        srSrc.put(0, 0, g);
        Imgproc.GaussianBlur(srSrc, srBlur, new Size(0, 0), 1.0);
        Core.addWeighted(srSrc, 1.4, srBlur, -0.4, 0, srDst);
        byte[] out = new byte[g.length];
        srDst.get(0, 0, out);
        return out;
    }

    /** cv2.addWeighted(n, 1.6, GaussianBlur(n, sigma=1), -0.6, 0), as on desktop. */
    private byte[] unsharp(byte[] g) {
        src.put(0, 0, g);
        Imgproc.GaussianBlur(src, blur, new Size(0, 0), 1.0);
        Core.addWeighted(src, 1.6, blur, -0.6, 0, dst);
        byte[] out = new byte[g.length];
        dst.get(0, 0, out);
        return out;
    }

    private byte[] upscale(byte[] g) {
        try {
            SuperRes net;
            if (scale == 4) {
                if (sr4Failed) return g;
                if (sr4 == null) sr4 = SuperRes.load(assets, 4);
                net = sr4;
            } else {
                if (sr2Failed) return g;
                if (sr2 == null) sr2 = SuperRes.load(assets, 2);
                net = sr2;
            }
            srError = null;
            return net.upscale(g);
        } catch (Exception e) {
            // Cache the failure: without this, every frame retries the load.
            if (scale == 4) sr4Failed = true; else sr2Failed = true;
            if (srError == null) Log.w(TAG, "SuperIR unavailable: " + e);
            srError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return g;
        }
    }
}
