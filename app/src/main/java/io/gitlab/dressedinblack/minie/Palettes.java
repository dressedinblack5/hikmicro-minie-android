package io.gitlab.dressedinblack.minie;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Palette table: Iron, the 12 desktop OpenCV LUTs, the 8 HIK LUTs, then Gray. */
public final class Palettes {

    private static final String[] OPENCV_MAPS = {
            "Inferno", "Magma", "Plasma", "Turbo", "Jet", "Hot",
            "Parula", "Viridis", "Cividis", "Twilight", "TwilightShift", "DeepGreen",
    };
    private static final List<String> OPENCV_NAMES = Arrays.asList(OPENCV_MAPS);

    public static final class Palette {
        public final String name;
        public final int[] argb = new int[256];

        Palette(String name) {
            this.name = name;
        }
    }

    private final List<Palette> palettes = new ArrayList<>();

    public Palettes(Context context) {
        AssetManager assets = context.getAssets();
        palettes.add(iron());
        for (String name : OPENCV_MAPS) {
            Palette p = loadLut(assets, "colormaps/" + name + ".txt", name);
            if (p != null) palettes.add(p);
        }
        loadHik(assets);
        palettes.add(gray());
    }

    public int size() {
        return palettes.size();
    }

    public Palette get(int index) {
        return palettes.get(Math.floorMod(index, palettes.size()));
    }

    public Palette byName(String name) {
        for (Palette p : palettes) if (p.name.equals(name)) return p;
        return palettes.get(0);
    }

    private static Palette iron() {
        Palette p = new Palette("Iron");
        int[] pos = {0, 64, 128, 192, 255};
        int[][] rgb = {{0, 0, 0}, {102, 0, 102}, {204, 0, 0}, {255, 153, 0}, {255, 255, 255}};
        for (int i = 0; i < 256; i++) {
            int seg = 0;
            while (seg < pos.length - 2 && i > pos[seg + 1]) seg++;
            float t = (i - pos[seg]) / (float) (pos[seg + 1] - pos[seg]);
            int r = lerp(rgb[seg][0], rgb[seg + 1][0], t);
            int g = lerp(rgb[seg][1], rgb[seg + 1][1], t);
            int b = lerp(rgb[seg][2], rgb[seg + 1][2], t);
            p.argb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return p;
    }

    private static Palette gray() {
        Palette p = new Palette("Gray");
        for (int i = 0; i < 256; i++) p.argb[i] = 0xFF000000 | (i << 16) | (i << 8) | i;
        return p;
    }

    private void loadHik(AssetManager assets) {
        String[] files;
        try {
            files = assets.list("colormaps");
        } catch (IOException e) {
            return;
        }
        if (files == null) return;
        Arrays.sort(files);
        for (String file : files) {
            if (!file.endsWith(".txt")) continue;
            if (OPENCV_NAMES.contains(file.substring(0, file.length() - 4))) continue;
            Palette p = loadLut(assets, "colormaps/" + file, null);
            if (p != null) palettes.add(p);
        }
    }

    private static Palette loadLut(AssetManager assets, String path, String name) {
        int[] argb = new int[256];
        try (BufferedReader in = new BufferedReader(new InputStreamReader(assets.open(path)))) {
            for (int i = 0; i < 256; i++) {
                String line = in.readLine();
                if (line == null) return null;
                String[] parts = line.trim().split("[\\s,]+");
                if (parts.length < 3) return null;
                int r = channel(Float.parseFloat(parts[0]));
                int g = channel(Float.parseFloat(parts[1]));
                int b = channel(Float.parseFloat(parts[2]));
                argb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        } catch (IOException | NumberFormatException e) {
            return null;
        }
        if (name == null) {
            String file = path.substring(path.lastIndexOf('/') + 1);
            String key = file.substring(0, file.length() - 4).replace("ColorMap", "").replace("Color", "");
            name = key.isEmpty() ? file.substring(0, file.length() - 4) : "HIK " + key;
        }
        Palette p = new Palette(name);
        System.arraycopy(argb, 0, p.argb, 0, 256);
        return p;
    }

    private static int channel(float v) {
        return Math.max(0, Math.min(255, Math.round(v * 255f)));
    }

    private static int lerp(int a, int b, float t) {
        return Math.round(a + (b - a) * t);
    }
}
