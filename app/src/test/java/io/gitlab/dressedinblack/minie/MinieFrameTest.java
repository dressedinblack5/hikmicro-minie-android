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
        // counts*0.01 + (10 - 0.01*5000) => 3000 -> -10
        assertEquals(-10f, f.tempAt(0, 0), 1e-3);
        assertEquals(10f, f.tempAt(19, 38), 1e-3);
        assertEquals(0f, f.tempAt(76, 19), 1e-3);
        assertEquals(-10f, f.tempMin, 1e-3);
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
    public void rotateAndUnrotateAreInverse() {
        for (int rot = 0; rot < 4; rot++) {
            int[] d = MinieFrame.rotateForward(10, 70, rot);
            assertArrayEquals(new int[]{10, 70}, MinieFrame.unrotate(d[0], d[1], rot));
        }
        assertArrayEquals(new int[]{25, 10}, MinieFrame.rotateForward(10, 70, 1));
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
