# HIK USB / UVC XU protocol notes (MiniE, `2bdf:0102`)

Working notes from SDK reverse engineering and read-only probing on 2026-12-24.
Primary reference is the vendor header and the Linux SDK binary in `reference/`;
the authoritative command mapping comes from disassembly of the SDK's
`CUsbCommandConfig<...>::Excute()` methods. Treat community notes as unverified
leads unless marked "verified" below.

## Transport

- Device: HIK camera, USB `2bdf:0102`; UVC extension unit **10** on interface 0.
- Vendor commands use UVC Extension Unit control transfers:
  - GET: `bmRequestType=0xA1`, `bRequest=0x81` (`GET_CUR`), `wIndex=0x0A00` (unit 10 << 8).
  - SET: `bmRequestType=0x21`, `bRequest=0x01` (`SET_CUR`), `wIndex=0x0A00`.
  - `wValue = selector << 8`.
- Selectors observed from SDK and probes:
  - `1` system command group
  - `2` image command group
  - `3` thermal / thermometry command group
  - `4` protocol version probe
  - `5` command switch / hold register
  - `6` last error
  - `8` also used by the SDK for capability GET commands (see below)

### Command switch

Before a command, the SDK sends `SET_CUR` to selector 5 with `wValue=0x0500` and a
2-byte payload `{group, sub}`:

```
SET_CUR bmRequestType=0x21 bRequest=0x01 wValue=0x0500 wIndex=0x0A00
data = [group, sub]
```

Verified in `CUsbDeviceVideoBase::SwitchCommand` (SDK offset `0x1edf5c`); it writes
`wValue=0x0500` and a 2-byte buffer `{wValue>>8, sub}`. Community notes say the
SDK caches the last `(group, sub)` and only sends it when it changes.

### Version probe and streaming state

From community notes (`reference/hcusb-uvc-protocol.md`), not re-verified in this
session:

- After each attach/power-up, before other XU commands: `GET_LEN` selector 4
  (`wValue=0x0400`), then `GET_CUR` selector 4; expects 4 bytes `"2.0\0"`.
- The XU command channel only answers while video is streaming.
- GET commands on groups 1–3 appeared not to answer until the version probe ran.

### Multi-part reads

Commands marked DoubleGet in the SDK (for example palette data 2105) return
payloads in chunks via repeated `GET_CUR` control transfers. Community notes
describe chunks of at most 512 bytes and a 5-byte per-chunk header. For normal
fixed-size commands, first read `GET_LEN` (selector/group, `0x85`) to size the
buffer, then `GET_CUR`.

## Verified SDK commands

Command numbers are `USB_*` constants from `HCUsbSDK.h`. `group/sub` is the
`{group, sub}` pair sent through selector 5, derived from the arguments passed by
each command's `Excute()` to `DoUvcCommonExcuteImpl` / `DoUvcDoubleGetExcuteImpl`.

