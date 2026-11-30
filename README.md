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

Requirements: JDK 17+ and the Android SDK (platform 34, build-tools 34.0.0).

```bash
echo "sdk.dir=$HOME/.local/android-sdk" > local.properties
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew test                   # MinieFrame decoder tests (no device needed)
```

Unit tests run on the host JVM; they need no camera.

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
| **Raw** | bypass EMA, sharp and SuperIR; off by default |
| **Enhance** | one menu for EMA (α 0.35, off by default), Sharp (on by default), SuperIR (2x → 4x → off → 2x, 2x by default) and CLAHE (clipLimit 3, 8x8 tiles, off by default) |
| **Center** | show/hide the centre-temperature cross (off by default) |
| tap image | add a marker at that pixel with a rotating colour and show its temperature |
| long-press image | remove the nearest marker and clear its readout |

The horizontal colour bar below the image runs cold (LO, left) to hot
(HI, right) using the temperature map's extremes (hot / cold spot fallback);
it never covers scene pixels. The measurement line shows only the latest tap result;
centre/hot/cold readings stay on their markers and the colour bar. Taps accumulate
coloured markers; long-press removes the nearest one. The status bar shows
palette, frame count, measured fps and the active enhancement flags. The image
is auto-gained per frame (min → max counts).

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
- `UvcBulk` — finds the VideoStreaming interface, picks 96x176, issues
  SET_CUR/GET_CUR probe + COMMIT, then reads the bulk endpoint, stripping
  2-byte UVC headers and ending each frame at the header's EOF flag. A fixed
  byte count would drift if the stream is joined mid-frame.
- `Palettes` — built-in Iron ramp + `assets/colormaps/*.txt`: the 12 desktop
  OpenCV LUTs in the desktop order, then the 8 HIK LUTs (including the
  `MultiYLBule` typo), then Gray.
- `Enhance` — the desktop `_norm_display` order: auto-level → EMA → CLAHE →
  unsharp → SuperIR. Raw mode returns the plain normalised frame.
- `SuperRes` — bundled FSRCNN x2/x4 graphs are cut after their last convolution
  because stock OpenCV DNN has no DepthToSpace layer; the depth-to-space shuffle
  and scalar bias are applied in Java. `assets/models/*.pb` are the cut graphs.
- `ThermalView` — nearest-neighbour bitmap (96/192/384 px depending on SR),
  hot/cold/centre crosses and rotating-colour tap markers on the 96-grid, colour
  bar with HI/LO temperatures.

## Known limitations

- **Temperature calibration is not validated.** The firmware's `code/64-50`
  scale is what the desktop app uses, but the MiniE's absolute accuracy has
  never been checked against a reference; treat readings as relative.
- **Never measure temperature on a SuperIR-upscaled image.** Tap measurements
  and the colour bar use the original 96x96 temperature map even when SR is on.
- No video recording, isotherm or gamma/contrast/level controls in v1.
- arm64-v8a only (OpenCV's native library is ~20 MB per ABI).
- Built for a 96x96 core only; other sensor sizes are out of scope.

## Tested on

Galaxy Note 9 (Android 10) with the MiniE on OTG: streaming endpoint is bulk
(EP 0x81, 512-byte packets), 25 fps, probe/commit accepted; palette cycling,
freeze, rotate, tap measurement and PNG saving all verified. EMA, Raw,
colour bar and SuperIR x2/x4 were verified on the same setup; SR and unsharp
use the stock OpenCV 4.9 runtime. Android 11+ builds are untested on hardware.
