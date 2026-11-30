package io.gitlab.dressedinblack.minie;

/** Pure-Java UVC bulk payload assembly, kept free of Android APIs for mock testing. */
final class UvcFrameAssembler {

    interface Reporter {
        void debug(String message);

        void warn(String message);
    }

    private final int frameBytes;
    private final Reporter reporter;
    private byte[] frame;
    private int filled;
    private boolean expectHeader = true;
    private int eofs;
    private int frames;
    private int payloadLogs;

    UvcFrameAssembler(int frameBytes, Reporter reporter) {
        this.frameBytes = frameBytes;
        this.reporter = reporter;
        this.frame = new byte[frameBytes];
    }

    int frames() {
        return frames;
    }

    int eofs() {
        return eofs;
    }

    int buffered() {
        return filled;
    }

    /** Feeds one bulk transfer; returns a completed frame or null. */
    byte[] feed(byte[] chunk, int n) {
        if (n == 0) {
            expectHeader = true;
            return null;
        }
        int start = 0;
        int flags = 0;
        if (expectHeader) {
            int hlen = chunk[0] & 0xFF;
            if (hlen < 2 || hlen > 12 || hlen > n) {
                reporter.debug("bad header " + hlen + " @" + filled);
                reset();
                return null;
            }
            start = hlen;
            flags = chunk[1] & 0xFF;
            if (payloadLogs++ < 10) {
                reporter.debug("payload hlen=" + hlen + " flags=0x"
                        + Integer.toHexString(flags) + " data=" + (n - hlen));
            }
        }
        int dataLen = n - start;
        if (filled + dataLen > frameBytes) {
            reporter.warn("payload overflow " + filled + "+" + dataLen);
            reset();
        } else {
            System.arraycopy(chunk, start, frame, filled, dataLen);
            filled += dataLen;
        }

        // The header EOF flag, not a byte count, marks the true frame end; a
        // mid-stream start would otherwise shift every frame and corrupt telemetry.
        if ((flags & 0x02) != 0) {
            eofs++;
            if (filled == frameBytes) return emit();
            if (filled != 0 && frames < 5) {
                reporter.warn("dropped short frame " + filled + "/" + frameBytes);
            }
            reset();
            return null;
        }
        if (filled == frameBytes && eofs == 0) {
            byte[] out = emit();
            expectHeader = n < chunk.length;
            return out;
        }
        expectHeader = n < chunk.length;
        return null;
    }

    private byte[] emit() {
        byte[] out = frame;
        frames++;
        frame = new byte[frameBytes];
        filled = 0;
        expectHeader = true;
        return out;
    }

    private void reset() {
        frame = new byte[frameBytes];
        filled = 0;
        expectHeader = true;
    }
}