| SDK cmd | Defines (direction) | group/sub | Notes |
|---|---|---|---|
| 2011 | `USB_GET_SYSTEM_DEVICE_INFO` (GET) | 1 / 1 | `USB_SYSTEM_DEVICE_INFO` |
| 2018 / 2019 | `USB_GET_IMAGE_BRIGHTNESS` / `USB_SET_IMAGE_BRIGHTNESS` | 2 / 1 | 1 value byte after flag byte |
| 2020 / 2021 | `USB_GET_IMAGE_CONTRAST` / `USB_SET_IMAGE_CONTRAST` | 2 / 2 | same shape as brightness |
| 2023 | `USB_SET_IMAGE_BACKGROUND_CORRECT` | 2 / 3 | trigger background correction |
| 2025 | `USB_SET_IMAGE_MANUAL_CORRECT` | 2 / 4 | trigger manual correction (FFC/NUC) |
| 2026 / 2027 | `USB_GET_IMAGE_ENHANCEMENT` / `USB_SET_IMAGE_ENHANCEMENT` | 2 / 5 | `USB_IMAGE_ENHANCEMENT` |
| 2028 / 2029 | `USB_GET_IMAGE_VIDEO_ADJUST` / `USB_SET_IMAGE_VIDEO_ADJUST` | 2 / 6 | |
| 2030 / 2031 | `USB_GET_THERMOMETRY_BASIC_PARAM` / `USB_SET_THERMOMETRY_BASIC_PARAM` | 3 / 1 | `USB_THERMOMETRY_BASIC_PARAM` |
| 2032 / 2033 | `USB_GET_THERMOMETRY_MODE` / `USB_SET_THERMOMETRY_MODE` | 3 / 2 | |
| 2034 | `USB_GET_THERMOMETRY_REGIONS` (GET) | 3 / 3 | unsupported on this firmware (see stale section) |
| 2036 | `USB_GET_THERMAL_ALG_VERSION` (GET) | 3 / 4 | ASCII version string + trailing byte |
| 2038 / 2039 | `USB_GET_THERMAL_STREAM_PARAM` / `USB_SET_THERMAL_STREAM_PARAM` | 3 / 5 | 1 byte coding type after flag byte |
| 2040 | `USB_GET_TEMPERATURE_CORRECT` (GET) | 3 / 6 | unsupported on this firmware |
| 2042 | `USB_GET_BLACK_BODY` (GET) | 3 / 7 | unsupported |
| 2044 | `USB_GET_BODYTEMP_COMPENSATION` (GET) | 3 / 8 | unsupported |
| 2048 | `USB_GET_P2P_PARAM` (GET) | 3 / 11 | unsupported |
| 2056 / 2057 | `USB_GET_THERMOMETRY_EXPERT_REGIONS` / SET | 3 / 15 | 5-byte payload, not decoded |
| 2058 | `USB_GET_THERMOMETRY_EXPERT_CORRECTION` (GET) | 3 / 16 | unsupported |
| 2061 | `USB_GET_THERMAL_RISE_SETTINGS` (GET) | 3 / 18 | unsupported |
| 2063 | `USB_GET_ENVIROTEMPERATURE_CORRECT` (GET) | 3 / 19 | unsupported |
| 2075 | `USB_GET_IMAGE_ENHANCEMENT_CAPABILITIES` (GET) | 8 / 35 | capability query |
| 2076 | `USB_GET_THERMAL_CAPABILITIES` (GET) | 8 / 48 | verified in disassembly; payload `USB_THERMAL_CAPABILITIES` |
| 2077 | `USB_GET_THERMOMETRY_BASIC_PARAM_CAPABILITIES` (GET) | 8 / 49 | capability query |
| 2080 / 2081 | `USB_GET_IMAGE_ENHANCEMENT_V20` / `USB_SET_IMAGE_ENHANCEMENT_V20` | 2 / 5 | `USB_IMAGE_ENHANCEMENT_EX` |
| 2082 | `USB_GET_THERMAL_STREAM_PARAM_CAPABILITIES` (GET) | 8 / 52 | capability query |
| 2093 | `USB_GET_THERMAL_THERMOMETRY_MODE_CAPABILITIES` (GET) | 8 / 50 | capability query |
| 2105 | `USB_GET_IMAGE_PALETTE_DATA` (GET DoubleGet) | 2 / 21 | `USB_IMAGE_PALETTE_DATA`; alpha/palette data |
| 3117 / 3118 | `USB_GET_IMAGE_SHUTTER` / `USB_SET_IMAGE_SHUTTER` | 2 / 18 | `USB_SHUTTER_PARAM` (level/default/min/max) |

Important correction to the community notes: the SDK sends capability GETs
(2075/2076/2077/2082/2093) to **selector 8**, not to groups 1–3. Do not assume
selector 8 is PTZ for this device.

Safety: `2014/2015` (`1/4`, USB mode UVC/NCM per prior notes) must never be
written. No SET commands were sent during this investigation.

## Wire payload layout (ParseRecvData)

`ParseRecvData` for each command type (addresses below, from `libHCUSBSDK.so`)
computes `p = data + byte(ctx + 0xc)`. For this device `ctx->offset` is 0, so
`p` starts at payload[0]. It then copies fields from `p` into the struct output.
The wire layout is NOT the same as the header struct order: fields are packed in
the order the parse function reads them, and multi-byte fields that the header
declares as DWORD may arrive as a single byte (the parse widens them). Values
are little-endian.

- For most settings commands (2018, 2020, 2026, 2028, 2030, 2032, 2038)
  payload[0] is a flag byte (0x01) that the parser skips; the first real field
  starts at p[1]. Exceptions: caps commands (2075/2076/2077/2082/2093),
  SHUTTER_PARAM (3117/3118) and SYSTEM_DEVICE_INFO (2011) read payload[0] as
  real data.
