package io.gitlab.dressedinblack.minie;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

public class EnhanceTest {

    private static byte[] raw(int[] counts) {
        byte[] b = new byte[MinieFrame.FRAME_BYTES];
        for (int i = 0; i < counts.length; i++) {
            b[i * 2] = (byte) (counts[i] & 0xFF);
            b[i * 2 + 1] = (byte) ((counts[i] >> 8) & 0xFF);
        }
        return b;
    }

    private static byte[] gray(int[] counts) {
        return Enhance.gray(MinieFrame.decode(raw(counts)));
    }

    @Test
    public void uniformFrameMapsToZero() {
        int[] counts = new int[MinieFrame.COUNTS];
        Arrays.fill(counts, 3000);
        byte[] g = gray(counts);
        for (byte v : g) assertEquals(0, v);
    }

    @Test
    public void roundsInsteadOfTruncating() {
        int[] counts = new int[MinieFrame.COUNTS];
        for (int i = 0; i < counts.length; i++) counts[i] = i % 2 == 0 ? 0 : 7;
        counts[100] = 2;
        byte[] g = gray(counts);
        assertEquals(0, g[0]);
        assertEquals(255, g[1] & 0xFF);
        assertEquals(73, g[100]);  // 2*255/7 = 72.86, truncation would give 72
    }

    @Test
    public void clipsOutliers() {
        int[] counts = new int[MinieFrame.COUNTS];
        for (int i = 0; i < counts.length; i++) counts[i] = i < counts.length / 2 ? 1000 : 2000;
        for (int i = 0; i < 50; i++) counts[i] = 0;
        for (int i = counts.length - 50; i < counts.length; i++) counts[i] = 60000;
        byte[] g = gray(counts);
        assertEquals(0, g[0]);
        assertEquals(255, g[counts.length - 1] & 0xFF);
        assertEquals(0, g[50]);
        assertEquals(255, g[counts.length - 51] & 0xFF);
    }

    @Test
    public void fixedLevelSpanClampsMockFrameExtremes() {
        MinieFrame f = MinieFrame.decode(MockFrame.raw());
        byte[] g = Enhance.stretch(f, 1600, 3200);
        boolean sawCold = false;
        boolean sawHot = false;
        for (byte b : g) {
            int v = b & 0xFF;
            if (v == 0) sawCold = true;
            if (v == 255) sawHot = true;
        }
        // MockFrame has counts below 1600 (cold spot) and above 3200 (warm block/peak).
        assertTrue(sawCold);
        assertTrue(sawHot);
    }
}
