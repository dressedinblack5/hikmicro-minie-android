# HT-203U temperature decoding

Protocol findings from an HT-203U (`2bdf:0102`) running firmware 4.09, investigated on 2026-09-20. Start with the [README](README.md) for setup, usage, and the vibecoded-project warning. Behavior on other firmware versions remains unverified.

The experimental recordings and generated images are not distributed with this repository. The measurements below are anonymized examples; capture new frames with the supplied commands to inspect your own camera. No manufacturer APKs, decompiled application sources, or third-party SDK binaries are bundled.

## What is established

**Calibrated full-frame capture now works on this camera.** The manufacturer app converts **temperature codes** as:

```python
temperature_c = unsigned_little_endian_u16 / 64.0 - 50.0
temperature_f = temperature_c * 1.8 + 32.0
```

The essential step is to **start USB streaming, then send thermal stream mode 8**. Sending mode 8 before starting capture does not work: the camera even reports mode 8 while still delivering the default sensor/metadata layout. Repeating the command after streaming begins switches the actual payload.

For a calibrated snapshot, first grant direct USB access as described in [the control section](#calibrated-full-frame-mode-and-linux-control-limitations), then run:

```bash
uv run capture_thermal.py --frames 25 --output recordings/latest.bin --csv
uv run temperatures.py --input recordings/latest.bin
```

The capture tool retains the last frame, writes a JSON summary beside it, and optionally writes a CSV of all 49,152 temperatures. It restores the camera setting and kernel driver when finished. Direct USB access must be granted again after unplugging; see the control section below.

One calibrated capture reported a maximum of **38.21875 °C / 100.79375 °F**, image center 37.828125 °C, and scene minimum 24.78125 °C. It is a separate observation from the default-stream example below, so their temperature values should not be compared as simultaneous measurements.

The default stream's **upper 256×192 sensor array is not an array of those temperature codes**. Its bottom metadata does contain camera-computed temperature summaries. Show live video and those summaries with a single command, using the existing video-node permissions:

```bash
uv run temperatures.py --live --view
```

One V4L2 capture supplies both the cropped 256×192 preview in `ffplay` and temperature output in the terminal. No direct USB access grant is needed. Maximum and minimum come from camera metadata; the mean and center field interpretations remain inferred and are marked `*`. Close `view.sh` before running it; one process captures the camera at a time. Press **q** or **Escape** in the video window, close the window, or press **Ctrl-C** in the terminal to stop both capture and playback. Omit `--view` for terminal output alone.

To save and decode a default-stream frame:

```bash
mkdir -p recordings
uv run temperatures.py --frames 25 --save recordings/default.raw
uv run temperatures.py --input recordings/default.raw --json
```

An example default-stream frame reported a maximum of **36.890625 °C / 98.403125 °F**, minimum 23.375 °C, probable center 35.125 °C, and probable mean 27.34375 °C. These values were decoded using the app formula, without adjusting coefficients to match an expected scene temperature.

The code-to-Celsius rule is confirmed by app code and the calibrated stream. Applying it to the default-stream metadata is strongly supported by the matching extrema coordinates, observed ranges, and consistency across scenes. Measurement accuracy has not been checked against an external temperature reference; these are the camera's reported values with its current settings. A read of those settings found emissivity **0.95**, external-optics transmittance **1.00**, and reflection compensation disabled. These settings were read, not changed; use `uv run camera_mode.py --thermometry` to read the settings on your own camera after granting direct USB access.

## Calibrated mode-8 frame layout

On this unit the calibrated payload is **201,248 bytes**, even though UVC negotiation advertises **200,704 bytes**. Preserve the complete frame delimited by UVC FID/EOF; do not truncate it to the advertised size.

| Byte range, end exclusive | Contents |
| --- | --- |
| 0–4 | Little-endian magic `0x70827773` |
| 4–8 | Little-endian header length excluding the first four bytes: **4636** here |
| 64–72 | Little-endian uint32 width and height: **256, 192** |
| 4636–4640 | Header-end marker `0xAABBCCDD` |
| 4640–102944 | 49,152 little-endian uint16 temperature codes |
| 102944–201248 | 256×192 YUYV preview |

Read the header length instead of hardcoding 4640. The app's exact decoding pattern is:

```python
import struct
import numpy as np

offset = struct.unpack_from('<I', frame, 4)[0] + 4
temperature_c = np.frombuffer(frame, dtype='<u2', count=256*192, offset=offset)
temperature_c = temperature_c.reshape(192, 256) / 64.0 - 50.0
```

The provided decoder checks magic, dimensions, header-end marker, and complete length before conversion. During mode switching we observed a transitional 196,608-byte frame and a 201,248-byte frame with zero dimensions before the valid frames. The capture tool discards these incomplete transitions.

The finished capture tool received **250 complete calibrated frames at 25.0003 fps** in 10.38 seconds including startup. Default V4L2 capture succeeded again after the tool restored the camera's setting and reattached the kernel driver. This establishes the capture/decoding path; it does not independently validate the camera's temperature accuracy.

An actual interrupt during capture also exited with status 130 and released the device; a subsequent default capture succeeded.

## Default-stream metadata layout

Each default frame is 200,704 bytes: 256×392×2. Read metadata at byte offset **198,656**, the start of row **388** (zero based). Interpret the following ten words as little-endian unsigned 16-bit integers:

| Word | Byte offset within metadata | Interpretation | Example value |
| --- | --- | --- | --- |
| 0 | 0 | Signature | `0xFFFF` |
| 1 | 2 | Signature | `0xEEEE` |
| 2 | 4 | Maximum temperature code | 5561 |
| 3 | 6 | Maximum x, normalized 0–1000 | 380 |
| 4 | 8 | Maximum y, normalized 0–1000 | 575 |
| 5 | 10 | Minimum temperature code | 4696 |
| 6 | 12 | Minimum x, normalized 0–1000 | 117 |
| 7 | 14 | Minimum y, normalized 0–1000 | 774 |
| 8 | 16 | Probable image mean temperature code | 4950 |
| 9 | 18 | Probable center temperature code | 5448 |

Coordinate conversion:

```python
x = round(encoded_x * 255 / 1000)
y = round(encoded_y * 191 / 1000)
```

On metadata updates, these coordinates match the extrema of the upper sensor array, often exactly. For example, one recorded frame identified maximum (94,109), minimum (13,125), matching its sensor array; another matched maximum (94,111), minimum (18,113). This establishes the temperature/coordinate grouping much more strongly than plausible numerical values alone.

The metadata updates roughly every **ten video frames**, about **2.5 Hz** at 25 fps. Each new summary describes the current or preceding frame, then holds its values. It must not be treated as a new synchronous measurement on every 25 Hz frame. Initial summaries can be zero or stale. The script suppresses identical summaries and rejects zero/uninitialized payloads.

Mean and center field names remain inferred from comparisons, rather than confirmed by a vendor structure definition. The center appears near (127,95). Other rows contain additional parameters: row 192 changes with camera thermal state; row 193 begins with `0xAABBCCDD` and geometry words. Raw captures preserve these rows for further analysis.

## Evidence from the apps and native SDK

Two app sources agree:

1. The actual [manufacturer download, HT-105-203U Smart Thermal 1.0.3.33](https://www.hti-meter.com/support/317.html), [APK](https://www.hti-meter.com/uploads/soft/20251013/2-251013154015106.apk), was downloaded and decompiled. `FeatureSearchThread.java:110` applies `/64.0f - 50.0f` to unsigned little-endian words. `F2Helper.java:601–606` selects thermal stream mode **8** after starting capture. The app also selects expert thermometry mode separately.
2. The [decompiled and modified HT-203U app repository](https://github.com/Chizz3x/ht-203u_105/blob/a4122f6b878d4eaf397c80e7323de1946aa28301/app/src/main/java/com/hti/xtherm/hti160203u/thread/FeatureSearchThread.java) uses the same formula. Its native SDK is byte-for-byte identical to the manufacturer's newer APK, so the inspected native protocol applies to both.

The [SDK header](https://github.com/No-9527149/hikmicro/blob/4ed05d6acd68d2be7e14d75941321fee93799031/include/HCUsbSDK.h#L1482) distinguishes:

- **8:** full-frame temperature data plus YUV;
- **9:** YUV plus sensor grayscale;
- **10:** pure YUV without the stream header;
- **11:** header plus YUV plus sensor grayscale.

Disassembly shows the SDK copying UVC frames and passing matching-format callbacks through unchanged. It is not performing a hidden host-side per-pixel calibration on that path. The app reads a little-endian header-length word at bytes 4–7, skips that length plus four bytes, copies 98,304 temperature bytes, then 98,304 YUYV bytes. This differs from the default frame's layout.

The specific functions, addresses, control payloads, and source commits are in [native SDK notes](thermometry/sdk-reverse-notes.md).

Artifact hashes:

```text
Official APK SHA256:
34ff4bf0ac5db060ec69601a60b549d3d97a5e745875ce7e449affe711148871
arm64 libHCUSBSDK.so SHA256, matching both app sources:
298cd4adda5a0454e12658ffc6642d5a4d531f537448b0181afb209d2f2b1bb7
```

## Why the obvious guesses fail

In one warmer-scene sample, the upper sensor plane ranged from 4909 to 5280; a room-scene sample's maximum was 5195. The camera's corresponding reported maxima are 36.89 °C and 26.91 °C, respectively.

| Formula applied directly to upper sensor words | Warmer-scene maximum | Room-scene maximum | Assessment |
| --- | --- | --- | --- |
| `raw / 64 - 50` | 32.50 °C | 31.17 °C | App units, wrong data plane in default mode |
| `raw / 160` | 33.00 °C | 32.47 °C | Plausible for one scene by coincidence; wrong room reading and contrast |
| `raw / 16 - 273.15` | 56.85 °C | 51.54 °C | Implausible; contradicted by camera metadata |
| `raw / 64 - 273.15` | −190.65 °C | −191.98 °C | Wrong camera family/data encoding |

The [taneron HIKMICRO project](https://github.com/taneron/hikmicro-thermal-camera) explicitly labels its `/16 - 273.15` scale unconfirmed and reports suspicious indoor readings. The [TC001N transport investigation](https://sam.konubinix.eu/blog/posts/streaming_the_tc001n_thermal_camera_with_python_on_android/) uses `/64 - 273.15` but labels absolute temperature uncalibrated. These are useful transport/layout leads, not validation of their temperature conversions for this camera.

An empirical alternative is to interpolate sensor values between the frame's camera-reported minimum and maximum temperatures. It approximately predicted the reported mean in two test recordings, but nonlinear calibration and the 2.5 Hz metadata hold limit it. A fit incorporating row 192's changing parameters also works locally:

```text
corrected_code ≈ 2.33821263 * raw + 1.61441505 * row192_word1 − 9526.89051
temperature_C ≈ corrected_code / 64 − 50
```

Across 34 synchronized extrema anchors from two recordings, training residuals are 0.059 °C RMS and 0.136 °C maximum relative to the camera's own metadata. This suggests thermal-state compensation, but the coefficients are only a local empirical fit, not a general decoded calibration. The original recordings and fitted anchors are not bundled, so these residuals document an observation rather than a reproducible calibration dataset. Neither approximation is needed for mode 8 or used by the temperature decoder.

## Calibrated full-frame mode and Linux control limitations

`capture_thermal.py` uses the stream-mode control sequence derived from the SDK, with the necessary **post-start timing**. It uses PyUSB through `uv`, temporarily detaches only this camera's kernel interface, and reattaches it when finished. The separate `camera_mode.py` is a diagnostic for reading saved configuration and settings:

```bash
uv run camera_mode.py --thermometry
```

`camera_mode.py --mode 8` alone is insufficient: its command precedes the next capture start. The camera's saved setting was already 8 throughout this investigation; startup order determines the actual output.

This requires read/write permission on the camera's `/dev/bus/usb/BBB/DDD` node. Connect one HT-203U and grant a temporary ACL to the current account using the detected USB node:

```bash
camera_usb_node=$(lsusb -d 2bdf:0102 | awk 'NR == 1 { sub(/:$/, "", $4); printf "/dev/bus/usb/%s/%s", $2, $4 }')
if [ -n "$camera_usb_node" ]; then
    sudo setfacl -m "u:$(id -un):rw" "$camera_usb_node"
else
    echo "HT-203U (2bdf:0102) not found" >&2
fi
```

The ACL disappears when the camera is unplugged, so repeat the lookup and grant after reconnecting. `lsusb` is supplied by `usbutils`; `setfacl` is supplied by `acl` on Debian/Ubuntu. The ordinary live metadata decoder only needs video-node access and does not require this direct USB permission grant.

The firmware's controls do not behave like standard UVC controls: the SDK asks for **four bytes** in `GET_LEN`, and does not ask for `GET_INFO`. Linux's `UVCIOC_CTRL_QUERY` performs extra two-byte length/info queries and caches the results. On this unit those queries returned stale bytes or invalid lengths/permissions, causing `ENOBUFS`/`EBADRQC`. Reconnecting clears the cache, but does not make that ioctl path compatible with the firmware. Direct libusb follows the app's sequence and avoids the kernel's control cache.

The stream-control wire sequence for protocol `2.0` is:

1. Unit 10, selector 5, `SET_CUR` data `03 05`: select stream configuration.
2. Unit 10, selector 3, `GET_LEN` requesting four bytes: payload length.
3. Unit 10, selector 3, `GET_CUR`: current configuration; byte 1 is mode.
4. To change mode, select the command again, query its length, then `SET_CUR` selector 3 with `01 08` for mode 8, padded to that length.

This changes the live stream format. The factory calibration coefficients are untouched. A mode-8 frame must be parsed using its header; `temperatures.py` recognizes both supported layouts and rejects malformed frames.
