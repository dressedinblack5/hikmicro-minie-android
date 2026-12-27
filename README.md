# MiniE Viewer (Android)

Native Android viewer for the **HIKMICRO MiniE** 96x96 thermal camera. It talks
to the camera directly over USB (UVC over bulk transfer), decodes the raw
count plane, and renders a false-colour image on the phone — no PC in the loop.

Ported from [hikmicro-minie-viewer](https://gitlab.com/dressedinblack/hikmicro-minie-viewer)
(MIT). The USB transport is an original implementation of the UVC probe/commit
protocol and bulk payload framing; it shares no code with GPL reference apps.

## Credits

- Original desktop viewer: [ibmua/thermal-viewer](https://github.com/ibmua/thermal-viewer)
  (MIT), via [hikmicro-minie-viewer](https://gitlab.com/dressedinblack/hikmicro-minie-viewer).
- UVC-over-bulk protocol facts came from public HIKMICRO camera research,
  including [cfbird/HT203U-Thermal](https://github.com/cfbird/HT203U-Thermal)
  (GPL-3.0). No code from that project is included.
- Development assistant: `sisyphus-dev-ai`, credited in every commit with a
  `Co-authored-by` trailer.

## Build

Requirements: JDK 17 or 21 (JDK 27 breaks AGP 8.5.2's `jlink` transform) and the
Android SDK (platform 34, build-tools 34.0.0). Point `JAVA_HOME` at the JDK.

```bash
echo "sdk.dir=$HOME/.local/android-sdk" > local.properties
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew test                   # decoder + UVC framing tests (no device needed)
```

Unit tests run on the host JVM; they need no camera.

Debug builds can render a synthetic frame without a camera (`MOCK` in the footer):

```bash
adb shell am start -S -n io.gitlab.dressedinblack.minie/.MainActivity --ez mock true
```

Launching normally returns to the camera.

## Install

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requires Android 8.0 (API 26) or newer, a USB-C OTG adapter, and the
**Camera** permission — Android 10+ silently refuses USB access to video-class
devices until that permission is granted.

## Use

Plug the camera in, open the app, grant Camera + "open MiniE Viewer?" USB
permission. Then:

| Control | Action |
|---|---|
| **Palette** | cycle Iron → 12 OpenCV LUTs (Inferno … DeepGreen) → 8 HIK LUTs → Gray |
| **Freeze** | stop updating; tap pixels to measure the frozen frame |
| **Save** | PNG to `Pictures/MiniE` (API 29+) or app-external `Pictures/`; horizontal colour bar, HI/LO range and markers baked in |
| **Rotate** | 90° steps |
| **Raw** | bypass EMA, CLAHE, sharp and SuperIR; off by default |
| **Enhance** | one menu for EMA (α 0.35, off by default), Sharp (on by default), SuperIR (2x → 4x → off → 2x, 2x by default) and CLAHE (clipLimit 2, 8x8 tiles, off by default) |
| **Level/Span** | fixed display count range under **View**; counts below min map to cold, above max to hot (manual level/span) |
| **Isotherm** | highlight pixels at/above a threshold temperature under **View** |
| **Center** | show/hide the centre-temperature cross (off by default) |
| **Measure** | approximate radiometric correction (emissivity presets, reflected temperature, distance, humidity), 1-point offset calibration and CSV export of the temperature matrix (Download/MiniE); correction off by default |
| tap image | add a marker at that pixel with a rotating colour and show its temperature |
| long-press image | remove the nearest marker and clear its readout |

The horizontal colour bar below the image runs cold (LO, left) to hot
(HI, right) using the temperature map's extremes (hot / cold spot fallback);
it never covers scene pixels. The measurement line shows the latest tap result,
or the scene mean when no marker is active; centre/hot/cold readings stay on their
markers and the colour bar. Taps accumulate
coloured markers; long-press removes the nearest one. The status bar shows
palette, frame count, read/display fps and the active enhancement flags, plus
`no OpenCV` if the native library failed to load. The image
is auto-gained per frame (1st–99th percentile of counts).

The screen stays on while the app is open. Unplugging the camera stops the
stream and shows a waiting message; replugging it resumes streaming
automatically. Locking and unlocking the phone also restarts a stopped stream.
Leaving the app closes the USB connection and unregisters its receivers, so the
official camera app can claim the device.

## How it works

- `MinieFrame` — decodes a 33792-byte YUYV frame: 96x96 little-endian uint16
  counts, plus the ten summary words at offset `172*192` (magic `0xFFFF 0xEEEE`)
  carrying hot/cold pixel positions and temperatures (`code/64 - 50` °C). Fits a
  per-pixel temperature map through the two hot/cold samples.
- `UvcBulk` — finds the VideoStreaming interface, requires the exact 96x176
  YUY2 mode (another mode or pixel format is rejected rather than guessed),
  issues SET_CUR/GET_CUR probe + COMMIT, then reads the bulk endpoint, stripping
  2-byte UVC headers and ending each frame at the header's EOF flag. A fixed
  byte count would drift if the stream is joined mid-frame; five seconds of
  failed transfers stop the reader.
- `Palettes` — built-in Iron ramp + `assets/colormaps/*.txt`: the 12 desktop
  OpenCV LUTs in the desktop order, then the 8 HIK LUTs (including the
  `MultiYLBule` typo), then Gray.
- `Enhance` — percentile auto-level → EMA → CLAHE → SuperIR → unsharp; bilateral
  denoise runs only before CLAHE, and with SuperIR on Sharp runs at the upscaled size. Raw mode returns the plain normalised frame.
- `SuperRes` — bundled FSRCNN x2/x4 graphs are cut after their last convolution
  because stock OpenCV DNN has no DepthToSpace layer; the depth-to-space shuffle
  and scalar bias are applied in Java. `assets/models/*.pb` are the cut graphs.
- `Radiometry` - approximate Planck (10 um band-effective) correction of the firmware
  temperatures with emissivity, reflected temperature, distance and humidity, plus a
  user offset; a pure-Java class with unit tests. Not a calibrated radiometer.
- `ThermalView` - nearest-neighbour bitmap (96/192/384 px depending on SR),
  hot/cold/centre crosses and rotating-colour tap markers on the 96-grid, colour
  bar with HI/LO temperatures.

## Known limitations

- **Temperature calibration is not validated.** The firmware's `code/64-50`
  scale is what the desktop app uses, but the MiniE's absolute accuracy has
  never been checked against a reference; treat readings as relative.
- **Never measure temperature on a SuperIR-upscaled image.** Tap measurements
  and the colour bar use the original 96x96 temperature map even when SR is on.
- No video recording or gamma/contrast controls in v1.
- arm64-v8a only (OpenCV's native library is ~20 MB per ABI).
- Built for a 96x96 core only; other sensor sizes are out of scope.

## Tested on

Galaxy Note 9 (Android 10) with the MiniE on OTG: streaming endpoint is bulk
(EP 0x81, 512-byte packets), 25 fps, probe/commit accepted; palette cycling,
freeze (also across Home/return), rotate, centre cross, tap measurement and
PNG saving to MediaStore verified. EMA, CLAHE, Sharp, Raw, colour bar and
SuperIR x2/x4 were verified live, as was restoring palette, rotation,
centre and the enhancement flags after process death; SR and unsharp use the
stock OpenCV 4.9 runtime. Android 11+ builds are untested on hardware.
