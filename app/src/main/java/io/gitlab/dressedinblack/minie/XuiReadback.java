package io.gitlab.dressedinblack.minie;

/**
 * Read-only HIKMICRO ThermalV2 XU queries.
 *
 * <p>Every transfer is a GET except selector 5 SET_CUR, which only selects
 * which command the GETs address; no device setting is changed.
 */
final class XuiReadback {

    private static final int XU_INDEX = 0x0A00; // unit 10 on interface 0
    private static final int CMD_MAX = 0x200;   // SDK GetDataLen cap

    interface Transport {
        int control(int requestType, int request, int value, int index, byte[] data, int length);
    }

    private static final class Command {
        final int id, group, sub;
        final String label;

        Command(int id, int group, int sub, String label) {
            this.id = id; this.group = group; this.sub = sub; this.label = label;
        }
    }

    private static final Command[] COMMANDS = {
            new Command(2011, 1, 1, "device info"),
            new Command(2018, 2, 1, "brightness"),
            new Command(2020, 2, 2, "contrast"),
            new Command(2026, 2, 5, "image enhancement"),
            new Command(2028, 2, 6, "image adjust"),
            new Command(2030, 3, 1, "thermometry basic param"),
            new Command(2032, 3, 2, "thermometry mode"),
            new Command(2036, 3, 4, "thermal alg version"),
            new Command(2038, 3, 5, "thermal stream param"),
            new Command(2075, 8, 35, "image enhancement caps"),
            new Command(2076, 8, 48, "thermal capabilities"),
            new Command(2077, 8, 49, "thermometry basic caps"),
            new Command(2082, 8, 52, "thermal stream caps"),
            new Command(2093, 8, 50, "thermometry mode caps"),
            new Command(3117, 2, 18, "shutter param"),
    };

    private XuiReadback() {
    }

    static String read(Transport t) {
        StringBuilder out = new StringBuilder();
        out.append("XU read-only readback\n");

        // Selector 4 version probe. Per the protocol notes it also unlocks the
        // command channel after each USB attach, so always send it first.
        out.append("version: ");
        byte[] verLen = new byte[4];
        int vr = t.control(0xA1, 0x85, 0x0400, XU_INDEX, verLen, 4);
        if (vr < 4) {
            out.append("GET_LEN failed ").append(vr).append('\n');
        } else {
            byte[] ver = new byte[4];
            int vg = t.control(0xA1, 0x81, 0x0400, XU_INDEX, ver, 4);
            if (vg == 4 && ver[0] == '2' && ver[1] == '.' && ver[2] == '0' && ver[3] == 0) {
                out.append("2.0\n");
            } else {
                out.append(vg < 0 ? "GET_CUR failed " + vg
                        : "unexpected " + hex(ver, vg) + "\n");
            }
        }

        for (Command cmd : COMMANDS) {
            int group = cmd.group;
            out.append('\n').append('[').append(cmd.id).append("] ").append(cmd.label)
                    .append(" sel ").append(group).append('/').append(cmd.sub).append('\n');

            // Selector 5: point the group's data channel at this subcommand.
            int sel = t.control(0x21, 0x01, 0x0500, XU_INDEX,
                    new byte[]{(byte) group, (byte) cmd.sub}, 2);
            if (sel < 0) {
                out.append("  select failed: ").append(sel).append('\n');
                continue;
            }

            byte[] lenBuf = new byte[4];
            int lr = t.control(0xA1, 0x85, group << 8, XU_INDEX, lenBuf, 4);
            if (lr < 4) {
                out.append("  GET_LEN failed: ").append(lr).append('\n');
                continue;
            }
            int rawLen = u32(lenBuf, 0);
            int len = rawLen <= 0 || rawLen > CMD_MAX ? CMD_MAX : rawLen;
            out.append("  len=").append(rawLen);
            if (len != rawLen) out.append(" (using ").append(len).append(')');
            out.append('\n');

            byte[] data = new byte[len];
            int got = t.control(0xA1, 0x81, group << 8, XU_INDEX, data, len);
            if (got < 0) {
                out.append("  GET_CUR failed: ").append(got).append('\n');
            } else if (got == 0) {
                out.append("  (empty)\n");
            } else {
                appendHex(out, data, got);
                appendDec(out, cmd.id, data, got);
            }

            byte[] err = new byte[1];
            int er = t.control(0xA1, 0x81, 0x0600, XU_INDEX, err, 1);
            out.append("  err=").append(er >= 1 ? String.valueOf(err[0] & 0xFF)
                    : "GET failed " + er).append('\n');
        }
        return out.toString();
    }

