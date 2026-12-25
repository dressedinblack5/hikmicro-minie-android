# DESIGN.md — MiniE Viewer (Android)

Design tokens for the programmatic `android.app.Activity` UI. No web framework,
no CSS, no SVG; all values below are expressed in Android `dp`/`sp`/ARGB so every
view can trace its colour, type and spacing back to this file.

## 1. Product and bar

A field tool for one HIKMICRO MiniE: see the thermal image, read a few numbers,
save a frame. Restraint with a visible hierarchy; internal tool, no atmosphere,
no decorative surfaces. Screen density here is ~2.6x (1080x2220 device).

## 2. Colour roles

| Role | Value | Use |
|---|---|---|
| `surface` | `#FF101010` | root background |
| `surfaceRaised` | `#FF1C1C1C` | secondary button fill |
| `surfaceRaisedPressed` | `#FF2B2B2B` | pressed button fill |
| `textPrimary` | `#FFF2F2F2` | title, active toggle label, primary button ink on dark |
| `textSecondary` | `#FFB8B8B8` | measurement values, button labels |
| `textMuted` | `#FF8D8D8D` | status line, hints |
| `accent` | `#FFFFB74D` | primary action fill, active state ink, frozen ink |
| `accentOn` | `#FF1A1208` | ink on accent fill |
| `hairline` | `#FF2E2E2E` | neutral image frame and separators only |
| `hot` / `cold` / `center` | `#FFFF3B30` / `#FFFFFFFF` / `#FF8D8D8D` | firmware and centre markers |
| `markerCycle` | `#FF00E6FF`, `#FFFFD700`, `#FF3C3CFF`, `#FF32DC32`, `#FFFF32FF`, `#FF0091FF`, `#FFC8B446`, `#FFFFFFFF` | rotating tap markers, desktop order |

## 3. Type and spacing

- Title 18sp bold; measurement values 14sp; status 12sp; buttons 13sp; overlay
  labels 12sp. Sentence case everywhere except the state words `RAW` and `SR`.
- Space scale: 8dp between controls, 12dp between groups, 16dp page inset.
- Buttons: equal width, 48dp tall, 8dp corner radius on a tonal fill; no accent
  outline on secondary controls. `Save` is the only accent-filled control.
- Touch targets >= 48dp.

## 4. Components

- `ThermalView`: letterboxed square bitmap, neutral 1dp hairline frame, hot/cold
  and centre crosses, rotating-colour tap markers (capped at the eight marker
  colours, oldest dropped), 17-stop palette colour bar
  with HI/LO labels, palette name.
  Empty state: "Waiting for MiniE camera" plus the USB-C OTG hint.
- Header: title `MiniE Viewer`; measurement line shows the tap readout when a
  marker is active, otherwise the scene mean; min/max stay on the colour bar.
- Two control rows of four: actions (Palette, Freeze, Save, Raw), then View
  (rotate/flip), Enhance (a menu with EMA, Sharp, SuperIR and CLAHE), Center
  and Measure (radiometry); active toggles carry a tonal fill and accent ink,
  and the status line is the only place that spells out flags.
- Footer: `palette · frames · fps · flags | tap to measure` in muted ink;
  `flags` are the active enhancement shortcuts, or `no OpenCV` when the native
  library failed to load.

## 5. Brief

- Primary action: **Save** (one accent-filled control; all peers quiet).
- Information priorities: 1 thermal image; 2 measurements (header + markers);
  3 controls and footer readout.
- Required content: image; hot/cold/centre markers and rotating-colour tap
  markers with °C; colour bar HI/LO with temperatures; palette name; frame count;
  measured fps; firmware centre reading (on its marker; hot/cold on markers and
  bar); enhancement flags; tap-to-measure hint; eight controls in two rows of
  four (Palette, Freeze, Save, Raw; View, Enhance, Center, Measure), with
  Enhance (EMA, Sharp, SR, CLAHE) and Measure as menus; connection and error
  messages; frozen state.
- Left out on purpose: card containers, accent outlines, stat tiles, decorative
  badges, repeated subtitle under the title, promotional copy.

## 6. Layout