- Full wire→struct offset mapping per command was extracted from disassembly;
  the important commands are listed in "Captured readback" with the field
  indices used there. For full offsets use the addresses listed in the
  `ParseRecvData` symbol table (`nm -n` on `libHCUSBSDK.so`).

## Key payload structs

Field names/order below are copied from `reference/HCUsbSDK.h`. The header's
comments are corrupted (`U+FFFD` replacement characters), so do not rely on
them; use names, types, order, and SDK symbols. C structs use natural alignment
and are not packed; check exact offsets against the header/compiler before
serializing.

### `USB_IMAGE_ENHANCEMENT` (GET/SET 2026/2027)

`DWORD dwSize; BYTE byNoiseReduceMode, byBirdWatchingMode, byHighLightMode,
byHighLightLevel; DWORD dwGeneralLevel, dwFrameNoiseReduceLevel,
dwInterFrameNoiseReduceLevel; BYTE byPaletteMode, byLSEDetailEnabled,
byHookEdgeMode, byHookEdgeLevel; DWORD dwLSEDetailLevel; BYTE
byWideTemperatureMode, byWideTemperatureWork, byIspAgcMode,
byAISuperResolution; DWORD dwWideTemperatureUpThreshold,
dwWideTemperatureDownThreshold; BYTE byRes[28];`

`USB_IMAGE_ENHANCEMENT_EX` (GET/SET 2080/2081) starts with the same
`USB_IMAGE_ENHANCEMENT struImageEnhancement`, followed by sky/AGC/filter fields
(`bySkyAreaCullLevel`, `byAGCMode`, `byGaussianFilterEnabled`,
`byEdgePreservingFilterEnabled`, bilateral/gaussian parameters, burn prevention,
isotherm, alarm limits, humidity/temperature, auto shutter, etc.); see header.

### `USB_THERMOMETRY_BASIC_PARAM` (GET/SET 2030/2031)

`DWORD dwSize; BYTE byTemperatureRangeAutoChangedEnabled, byEnabled,
byDisplayMaxTemperatureEnabled, byDisplayMinTemperatureEnabled,
byDisplayAverageTemperatureEnabled, byTemperatureUnit, byTemperatureRange,
byCalibrationCoefficientEnabled; DWORD dwCalibrationCoefficient,
dwExternalOpticsWindowCorrection, dwEmissivity; BYTE byDistanceUnit,
byShowAlarmColorEnabled, byAlarmType, byAlarmRult; DWORD dwDistance; BYTE
byReflectiveEnable, byAutoDrift, bySSECompensation, byThermalRawData; DWORD
dwReflectiveTemperature; BYTE byThermomrtryInfoDisplayPosition,
byThermometryStreamOverlay, byDisplayCenTempEnabled, byBackcolorEnabled; DWORD
dwAlert, dwAlarm, dwExternalOpticsTransmit, dwTemperatureRangeUpperLimit,
dwTemperatureRangeLowerLimit, dwTemperatureRangeExcursionUpperLimit,
dwTemperatureRangeExcursionLowerLimit, dwAtmosphericHumidity; BYTE
byFloatTransMode, byShiftLength, byEnviromentTemperatureEnable, byRes1; DWORD
dwEnviromentTemperature; BYTE byRes[176];`

Units from the header (where readable): temperature unit 1=°C, 2=°F, 3=K;
distance unit 1=m, 2=cm, 3=ft; emissivity and calibration coefficient are stored
×100; `byAutoDrift` 1=algorithm, 2=NUC. Temperature-like DWORDs use
`(actual + 100) * 10`; `dwEnviromentTemperature` uses `(actual + 100) * 100`.

### `USB_THERMAL_CAPABILITIES` (GET 2076)

`DWORD dwSize;` then byte flags: `byIsSupportThermometryBasicParam`,
`byThermometryType`, `byThermalThermometryRegions`, `byThermalAlgVersion`,
`byThermalStreamParam`, `byThermalTempeatureCorrect`, `byThermalBlackBody`,
`byThermalBodyTempCompensation`, `byThermalJpecpic`,
`byThermalROIMaxTemperatrueSearch`, `byThermalP2PParam`,
`byThermometryCalibrationFile`, `byThermometryExpertRegions`,
`byThermometryExpertCorrection`, `BYTE byRes[494];`.

