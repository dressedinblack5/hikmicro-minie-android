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
    /** Bytes after a completed frame in the same chunk: next payload, header first. */
    private byte[] carry;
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
        byte[] buf = chunk;
        int len = n;
        if (carry != null) {
            buf = new byte[carry.length + n];
            System.arraycopy(carry, 0, buf, 0, carry.length);
            System.arraycopy(chunk, 0, buf, carry.length, n);
            len = buf.length;
            carry = null;
        }
        int start = 0;
        int flags = 0;
        if (expectHeader) {
            int hlen = buf[0] & 0xFF;
            if (hlen < 2 || hlen > 12 || hlen > len) {
                reporter.debug("bad header " + hlen + " @" + filled);
                reset();
                return null;
            }
            start = hlen;
            flags = buf[1] & 0xFF;
            if (payloadLogs++ < 10) {
                reporter.debug("payload hlen=" + hlen + " flags=0x"
                        + Integer.toHexString(flags) + " data=" + (len - hlen));
            }
        }
        int dataLen = len - start;

        // The header EOF flag, not a byte count, marks the true frame end; a
        // mid-stream start would otherwise shift every frame and corrupt telemetry.
        // An EOF payload carries exactly the bytes left in this frame, so any
        // trailing bytes are the next frame's first payload: keep them (carry)
        // instead of discarding the chunk remainder.
        if ((flags & 0x02) != 0) {
            eofs++;
            int expected = frameBytes - filled;
            if (dataLen >= expected) {
                System.arraycopy(buf, start, frame, filled, expected);
                byte[] out = emit();
                int used = start + expected;
                if (used < len) {
                    carry = new byte[len - used];
                    System.arraycopy(buf, used, carry, 0, carry.length);
                }
                return out;
            }
            System.arraycopy(buf, start, frame, filled, dataLen);
            filled += dataLen;
            if (filled != 0 && frames < 5) {
                reporter.warn("dropped short frame " + filled + "/" + frameBytes);
            }
            reset();
            return null;
        }
        if (filled + dataLen > frameBytes) {
            reporter.warn("payload overflow " + filled + "+" + dataLen);
            reset();
        } else {
            System.arraycopy(buf, start, frame, filled, dataLen);
            filled += dataLen;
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
        carry = null;
        expectHeader = true;
    }
}
