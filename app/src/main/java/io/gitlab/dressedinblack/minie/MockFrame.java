package io.gitlab.dressedinblack.minie;

final class MockFrame {
    private MockFrame() {
    }

    static byte[] raw() {
        int[] counts = new int[MinieFrame.COUNTS];
        int hotIndex = 0;
        int coldIndex = 0;
        for (int y = 0; y < MinieFrame.H; y++) {
            for (int x = 0; x < MinieFrame.W; x++) {
                int i = y * MinieFrame.W + x;
                int v = 1600 + x * 8 + y * 5;
                if (x >= 38 && x <= 84 && y >= 28 && y <= 68) v += 900;
                if ((y >= 18 && y <= 19 || y >= 74 && y <= 75 || y >= 82 && y <= 83)
                        && x >= 8 && x <= 88) v += 600;
                if ((x >= 12 && x <= 13 || x >= 42 && x <= 43 || x >= 86 && x <= 87)
                        && y >= 8 && y <= 88) v += 600;
                v += bump(x, y, 68, 42, 4, 2800);
                v += bump(x, y, 30, 26, 4, 1000);
                v += bump(x, y, 58, 70, 3, 1300);
                v -= bump(x, y, 18, 80, 4, 1200);
                counts[i] = Math.max(400, Math.min(6000, v));
                if (counts[i] > counts[hotIndex]) hotIndex = i;
                if (counts[i] < counts[coldIndex]) coldIndex = i;
            }
        }

        byte[] raw = new byte[MinieFrame.FRAME_BYTES];
        for (int i = 0; i < counts.length; i++) putU16(raw, i * 2, counts[i]);

        int off = MinieFrame.TAIL_OFFSET;
        putU16(raw, off, 0xFFFF);
        putU16(raw, off + 2, 0xEEEE);
        putU16(raw, off + 4, code(62.5f));
        putU16(raw, off + 6, perMille(hotIndex % MinieFrame.W));
        putU16(raw, off + 8, perMille(hotIndex / MinieFrame.W));
        putU16(raw, off + 10, code(20.5f));
        putU16(raw, off + 12, perMille(coldIndex % MinieFrame.W));
        putU16(raw, off + 14, perMille(coldIndex / MinieFrame.W));
        putU16(raw, off + 16, code(31.0f));
        putU16(raw, off + 18, code(34.0f));
        return raw;
    }

    private static int bump(int x, int y, int cx, int cy, int radius, int amp) {
        int dx = x - cx;
        int dy = y - cy;
        double d2 = dx * dx + dy * dy;
        return (int) Math.round(amp * Math.exp(-d2 / (2.0 * radius * radius)));
    }

    private static int code(float celsius) {
        return Math.round((celsius + 50f) * 64f);
    }

    private static int perMille(int coord) {
        return Math.round(coord * 1000f / 95f);
    }

    private static void putU16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
    }
}
