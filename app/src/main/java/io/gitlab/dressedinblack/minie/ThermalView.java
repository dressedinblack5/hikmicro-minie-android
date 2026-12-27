package io.gitlab.dressedinblack.minie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Letterboxed thermal image with hot/cold markers, colour bar and tap-to-measure. */
public final class ThermalView extends View {

    public interface OnPixelTap {
        void onPixelTap(int x, int y);
    }

    public interface OnMarkerRemoved {
        void onMarkerRemoved();
    }

    private static final class Marker {
        final int x, y, color;

        Marker(int x, int y, int color) {
            this.x = x;
            this.y = y;
            this.color = color;
        }
    }

    private static final int[] MARKER_COLORS = {
            0xFF00E6FF, 0xFFFFD700, 0xFF3C3CFF, 0xFF32DC32,
            0xFFFF32FF, 0xFF0091FF, 0xFFC8B446, 0xFFFFFFFF,
    };

    private Bitmap bitmap;
    private int[] pixels;
    private Rect src = new Rect();
    private int size;
    private byte[] enhanced;

    private final RectF dst = new RectF();
    private final RectF bar = new RectF();
    private final RectF barDrawn = new RectF();
    private final Paint bitmapPaint = new Paint();
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxPaint = new Paint();
    private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint();
    private Shader barShader;
    private Palettes.Palette gradientPalette;

    private MinieFrame frame;
    // Volatile: the pipeline thread snapshots these when colourising off-UI.
    private volatile Palettes.Palette palette;
    private volatile int rotation;
    private final List<Marker> markers = new ArrayList<>();
    private int markerSeq;
    private boolean showCenter;
    private volatile boolean flipH, flipV;
    /** Isotherm highlight: pixels at/above this temperature are painted magenta. */
    private volatile boolean isothermOn;
    private float isothermTempC = 40f;
    private static final int ISOTHERM_COLOR = 0xFFFF00FF;
    private int[] hist;
    private Radiometry.Settings radiometry;
    private OnPixelTap tapListener;
    private OnMarkerRemoved removeListener;
    private long downTime;
    private float downX, downY;