    // ---- payload decoders (read-only; data is the raw GET_CUR payload) ----

    private static void appendDec(StringBuilder out, int id, byte[] data, int n) {
        String[] lines = decode(id, data, n);
        if (lines == null) {
            return;
        }
        for (String line : lines) {
            out.append("  dec ").append(line).append('\n');
        }
    }

    private static String[] decode(int id, byte[] d, int n) {
        switch (id) {
            case 2011: return decodeDeviceInfo(d, n);
            case 2018: return n >= 2 ? new String[]{"brightness=" + b(d, 1)} : null;
            case 2020: return n >= 2 ? new String[]{"contrast=" + b(d, 1)} : null;
            case 2026: return decodeEnhancement(d, n);
            case 2028: return decodeVideoAdjust(d, n);
            case 2030: return decodeThermoBasic(d, n);
            case 2032: return n >= 3 ? new String[]{"mode=" + b(d, 1)
                    + " roi=" + b(d, 2)} : null;
            case 2036: return decodeAlgVersion(d, n);
            case 2038: return n >= 2 ? new String[]{"codingType=" + b(d, 1)} : null;
            default: return null;
        }
    }

    private static String[] decodeDeviceInfo(byte[] d, int n) {
        if (n < 488) return null;
        return new String[]{
            "firmware=" + cstr(d, 0, 64),
            "encoder=" + cstr(d, 64, 64),
            "hardware=" + cstr(d, 128, 64),
            "deviceType=" + cstr(d, 192, 64),
            "protocol=" + cstr(d, 256, 4),
            "serial=" + cstr(d, 260, 64),
            "secondHardware=" + cstr(d, 324, 64),
            "moduleId=" + cstr(d, 388, 32),
            "deviceId=" + cstr(d, 420, 64),
            "assemble=" + b(d, 484) + " manufacturer=" + b(d, 485)
                    + " language=" + b(d, 486) + " deviceClass=" + b(d, 487),
        };
    }

    private static String[] decodeEnhancement(byte[] d, int n) {
        if (n < 25) return null;
        return new String[]{
            "noiseReduceMode=" + b(d, 1),
            "generalLevel=" + b(d, 2),
            "frameNoiseReduceLevel=" + b(d, 3),
            "interFrameNoiseReduceLevel=" + b(d, 4),
            "paletteMode=" + b(d, 5),
            "lseDetailEnabled=" + b(d, 6),
            "lseDetailLevel=" + b(d, 7),
            "wideTempMode=" + b(d, 8),
            "wideTempUpThreshold=" + u32(d, 9),
            "wideTempDownThreshold=" + u32(d, 13),
            "birdWatchingMode=" + b(d, 17),
            "highLightMode=" + b(d, 18),
            "highLightLevel=" + b(d, 19),
            "hookEdgeMode=" + b(d, 20),
            "hookEdgeLevel=" + b(d, 21),
            "wideTempWork=" + b(d, 22),
            "ispAgcMode=" + b(d, 23),
            "aiSuperResolution=" + b(d, 24),
        };
    }

    private static String[] decodeVideoAdjust(byte[] d, int n) {
        if (n < 30) return null;
        return new String[]{
            "flip=" + b(d, 1),
            "powerLineFrequencyMode=" + b(d, 2),
            "corridor=" + b(d, 3),
            "digitalZoom=" + b(d, 4),
            "cursor=" + b(d, 5),
            "cursorPointX=" + u32(d, 6),
            "cursorPointY=" + u32(d, 10),
            "badPointCursor=" + b(d, 14),
            "badPointCursorShiftMode=" + b(d, 15),
            "badCursorPointX=" + u32(d, 16),
            "badCursorPointY=" + u32(d, 20),
            "pointXShiftLeft=" + b(d, 24),
            "pointXShiftRight=" + b(d, 25),
            "pointYShiftUp=" + b(d, 26),
            "pointYShiftDown=" + b(d, 27),
            "deleteBadPoint=" + b(d, 28),
            "mappingStyle=" + b(d, 29),
        };
    }