Layout: single-column vertical stack — header (wrap content) / image (weight 1,
square letterboxed) / action row / toggle row / status footer; read top-to-bottom
in that order; fills a 1080x2220 portrait screen with no scrolling.

## 7. States

| State | Decided by | Visible | Next action |
|---|---|---|---|
| Waiting | no UVC device | empty state with OTG hint | plug camera in |
| Live | stream open | image + header measurements updating | tap to add a marker, long-press to remove nearest, toggle, save |
| Frozen | Freeze tapped | image held, status in accent ink "Frozen — tap a pixel to measure" | Freeze again or tap to measure |
| Raw | Raw tapped | uncorrected image, `RAW` footer flag | toggle back |
| SR | SR tapped to 2x/4x | upscaled image, `SR2x`/`SR4x` flag | cycle to off |
| Error | UVC error | error text in status, stream stopped | replug / relaunch |

## 8. Accessibility and accepted debt

- Contrast (WCAG 2.2 1.4.3, computed on painted backgrounds): primary
  17.0:1, secondary 9.59:1, muted 5.73:1, accent 10.99:1 on `#101010`;
  Save's accentOn ink is 10.7:1 on accent; button ink 8.59:1 on raised.
  All pass 4.5:1; marker colours are non-text and match the v1 palette.
- Target size (2.5.8): all eight visible controls are 48dp tall in two full-width
  shared rows (≥44pt); Enhance menu items use platform PopupMenu row height.
- Reflow (1.4.10): single-column stack with a weight-1 square image and no
  scrolling; verified at the only supported portrait size (1080x2220).
- Keyboard/focus (2.1.1, 2.4.7): left to the platform default; not verified —
  this is a touch-only field tool with no keyboard path. Accepted debt.
- State stability (2.5.8-adjacent): label text changes inside a fixed 48dp
  button; frozen status uses the same footer slot in accent ink.
- Device verification uses adb screenshots and `screenrecord`; browser
  Lighthouse/Playwright checks are N/A for this native surface.
- Before baseline: `/tmp/ui_before_polish.png`; after: `/tmp/ui_polished2.png`.

## 9. Grounding gap ledger

Grounding adapted to this native surface: universal hierarchy/feedback/legibility
principles from Material 3 + WCAG 2.2, with browser-specific rules N/A.
Persona: a field user wearing gloves, one hand on the camera, glancing at the
screen, then tapping Save. Ideal state: image and live numbers first, one clear
capture action, a stable path back from freeze/raw/SR.

| ID | Screen / state | Gap | Principle or rule broken | Evidence | Fix | Proof | Status |
|---|---|---|---|---|---|---|---|
| G1 | Live | ~350dp black void above and below the image, image floats | Hierarchy / density | `/tmp/ui_before_polish.png` | Header in the top void; controls grouped at bottom | `/tmp/ui_polished2.png`, header readable | closed |
| G2 | Live | Default flat-grey Android buttons, all-caps text | Consistency / component identity | same screenshot | 48dp tonal buttons, sentence case, 8dp corners | After screenshot, equal button sizes | closed |
| G3 | Live | Save has no visual priority among seven peers | One primary action | same screenshot | Save is the only accent-filled control | After screenshot | closed |
| G4 | Live | Status text tiny/low-contrast against #101010 | Legibility / contrast | same screenshot | 12sp muted ink ≥4.5:1; explicit sp sizes | Contrast calculation + screenshot | closed |
| G5 | Live | Temperatures duplicated in footer | One fact, one place | same screenshot | 14sp measurement line shows the tap readout, otherwise only the scene mean; min/max/ΔT stay on the colour bar | Device screenshot after grouping work | closed |
| G6 | Live | Temperatures lack degree symbol | Correct copy | same screenshot | `fmt()` and status emit `°C` | After screenshot | closed |
| G7 | Live | Image has no frame; colour bar labels detached | Grouping by whitespace, not decoration | same screenshot | Neutral 1dp hairline around image; bar labels stay attached | After screenshot | closed |
| G8 | Waiting | Empty state gives no next action | Empty state offers next action | code read | Add USB-C OTG hint beneath "Waiting for MiniE camera" | Code check only — no device screenshot of waiting state | closed |