### `USB_THERMOMETRY_BASIC_PARAM_CAPABILITIES` (GET 2077)

`DWORD dwSize; DWORD dwTemperatureRange;` (bit0: -20~150°C, bit1: 0~550°C,
bit2: 0~650°C, bit3: -4~302°C, bit4: 32~1022°C, bit5: 32~1200°C,
bit6: -20~650°C, bit7: -20~1500°C, bit8: automatic, bit9: -20~120°C,
bit10: 100~550°C, bit11: 28~45°C, bit12: 20~350°C, bit13: 20~45°C,
bit14: 0~400°C, bit15: 30~45°C, bit16: 100~400°C, bit17: 100~350°C,
bit18: -40~150°C, bit19: 100~650°C, bit20: 300~2200°C, bit22: -20~200°C,
bit23: 0~800°C, bit24: 600~1800°C, bit25: 300~2000°C, bit26: 300~1500°C,
bit27: 0~1200°C); DWORD upper/lower limit DWORDs (environment,
reflective temperature, humidity, emissivity, distance); byte flags for
supported features/units; `USB_TEMPERATURE_RANGE_INFO
struTempRangeInfo[MAX_TEMP_RANGE_NUM]` (`MAX_TEMP_RANGE_NUM=10`; each entry has
`BYTE byTemperatureRangeID`, `BYTE byRes[3]`, DWORD upper/lower); byte flags
`byFloatTransMode`, `byShiftLength`, `byEnviromentTemperatureEnable`,
`BYTE byRes[289];`. Temperature-range bitmap bit meanings are in the mangled
header comments; do not guess them from memory.

### `USB_SHUTTER_PARAM` (GET/SET 3117/3118)

`DWORD dwSize; BYTE byLevel, byDefault, byMin, byMax; BYTE byRes[128];`

### `USB_IMAGE_PALETTE_DATA` (GET 2105, DoubleGet)

`DWORD dwSize; BYTE byPaletteMode; BYTE byRes1[3]; DWORD dwDataLen; BYTE
byRes2[4]; BYTE *pData; BYTE byRes[1024];` (pointer field is SDK-side; wire
payload is the structure plus pointed-to data / chunk stream).

## Captured readback (2026-12-24)

Read-only capture via `/tmp/xu_dump` (selector-5 select + GET_LEN + GET_CUR).
Non-responders of this firmware (2034, 2040, 2042, 2044, 2048, 2058, 2061, 2063,
3117) returned the previous command's data (stale), so treat their payloads as
not belonging to the requested command.

### 1 / 1 - SYSTEM_DEVICE_INFO (2011) - GET_LEN=488

Wire = struct minus `dwSize` (4 B) and trailing `byRes[24]`; fields in header
order, little-endian strings null-terminated:

- byFirmwareVersion = `APP_020024_BUILD_20260817`
- byEncoderVersion = `` (empty)
- byHardwareVersion = `FPGA_010311_CAMERAID_0953080000`
- byDeviceType = `FPGA UVC Camera`
- byProtocolVersion = `2.0`
- bySerialNumber = `EA7618551`
- bySecondHardwareVersion = `` (empty)
- byModuleID = `0953080000`
- byDeviceID = `MiniE20260407AAWREA7618551`
- byDeviceAssembleType=1, byManufacturer=1, byLanguageType=2, byDeviceClass=2

### 2 / 1 - IMAGE_BRIGHTNESS (2018), 2 / 2 - IMAGE_CONTRAST (2020) - GET_LEN=2

payload `[01, 0x32]` → value byte 0x32 = 50 (brightness=50, contrast=50).

### 2 / 5 - IMAGE_ENHANCEMENT (2026) - GET_LEN=79

Wire indices (payload index: field, 1 byte unless marked u32):

- [1] noiseReduceMode = 2
- [2] generalLevel = 50
- [3] frameNoiseReduceLevel = 50
- [4] interFrameNoiseReduceLevel = 50
- [5] paletteMode = 14
- [6] lseDetailEnabled = 1
- [7] lseDetailLevel = 50
- [8] wideTempMode = 0
- [9..12] dwWideTemperatureUpThreshold = 1300 (→ 30.0°C)
- [13..16] dwWideTemperatureDownThreshold = 1200 (→ 20.0°C)
- [17] birdWatchingMode = 0
- [18] highLightMode = 0
- [19] highLightLevel = 50
- [20] hookEdgeMode = 0
- [21] hookEdgeLevel = 50
- [22] wideTempWork = 1
- [23] ispAgcMode = 2
- [24] aiSuperResolution = 1

