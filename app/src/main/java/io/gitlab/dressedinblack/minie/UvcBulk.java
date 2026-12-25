package io.gitlab.dressedinblack.minie;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Minimal UVC-over-bulk reader for HIKMICRO modules.
 *
 * <p>libuvc-based stacks fail on this family (UVC_ERROR_INVALID_MODE), so this
 * negotiates the stream with raw control transfers and reads the bulk endpoint
 * itself, stripping the 2..12-byte UVC payload headers.
 */
public final class UvcBulk implements Runnable {

    public interface Listener {
        void onStatus(String message);

        void onFrame(byte[] frame);

        void onError(String message);
    }

    public static final class Mode {
        public final int ifNum, formatIndex, frameIndex, width, height;
        public final long interval100ns;
        public final long defaultInterval100ns;

        Mode(int ifNum, int formatIndex, int frameIndex, int width, int height,
             long interval100ns, long defaultInterval100ns) {
            this.ifNum = ifNum;
            this.formatIndex = formatIndex;
            this.frameIndex = frameIndex;
            this.width = width;
            this.height = height;
            this.interval100ns = interval100ns;
            this.defaultInterval100ns = defaultInterval100ns;
        }

        public String describe() {
            return width + "x" + height + " @" + (interval100ns > 0 ? Math.round(1e7 / interval100ns) : "?") + "fps";
        }

        @Override
        public String toString() {
            return "if" + ifNum + " fmt" + formatIndex + " frame" + frameIndex + " " + describe();
        }
    }

    private static final int VS_CLASS = 14;   // USB_CLASS_VIDEO
    private static final int VS_SUBCLASS = 2; // VideoStreaming
    private static final String TAG = "MiniE/Uvc";

    private final UsbManager manager;
    private final UsbDevice device;
    private final Listener listener;

    private volatile UsbDeviceConnection connection;
    private UsbInterface iface;
    private UsbEndpoint endpoint;
    private Mode mode;
    private int frameBytes;
    private volatile boolean running;
    private volatile boolean closed;
    private Thread thread;

    public UvcBulk(UsbManager manager, UsbDevice device, Listener listener) {
        this.manager = manager;
        this.device = device;
        this.listener = listener;
    }

    /** Claims the streaming interface and commits the first frame. Blocking. */
    public synchronized boolean open() {
        if (closed) return false;
        iface = null;
        endpoint = null;
        connection = manager.openDevice(device);
        if (closed) {
            close();
            return false;
        }
        if (connection == null) {
            notifyError("Cannot open USB device");
            return false;
        }

        byte[] raw = connection.getRawDescriptors();
        hexdump(raw);
        List<Mode> modes = parseModes(raw);
        for (Mode m : modes) Log.d(TAG, "mode " + m);
        if (modes.isEmpty()) {
            notifyError("No uncompressed UVC frame descriptors found");
            close();
            return false;
        }
        Mode pick = choose(modes);
        if (pick == null) {
            notifyError("No 96x176 UVC mode on this camera");
            close();
            return false;
        }

        iface = findStreamingInterface(pick.ifNum);
        if (iface == null) {
            notifyError("No bulk UVC streaming endpoint on interface " + pick.ifNum
                    + " (device may be isochronous)");
            close();
            return false;
        }
        endpoint = bulkIn(iface);
        if (!connection.claimInterface(iface, true)) {
            notifyError("Cannot claim UVC streaming interface");
            close();
            return false;
        }
        if (closed) {
            close();
            return false;
        }
        if (!connection.setInterface(iface)) {
            notifyError("Cannot select UVC streaming alt setting "
                    + iface.getAlternateSetting());
            close();
            return false;
        }
        Log.d(TAG, "claim if" + iface.getId() + " alt=" + iface.getAlternateSetting()
                + " ep=0x" + Integer.toHexString(endpoint.getAddress())
                + " maxPkt=" + endpoint.getMaxPacketSize());

        if (!probe(pick)) {
            close();
            return false;
        }
        if (closed) {
            close();
            return false;
        }
        mode = pick;
        notifyStatus("Streaming " + pick.describe());
        return true;
    }

