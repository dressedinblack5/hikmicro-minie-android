package io.gitlab.dressedinblack.minie;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MinieFrameTest {

    private static final int TAIL = 172 * 192;

    private static void put16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
    }

    private static byte[] synthetic() {
        byte[] raw = new byte[MinieFrame.FRAME_BYTES];
        for (int i = 0; i < MinieFrame.COUNTS; i++) put16(raw, i * 2, 3000);
        put16(raw, (38 * 96 + 19) * 2, 5000);  // hot
        put16(raw, (19 * 96 + 76) * 2, 4000);  // cold
        int[] tail = {0xFFFF, 0xEEEE, 3840, 200, 400, 3200, 800, 200, 4000, 4100};
        for (int i = 0; i < tail.length; i++) put16(raw, TAIL + i * 2, tail[i]);
        return raw;
    }

    @Test
    public void decodesCountsAndSpots() {
        MinieFrame f = MinieFrame.decode(synthetic());
        assertEquals(3000, f.min);
        assertEquals(5000, f.max);
        assertEquals(5000, f.counts[38 * 96 + 19]);
        assertTrue(f.hasSpots);
        assertEquals(19, f.hotX);
        assertEquals(38, f.hotY);
        assertEquals(76, f.coldX);
        assertEquals(19, f.coldY);
        assertEquals(10f, f.hotC, 1e-3);
        assertEquals(0f, f.coldC, 1e-3);
        assertEquals(12.5f, f.meanC, 1e-3);
        assertEquals(14.0625f, f.centerC, 1e-3);
    }

    @Test
    public void fitsTemperatureMapThroughHotAndCold() {
        MinieFrame f = MinieFrame.decode(synthetic());
        // counts*0.01 + (10 - 0.01*5000) => 3000 -> -10, clamped to the cold spot's 0
        assertEquals(0f, f.tempAt(0, 0), 1e-3);
        assertEquals(10f, f.tempAt(19, 38), 1e-3);
        assertEquals(0f, f.tempAt(76, 19), 1e-3);
        assertEquals(0f, f.tempMin, 1e-3);
        assertEquals(10f, f.tempMax, 1e-3);
    }

    @Test
    public void rejectsShortFrame() {
        assertThrows(IllegalArgumentException.class, () -> MinieFrame.decode(new byte[100]));
        assertThrows(IllegalArgumentException.class, () -> MinieFrame.decode(null));
    }

    @Test
    public void zeroFrameHasNoSpotsOrTemps() {
        MinieFrame f = MinieFrame.decode(new byte[MinieFrame.FRAME_BYTES]);
        assertFalse(f.hasSpots);
        assertNull(f.tempC);
        assertTrue(Float.isNaN(f.tempAt(5, 5)));
    }

    @Test
    public void invertedSpotCountsDropMapButKeepSpots() {
        byte[] raw = synthetic();
        put16(raw, (38 * 96 + 19) * 2, 3000);  // hot spot now reads colder than cold spot
        put16(raw, (19 * 96 + 76) * 2, 6000);
        MinieFrame f = MinieFrame.decode(raw);
        assertTrue(f.hasSpots);
        assertEquals(10f, f.hotC, 1e-3);
        assertEquals(0f, f.coldC, 1e-3);
        assertNull(f.tempC);
        assertTrue(Float.isNaN(f.tempMin));
        assertTrue(Float.isNaN(f.tempMax));
    }

    @Test
    public void tempsAreClampedToFirmwareExtremes() {
        byte[] raw = synthetic();
        put16(raw, 0, 9000);                    // hotter count than the hot spot
        put16(raw, (95 * 96 + 95) * 2, 1000);   // colder count than the cold spot
        MinieFrame f = MinieFrame.decode(raw);
        assertEquals(10f, f.tempAt(0, 0), 1e-3);       // hotC, not the extrapolated 50
        assertEquals(0f, f.tempAt(95, 95), 1e-3);      // coldC, not the extrapolated -30
        assertEquals(0f, f.tempMin, 1e-3);
        assertEquals(10f, f.tempMax, 1e-3);
    }

    @Test
    public void hotSpotOnLeftEdgeKeepsTelemetry() {
        byte[] raw = synthetic();
        put16(raw, TAIL + 3 * 2, 0);                  // hotX per-mille 0
        put16(raw, (38 * 96 + 0) * 2, 5000);          // hot pixel on column 0
        MinieFrame f = MinieFrame.decode(raw);
        assertTrue(f.hasSpots);
        assertEquals(0, f.hotX);
        assertEquals(38, f.hotY);
        assertEquals(10f, f.tempAt(0, 38), 1e-3);
    }

    @Test
    public void rotateAndUnrotateAreInverse() {
        for (int rot = 0; rot < 4; rot++) {
            int[] d = MinieFrame.rotateForward(10, 70, rot);
            assertArrayEquals(new int[]{10, 70}, MinieFrame.unrotate(d[0], d[1], rot));
        }
        assertArrayEquals(new int[]{25, 10}, MinieFrame.rotateForward(10, 70, 1));
    }

    /** Mirror of ThermalView.colorize(): where a displayed pixel reads from the source. */
    private static int[] colorizeSource(int dx, int dy, int rot, boolean flipH, boolean flipV) {
        int n = MinieFrame.W;
        int fx = flipH ? n - 1 - dx : dx;
        int fy = flipV ? n - 1 - dy : dy;
        switch (rot) {
            case 1: return new int[]{fy, n - 1 - fx};
            case 2: return new int[]{n - 1 - fx, n - 1 - fy};
            case 3: return new int[]{n - 1 - fy, fx};
            default: return new int[]{fx, fy};
        }
    }

    @Test
    public void markerTransformMatchesColorizeForEveryRotationAndFlip() {
        int n = MinieFrame.W;
        for (int rot = 0; rot < 4; rot++) {
            for (boolean flipH : new boolean[]{false, true}) {
                for (boolean flipV : new boolean[]{false, true}) {
                    int[][] displayOf = new int[n * n][];
                    for (int dy = 0; dy < n; dy++) {
                        for (int dx = 0; dx < n; dx++) {
                            int[] s = colorizeSource(dx, dy, rot, flipH, flipV);
                            displayOf[s[1] * n + s[0]] = new int[]{dx, dy};
                        }
                    }
                    for (int x = 0; x < n; x++) {
                        for (int y = 0; y < n; y++) {
                            int[] shown = MinieFrame.toDisplay(x, y, rot, flipH, flipV);
                            assertArrayEquals(displayOf[y * n + x], shown);
                            assertArrayEquals(new int[]{x, y},
                                    MinieFrame.fromDisplay(shown[0], shown[1], rot, flipH, flipV));
                        }
                    }
                }
            }
        }
    }

    private interface ThrowingRunnable {
        void run();
    }

    private static void assertThrows(Class<? extends Throwable> type, ThrowingRunnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) return;
            throw new AssertionError("expected " + type.getSimpleName() + " but got " + t, t);
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }
}
