package io.gitlab.dressedinblack.minie;

/**
 * Decodes one raw MiniE UVC frame (YUYV 96x176, 33792 bytes).
 *
 * <p>Bytes 0..18431 hold a 96x96 little-endian uint16 count plane. The last
 * row is replicated YUYV padding, so only the first 96 rows are counts. At
 * offset 172*192 the firmware appends ten uint16 summary words prefixed with
 * 0xFFFF,0xEEEE: (hotCode, hotX, hotY, coldCode, coldX, coldY, mean, center).
 * Codes are stored as (degC + 50) * 64.
 */
public final class MinieFrame {
    public static final int W = 96;
    public static final int H = 96;
    public static final int UVC_W = 96;
    public static final int UVC_H = 176;
    public static final int FRAME_BYTES = UVC_W * UVC_H * 2;
    public static final int COUNTS = W * H;
    static final int TAIL_OFFSET = 172 * 192;
    private static final int TAIL_WORDS = 10;

    public final int[] counts = new int[COUNTS];
    public final int min;
    public final int max;
    /** Ten summary words from the frame tail, or null when the frame is too short. */
    public final int[] tail;
    /** Pixel-wise degrees C, or null when the frame carries no valid summary. */
    public final float[] tempC;
    /** Range of {@link #tempC}, or NaN when there is no map. */
    public final float tempMin, tempMax;

    public final boolean hasSpots;
    public final int hotX, hotY, coldX, coldY;
    public final float hotC, coldC, meanC, centerC;

    private MinieFrame(byte[] raw) {
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int i = 0; i < COUNTS; i++) {
            int v = u16(raw, i * 2);
            counts[i] = v;
            if (v < lo) lo = v;
            if (v > hi) hi = v;
        }
        min = lo;
        max = hi;

        if (raw.length < TAIL_OFFSET + TAIL_WORDS * 2) {
            tail = null;
            hasSpots = false;
            hotX = hotY = coldX = coldY = -1;
            hotC = coldC = meanC = centerC = Float.NaN;
            tempC = null;
            tempMin = tempMax = Float.NaN;
            return;
        }
        int[] t = new int[TAIL_WORDS];
        for (int i = 0; i < TAIL_WORDS; i++) t[i] = u16(raw, TAIL_OFFSET + i * 2);
        tail = t;

        // 0 per-mille is a legal edge spot; all-zero codes still mean no telemetry.
        boolean valid = t[0] == 0xFFFF && t[1] == 0xEEEE
                && t[3] <= 1000 && t[4] <= 1000 && t[6] <= 1000 && t[7] <= 1000
                && (t[2] | t[5] | t[8] | t[9]) != 0;
        hasSpots = valid;
        if (!valid) {
            hotX = hotY = coldX = coldY = -1;
            hotC = coldC = meanC = centerC = Float.NaN;
            tempC = null;
            tempMin = tempMax = Float.NaN;
            return;
        }
        // Coordinates arrive in per-mille and must be clamped: firmware has been
        // seen reporting 1000, which rounds past the last row.
        hotX = clamp(t[3]);
        hotY = clamp(t[4]);
        coldX = clamp(t[6]);
        coldY = clamp(t[7]);
        hotC = t[2] / 64f - 50f;
        coldC = t[5] / 64f - 50f;
        meanC = t[8] / 64f - 50f;
        centerC = t[9] / 64f - 50f;

        int rh = counts[hotY * W + hotX], rc = counts[coldY * W + coldX];
        // While the camera moves, the firmware spots can lag the count plane by
        // a frame: the spot counts then order against the spot temps (or nearly
        // tie), and the fitted slope explodes or flips, hallucinating temps far
        // outside the measured hot/cold range. Keep the firmware spots, drop
        // only the fitted map in that case.
        boolean ordered = rh != rc && (hotC - coldC) * (rh - rc) > 0;
        if (!ordered) {
            tempC = null;
            tempMin = tempMax = Float.NaN;
        } else {
            float slope = (hotC - coldC) / (rh - rc);
            float tLo = Math.min(hotC, coldC), tHi = Math.max(hotC, coldC);
            tempC = new float[COUNTS];
            float offset = hotC - slope * rh;
            float tMin = Float.MAX_VALUE, tMax = -Float.MAX_VALUE;
            for (int i = 0; i < COUNTS; i++) {
                // No pixel can exceed the firmware frame extremes; clamp the
                // extrapolation instead of inventing hotter/colder readings.
                float v = Math.max(tLo, Math.min(tHi, counts[i] * slope + offset));
                tempC[i] = v;
                if (v < tMin) tMin = v;
                if (v > tMax) tMax = v;
            }
            tempMin = tMin;
            tempMax = tMax;
        }
    }

    public static MinieFrame decode(byte[] raw) {
        if (raw == null) throw new IllegalArgumentException("frame is null");
        if (raw.length < FRAME_BYTES) {
            throw new IllegalArgumentException("MiniE frame too short: " + raw.length);
        }
        return new MinieFrame(raw);
    }

    public float tempAt(int x, int y) {
        if (tempC == null) return Float.NaN;
        return tempC[y * W + x];
    }

    /** Rotates a source pixel into the displayed orientation (clockwise steps). */
    public static int[] rotateForward(int x, int y, int rot) {
        switch (((rot % 4) + 4) % 4) {
            case 1: return new int[]{H - 1 - y, x};
            case 2: return new int[]{W - 1 - x, H - 1 - y};
            case 3: return new int[]{y, W - 1 - x};
            default: return new int[]{x, y};
        }
    }

    /** Inverse of {@link #rotateForward}: displayed pixel back to source. */
    public static int[] unrotate(int x, int y, int rot) {
        switch (((rot % 4) + 4) % 4) {
            case 1: return new int[]{y, H - 1 - x};
            case 2: return new int[]{W - 1 - x, H - 1 - y};
            case 3: return new int[]{W - 1 - y, x};
            default: return new int[]{x, y};
        }
    }

    /** Source pixel to the displayed grid after rotation, then horizontal/vertical flip. */
    static int[] toDisplay(int x, int y, int rot, boolean flipH, boolean flipV) {
        int[] r = rotateForward(x, y, rot);
        return new int[]{
                flipH ? W - 1 - r[0] : r[0],
                flipV ? H - 1 - r[1] : r[1]
        };
    }

    /** Inverse of {@link #toDisplay}: displayed pixel back to the source grid. */
    static int[] fromDisplay(int x, int y, int rot, boolean flipH, boolean flipV) {
        int fx = flipH ? W - 1 - x : x;
        int fy = flipV ? H - 1 - y : y;
        return unrotate(fx, fy, rot);
    }

    private static int clamp(int perMille) {
        int v = Math.round(perMille * 95f / 1000f);
        return Math.max(0, Math.min(95, v));
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }
}
