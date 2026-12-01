package io.gitlab.dressedinblack.minie;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
import android.util.Log;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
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
    private Button enhanceButton, centerButton, rawButton, saveButton, imageButton;
    private int paletteIndex;
    private int rotation;
    private volatile boolean frozen;
    private boolean showCenter;
    private volatile int frames;
    private int badFrames;
    private long fpsSince;
    private int fpsCount;
    private volatile float fps;
    private volatile UvcBulk uvc;
    private BroadcastReceiver usbReceiver;
    private final AtomicReference<MinieFrame> pending = new AtomicReference<>();
    private final AtomicBoolean enhancing = new AtomicBoolean();
    private ExecutorService pipeline;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        palettes = new Palettes(this);
        enhance = new Enhance(getAssets());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101010);

        TextView header = new TextView(this);
        header.setText("MiniE Viewer");
        header.setTextColor(0xFFF2F2F2);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        header.setTypeface(null, Typeface.BOLD);
        header.setPadding(dp(16), dp(12), dp(16), dp(4));
        root.addView(header);

        view = new ThermalView(this, null);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        view.setOnPixelTap((x, y) -> {
            MinieFrame f = view.frame();
            if (f != null) {
                float t = f.tempAt(x, y);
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
        row.addView(button("Palette", false, v -> cyclePalette()));
        row.addView(button("Freeze", false, v -> toggleFreeze()));
        saveButton = button("Save", true, v -> savePng());
        row.addView(saveButton);
        imageButton = button("View", false, v -> showImageMenu());
        row.addView(imageButton);
        rawButton = button("Raw", false, v -> {
            enhance.raw = !enhance.raw;
            reprocess();
        });
        row.addView(rawButton);

        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.CENTER);
        row2.setPadding(dp(12), dp(0), dp(12), dp(4));
        enhanceButton = button("Enhance", false, v -> showEnhanceMenu());
        row2.addView(enhanceButton);
        centerButton = button("Center", false, v -> {
            showCenter = !showCenter;
            view.setShowCenter(showCenter);
            updateButtons();
        });
        row2.addView(centerButton);

        measurements = new TextView(this);
        measurements.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        measurements.setTextColor(0xFFF2F2F2);
        measurements.setLines(2);
        measurements.setPadding(dp(16), dp(8), dp(16), dp(2));
        measurements.setFontFeatureSettings("tnum");

        status = new TextView(this);
        status.setText("Checking camera...");
        status.setTextColor(0xFF8D8D8D);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setPadding(dp(16), dp(2), dp(16), dp(12));
        status.setFontFeatureSettings("tnum");

        root.addView(view);
        root.addView(row);
        root.addView(row2);
        root.addView(measurements);
        root.addView(status);
        setContentView(root);
        if (savedInstanceState != null) {
            paletteIndex = savedInstanceState.getInt("palette", 0);
            rotation = savedInstanceState.getInt("rotation", 0);
            showCenter = savedInstanceState.getBoolean("center", false);
            enhance.smooth = savedInstanceState.getBoolean("smooth", enhance.smooth);
            enhance.claheOn = savedInstanceState.getBoolean("clahe", enhance.claheOn);
            enhance.sharp = savedInstanceState.getBoolean("sharp", enhance.sharp);
            enhance.raw = savedInstanceState.getBoolean("raw", enhance.raw);
            enhance.scale = savedInstanceState.getInt("scale", enhance.scale);
            view.setFlipH(savedInstanceState.getBoolean("flipH", false));
            view.setFlipV(savedInstanceState.getBoolean("flipV", false));
        }
        pipeline = Executors.newSingleThreadExecutor(r -> new Thread(r, "minie-enhance"));
        view.setPalette(palettes.get(paletteIndex));
        view.setRotation(rotation);
        view.setShowCenter(showCenter);
        updateButtons();

        registerUsbReceiver();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        } else {
            connect();
        }
    }

    private Button button(String text, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setAllCaps(false);
        b.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(lp);
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(8));
        int base = primary ? 0xFFFFB74D : 0xFF1C1C1C;
        int pressed = primary ? 0xFFE0A040 : 0xFF2B2B2B;
        background.setColor(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_pressed}, new int[]{}},
                new int[]{pressed, base}));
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
            status.setText("Camera permission is required: Android 10+ blocks USB video devices without it.");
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
                        status.setText("USB permission denied. Replug the camera and retry.");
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
                    status.setText("No device connected. Waiting for MiniE...");
                } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)
                        && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    connect();
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        registerReceiver(usbReceiver, filter, null, null, Context.RECEIVER_NOT_EXPORTED);
    }

    private void unregisterUsbReceiver() {
        if (usbReceiver == null) return;
        unregisterReceiver(usbReceiver);
        usbReceiver = null;
    }

    private void connect() {
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        UsbDevice device = findCamera(manager);
        if (device == null) {
            status.setText("No MiniE camera found. Plug it in via USB-C OTG.");
            return;
        }
        if (manager.hasPermission(device)) {
            startStream(device);
            return;
        }
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(this, 0,
                new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName()), flags);
        status.setText("Requesting USB access...");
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

    private void startStream(UsbDevice device) {
        stopStream();
        enhance.reset();
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        UvcBulk bulk = new UvcBulk(manager, device, this);
        uvc = bulk;
        status.setText("Opening " + device.getProductName() + "...");
        new Thread(() -> {
            if (!bulk.open()) {
                if (uvc == bulk) uvc = null;
                return;
            }
            bulk.start();
        }, "uvc-open").start();
    }

    private void stopStream() {
        UvcBulk old = uvc;
        uvc = null;
        pending.set(null);
        if (old != null) old.close();
    }

    @Override
    public void onStatus(String message) {
        runOnUiThread(() -> {
            if (uvc != null) status.setText(message);
        });
    }

    @Override
    public void onFrame(byte[] data) {
        if (frozen || uvc == null) return;
        MinieFrame f;
        try {
            f = MinieFrame.decode(data);
        } catch (IllegalArgumentException e) {
            if (++badFrames % 50 == 1) {
                runOnUiThread(() -> {
                    if (uvc != null) status.setText("Bad frame: " + e.getMessage());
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
            try {
                enhanced = enhance.process(f);
            } catch (RuntimeException e) {
                Log.e(TAG, "enhance failed", e);
                continue;
            }
            int shot = frames;
            runOnUiThread(() -> {
                // A frozen view holds its own frame and has no stream (onPause closed it).
                if (uvc == null && !frozen) return;
                view.setFrame(f);
                view.setEnhanced(enhanced);
                if (shot % 5 == 0) {
                    measurements.setText(measureText());
                    updateStatus(f);
                }
            });
        }
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> {
            if (uvc == null) return;
            stopStream();
            status.setText(message);
        });
    }

    private String statusText(MinieFrame f) {
        return palettes.get(paletteIndex).name + " · " + frames + "f · "
                + (fps > 0 ? String.format(Locale.ROOT, "%.1f", fps) : "--") + "fps";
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
        float tMean = tempMin + (mean / 255f) * (tempMax - tempMin);

        return String.format(Locale.US, "mean %.1f°C", tMean);
    }

    private void updateStatus(MinieFrame f) {
        if (!frozen) status.setText(statusText(f) + flags() + " | tap to measure");
    }

    private String flags() {
        StringBuilder sb = new StringBuilder();
        if (!enhance.available()) sb.append(" · no OpenCV");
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
        }
        return sb.toString();
    }

    private void updateButtons() {
        enhanceButton.setText("Enhance");
        enhanceButton.setTextColor(toggleColor(enhance.smooth || enhance.claheOn
                || enhance.sharp || enhance.scale > 1));
        imageButton.setText("View");
        imageButton.setTextColor(toggleColor(rotation != 0 || view.getFlipH() || view.getFlipV()));
        rawButton.setText("Raw");
        rawButton.setTextColor(toggleColor(enhance.raw));
        centerButton.setText("Center");
        centerButton.setTextColor(toggleColor(showCenter));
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

    private void showImageMenu() {
        PopupMenu popup = new PopupMenu(new ContextThemeWrapper(this, R.style.MiniEPopup), imageButton);
        Menu menu = popup.getMenu();
        menu.add(0, 1, 0, "Rotate: " + (rotation == 0 ? "0°" : rotation == 1 ? "90°" : rotation == 2 ? "180°" : "270°"));
        menu.add(0, 2, 1, "Flip H: " + (view.getFlipH() ? "on" : "off"));
        menu.add(0, 3, 2, "Flip V: " + (view.getFlipV() ? "on" : "off"));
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
                default:
                    return false;
            }
            return true;
        });
        popup.show();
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

    private void cyclePalette() {
        paletteIndex = (paletteIndex + 1) % palettes.size();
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
        status.setText(frozen ? "Frozen — tap a pixel to measure" : "Live");
    }

    private void savePng() {
        Bitmap out = view.snapshot(768);
        if (out == null) {
            toast("No frame to save");
            return;
        }

        String name = "minie_" + System.currentTimeMillis() + ".png";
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
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        out.compress(Bitmap.CompressFormat.PNG, 100, os);
                    }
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
                try (FileOutputStream os = new FileOutputStream(new File(dir, name))) {
                    out.compress(Bitmap.CompressFormat.PNG, 100, os);
                }
            }
            toast("Saved " + name);
        } catch (Exception e) {
            toast("Save failed: " + e.getMessage());
        }
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private static String px(int x, int y) {
        return String.format(Locale.US, "(%d,%d)", x, y);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (usbReceiver == null) registerUsbReceiver();
        // While frozen we hold the last frame, so leave the camera closed until unfreeze.
        if (!frozen && uvc == null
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
        outState.putBoolean("flipH", view.getFlipH());
        outState.putBoolean("flipV", view.getFlipV());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopStream();
        unregisterUsbReceiver();
        pipeline.shutdownNow();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