    public ThermalView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setContentDescription(context.getString(R.string.thermal_image));
        bitmapPaint.setFilterBitmap(false);
        bitmapPaint.setDither(false);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(dp(1.5f));
        textPaint.setTextSize(dp(12));
        textPaint.setColor(Color.WHITE);
        textPaint.setShadowLayer(dp(2), 0, 0, Color.BLACK);
        boxPaint.setColor(0x99000000);
        framePaint.setStyle(Paint.Style.STROKE);
        framePaint.setStrokeWidth(dp(1));
        framePaint.setColor(0xFF2E2E2E);
    }

    public void setOnPixelTap(OnPixelTap listener) {
        tapListener = listener;
    }

    public void setOnMarkerRemoved(OnMarkerRemoved listener) {
        removeListener = listener;
    }

    public void setRadiometry(Radiometry.Settings settings) {
        radiometry = settings;
        invalidate();
    }

    private float temp(float tC) {
        return radiometry == null ? tC : Radiometry.correct(tC, radiometry);
    }

    public void setShowCenter(boolean show) {
        showCenter = show;
        invalidate();
    }

    public void setPalette(Palettes.Palette p) {
        palette = p;
        if (enhanced != null) renderPixels();
        invalidate();
    }

    public void setRotation(int rot) {
        rotation = ((rot % 4) + 4) % 4;
        if (enhanced != null) renderPixels();
        invalidate();
    }

    public void setFlipH(boolean flip) {
        flipH = flip;
        if (enhanced != null) renderPixels();
        invalidate();
    }

    public void setFlipV(boolean flip) {
        flipV = flip;
        if (enhanced != null) renderPixels();
        invalidate();
    }

    public boolean getFlipH() {
        return flipH;
    }

    public boolean getFlipV() {
        return flipV;
    }

    public void setIsotherm(boolean on, float thresholdC) {
        isothermOn = on;
        isothermTempC = thresholdC;
        if (enhanced != null) renderPixels();
        invalidate();
    }

    public boolean isIsothermOn() {
        return isothermOn;
    }

    boolean isIsothermApplied() {
        return isothermOn && size > 0 && frame != null && frame.tempC != null;
    }

    public float getIsothermTempC() {
        return isothermTempC;
    }

    public void setFrame(MinieFrame f) {
        frame = f;
        invalidate();
    }

    public MinieFrame frame() {
        return frame;
    }

    /** Draws a pre-processed grey image; its size may be 96, 192 or 384 per side. */
    public void setEnhanced(byte[] gray) {
        int n = (int) Math.round(Math.sqrt(gray.length));
        if (n < 1 || n * n != gray.length) {
            throw new IllegalArgumentException("bad image size " + gray.length);
        }
        if (n != size) {
            size = n;
            bitmap = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
            pixels = new int[gray.length];
            src = new Rect(0, 0, n, n);
        }
        enhanced = gray;
        hist = histogramOf(gray);
        if (palette != null) renderPixels();
        invalidate();
    }

    private void renderPixels() {
        if (palette == null || enhanced == null || bitmap == null) return;
        colorizeInto(enhanced, size, pixels);
        applyIsotherm();
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size);
    }

    /** Colourises one grey frame; safe off the UI thread (snapshots view state). */
    int[] colorizeFrame(byte[] gray) {
        int n = (int) Math.round(Math.sqrt(gray.length));
        if (n < 1 || n * n != gray.length) {
            throw new IllegalArgumentException("bad image size " + gray.length);
        }
        int[] out = new int[gray.length];
        colorizeInto(gray, n, out);
        return out;
    }

    /** Pipeline-thread result handed over on the UI thread. */
    void setRendered(MinieFrame f, byte[] gray, int[] argbPixels, int[] histogram) {
        int n = (int) Math.round(Math.sqrt(gray.length));
        if (n != size) {
            size = n;
            bitmap = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
            src = new Rect(0, 0, n, n);
        }
        frame = f;
        enhanced = gray;
        hist = histogram;
        pixels = argbPixels;
        applyIsotherm();
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size);
        invalidate();
    }

    /** Highlights pixels at/above the isotherm threshold in the rendered pixel array.
     *  Mirrors {@link #colorizeInto}: iterate display pixels and map each back to its
     *  source pixel, so the highlight lands on the same displayed cell as the data. */
    private void applyIsotherm() {
        if (!isothermOn || Float.isNaN(isothermTempC) || frame == null || frame.tempC == null || pixels == null) return;
        if (size <= 0 || size % MinieFrame.W != 0) return;
        // Isotherm thresholds are in displayed (radiometry-corrected) degrees,
        // the same scale as markers, while tempC is raw firmware degrees.
        // Convert the threshold once by binary search instead of correcting
        // every pixel with the Planck model.
        float rawThreshold = isothermTempC;
        if (radiometry != null) {
            double lo = -100, hi = 1200;
            if (temp((float) lo) >= isothermTempC) {
                rawThreshold = (float) lo;
            } else if (temp((float) hi) < isothermTempC) {
                rawThreshold = (float) (hi + 1);
            } else {
                for (int i = 0; i < 60; i++) {
                    double mid = (lo + hi) / 2;
                    if (temp((float) mid) < isothermTempC) lo = mid; else hi = mid;
                }
                rawThreshold = (float) ((lo + hi) / 2);
            }
        }
        int n = size;
        int factor = n / MinieFrame.W;
        int w = MinieFrame.W;
        int h = MinieFrame.H;
        boolean fh = flipH, fv = flipV;
        int rot = rotation;
        for (int dy = 0; dy < n; dy++) {
            for (int dx = 0; dx < n; dx++) {
                // Same display->source mapping as colorizeInto, on the rendered
                // size, then downsample to the 96x96 temperature grid.
                int fx = fh ? n - 1 - dx : dx;
                int fy = fv ? n - 1 - dy : dy;
                int sxn, syn;
                switch (rot) {
                    case 1: sxn = fy; syn = n - 1 - fx; break;
                    case 2: sxn = n - 1 - fx; syn = n - 1 - fy; break;
                    case 3: sxn = n - 1 - fy; syn = fx; break;
                    default: sxn = fx; syn = fy;
                }
                int sx = Math.max(0, Math.min(w - 1, sxn / factor));
                int sy = Math.max(0, Math.min(h - 1, syn / factor));
                float t = frame.tempC[sy * w + sx];
                if (Float.isNaN(t) || t < rawThreshold) continue;
                pixels[dy * n + dx] = ISOTHERM_COLOR;
            }
        }
    }

    static int[] histogramOf(byte[] gray) {
        int bins = 64;
        int[] hist = new int[bins];
        for (int i = 0; i < gray.length; i++) {
            int bin = (gray[i] & 0xFF) * bins / 256;
            hist[Math.min(bin, bins - 1)]++;
        }
        return hist;
    }

    private void colorizeInto(byte[] g, int n, int[] out) {
        Palettes.Palette p = palette;
        if (p == null) return;
        boolean fh = flipH, fv = flipV;
        int rot = rotation;
        int[] argb = p.argb;
        for (int dy = 0; dy < n; dy++) {
            for (int dx = 0; dx < n; dx++) {
                // Apply flip to source coordinates first
                int fx = fh ? n - 1 - dx : dx;
                int fy = fv ? n - 1 - dy : dy;
                int sx, sy;
                switch (rot) {
                    case 1: sx = fy; sy = n - 1 - fx; break;
                    case 2: sx = n - 1 - fx; sy = n - 1 - fy; break;
                    case 3: sx = n - 1 - fy; sy = fx; break;
                    default: sx = fx; sy = fy;
                }
                out[dy * n + dx] = argb[g[sy * n + sx] & 0xFF];
            }
        }
    }

    /** Colourised copy with the colour bar and measurement markers, for PNG snapshots. */
    public Bitmap snapshot(int outSize) {
        if (palette == null || enhanced == null || bitmap == null) return null;
        float text = outSize / 48f;
        int barHeight = Math.round(dp(8) + text * 2 + dp(4));
        Bitmap b = Bitmap.createBitmap(outSize, outSize + barHeight, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawBitmap(bitmap, src, new RectF(0, 0, outSize, outSize), bitmapPaint);
        if (frame != null) {
            RectF savedDst = new RectF(dst);
            RectF savedBarDrawn = new RectF(barDrawn);
            float savedTextSize = textPaint.getTextSize();
            try {
                dst.set(0, 0, outSize, outSize);
                barDrawn.set(0, 0, 0, 0);
                textPaint.setTextSize(text);
                drawBar(c, b.getHeight());
                drawMarkers(c);
            } finally {
                textPaint.setTextSize(savedTextSize);
                dst.set(savedDst);
                barDrawn.set(savedBarDrawn);
                barShader = null; // snapshot gradient was built for the snapshot's rect
            }
        }
        return b;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float side = Math.min(w, h);
        dst.set((w - side) / 2f, (h - side) / 2f, (w + side) / 2f, (h + side) / 2f);
        barDrawn.set(0, 0, 0, 0);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (frame == null) {
            float y = getHeight() / 2f - dp(8);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFF2F2F2);
            canvas.drawText("Waiting for MiniE camera", getWidth() / 2f, y, textPaint);
            textPaint.setColor(0xFF8D8D8D);
            canvas.drawText("Plug the camera into USB-C OTG", getWidth() / 2f,
                    y + dp(24), textPaint);
            textPaint.setColor(Color.WHITE);
            return;
        }
        if (bitmap != null) canvas.drawBitmap(bitmap, src, dst, bitmapPaint);
        canvas.drawRect(dst.left + dp(0.5f), dst.top + dp(0.5f),
                dst.right - dp(0.5f), dst.bottom - dp(0.5f), framePaint);
        drawBar(canvas, getHeight());
        drawMarkers(canvas);
        if (palette != null) {
            label(canvas, palette.name, dst.left + dp(4), dst.bottom - dp(4), Paint.Align.LEFT);
        }
    }

    /** Palette strip below the image with the measured range; never covers scene pixels. */
    private void drawBar(Canvas canvas, float canvasH) {
        if (palette == null || frame == null || size == 0) return;
        float strip = textPaint.getTextSize();
        float top = dst.bottom + dp(8);
        if (top + strip * 2 + dp(2) > canvasH) return;
        bar.set(dst.left, top, dst.right, top + strip);
        if (barShader == null || gradientPalette != palette || !barDrawn.equals(bar)) {
            // A 2-stop ramp is grey for Iron (black and white endpoints); sample the LUT.
            int[] colors = new int[17];
            float[] positions = new float[colors.length];
            for (int k = 0; k < colors.length; k++) {
                positions[k] = k / (float) (colors.length - 1);
                colors[k] = palette.argb[Math.round((1f - positions[k]) * 255f)];
            }
            barShader = new LinearGradient(bar.right, bar.top, bar.left, bar.top,
                    colors, positions, Shader.TileMode.CLAMP);
            gradientPalette = palette;
            barDrawn.set(bar);
        }
        barPaint.setShader(barShader);
        canvas.drawRect(bar, barPaint);
        barPaint.setShader(null);

        float pad = dp(2);
        float labelY = bar.bottom + strip + pad;
        float hi = temp(Float.isNaN(frame.tempMax) ? frame.hotC : frame.tempMax);
        float lo = temp(Float.isNaN(frame.tempMin) ? frame.coldC : frame.tempMin);
        if (!Float.isNaN(hi)) {
            label(canvas, "HI " + fmt(hi), bar.right - pad, labelY, Paint.Align.RIGHT);
        }
        if (!Float.isNaN(lo)) {
            label(canvas, "LO " + fmt(lo), bar.left + pad, labelY, Paint.Align.LEFT);
        }

        // Draw histogram below the color bar, using palette colors
        drawHistogram(canvas, canvasH, labelY + strip + pad);
    }

    /** Draws a histogram of temperature distribution using palette colors. */
    private void drawHistogram(Canvas canvas, float canvasH, float top) {
        if (enhanced == null || palette == null) return;
        float strip = textPaint.getTextSize();
        float barH = Math.min(strip * 2, canvasH - top - dp(2));
        if (barH < dp(8)) return;

        // Histogram is built on the pipeline thread; fall back to computing it
        // here only for frames that arrived without one.
        int bins = 64;
        int[] hist = this.hist;
        if (hist == null) hist = histogramOf(enhanced);
        int maxCount = 0;
        for (int c : hist) if (c > maxCount) maxCount = c;
        if (maxCount == 0) return;

        float binW = bar.width() / bins;
        float scale = barH / maxCount;

        // Draw bars using palette colors (same mapping as colorize)
        for (int b = 0; b < bins; b++) {
            int paletteIndex = b * 256 / bins + 128 / bins; // midpoint of bin range
            int color = palette.argb[paletteIndex];
            float h = hist[b] * scale;
            float left = bar.left + b * binW;
            float right = left + binW * 0.9f;
            barPaint.setColor(color);
            canvas.drawRect(left, top + barH - h, right, top + barH, barPaint);
        }
        barPaint.setColor(Color.WHITE); // reset
    }

    private void drawMarkers(Canvas canvas) {
        if (showCenter && !Float.isNaN(frame.centerC)) {
            marker(canvas, MinieFrame.W / 2, MinieFrame.H / 2,
                    0xFF8D8D8D, "center " + fmt(temp(frame.centerC)));
        }
        if (frame.hasSpots) {
            // Firmware readings at the firmware spots. The fitted-map extremes
            // can sit on other pixels and swing wildly while the camera moves.
            marker(canvas, frame.hotX, frame.hotY, Color.RED, fmt(temp(frame.hotC)));
            marker(canvas, frame.coldX, frame.coldY, Color.WHITE, fmt(temp(frame.coldC)));
        }
        for (Marker m : markers) {
            float t = frame.tempAt(m.x, m.y);
            marker(canvas, m.x, m.y, m.color, Float.isNaN(t) ? null : fmt(temp(t)));
        }
    }

    private void marker(Canvas canvas, int x, int y, int color, String text) {
        int[] d = transformMarker(x, y);
        float cell = dst.width() / MinieFrame.W;
        float px = dst.left + (d[0] + 0.5f) * cell;
        float py = dst.top + (d[1] + 0.5f) * cell;
        float arm = cell * 3;
        linePaint.setColor(color);
        canvas.drawLine(px - arm, py, px + arm, py, linePaint);
        canvas.drawLine(px, py - arm, px, py + arm, linePaint);
        if (text != null) {
            // Keep the label box inside the view so edge markers stay readable.
            float pad = dp(2);
            float w = textPaint.measureText(text);
            float lx = Math.max(pad, Math.min(px + arm, canvas.getWidth() - w - pad));
            float ly = Math.max(textPaint.getTextSize(),
                    Math.min(py - arm, canvas.getHeight() - pad));
            label(canvas, text, lx, ly, Paint.Align.LEFT);
        }
    }

    /** Apply flip + rotation to marker coordinates, matching colorize(). */
    private int[] transformMarker(int x, int y) {
        return MinieFrame.toDisplay(x, y, rotation, flipH, flipV);
    }

    private void label(Canvas canvas, String text, float x, float y, Paint.Align align) {
        textPaint.setTextAlign(align);
        float pad = dp(2);
        float w = textPaint.measureText(text);
        float left = align == Paint.Align.LEFT ? x : x - w;
        canvas.drawRect(left - pad, y - textPaint.getTextSize(), left + w + pad, y + pad, boxPaint);
        canvas.drawText(text, x, y, textPaint);
    }

    @Override
    public boolean performClick() {
        // Required by lint for custom views that override onTouchEvent.
        return super.performClick();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (frame == null) return true;
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            downTime = event.getEventTime();
            downX = event.getX();
            downY = event.getY();
            return true;
        }
        if (event.getAction() != MotionEvent.ACTION_UP) return true;

        int[] p = pixelAt(event.getX(), event.getY());
        if (p == null) return true;
        if (event.getEventTime() - downTime >= ViewConfiguration.getLongPressTimeout()
                && Math.hypot(event.getX() - downX, event.getY() - downY) < dp(12)) {
            removeNearest(p[0], p[1]);
            return true;
        }
        if (markers.size() >= MARKER_COLORS.length) markers.remove(0);
        markers.add(new Marker(p[0], p[1], MARKER_COLORS[markerSeq++ % MARKER_COLORS.length]));
        invalidate();
        if (tapListener != null) tapListener.onPixelTap(p[0], p[1]);
        performClick();
        return true;
    }

    private int[] pixelAt(float x, float y) {
        if (dst.width() <= 0) return null;
        float cell = dst.width() / MinieFrame.W;
        int dx = (int) ((x - dst.left) / cell);
        int dy = (int) ((y - dst.top) / cell);
        if (dx < 0 || dx >= MinieFrame.W || dy < 0 || dy >= MinieFrame.H) return null;
        return MinieFrame.fromDisplay(dx, dy, rotation, flipH, flipV);
    }

    private void removeNearest(int x, int y) {
        int best = -1;
        int bestDistance = Integer.MAX_VALUE;
        for (int i = 0; i < markers.size(); i++) {
            Marker m = markers.get(i);
            int distance = Math.abs(m.x - x) + Math.abs(m.y - y);
            if (distance < bestDistance) {
                best = i;
                bestDistance = distance;
            }
        }
        if (best < 0) return;
        markers.remove(best);
        invalidate();
        if (removeListener != null) removeListener.onMarkerRemoved();
    }

    static String fmt(float celsius) {
        if (Float.isNaN(celsius)) return "--.-°C";
        return String.format(Locale.US, "%.1f°C", celsius);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
