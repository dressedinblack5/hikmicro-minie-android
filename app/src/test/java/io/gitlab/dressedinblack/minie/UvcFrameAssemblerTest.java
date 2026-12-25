package io.gitlab.dressedinblack.minie;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Mock UVC bulk streams: frame boundaries and recovery without a camera. */
public class UvcFrameAssemblerTest {

    private static final UvcFrameAssembler.Reporter SILENT =
            new UvcFrameAssembler.Reporter() {
                @Override
                public void debug(String message) {
                }

                @Override
                public void warn(String message) {
                }
            };

    private static UvcFrameAssembler assembler(int frameBytes) {
        return new UvcFrameAssembler(frameBytes, SILENT);
    }

    private static byte[] data(int seed, int len) {
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) out[i] = (byte) (seed + i);
        return out;
    }

    /** 64-byte read buffer, so a short transfer leaves expectHeader true. */
    private static byte[] payload(int hlen, int flags, byte[] body) {
        byte[] chunk = new byte[64];
        chunk[0] = (byte) hlen;
        chunk[1] = (byte) flags;
        System.arraycopy(body, 0, chunk, hlen, body.length);
        return chunk;
    }

    @Test
    public void eofDelimitsFrame() {
        UvcFrameAssembler a = assembler(16);
        byte[] first = data(0, 8);
        byte[] second = data(8, 8);
        assertNull(a.feed(payload(2, 0, first), 2 + first.length));
        assertEquals(8, a.buffered());
        assertArrayEquals(data(0, 16), a.feed(payload(2, 0x02, second), 2 + second.length));
        assertEquals(1, a.frames());
        assertEquals(1, a.eofs());
        assertEquals(0, a.buffered());
    }

    @Test
    public void coalescedChunkKeepsCompletedFrameAndResyncs() {
        UvcFrameAssembler a = assembler(16);
        assertNull(a.feed(payload(2, 0, data(0, 8)), 10));
        // One chunk: EOF tail of frame 1, then the next payload's header+data.
        byte[] chunk = new byte[64];
        chunk[0] = 2;
        chunk[1] = 0x02;
        System.arraycopy(data(8, 8), 0, chunk, 2, 8);
        chunk[10] = 2;
        chunk[11] = 0;
        System.arraycopy(data(100, 8), 0, chunk, 12, 8);
        assertArrayEquals(data(0, 16), a.feed(chunk, 20));
        // The carried payload plus this EOF payload cannot align (no payload
        // length in the stream), so it drops; the following frame parses clean.
        assertNull(a.feed(payload(2, 0x02, data(108, 8)), 10));
        assertNull(a.feed(payload(2, 0, data(200, 8)), 10));
        assertArrayEquals(data(200, 16), a.feed(payload(2, 0x02, data(208, 8)), 10));
        assertEquals(2, a.frames());
    }

    @Test
    public void shortFrameIsDroppedThenNextFrameAligns() {
        UvcFrameAssembler a = assembler(16);
        assertNull(a.feed(payload(2, 0, data(0, 4)), 6));
        byte[] shortEnd = a.feed(payload(2, 0x02, data(4, 4)), 6);
        assertNull(shortEnd);
        assertEquals(0, a.frames());
        assertEquals(0, a.buffered());

        assertNull(a.feed(payload(2, 0, data(100, 8)), 10));
        byte[] frame = a.feed(payload(2, 0x02, data(108, 8)), 10);
        assertNotNull(frame);
        assertArrayEquals(data(100, 16), frame);
        assertEquals(1, a.frames());
        assertEquals(2, a.eofs());
    }

    @Test
    public void zeroLengthPacketRestoresHeaderExpectation() {
        UvcFrameAssembler a = assembler(16);
        byte[] exact = new byte[4]; // n == chunk.length, so the next read is headerless
        exact[0] = 2;
        exact[1] = 0;
        exact[2] = 7;
        exact[3] = 9;
        assertNull(a.feed(exact, exact.length));
        assertNull(a.feed(new byte[64], 0));
        byte[] tail = data(20, 14);
        byte[] frame = a.feed(payload(2, 0x02, tail), 2 + tail.length);
        assertNotNull(frame);
        byte[] expected = data(0, 16);
        expected[0] = 7;
        expected[1] = 9;
        System.arraycopy(tail, 0, expected, 2, tail.length);
        assertArrayEquals(expected, frame);
        assertEquals(1, a.frames());
    }

    @Test
    public void badHeaderResetsWithoutEmitting() {
        UvcFrameAssembler a = assembler(16);
        assertNull(a.feed(payload(13, 0, data(0, 4)), 13));
        assertEquals(0, a.buffered());
        assertEquals(0, a.frames());
        assertNull(a.feed(payload(2, 0, data(30, 8)), 10));
        assertArrayEquals(data(30, 16), a.feed(payload(2, 0x02, data(38, 8)), 10));
    }

    @Test
    public void overflowResetsWithoutEmitting() {
        UvcFrameAssembler a = assembler(16);
        assertNull(a.feed(payload(2, 0, data(0, 10)), 12));
        assertNull(a.feed(payload(2, 0, data(10, 10)), 12));
        assertEquals(0, a.buffered());
        assertEquals(0, a.frames());
        assertNull(a.feed(payload(2, 0, data(50, 8)), 10));
        assertArrayEquals(data(50, 16), a.feed(payload(2, 0x02, data(58, 8)), 10));
    }

    @Test
    public void fullFrameWithoutEofIsStillEmitted() {
        UvcFrameAssembler a = assembler(16);
        assertNull(a.feed(payload(2, 0, data(0, 8)), 10));
        byte[] frame = a.feed(payload(2, 0, data(8, 8)), 10);
        assertNotNull(frame);
        assertArrayEquals(data(0, 16), frame);
        assertEquals(1, a.frames());
        assertEquals(0, a.eofs());
    }

    @Test
    public void mockStreamKeepsBufferBoundedAndFramesDistinct() {
        UvcFrameAssembler a = assembler(16);
        byte[] previous = null;
        for (int i = 0; i < 1000; i++) {
            int seed = i * 16;
            assertNull(a.feed(payload(2, 0, data(seed, 8)), 10));
            byte[] frame = a.feed(payload(2, 0x02, data(seed + 8, 8)), 10);
            assertNotNull(frame);
            assertArrayEquals(data(seed, 16), frame);
            if (previous != null) assertNotSame(previous, frame);
            previous = frame;
            assertEquals(0, a.buffered());
        }
        assertEquals(1000, a.frames());
        assertEquals(1000, a.eofs());
    }
}
