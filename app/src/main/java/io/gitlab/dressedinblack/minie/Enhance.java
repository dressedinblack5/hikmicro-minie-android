package io.gitlab.dressedinblack.minie;

import android.content.res.AssetManager;
import android.util.Log;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.CLAHE;
import org.opencv.imgproc.Imgproc;

/**
 * Live display pipeline, mirroring thermal_viewer.py's _norm_display:
 * counts -> grey (auto min/max) -> EMA -> CLAHE -> unsharp -> SuperIR.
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

    private float[] ema;
    private boolean emaSeeded;
    private SuperRes sr2, sr4;

    /** Defaults match the desktop app: smoothing off, sharpening on, SuperIR 2x. */
    volatile boolean smooth;
    volatile boolean claheOn;
    volatile boolean sharp = true;
    volatile int scale = 2;
    volatile boolean raw;
    private String srError;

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

    /** The reader thread and UI toggles share these Mats and the EMA state. */
    synchronized void reset() {
        ema = null;
        emaSeeded = false;
        srError = null;
    }

    synchronized String srError() {
        return srError;
    }

    /** False when OpenCV could not load; only the pure-Java stages still work. */
    boolean available() {
        return cv;
    }

    synchronized byte[] process(MinieFrame f) {
        byte[] g = gray(f);
        if (raw) return g;
        if (smooth) g = ema(g);
        if (claheOn && cv) g = applyClahe(g);
        if (sharp && cv) g = unsharp(g);
        if (scale > 1 && cv) g = upscale(g);
        return g;
    }

    /** cv2.normalize(MINMAX) equivalent: the same mapping the view always used. */
    static byte[] gray(MinieFrame f) {
        byte[] g = new byte[MinieFrame.COUNTS];
        int span = Math.max(1, f.max - f.min);
        for (int i = 0; i < g.length; i++) {
            int v = (f.counts[i] - f.min) * 255 / span;
            g[i] = (byte) Math.max(0, Math.min(255, v));
        }
        return g;
    }

    private byte[] ema(byte[] g) {
        if (ema == null) ema = new float[g.length];
        byte[] out = new byte[g.length];
        for (int i = 0; i < g.length; i++) {
            ema[i] = emaSeeded ? ema[i] * (1f - ALPHA) + (g[i] & 0xFF) * ALPHA : (g[i] & 0xFF);
            out[i] = (byte) Math.min(255, Math.round(ema[i]));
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
                if (sr4 == null) sr4 = SuperRes.load(assets, 4);
                net = sr4;
            } else {
                if (sr2 == null) sr2 = SuperRes.load(assets, 2);
                net = sr2;
            }
            srError = null;
            return net.upscale(g);
        } catch (Exception e) {
            if (srError == null) Log.w(TAG, "SuperIR unavailable: " + e);
            srError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return g;
        }
    }
}
