package io.gitlab.dressedinblack.minie;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class MainActivity extends Activity implements UvcBulk.Listener {

    private static final String TAG = "MiniE/App";
    private static final String ACTION_USB_PERMISSION = "io.gitlab.dressedinblack.minie.USB_PERMISSION";
    private static final int VENDOR_ID = 0x2BDF;
    private static final int REQ_CAMERA = 1;

    private ThermalView view;
    private TextView measurements;
    private TextView status;
    private String tapText;
    private Palettes palettes;
    private Enhance enhance;
    private Button enhanceButton, centerButton, rawButton, saveButton, imageButton, measureButton;
    private int paletteIndex;
    private int rotation = 1;
    private volatile boolean frozen;
    private boolean showCenter;
    private volatile int frames;
    private int badFrames;
    private long fpsSince;
    private int fpsCount;
    private volatile float fps;
    private long shownSince;
    private int shownCount;
    private volatile float shownFps;
    private volatile UvcBulk uvc;
    private BroadcastReceiver usbReceiver;
    private final AtomicReference<MinieFrame> pending = new AtomicReference<>();
    private final AtomicBoolean enhancing = new AtomicBoolean();
    private ExecutorService pipeline;
    private SharedPreferences prefs;
    private Radiometry.Settings radiometry;
    private boolean mock;
    private volatile Thread mockThread;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        palettes = new Palettes(this);
        enhance = new Enhance(getAssets());
        prefs = getSharedPreferences("radiometry", MODE_PRIVATE);
        radiometry = loadRadiometry();
        mock = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && getIntent().getBooleanExtra("mock", false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101010);

        TextView header = new TextView(this);
        header.setText(getString(R.string.app_title));
        header.setTextColor(0xFFF2F2F2);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        header.setTypeface(null, Typeface.BOLD);
        header.setPadding(dp(16), dp(12), dp(16), dp(4));
        ViewCompat.setAccessibilityHeading(header, true);
        root.addView(header);

        view = new ThermalView(this, null);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        view.setOnPixelTap((x, y) -> {
            MinieFrame f = view.frame();
            if (f != null) {
                float t = Radiometry.correct(f.tempAt(x, y), radiometry);
                tapText = Float.isNaN(t) ? "tap " + px(x, y) + " · no telemetry"
                        : "tap " + px(x, y) + " " + ThermalView.fmt(t);
                measurements.setText(measureText());
                if (!frozen) updateStatus(f);
            }
        });
        view.setOnMarkerRemoved(() -> {
            tapText = null;
            MinieFrame f = view.frame();
            if (f != null) {
                measurements.setText(measureText());
                if (!frozen) updateStatus(f);
            }
        });

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(12), dp(4), dp(12), dp(4));
        Button paletteButton = button("Palette", false, v -> cyclePalette());
        paletteButton.setOnLongClickListener(v -> {
            showPaletteMenu(paletteButton);
            return true;
        });
        row.addView(paletteButton);
        row.addView(button("Freeze", false, v -> toggleFreeze()));
        saveButton = button("Save", true, v -> savePng());
        row.addView(saveButton);
        rawButton = button("Raw", false, v -> {
            enhance.raw = !enhance.raw;
            reprocess();
        });
        row.addView(rawButton);

        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.CENTER);
        row2.setPadding(dp(12), dp(0), dp(12), dp(4));
        imageButton = button("View", false, v -> showImageMenu());
        row2.addView(imageButton);
        enhanceButton = button("Enhance", false, v -> showEnhanceMenu());
        row2.addView(enhanceButton);
        centerButton = button("Center", false, v -> {
            showCenter = !showCenter;
            view.setShowCenter(showCenter);
            updateButtons();
        });
        row2.addView(centerButton);
        measureButton = button("Measure", false, v -> showMeasureMenu());
        row2.addView(measureButton);

        measurements = new TextView(this);
        measurements.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        measurements.setTextColor(0xFFF2F2F2);
        measurements.setLines(2);
        measurements.setEllipsize(TextUtils.TruncateAt.END);
        measurements.setPadding(dp(16), dp(8), dp(16), dp(2));
        measurements.setFontFeatureSettings("tnum");

        status = new TextView(this);
        status.setText(getString(R.string.status_checking));
        // One line, always: a wrapped status steals height from the weighted
        // image above it and visibly shoves the picture up as flags come/go.
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setTextColor(0xFF8D8D8D);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setPadding(dp(16), dp(2), dp(16), dp(12));
        // Keep the status line clear of the gesture bar (insets are consumed by the decor pre-API 30).
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.bottomMargin = dp(28);
        status.setLayoutParams(statusLp);
        status.setFontFeatureSettings("tnum");

        root.addView(view);
        root.addView(measurements);
        root.addView(row);
        root.addView(row2);
        root.addView(status);
        setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            // Gesture nav reports a 0 bottom inset while the bar still overlays
            // the status line; keep a minimum clearance so it stays readable.
            int bottom = Math.max(bars.bottom, dp(28));
            v.setPadding(bars.left, bars.top, bars.right, bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        if (savedInstanceState != null) {
            paletteIndex = savedInstanceState.getInt("palette", 0);
            rotation = savedInstanceState.getInt("rotation", rotation);
            showCenter = savedInstanceState.getBoolean("center", false);
            enhance.smooth = savedInstanceState.getBoolean("smooth", enhance.smooth);
            enhance.claheOn = savedInstanceState.getBoolean("clahe", enhance.claheOn);
            enhance.sharp = savedInstanceState.getBoolean("sharp", enhance.sharp);
            enhance.raw = savedInstanceState.getBoolean("raw", enhance.raw);
            enhance.scale = savedInstanceState.getInt("scale", enhance.scale);
            enhance.levelLocked = savedInstanceState.getBoolean("levelLocked", false);
            enhance.levelLo = savedInstanceState.getInt("levelLo", enhance.levelLo);
            enhance.levelHi = savedInstanceState.getInt("levelHi", enhance.levelHi);
            if (enhance.levelLocked && enhance.levelHi <= enhance.levelLo) enhance.levelLocked = false;
            view.setFlipH(savedInstanceState.getBoolean("flipH", view.getFlipH()));
            view.setFlipV(savedInstanceState.getBoolean("flipV", false));
            view.setIsotherm(savedInstanceState.getBoolean("isothermOn", false),
                    savedInstanceState.getFloat("isothermTempC", view.getIsothermTempC()));
        }
        pipeline = Executors.newSingleThreadExecutor(r -> new Thread(r, "minie-enhance"));
        view.setRadiometry(radiometry);
        view.setPalette(palettes.get(paletteIndex));
        view.setRotation(rotation);
        view.setShowCenter(showCenter);
        updateButtons();

        registerUsbReceiver();
        if (mock) {
            startMock();
        } else if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        } else {
            connect();
        }
    }

    private Button button(String text, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setAllCaps(false);
        b.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(lp);
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(8));
        int base = primary ? 0xFFFFB74D : 0xFF1C1C1C;
        int highlighted = primary ? 0xFFE0A040 : 0xFF2B2B2B;
        background.setColor(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_pressed},
                        new int[]{android.R.attr.state_focused}, new int[]{}},
                new int[]{highlighted, highlighted, base}));
        b.setBackground(background);
        b.setTextColor(ColorStateList.valueOf(primary ? 0xFF1A1208 : 0xFFF2F2F2));
        b.setOnClickListener(l);
        return b;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_CAMERA) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            connect();
        } else {
            status.setText(getString(R.string.status_camera_permission));
        }
    }

    private void registerUsbReceiver() {
        usbReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (ACTION_USB_PERMISSION.equals(action)) {
                    Bundle extras = intent.getExtras();
                    boolean granted = extras != null
                            && extras.getBoolean(UsbManager.EXTRA_PERMISSION_GRANTED);
                    UsbDevice device = extras == null ? null
                            : (UsbDevice) extras.get(UsbManager.EXTRA_DEVICE);
                    if (granted && device != null) {
                        startStream(device);
                    } else {
                        status.setText(getString(R.string.status_usb_permission_denied));
                    }
                    return;
                }
                UsbDevice device;
                if (Build.VERSION.SDK_INT >= 33) {
                    device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
                } else {
                    device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                }
                if (device == null || !isCamera(device)) return;
                if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                    stopStream();
                    status.setText(getString(R.string.status_no_device));
                } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)
                        && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    connect();
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private void unregisterUsbReceiver() {
        if (usbReceiver == null) return;
        unregisterReceiver(usbReceiver);
        usbReceiver = null;
    }

    private void connect() {
        if (mock) {
            if (mockThread == null) startMock();
            return;
        }
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        UsbDevice device = findCamera(manager);
        if (device == null) {
            status.setText(getString(R.string.status_no_camera));
            return;
        }
        if (manager.hasPermission(device)) {
            startStream(device);
            return;
        }
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(this, 0,
                new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName()), flags);
        status.setText(getString(R.string.status_requesting_usb));
        manager.requestPermission(device, pi);
    }

    /** Accepts only the MiniE vendor: frame bytes decode as this sensor alone. */
    private static UsbDevice findCamera(UsbManager manager) {
        for (UsbDevice d : manager.getDeviceList().values()) {
            if (d.getVendorId() == VENDOR_ID && isCamera(d)) return d;
        }
        return null;
    }

    private static boolean isCamera(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            if (d.getInterface(i).getInterfaceClass() == 14
                    && d.getInterface(i).getInterfaceSubclass() == 2) return true;
        }
        return false;
    }

    private void startMock() {
        stopStream();
        enhance.reset();
        status.setText("Mock frame");
        byte[] raw = MockFrame.raw();
        Thread t = new Thread(() -> {
            while (mockThread == Thread.currentThread()) {
                onFrame(raw);
                try {
                    Thread.sleep(40);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "minie-mock");
        mockThread = t;
        t.start();
    }

    private void startStream(UsbDevice device) {
        stopStream();
        enhance.reset();
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        UvcBulk bulk = new UvcBulk(manager, device, this);
        uvc = bulk;
        status.setText(getString(R.string.status_opening, device.getProductName()));
        new Thread(() -> {
            if (!bulk.open()) {
                if (uvc == bulk) uvc = null;
                return;
            }
            bulk.start();
        }, "uvc-open").start();
    }

    private void stopStream() {
        Thread mock = mockThread;
        mockThread = null;
        if (mock != null) mock.interrupt();
        UvcBulk old = uvc;
        uvc = null;
        pending.set(null);
        shownFps = 0;
        shownSince = 0;
        shownCount = 0;
        if (old != null) old.close();
    }

    @Override
    public void onStatus(String message) {
        UvcBulk src = uvc;
        runOnUiThread(() -> {
            if (src != null && uvc == src) status.setText(message);
        });
    }

    @Override
    public void onFrame(byte[] data) {
        if (frozen || (uvc == null && mockThread == null)) return;
        MinieFrame f;
        try {
            f = MinieFrame.decode(data);
        } catch (IllegalArgumentException e) {
            if (++badFrames % 50 == 1) {
                runOnUiThread(() -> {
                    if (uvc != null) status.setText(getString(R.string.status_bad_frame, e.getMessage()));
                });
            }
            return;
        }
        frames++;
        long now = System.currentTimeMillis();
        if (fpsSince == 0) fpsSince = now;
        if (now - fpsSince >= 1000) {
            fps = fpsCount * 1000f / (now - fpsSince);
            fpsCount = 0;
            fpsSince = now;
        }
        fpsCount++;
        if (!f.hasSpots && frames % 50 == 0) {
            Log.w(TAG, "no telemetry tail=" + Arrays.toString(f.tail)
                    + " min=" + f.min + " max=" + f.max
                    + " c0=" + f.counts[0] + " cMid=" + f.counts[MinieFrame.COUNTS / 2]
                    + " cLast=" + f.counts[MinieFrame.COUNTS - 1]);
        }
        submit(f);
    }

    /** Latest frame wins, so the USB reader never waits on SuperIR. */
    private void submit(MinieFrame f) {
        pending.set(f);
        if (!enhancing.compareAndSet(false, true)) return;
        try {
            pipeline.execute(this::drain);
        } catch (RejectedExecutionException e) {
            enhancing.set(false);
        }
    }

    private void drain() {
        while (true) {
            MinieFrame f = pending.getAndSet(null);
            if (f == null) {
                enhancing.set(false);
                if (pending.get() == null || !enhancing.compareAndSet(false, true)) return;
                continue;
            }
            byte[] enhanced;
            int[] pixels;
            int[] histogram;
            try {
                enhanced = enhance.process(f);
                // Colourise + histogram here, not on the UI thread.
                pixels = view.colorizeFrame(enhanced);
                histogram = ThermalView.histogramOf(enhanced);
            } catch (RuntimeException e) {
                Log.e(TAG, "enhance failed", e);
                continue;
            }
            int shot = frames;
            runOnUiThread(() -> {
                // A frozen view holds its own frame and has no stream (onPause closed it).
                if (uvc == null && mockThread == null && !frozen) return;
                view.setRendered(f, enhanced, pixels, histogram);
                long now = System.currentTimeMillis();
                if (shownSince == 0) shownSince = now;
                shownCount++;
                if (now - shownSince >= 1000) {
                    shownFps = shownCount * 1000f / (now - shownSince);
                    shownCount = 0;
                    shownSince = now;
                }
                if (shot % 5 == 0) {
                    measurements.setText(measureText());
                    updateStatus(f);
                }
            });
        }
    }

    @Override
    public void onError(String message) {
        UvcBulk src = uvc;
        runOnUiThread(() -> {
            if (src == null || uvc != src) return;
            stopStream();
            status.setText(message);
        });
    }

    private String statusText(MinieFrame f) {
        // read/display fps: the reader can run at 25 while SR throttles what renders.
        String rate = fps > 0 ? String.format(Locale.ROOT, "%.1f", fps) : "--";
        if (shownFps > 0) rate += "/" + String.format(Locale.ROOT, "%.1f", shownFps);
        return palettes.get(paletteIndex).name + " · " + frames + "f · " + rate + "fps";
    }

    private String measureText() {
        if (tapText != null) return tapText;
        MinieFrame f = view.frame();
        if (f == null) return "";
        if (!f.hasSpots) return "no telemetry";
        byte[] g = Enhance.gray(f);
        float mean = 0;
        for (int i = 0; i < g.length; i++) mean += g[i] & 0xFF;
        mean /= g.length;

        float tempMin = f.coldC;
        float tempMax = f.hotC;
        if (!Float.isNaN(f.tempMin)) tempMin = f.tempMin;
        if (!Float.isNaN(f.tempMax)) tempMax = f.tempMax;
        tempMin = Radiometry.correct(tempMin, radiometry);
        tempMax = Radiometry.correct(tempMax, radiometry);
        float tMean = tempMin + (mean / 255f) * (tempMax - tempMin);

        return String.format(Locale.US, "mean %.1f°C", tMean);
    }

    private void updateStatus(MinieFrame f) {
        if (!frozen) status.setText(getString(R.string.status_footer, statusText(f), flags()));
    }

    private String flags() {
        StringBuilder sb = new StringBuilder();
        if (!enhance.available()) sb.append(" · no OpenCV");
        if (mock) sb.append(" · MOCK");
        if (enhance.raw) {
            sb.append(" · RAW");
        } else {
            if (enhance.smooth) sb.append(" · EMA");
            if (enhance.claheOn) sb.append(" · CLAHE");
            if (enhance.sharp) sb.append(" · sharp");
            if (enhance.scale > 1) sb.append(" · SR").append(enhance.scale).append('x');
            if (view.getFlipH()) sb.append(" · FlipH");
            if (view.getFlipV()) sb.append(" · FlipV");
            if (enhance.srError() != null) sb.append(" · SR failed");
            if (enhance.levelLocked) sb.append(" · L/S").append(enhance.levelLo).append('-').append(enhance.levelHi);
        }
        if (view.isIsothermApplied()) sb.append(" · ISO").append(ThermalView.fmt(view.getIsothermTempC()));
        return sb.toString();
    }

    private void updateButtons() {
        boolean enhanceOn = enhance.smooth || enhance.claheOn || enhance.sharp || enhance.scale > 1;
        enhanceButton.setText(getString(R.string.btn_enhance));
        enhanceButton.setTextColor(toggleColor(enhanceOn));
        enhanceButton.setBackground(toggleBg(enhanceOn));
        boolean imageOn = rotation != 0 || view.getFlipH() || view.getFlipV()
                || enhance.levelLocked || view.isIsothermOn();
        imageButton.setText(getString(R.string.btn_view));
        imageButton.setTextColor(toggleColor(imageOn));
        imageButton.setBackground(toggleBg(imageOn));
        rawButton.setText(getString(R.string.btn_raw));
        rawButton.setTextColor(toggleColor(enhance.raw));
        rawButton.setBackground(toggleBg(enhance.raw));
        ViewCompat.setStateDescription(rawButton, enhance.raw ? "On" : "Off");
        centerButton.setText(getString(R.string.btn_center));
        centerButton.setTextColor(toggleColor(showCenter));
        centerButton.setBackground(toggleBg(showCenter));
        ViewCompat.setStateDescription(centerButton, showCenter ? "On" : "Off");
        measureButton.setTextColor(toggleColor(radiometry.enabled));
        measureButton.setBackground(toggleBg(radiometry.enabled));
    }

    private GradientDrawable toggleBg(boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(8));
        int base = active ? 0xFF4A3418 : 0xFF1C1C1C;
        int hi = active ? 0xFF5C431F : 0xFF2B2B2B;
        bg.setColor(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_pressed},
                        new int[]{android.R.attr.state_focused}, new int[]{}},
                new int[]{hi, hi, base}));
        return bg;
    }

    private void showEnhanceMenu() {
        PopupMenu popup = new PopupMenu(new ContextThemeWrapper(this, R.style.MiniEPopup), enhanceButton);
        Menu menu = popup.getMenu();
        menu.add(0, 1, 0, "EMA: " + (enhance.smooth ? "on" : "off"));
        menu.add(0, 2, 1, "Sharp: " + (enhance.sharp ? "on" : "off"));
        menu.add(0, 3, 2, "SuperIR: " + (enhance.scale > 1 ? enhance.scale + "x" : "off"));
        menu.add(0, 4, 3, "CLAHE: " + (enhance.claheOn ? "on" : "off"));
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    enhance.smooth = !enhance.smooth;
                    enhance.reset();
                    reprocess();
                    break;
                case 2:
                    enhance.sharp = !enhance.sharp;
                    reprocess();
                    break;
                case 3:
                    enhance.scale = enhance.scale == 1 ? 2 : enhance.scale == 2 ? 4 : 1;
                    enhance.reset();
                    reprocess();
                    break;
                case 4:
                    enhance.claheOn = !enhance.claheOn;
                    reprocess();
                    break;
                default:
                    return false;
            }
            return true;
        });
        popup.show();
    }

    private void showMeasureMenu() {
        PopupMenu popup = new PopupMenu(new ContextThemeWrapper(this, R.style.MiniEPopup), measureButton);
        Menu menu = popup.getMenu();
        menu.add(0, 1, 0, "Correction: " + (radiometry.enabled ? "on" : "off"));
        menu.add(0, 2, 1, "Emissivity: " + String.format(Locale.US, "%.2f", radiometry.emissivity));
        menu.add(0, 3, 2, "Reflected: " + String.format(Locale.US, "%.1f\u00b0C", radiometry.reflectedC));
        menu.add(0, 4, 3, "Distance: " + String.format(Locale.US, "%.1f m", radiometry.distanceM));
        menu.add(0, 5, 4, "Humidity: " + Math.round(radiometry.humidity * 100) + "%");
        menu.add(0, 6, 5, "Offset: " + String.format(Locale.US, "%+.1f\u00b0C", radiometry.offsetC));
        menu.add(0, 7, 6, "Reset Offset");
        menu.add(0, 8, 7, "Export CSV");
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    radiometry.enabled = !radiometry.enabled;
                    onRadiometryChanged();
                    break;
                case 2:
                    emissivityDialog();
                    break;
                case 3:
                    numberDialog("Reflected temperature (\u00b0C)", radiometry.reflectedC, -40f, 200f,
                            v -> { radiometry.reflectedC = v; onRadiometryChanged(); });
                    break;
                case 4:
                    numberDialog("Distance (m)", radiometry.distanceM, 0f, 100f,
                            v -> { radiometry.distanceM = v; onRadiometryChanged(); });
                    break;
                case 5:
                    numberDialog("Humidity (0-100 %)", radiometry.humidity * 100f, 0f, 100f,
                            v -> { radiometry.humidity = v / 100f; onRadiometryChanged(); });
                    break;
                case 6:
                    calibrateDialog();
                    break;
                case 7:
                    radiometry.offsetC = 0f;
                    onRadiometryChanged();
                    break;
                case 8:
                    exportCsv();
                    break;
                default:
                    return false;
            }
            return true;
        });
        popup.show();
    }

    private void emissivityDialog() {
        String[] labels = {"Matte tape 0.95", "Skin 0.98", "Oxidized metal 0.80",
                "Solder / copper 0.15", "Custom\u2026"};
        float[] values = {0.95f, 0.98f, 0.80f, 0.15f, -1f};
        new AlertDialog.Builder(this)
                .setTitle("Emissivity")
                .setItems(labels, (d, which) -> {
                    if (values[which] < 0) {
                        numberDialog("Emissivity (0.01-1.00)", radiometry.emissivity, 0.01f, 1f,
                                v -> { radiometry.emissivity = v; onRadiometryChanged(); });
                    } else {
                        radiometry.emissivity = values[which];
                        onRadiometryChanged();
                    }
                })
                .show();
    }

    private void numberDialog(String title, float value, float min, float max,
                              java.util.function.Consumer<Float> apply) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setText(String.format(Locale.US, "%.2f", value));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("OK", (d, w) -> {
                    try {
                        float v = Float.parseFloat(input.getText().toString().trim());
                        apply.accept(Math.max(min, Math.min(max, v)));
                    } catch (NumberFormatException e) {
                        toast("Not a number");
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void calibrateDialog() {
        MinieFrame f = view.frame();
        if (f == null || Float.isNaN(f.centerC)) {
            toast("No centre reading");
            return;
        }
        // Show the RAW firmware centre temperature (no offset applied) so the
        // user calibrates against what the sensor actually reports, not an
        // already-shifted value. Offset is set directly, not accumulated, so
        // repeated calibrations with noisy readings cannot drift it crazy.
        float rawCenterC = f.centerC;
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setText(String.format(Locale.US, "%.1f", rawCenterC));
        new AlertDialog.Builder(this)
                .setTitle("Offset calibration")
                .setMessage("Centre reads " + String.format(Locale.US, "%.1f\u00b0C", rawCenterC)
                        + " raw. Enter the true temperature of that point.")
                .setView(input)
                .setPositiveButton("OK", (d, w) -> {
                    try {
                        float trueC = Float.parseFloat(input.getText().toString().trim());
                        radiometry.offsetC = trueC - rawCenterC;
                        onRadiometryChanged();
                    } catch (NumberFormatException e) {
                        toast("Not a number");
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private Radiometry.Settings loadRadiometry() {
        Radiometry.Settings s = new Radiometry.Settings();
        s.enabled = prefs.getBoolean("enabled", s.enabled);
        s.emissivity = prefs.getFloat("emissivity", s.emissivity);
        s.reflectedC = prefs.getFloat("reflected", s.reflectedC);
        s.distanceM = prefs.getFloat("distance", s.distanceM);
        s.humidity = prefs.getFloat("humidity", s.humidity);
        s.offsetC = prefs.getFloat("offset", s.offsetC);
        return s;
    }

    private void saveRadiometry() {
        prefs.edit()
                .putBoolean("enabled", radiometry.enabled)
                .putFloat("emissivity", radiometry.emissivity)
                .putFloat("reflected", radiometry.reflectedC)
                .putFloat("distance", radiometry.distanceM)
                .putFloat("humidity", radiometry.humidity)
                .putFloat("offset", radiometry.offsetC)
                .apply();
    }

    private void onRadiometryChanged() {
        saveRadiometry();
        updateButtons();
        view.setRadiometry(radiometry);
        MinieFrame f = view.frame();
        if (f != null) {
            measurements.setText(measureText());
            if (!frozen) updateStatus(f);
        }
    }

    private void showImageMenu() {
        PopupMenu popup = new PopupMenu(new ContextThemeWrapper(this, R.style.MiniEPopup), imageButton);
        Menu menu = popup.getMenu();
        menu.add(0, 1, 0, "Rotate: " + (rotation == 0 ? "0°" : rotation == 1 ? "90°" : rotation == 2 ? "180°" : "270°"));
        menu.add(0, 2, 1, "Flip H: " + (view.getFlipH() ? "on" : "off"));
        menu.add(0, 3, 2, "Flip V: " + (view.getFlipV() ? "on" : "off"));
        menu.add(0, 4, 3, "Level/Span: " + (enhance.levelLocked ? "on" : "off"));
        menu.add(0, 5, 4, "Isotherm: " + (view.isIsothermOn() ? "on" : "off"));
        menu.add(0, 6, 5, "Camera info");
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    rotation = (rotation + 1) % 4;
                    view.setRotation(rotation);
                    updateButtons();
                    reprocess();
                    break;
                case 2:
                    view.setFlipH(!view.getFlipH());
                    reprocess();
                    break;
                case 3:
                    view.setFlipV(!view.getFlipV());
                    reprocess();
                    break;
                case 4:
                    if (!enhance.levelLocked) {
                        showLevelSpanDialog();
                    } else {
                        enhance.levelLocked = false;
                        reprocess();
                    }
                    break;
                case 5:
                    view.setIsotherm(!view.isIsothermOn(), view.getIsothermTempC());
                    if (view.isIsothermOn()) showIsothermDialog();
                    reprocess();
                    break;
                case 6:
                    showCameraInfo();
                    break;
                default:
                    return false;
            }
            return true;
        });
        popup.show();
    }

    private void showLevelSpanDialog() {
        MinieFrame f = view.frame();
        int defLo = f != null ? f.min : 0;
        int defHi = f != null ? f.max : 6000;
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(16), dp(8), dp(16), dp(8));
        EditText loIn = new EditText(this);
        loIn.setInputType(InputType.TYPE_CLASS_NUMBER);
        loIn.setText(String.valueOf(defLo));
        EditText hiIn = new EditText(this);
        hiIn.setInputType(InputType.TYPE_CLASS_NUMBER);
        hiIn.setText(String.valueOf(defHi));
        container.addView(loIn);
        container.addView(hiIn);
        new AlertDialog.Builder(this)
                .setTitle("Level / Span (counts)")
                .setMessage("Fixed display range: counts below min map to cold, above max to hot.")
                .setView(container)
                .setPositiveButton("OK", (d, w) -> {
                    try {
                        int lo = Integer.parseInt(loIn.getText().toString().trim());
                        int hi = Integer.parseInt(hiIn.getText().toString().trim());
                        if (hi <= lo) {
                            toast("Max must be greater than min");
                            return;
                        }
                        enhance.setLevelSpan(true, lo, hi);
                        reprocess();
                    } catch (NumberFormatException e) {
                        toast("Not a number");
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showIsothermDialog() {
        MinieFrame f = view.frame();
        float def = f != null && !Float.isNaN(f.tempMax) ? Radiometry.correct(f.tempMax, radiometry) : 40f;
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setText(String.format(Locale.US, "%.1f", def));
        new AlertDialog.Builder(this)
                .setTitle("Isotherm threshold (\u00b0C)")
                .setMessage("Highlight pixels at or above this temperature.")
                .setView(input)
                .setPositiveButton("OK", (d, w) -> {
                    try {
                        float v = Float.parseFloat(input.getText().toString().trim());
                        view.setIsotherm(true, v);
                        reprocess();
                    } catch (NumberFormatException e) {
                        toast("Not a number");
                        view.setIsotherm(false, view.getIsothermTempC());
                    }
                })
                .setNegativeButton("Cancel", (d, w) -> view.setIsotherm(false, view.getIsothermTempC()))
                .show();
    }

    private void showCameraInfo() {
        UvcBulk bulk = uvc;
        if (bulk == null) {
            toast("Camera not streaming");
            return;
        }
        toast("Reading camera info…");
        new Thread(() -> {
            String report = bulk.readXuiInfo();
            Log.d(TAG, "XU readback:\n" + report);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this)
                        .setTitle("Camera info")
                        .setMessage(report)
                        .setPositiveButton("Close", null)
                        .show();
            });
        }, "minie-xui").start();
    }

    private static int toggleColor(boolean active) {
        return active ? 0xFFFFB74D : 0xFFB8B8B8;
    }

    /** Requeues the last frame after a toggle, even while frozen. */
    private void reprocess() {
        MinieFrame f = view.frame();
        updateButtons();
        if (f == null) return;
        submit(f);
        measurements.setText(measureText());
        updateStatus(f);
    }

    private void showPaletteMenu(View anchor) {
        PopupMenu popup = new PopupMenu(new ContextThemeWrapper(this, R.style.MiniEPopup), anchor);
        Menu menu = popup.getMenu();
        for (int i = 0; i < palettes.size(); i++) menu.add(0, i, 0, palettes.get(i).name);
        menu.setGroupCheckable(0, true, true);
        if (menu.findItem(paletteIndex) != null) menu.findItem(paletteIndex).setChecked(true);
        popup.setOnMenuItemClickListener(item -> {
            paletteIndex = item.getItemId();
            view.setPalette(palettes.get(paletteIndex));
            MinieFrame f = view.frame();
            if (f != null) {
                updateStatus(f);
                measurements.setText(measureText());
            }
            return true;
        });
        popup.show();
    }

    private void cyclePalette() {
        paletteIndex = (paletteIndex + 1) % palettes.size();
        view.setRadiometry(radiometry);
        view.setPalette(palettes.get(paletteIndex));
        MinieFrame f = view.frame();
        if (f != null) updateStatus(f);
        if (f != null) measurements.setText(measureText());
    }

    private void toggleFreeze() {
        frozen = !frozen;
        if (!frozen) {
            fpsSince = System.currentTimeMillis();
            fpsCount = 0;
            if (uvc == null) connect();
        }
        status.setTextColor(frozen ? 0xFFFFB74D : 0xFF8D8D8D);
        status.setText(frozen ? getString(R.string.status_frozen) : getString(R.string.status_live));
    }

    private void savePng() {
        Bitmap out = view.snapshot(768);
        if (out == null) {
            toast("No frame to save");
            return;
        }

        String name = "minie_" + System.currentTimeMillis() + ".png";
        // PNG encoding and storage IO must not stall the UI thread.
        new Thread(() -> {
            String error = null;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                    values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MiniE");
                    values.put(MediaStore.Images.Media.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new IllegalStateException("MediaStore insert failed");
                    try {
                        boolean ok;
                        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                            ok = os != null && out.compress(Bitmap.CompressFormat.PNG, 100, os);
                        }
                        if (!ok) throw new IllegalStateException("PNG encode failed");
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.Images.Media.IS_PENDING, 0);
                        getContentResolver().update(uri, done, null, null);
                    } catch (Exception e) {
                        getContentResolver().delete(uri, null, null);
                        throw e;
                    }
                } else {
                    File dir = new File(getExternalFilesDir(null), "Pictures");
                    if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("mkdirs failed");
                    boolean ok;
                    try (FileOutputStream os = new FileOutputStream(new File(dir, name))) {
                        ok = out.compress(Bitmap.CompressFormat.PNG, 100, os);
                    }
                    if (!ok) throw new IllegalStateException("PNG encode failed");
                }
            } catch (Exception e) {
                error = e.getMessage();
            } finally {
                out.recycle();
            }
            String message = error == null ? "Saved " + name : "Save failed: " + error;
            runOnUiThread(() -> toast(message));
        }, "minie-save").start();
    }

    private void exportCsv() {
        MinieFrame f = view.frame();
        if (f == null || f.tempC == null) {
            toast("No temperature map");
            return;
        }
        Radiometry.Settings snap = radiometry.copy();
        String name = "minie_" + System.currentTimeMillis() + ".csv";
        new Thread(() -> {
            String error = null;
            try {
                StringBuilder sb = new StringBuilder(1 << 19);
                sb.append("x,y,temp_c\n");
                for (int y = 0; y < MinieFrame.H; y++) {
                    for (int x = 0; x < MinieFrame.W; x++) {
                        sb.append(x).append(',').append(y).append(',')
                                .append(String.format(Locale.US, "%.2f",
                                        Radiometry.correct(f.tempC[y * MinieFrame.W + x], snap)))
                                .append('\n');
                    }
                }
                byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.Downloads.MIME_TYPE, "text/csv");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, "Download/MiniE");
                    values.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new IllegalStateException("MediaStore insert failed");
                    try {
                        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                            if (os == null) throw new IllegalStateException("no output stream");
                            os.write(bytes);
                        }
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.Downloads.IS_PENDING, 0);
                        getContentResolver().update(uri, done, null, null);
                    } catch (Exception e) {
                        getContentResolver().delete(uri, null, null);
                        throw e;
                    }
                } else {
                    File dir = new File(getExternalFilesDir(null), "Download");
                    if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("mkdirs failed");
                    try (FileOutputStream os = new FileOutputStream(new File(dir, name))) {
                        os.write(bytes);
                    }
                }
            } catch (Exception e) {
                error = e.getMessage();
            }
            String message = error == null ? "Saved " + name : "Export failed: " + error;
            runOnUiThread(() -> toast(message));
        }, "minie-export").start();
    }


    private void toast(String text) {
        Toast.makeText(getApplicationContext(), text, Toast.LENGTH_SHORT).show();
    }

    private static String px(int x, int y) {
        return String.format(Locale.US, "(%d,%d)", x, y);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (usbReceiver == null) registerUsbReceiver();
        // While frozen we hold the last frame, so leave the camera closed until unfreeze.
        if (mock) {
            if (!frozen && mockThread == null) startMock();
        } else if (!frozen && uvc == null
                && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            connect();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopStream();
        unregisterUsbReceiver();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("palette", paletteIndex);
        outState.putInt("rotation", rotation);
        // A freeze holds the last frame, which a new process does not have.
        outState.putBoolean("center", showCenter);
        outState.putBoolean("smooth", enhance.smooth);
        outState.putBoolean("clahe", enhance.claheOn);
        outState.putBoolean("sharp", enhance.sharp);
        outState.putBoolean("raw", enhance.raw);
        outState.putInt("scale", enhance.scale);
        outState.putBoolean("levelLocked", enhance.levelLocked);
        outState.putInt("levelLo", enhance.levelLo);
        outState.putInt("levelHi", enhance.levelHi);
        outState.putBoolean("flipH", view.getFlipH());
        outState.putBoolean("flipV", view.getFlipV());
        outState.putBoolean("isothermOn", view.isIsothermOn());
        outState.putFloat("isothermTempC", view.getIsothermTempC());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopStream();
        unregisterUsbReceiver();
        if (pipeline != null) pipeline.shutdownNow();
        if (enhance != null) enhance.close();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