### 2 / 6 - IMAGE_VIDEO_ADJUST (2028) - GET_LEN=31

- [1] byImageFlipStyle = 0
- [2] byPowerLineFrequencyMode = 1 (50 Hz)
- [3] byCorridor = 0
- [4] byDigitalZoom = 0
- [5] byCursor = 0
- [6..9] dwCursorPointX = 500
- [10..13] dwCursorPointY = 500
- [14] byBadPointCursor = 0
- [15] byBadPointCursorShiftMode = 0
- [16..19] dwBadCursorPointX = 500
- [20..23] dwBadCursorPointY = 500
- [24] byPointXShiftLeft = 0, [25] byPointXShiftRight = 0
- [26] byPointYShiftUp = 0, [27] byPointYShiftDown = 0
- [28] byDeleteBadPoint = 0
- [29] byMappingStyle = 0

### 3 / 1 - THERMOMETRY_BASIC_PARAM (2030) - GET_LEN=80

Wire indices:

- [1] byEnabled = 1
- [2] byDisplayMaxTemperatureEnabled = 1
- [3] byDisplayMinTemperatureEnabled = 0
- [4] byDisplayAverageTemperatureEnabled = 0
- [5] byTemperatureUnit = 1 (°C)
- [6] byTemperatureRange = 2
- [7] byCalibrationCoefficientEnabled = 0
- [8..11] dwCalibrationCoefficient = 200 (2.00)
- [12..15] dwExternalOpticsWindowCorrection = 1200 (20.0°C)
- [16..19] dwEmissivity = 91 (0.91)
- [20] byDistanceUnit = 2 (cm)
- [21..24] dwDistance = 90 (0.9 m)
- [25] byReflectiveEnable = 0
- [26..29] dwReflectiveTemperature = 1200 (20.0°C)
- [30] byThermomrtryInfoDisplayPosition = 2
- [31] byThermometryStreamOverlay = 1
- [32..35] dwAlert = 1800 (80°C)
- [36..39] dwAlarm = 1800 (80°C)
- [40..43] dwExternalOpticsTransmit = 100 (1.00)
- [44] byDisplayCenTempEnabled = 0
- [45] byBackcolorEnabled = 0
- [46] byShowAlarmColorEnabled = 0
- [47] byAlarmType = 1
- [48] byAlarmRult = 1
- [49] byAutoDrift = 2 (NUC)
- [50] bySSECompensation = 2
- [51] byThermalRawData = 0
- [52..55] dwTemperatureRangeUpperLimit = 6500 (550°C)
- [56..59] dwTemperatureRangeLowerLimit = 800 (-20°C)
- [60..63] dwTemperatureRangeExcursionUpperLimit = 6500 (550°C)
- [64..67] dwTemperatureRangeExcursionLowerLimit = 800 (-20°C)
- [68] byTemperatureRangeAutoChangedEnabled = 0
- [69..72] dwAtmosphericHumidity = 20 (header: actual×10 → 2.0%)
- [73] byFloatTransMode = 1
- [74] byShiftLength = 3
- [75] byEnviromentTemperatureEnable = 1
- [76..79] dwEnviromentTemperature = 12000 (20.00°C)

### 3 / 2 - THERMOMETRY_MODE (2032) - GET_LEN=3

payload `[01, 0x02, 0x00]` → byThermometryMode=2 (professional), byThermometryROIEnabled=0.

### 3 / 4 - THERMAL_ALG_VERSION (2036) - GET_LEN=65

ASCII `"THERM_ALG  20301 BUILD 20220420"` at payload[0..30] (null-padded
to 64) + trailing byte 0x03 at offset 64.

### 3 / 5 - THERMAL_STREAM_PARAM (2038) - GET_LEN=2

payload `[01, 0x09]` → byVideoCodingType=9 (YUV + temperature data).

### 3 / 15 - THERMOMETRY_EXPERT_REGIONS (2056) - GET_LEN=5

payload `[01, 0x61, 0x0e, 0x00, 0x00]`, not decoded.

