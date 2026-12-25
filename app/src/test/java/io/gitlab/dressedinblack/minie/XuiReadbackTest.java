package io.gitlab.dressedinblack.minie;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class XuiReadbackTest {

    private static final class Call {
        final int requestType, request, value, index, length;
        final byte[] data;

        Call(int requestType, int request, int value, int index, byte[] data, int length) {
            this.requestType = requestType;
            this.request = request;
            this.value = value;
            this.index = index;
            this.length = length;
            this.data = data == null ? null : data.clone();
        }
    }

    private static final class Fake implements XuiReadback.Transport {
        final List<Call> calls = new ArrayList<>();
        int zeroLenGroup = -1;
        int hugeLenGroup = -1;
        boolean failSelect;

        @Override
        public int control(int requestType, int request, int value, int index, byte[] data, int length) {
            calls.add(new Call(requestType, request, value, index, data, length));
            if (requestType == 0x21 && request == 0x01) {
                return failSelect ? -1 : 2;
            }
            if (request == 0x85) {
                int group = value >> 8;
                int len = group == zeroLenGroup ? 0 : group == hugeLenGroup ? 9999 : 2;
                data[0] = (byte) len;
                data[1] = (byte) (len >> 8);
                data[2] = (byte) (len >> 16);
                data[3] = (byte) (len >> 24);
                return 4;
            }
            if (request == 0x81) {
                if (value == 0x0400) {
                    data[0] = '2';
                    data[1] = '.';
                    data[2] = '0';
                    data[3] = 0;
                    return 4;
                }
                if (value == 0x0600) {
                    data[0] = 0;
                    return 1;
                }
                if (value == 0x0300) {
                    data[0] = (byte) 0xDE;
                    data[1] = (byte) 0xAD;
                    return 2;
                }
                data[0] = 0x01;
                if (length >= 2) {
                    data[1] = 0x32;
                }
                return Math.min(length, 2);
            }
            return -1;
        }
    }

    private static final int[][] EXPECTED_CMDS = {
            {1, 1}, {2, 1}, {2, 2}, {2, 5}, {2, 6}, {3, 1}, {3, 2}, {3, 4},
            {3, 5}, {8, 35}, {8, 48}, {8, 49}, {8, 52}, {8, 50}, {2, 18}
    };

    @Test
    public void readsVersionThenEveryCommandInOrderAndOnlySelectsWithSet() {
        Fake t = new Fake();
        String report = XuiReadback.read(t);

        assertTrue(report.contains("version: 2.0"));
        assertTrue(report.contains("[2011] device info sel 1/1"));
        assertTrue(report.contains("[3117] shutter param sel 2/18"));
        assertTrue(report.contains("de ad"));
        assertTrue(report.contains("dec brightness=50"));
        assertTrue(report.contains("dec contrast=50"));

        assertEquals(2 + EXPECTED_CMDS.length * 4, t.calls.size());
        Call len = t.calls.get(0);
        assertEquals(0xA1, len.requestType);
        assertEquals(0x85, len.request);
        assertEquals(0x0400, len.value);
        assertEquals(0x0A00, len.index);
        Call cur = t.calls.get(1);
        assertEquals(0xA1, cur.requestType);
        assertEquals(0x81, cur.request);
        assertEquals(0x0400, cur.value);
        assertEquals(4, cur.length);

        for (int i = 0; i < EXPECTED_CMDS.length; i++) {
            Call sel = t.calls.get(2 + i * 4);
            assertEquals(0x21, sel.requestType);
            assertEquals(0x01, sel.request);
            assertEquals(0x0500, sel.value);
            assertEquals(0x0A00, sel.index);
            assertArrayEquals(new byte[]{(byte) EXPECTED_CMDS[i][0], (byte) EXPECTED_CMDS[i][1]}, sel.data);
        }

        for (Call c : t.calls) {
            if (c.requestType == 0x21) {
                assertEquals(0x0500, c.value);
            } else {
                assertEquals(0xA1, c.requestType);
                assertTrue(c.request == 0x81 || c.request == 0x85);
            }
        }
    }

    @Test
    public void clampsZeroAndOversizeGetlenTo512() {
        Fake t = new Fake();
        t.zeroLenGroup = 8;
        t.hugeLenGroup = 2;
        String report = XuiReadback.read(t);

        assertTrue(report.contains("len=0 (using 512)"));
        assertTrue(report.contains("len=9999 (using 512)"));
        boolean sawZero = false, sawHuge = false;
        for (Call c : t.calls) {
            if (c.request == 0x81 && c.value == 0x0800) {
                assertEquals(512, c.length);
                sawZero = true;
            }
            if (c.request == 0x81 && c.value == 0x0200) {
                assertEquals(512, c.length);
                sawHuge = true;
            }
        }
        assertTrue(sawZero && sawHuge);
    }

    @Test
    public void reportsFailedSelectAndSkipsItsGets() {
        Fake t = new Fake();
        t.failSelect = true;
        String report = XuiReadback.read(t);

        assertTrue(report.contains("version: 2.0"));
        assertTrue(report.contains("select failed: -1"));
        assertEquals(2 + EXPECTED_CMDS.length, t.calls.size());
    }
}
