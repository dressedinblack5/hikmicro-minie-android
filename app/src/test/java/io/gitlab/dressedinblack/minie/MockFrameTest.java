package io.gitlab.dressedinblack.minie;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MockFrameTest {

    @Test
    public void decodesTelemetryAndTemperatureMap() {
        byte[] raw = MockFrame.raw();
        assertEquals(MinieFrame.FRAME_BYTES, raw.length);

        MinieFrame f = MinieFrame.decode(raw);
        assertTrue(f.hasSpots);
        assertNotNull(f.tempC);
        assertEquals(62.5f, f.hotC, 1e-4f);
        assertEquals(20.5f, f.coldC, 1e-4f);
        assertEquals(34.0f, f.centerC, 1e-4f);
        assertEquals(f.max, f.counts[f.hotY * MinieFrame.W + f.hotX]);
        assertEquals(f.min, f.counts[f.coldY * MinieFrame.W + f.coldX]);
        assertTrue(f.tempAt(f.hotX, f.hotY) > f.tempAt(f.coldX, f.coldY));
    }

    @Test
    public void grayFrameUsesWideToneRange() {
        byte[] g = Enhance.gray(MinieFrame.decode(MockFrame.raw()));
        int lo = 255;
        int hi = 0;
        for (byte b : g) {
            int v = b & 0xFF;
            lo = Math.min(lo, v);
            hi = Math.max(hi, v);
        }
        assertEquals(0, lo);
        assertEquals(255, hi);
    }
}