### 2 / 18 - SHUTTER_PARAM (3117) - GET_LEN=31

Returned previous command's (2028) data; not a valid shutter response on this
firmware. (Parse mapping: p[0]→byLevel, p[1]→byDefault, p[2]→byMin,
p[3]→byMax, p[0] is real data, no flag byte skip.)

### Capability commands (selector 8)

Real GET_LENs: 2075=71, 2076=14, 2077=188, 2082=4, 2093=2. The PC
`UVCIOC_CTRL_QUERY` probe was kernel-size-locked to 7 bytes this boot (see
below), so only the first 7 bytes of each cap payload are captured here:

- 2075 (image enhancement caps), prefix `64 00 00 00 00 00 00` →
  dwHighLightLevelUpperLimit=100, dwHighLightLevelLowerLimit=0 (low bytes).
- 2076 (thermal caps), prefix `01 02 00 01 01 00 00` →
  byIsSupportThermometryBasicParam=1, byThermometryType=2,
  byThermalThermometryRegions=0, byThermalAlgVersion=1,
  byThermalStreamParam=1, byThermalTempeatureCorrect=0,
  byThermalBlackBody=0.
- 2077 (thermometry basic caps), prefix `01 00 01 00 c6 07 00` →
  dwTemperatureRange=0x00010001 (bit0: -20~150°C, bit16: 100~400°C),
  dwEnviroTemperatureUpperLimit=0x0007c6 (truncated; full payload has the rest).
- 2082 (thermal stream caps), prefix `a4 07 00 00` →
  dwVideoCodingType=0x7A4=1956 (bits 2,5,6,7,8,9,10 supported).
- 2093 (thermometry mode caps), prefix `03 00` →
  byThermometryMode mask=3 (bit0: normal, bit1: professional), byThermometryROIEnabled=0.

## Read-only probe result (2026-12-24)

Two `UVCIOC_CTRL_QUERY` probes were run against `/dev/video0` (HIK camera on
USB bus 005 dev 003) using only `GET_INFO`, `GET_LEN`, `GET_CUR`, `GET_DEF`
and the selector-5 command select; no SET commands, no detach.

Initial probe (historical, before the kernel caches its size): selectors 1–4
returned `INFO=0x07`, settings GET_CUR/GET_DEF `ENOBUFS`; selector 5
`INFO=0x04`, `LEN=2`; selector 6 `INFO=0x02`, `LEN=1`; selectors 7–10
`INFO=0x07`, `LEN=7`.

Second probe (this boot): `uvc_xu_ctrl_query` (Linux `drivers/media/usb/uvc/uvc_ctrl.c`,
~3171 of `/tmp/uvc_ctrl.c`) rejects any `GET_CUR`/`SET_CUR` ioctl request whose
`size` differs from the kernel-cached XU control size (`if (size !=
xqry->size) ret = -ENOBUFS`), while `GET_LEN` always uses size 2 and `GET_INFO`
size 1. The cache is filled from the first `GET_LEN` the kernel saw; selector
8 was cached at 7 bytes this boot, so only 7-byte `GET_CUR` worked for the
capability commands even though the device reports real lengths
(2075=71, 2076=14, 2077=188, 2082=4, 2093=2). Settings groups 2/3 were cached
at 512 bytes and read normally. A clean full read of the cap payloads needs
raw control transfers (as in the app) or usbfs / module rebind.

Command select and stale responses: selecting an unsupported `(group, sub)`
(such as 2034, 2040, 2042, 2044, 2048, 2058, 2061, 2063, 3117 on this
firmware) leaves the device's response channel pointing at the previous
command: the following `GET_LEN`/`GET_CUR` return the previous command's data
and the errbyte is 0. Detect this by comparing with the previous response or
by first selecting a known command (e.g. baseline 3 / 4 = alg version).

## Open items

- Full capability payloads (2075=71, 2077=188) and the expert regions (2056)
  still need full reads (app raw control transfers, or usbfs / module rebind
  with user consent).
- Confirm exact SET payload wire layouts (reverse of the ParseRecvData
  mappings above) before sending any SET.
- Decode 2056 (expert regions) once the payload is complete.
- Install the app build on the phone and verify the Camera info readback and
  the decoded values above.
- Then propose the first write feature (FFC 2025, thermometry 2030/2031,
  palette 2105) for explicit permission.