    private static String[] decodeThermoBasic(byte[] d, int n) {
        if (n < 80) return null;
        String[] out = {
            "enabled=" + b(d, 1),
            "displayMaxTemperatureEnabled=" + b(d, 2),
            "displayMinTemperatureEnabled=" + b(d, 3),
            "displayAverageTemperatureEnabled=" + b(d, 4),
            "temperatureUnit=" + b(d, 5),
            "temperatureRange=" + b(d, 6),
            "calibrationCoefficientEnabled=" + b(d, 7),
            "calibrationCoefficient=" + u32(d, 8),
            "externalOpticsWindowCorrection=" + u32(d, 12),
            "emissivity=" + u32(d, 16),
            "distanceUnit=" + b(d, 20),
            "distance=" + u32(d, 21),
            "reflectiveEnable=" + b(d, 25),
            "reflectiveTemperature=" + u32(d, 26),
            "infoDisplayPosition=" + b(d, 30),
            "streamOverlay=" + b(d, 31),
            "alert=" + u32(d, 32),
            "alarm=" + u32(d, 36),
            "externalOpticsTransmit=" + u32(d, 40),
            "displayCenTempEnabled=" + b(d, 44),
            "backcolorEnabled=" + b(d, 45),
            "showAlarmColorEnabled=" + b(d, 46),
            "alarmType=" + b(d, 47),
            "alarmResult=" + b(d, 48),
            "autoDrift=" + b(d, 49),
            "sseCompensation=" + b(d, 50),
            "thermalRawData=" + b(d, 51),
            "temperatureRangeUpperLimit=" + u32(d, 52),
            "temperatureRangeLowerLimit=" + u32(d, 56),
            "temperatureRangeExcursionUpperLimit=" + u32(d, 60),
            "temperatureRangeExcursionLowerLimit=" + u32(d, 64),
            "temperatureRangeAutoChangedEnabled=" + b(d, 68),
            "atmosphericHumidity=" + u32(d, 69),
            "floatTransMode=" + b(d, 73),
            "shiftLength=" + b(d, 74),
            "environmentTemperatureEnable=" + b(d, 75),
            "environmentTemperature=" + u32(d, 76),
        };
        return out;
    }

    private static String[] decodeAlgVersion(byte[] d, int n) {
        if (n < 31) return null;
        String[] out = {"algVersion=" + cstr(d, 0, 64)};
        if (n >= 65) {
            out = append(out, "tail=" + b(d, 64));
        }
        return out;
    }

    // ---- payload byte helpers (bounds are guaranteed by the n checks above) ----

    private static int b(byte[] d, int i) {
        return (d[i] & 0xFF);
    }

    private static int u32(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8)
                | ((d[off + 2] & 0xFF) << 16) | ((d[off + 3] & 0xFF) << 24);
    }

    private static String cstr(byte[] d, int off, int max) {
        int len = Math.min(max, d.length - off);
        int end = 0;
        while (end < len && d[off + end] != 0) end++;
        return new String(d, off, end);
    }

    private static String[] append(String[] arr, String line) {
        String[] out = new String[arr.length + 1];
        System.arraycopy(arr, 0, out, 0, arr.length);
        out[arr.length] = line;
        return out;
    }

    private static void appendHex(StringBuilder out, byte[] data, int len) {
        out.append("  data ").append(len).append(" B:\n");
        for (int off = 0; off < len; off += 16) {
            out.append("    ").append(String.format("%04x: ", off));
            int end = Math.min(off + 16, len);
            for (int i = off; i < end; i++) {
                out.append(String.format("%02x", data[i] & 0xFF));
                if (i + 1 < end) out.append(i % 8 == 7 ? "  " : " ");
            }
            out.append('\n');
        }
    }

    private static String hex(byte[] b, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format("%02x", b[i] & 0xFF));
        }
        return sb.toString();
    }
}
