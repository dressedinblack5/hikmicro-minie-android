# Research archive — HIK USB / UVC XU

Preserved on 2026-12-24 from the `/tmp` investigation of the HIK camera
(`2bdf:0102`) and the vendor HCUSBSDK.

## Main note

- [`HIK_USB_PROTOCOL.md`](HIK_USB_PROTOCOL.md) — synthesized, verified protocol
  and command mapping from the vendor SDK binary/header, payload struct fields,
  read-only probe results, and open items.

## Reference files

- `reference/HCUsbSDK.h` — vendor SDK header (`HCUSBSDK`). **Comments are
  corrupted** with `U+FFFD` replacement characters in the upstream file; field
  names, types and declaration order are intact.
- `reference/libHCUSBSDK.so` — Linux x86-64 SDK binary with debug info. Used for
  symbol/disassembly analysis only; not used by the Android app.
- `reference/hcusb-uvc-protocol.md` — community UVC XU protocol notes (Chinese).
  Its group-8 = PTZ assumption is not valid for the capability commands; see
  `HIK_USB_PROTOCOL.md`.
- `reference/Hik4117Source.kt`, `reference/PLAN_HIK4117.md` — earlier local
  research/prototype notes on TB-4117 / `2bdf:0102` cameras. Reference only;
  not part of the app build.
- `reference/ht203u/` — CC0 notes and Python tools from
  <https://github.com/Krastanov/ht-203u-linux> (HTI HT-203U, same `2bdf:0102`
  ID): `README.md`, `THERMOMETRY.md`, `camera_mode.py`, `temperatures.py`.
- `tools/xu_probe3.c` — read-only `UVCIOC_CTRL_QUERY` probe (GET_INFO/GET_LEN/
  GET_CUR/GET_DEF only). Build: `cc -O2 -o /tmp/xu_probe3 tools/xu_probe3.c`.
  Run with the camera on `/dev/video0`; it sends no SET requests and does not
  detach the kernel driver.

## Provenance

- Vendor header and Linux SDK binary:
  <https://github.com/No-9527149/hikmicro> commit
  `4ed05d6acd68d2be7e14d75941321fee93799031`
  - header: `include/HCUsbSDK.h`
  - binary: `library/linux64/libHCUSBSDK.so`
  - SHA-256:
    - `HCUsbSDK.h`: `9922f3a25323567fd6b404615f1098166c099c5659954b956fb30e709322f8c1`
    - `libHCUSBSDK.so`: `63ac200f5e990b6c65aeded8d37b1a5baff15caa8945edc466a0757426a9fd99`
  - The upstream header matched byte-for-byte when re-downloaded.
- `hcusb-uvc-protocol.md`: community reverse-engineering notes attributed to
  `vilicvane/hik-tb4117` (`docs/hcusb-uvc-protocol.md`). No license was found
  in that repository; keep as reference only.
- `ht203u/`: `Krastanov/ht-203u-linux`, CC0 1.0 per its README.
- `HCUsbSDK.h` and `libHCUSBSDK.so` are vendor materials with no explicit
  redistribution license; do not publish them without checking HIKMICRO terms.

## Intentionally not saved here

- 35 MB `hc_disasm.txt` — reproducible with
  `objdump -d docs/research/reference/libHCUSBSDK.so > hc_disasm.txt`.
- `HCUsbSDK.dec.txt` / `HCUsbSDK.utf8.h` — byte-for-byte duplicates of
  `HCUsbSDK.h` (same SHA-256).
- Linux kernel `uvcvideo` sources (`uvc_ctrl.c`, `uvc_driver.c`, `uvc_h264.h`) —
  upstream kernel source, easily re-fetched.
- Compiled probe binaries, empty screenshots, and test images.