    private UsbInterface findStreamingInterface(int number) {
        UsbInterface best = null;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface itf = device.getInterface(i);
            if (itf.getId() != number) continue;
            if (itf.getInterfaceClass() != VS_CLASS || itf.getInterfaceSubclass() != VS_SUBCLASS) continue;
            if (bulkIn(itf) == null) continue;
            if (best == null || itf.getAlternateSetting() < best.getAlternateSetting()) best = itf;
        }
        return best;
    }

    private static UsbEndpoint bulkIn(UsbInterface itf) {
        for (int e = 0; e < itf.getEndpointCount(); e++) {
            UsbEndpoint ep = itf.getEndpoint(e);
            if (ep.getDirection() == UsbConstants.USB_DIR_IN
                    && ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) return ep;
        }
        return null;
    }

    /** Only 96x176 YUYV is MiniE data; another advertised mode would decode as noise. */
    private static Mode choose(List<Mode> modes) {
        for (Mode m : modes) if (m.width == 96 && m.height == 176) return m;
        return null;
    }

    private boolean probe(Mode m) {
        long interval = m.interval100ns;
        int r = setProbe(m, interval);
        if (r < 0 && m.defaultInterval100ns != interval) {
            Log.w(TAG, "probe rejected " + interval
                    + ", retrying default " + m.defaultInterval100ns);
            interval = m.defaultInterval100ns;
            r = setProbe(m, interval);
        }
        if (r < 0) {
            notifyError("UVC SET_CUR probe failed (" + r + ")");
            return false;
        }

        byte[] resp = new byte[34];
        int got = connection.controlTransfer(0xA1, 0x81, 0x0100, m.ifNum, resp, resp.length, 1000);
        byte[] fallback = new byte[26];
        fallback[0] = 0x01;
        fallback[2] = (byte) m.formatIndex;
        fallback[3] = (byte) m.frameIndex;
        putU32(fallback, 4, interval);
        byte[] commit = got >= 26 ? Arrays.copyOf(resp, got) : fallback;
        int c = connection.controlTransfer(0x21, 0x01, 0x0200, m.ifNum, commit, commit.length, 1000);
        if (c < 0) {
            notifyError("UVC COMMIT failed (" + c + ")");
            return false;
        }

        // dwMaxVideoFrameSize is a buffer bound, not the frame length: the MiniE
        // streams uncompressed YUYV, so every frame is exactly w*h*2 bytes.
        long maxFrame = u32(resp, 18);
        frameBytes = m.width * m.height * 2;
        Log.d(TAG, "probe got=" + got + " maxFrame=" + maxFrame
                + " maxPayload=" + u32(resp, 22) + " interval=" + u32(resp, 4)
                + " -> frameBytes=" + frameBytes);
        return true;
    }

    private int setProbe(Mode m, long interval100ns) {
        byte[] ctrl = new byte[34];
        ctrl[0] = 0x01; // bmHint: keep dwFrameInterval from the probe
        ctrl[2] = (byte) m.formatIndex;
        ctrl[3] = (byte) m.frameIndex;
        putU32(ctrl, 4, interval100ns);
        int r = connection.controlTransfer(0x21, 0x01, 0x0100, m.ifNum, ctrl, 26, 1000);
        if (r < 0) r = connection.controlTransfer(0x21, 0x01, 0x0100, m.ifNum, ctrl, 34, 1000);
        return r;
    }

    /** Read-only XU diagnostics. Blocks: call from a worker thread while streaming. */
    public String readXuiInfo() {
        UsbDeviceConnection c = connection;
        if (c == null) return "Camera is not connected";
        try {
            return XuiReadback.read((requestType, request, value, index, data, length) ->
                    c.controlTransfer(requestType, request, value, index, data, length, 1000));
        } catch (RuntimeException e) {
            return "XU read failed: " + e;
        }
    }

    public void start() {
        if (closed || mode == null || running) return;
        running = true;
        thread = new Thread(this, "uvc-reader");
        thread.start();
    }

    @Override
    public void run() {
        byte[] chunk = new byte[65536];
        UvcFrameAssembler assembler = new UvcFrameAssembler(frameBytes,
                new UvcFrameAssembler.Reporter() {
                    @Override
                    public void debug(String message) {
                        Log.d(TAG, message);
                    }

                    @Override
                    public void warn(String message) {
                        Log.w(TAG, message);
                    }
                });
        int reads = 0;
        long lastRead = System.currentTimeMillis();
        try {
            while (running && !closed) {
                int n = connection.bulkTransfer(endpoint, chunk, chunk.length, 1000);
                if (reads++ < 10) Log.d(TAG, "read n=" + n);
                if (n < 0) {
                    if (System.currentTimeMillis() - lastRead > 5000) {
                        notifyError("USB reads failing for 5 s, stopping");
                        break;
                    }
                    sleep(5);
                    continue;
                }
                lastRead = System.currentTimeMillis();
                byte[] frame = assembler.feed(chunk, n);
                if (frame != null) {
                    if (assembler.frames() % 25 == 0) {
                        Log.d(TAG, "frame " + assembler.frames());
                    }
                    notifyFrame(frame);
                }
            }
        } finally {
            Log.d(TAG, "reader stopped after " + assembler.frames() + " frames, "
                    + assembler.eofs() + " eofs");
            closeConnection();
        }
    }

    // A replaced stream must not deliver callbacks into its successor's UI.
    private void notifyStatus(String message) { if (!closed) listener.onStatus(message); }
    private void notifyError(String message) { if (!closed) listener.onError(message); }
    private void notifyFrame(byte[] frame) { if (!closed) listener.onFrame(frame); }

    public void close() {
        // Suppress callbacks first, even when close is called from the UI thread.
        closed = true;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            new Thread(this::finishClose, "uvc-close").start();
            return;
        }
        finishClose();
    }

    private void finishClose() {
        Thread t;
        synchronized (this) {
            running = false;
            t = thread;
            thread = null;
        }
        if (t != null) {
            t.interrupt();
            try {
                t.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (t == null || !t.isAlive()) {
            closeConnection();
        } else {
            // Never close a descriptor the reader may still be using: it closes
            // it in its own finally once the in-flight transfer returns.
            Log.w(TAG, "reader still alive, leaving the close to it");
        }
    }

    private synchronized void closeConnection() {
        if (connection == null) return;
        if (iface != null) connection.releaseInterface(iface);
        connection.close();
        connection = null;
    }

    private static List<Mode> parseModes(byte[] raw) {
        List<Mode> modes = new ArrayList<>();
        if (raw == null) return modes;
        int vsIfNum = -1;
        int formatIndex = -1;
        boolean yuy2 = false;
        int i = 0;
        while (i + 1 < raw.length) {
            int len = raw[i] & 0xFF;
            if (len < 2) break;
            int end = Math.min(i + len, raw.length);
            int type = raw[i + 1] & 0xFF;
            if (type == 0x04 && len >= 9) { // INTERFACE
                boolean vs = (raw[i + 5] & 0xFF) == VS_CLASS
                        && (raw[i + 6] & 0xFF) == VS_SUBCLASS;
                vsIfNum = vs ? (raw[i + 2] & 0xFF) : -1;
                formatIndex = -1;
                yuy2 = false;
                Log.d(TAG, "iface if" + (raw[i + 2] & 0xFF) + " alt" + (raw[i + 3] & 0xFF)
                        + " class" + (raw[i + 5] & 0xFF) + "/" + (raw[i + 6] & 0xFF)
                        + " eps" + (raw[i + 4] & 0xFF));
            } else if (vsIfNum >= 0 && type == 0x24 && len >= 4) { // CS_INTERFACE
                int subtype = raw[i + 2] & 0xFF;
                if (subtype == 0x04 && len >= 5) {
                    formatIndex = raw[i + 3] & 0xFF;
                    // "YUY2" in little-endian GUID form; NV12 and friends decode as noise.
                    yuy2 = len >= 9 && raw[i + 5] == 'Y' && raw[i + 6] == 'U'
                            && raw[i + 7] == 'Y' && raw[i + 8] == '2';
                    Log.d(TAG, "  fmt" + formatIndex + " subtype4 guid=" + guid(raw, i + 5, len));
                } else if (subtype == 0x05 && formatIndex >= 0 && len >= 26) {
                    int frameIndex = raw[i + 3] & 0xFF;
                    int w = u16(raw, i + 5);
                    int h = u16(raw, i + 7);
                    long defaultInterval = u32(raw, i + 21);
                    long fastest = fastestInterval(raw, i, end);
                    if (yuy2 && w > 0 && h > 0) {
                        modes.add(new Mode(vsIfNum, formatIndex, frameIndex, w, h,
                                fastest != 0 ? fastest : defaultInterval, defaultInterval));
                    }
                }
            }
            i = end;
        }
        return modes;
    }

    /** Smallest dwFrameInterval (fastest fps) advertised by a UVC 1.1 frame descriptor. */
    private static long fastestInterval(byte[] b, int off, int end) {
        int type = b[off + 25] & 0xFF;
        long best = 0;
        if (type == 0) { // continuous: min, max, step
            best = u32(b, off + 26);
        } else {
            for (int k = 0; k < type && off + 30 + 4 * k <= end; k++) {
                long iv = u32(b, off + 26 + 4 * k);
                if (iv > 0 && (best == 0 || iv < best)) best = iv;
            }
        }
        return best;
    }

    private static String guid(byte[] b, int off, int len) {
        if (len < 21) return "?";
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < 16; k++) sb.append(String.format("%02x", b[off + k]));
        return sb.toString();
    }

    private static void hexdump(byte[] raw) {
        if (raw == null) return;
        for (int off = 0; off < Math.min(raw.length, 768); off += 64) {
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < 64 && off + k < raw.length; k++) {
                sb.append(String.format("%02x", raw[off + k]));
            }
            Log.d(TAG, "desc " + off + ": " + sb);
        }
    }

    private static long u32(byte[] b, int off) {
        if (off + 4 > b.length) return 0;
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static int u16(byte[] b, int off) {
        if (off + 2 > b.length) return 0;
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static void putU32(byte[] b, int off, long v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
