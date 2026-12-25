package io.gitlab.dressedinblack.minie;

import android.content.res.AssetManager;
import android.util.Log;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.dnn.Dnn;
import org.opencv.dnn.Net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * FSRCNN x2/x4 inference on the stock OpenCV DNN module.
 *
 * <p>The bundled graphs were cut after the last convolution: the stock importer
 * has no DepthToSpace layer, so this class applies the depth-to-space shuffle
 * and the model's final scalar bias itself. Both bias values come from each
 * graph's BiasAdd node; the result matches cv2.dnn_superres to within one grey
 * level.
 */
final class SuperRes {

    private static final String TAG = "MiniE/SR";
    private static final float BIAS_X2 = 0.203887865f;
    private static final float BIAS_X4 = 0.466737300f;

    private final int scale;
    private final float bias;
    private final Net net;
    private final Mat gray = new Mat(MinieFrame.H, MinieFrame.W, CvType.CV_8UC1);
    private final Mat input = new Mat(MinieFrame.H, MinieFrame.W, CvType.CV_32F);
    /** Reused across frames; fully overwritten by flat.get before every read. */
    private final float[] v;
    private boolean loggedSize;

    private SuperRes(int scale, float bias, Net net) {
        this.scale = scale;
        this.bias = bias;
        this.net = net;
        this.v = new float[scale * scale * MinieFrame.W * MinieFrame.H];
    }

    void close() {
        gray.release();
        input.release();
    }

    static SuperRes load(AssetManager assets, int scale) throws IOException {
        String name = "models/fsrcnn_x" + scale + ".pb";
        Net net = Dnn.readNetFromTensorflow(new MatOfByte(read(assets, name)));
        Log.d(TAG, "loaded " + name);
        return new SuperRes(scale, scale == 2 ? BIAS_X2 : BIAS_X4, net);
    }

    /** Upscales a 96x96 8-bit image; returns (96*scale)^2 bytes. */
    byte[] upscale(byte[] src) {
        gray.put(0, 0, src);
        gray.convertTo(input, CvType.CV_32F, 1.0 / 255.0);
        Mat blob = Dnn.blobFromImage(input);
        net.setInput(blob);
        Mat out = net.forward();
        try {
            int channels = scale * scale;
            int plane = MinieFrame.W * MinieFrame.H;
            if (out.total() != (long) channels * plane) {
                throw new IllegalStateException("unexpected SR output: " + out.total());
            }
            Mat flat = out.reshape(1, channels);
            flat.get(0, 0, v);

            int size = MinieFrame.W * scale;
            if (!loggedSize) {
                Log.d(TAG, scale + "x output " + size + "x" + size + " from " + MinieFrame.W + "x" + MinieFrame.H);
                loggedSize = true;
            }
            byte[] dst = new byte[plane * channels];
            // Depth-to-space as sub-pixel convolution: plane selected by the
            // sub-pixel offset, no per-plane blending (that alternates sharp and
            // averaged rows). Smoothing happens on the full image afterwards.
            for (int Y = 0; Y < size; Y++) {
                int y0 = Y / scale;
                int chRow = (Y % scale) * scale;
                for (int X = 0; X < size; X++) {
                    int base = (chRow + X % scale) * plane;
                    float value = (v[base + y0 * MinieFrame.W + X / scale] + bias) * 255f;
                    dst[Y * size + X] = (byte) Math.max(0, Math.min(255, Math.round(value)));
                }
            }
            flat.release();
            return dst;
        } finally {
            blob.release();
            out.release();
        }
    }

    private static byte[] read(AssetManager assets, String name) throws IOException {
        try (InputStream in = assets.open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
