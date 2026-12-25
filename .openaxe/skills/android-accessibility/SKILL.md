---
name: android-accessibility
description: >-
  Checklist for auditing and fixing accessibility in this Android Views app
  (Java): content descriptions, touch targets, contrast, focus order, headings,
  TalkBack.
---
# Android Accessibility (Views)

Applies to this project: Java, classic Views (`MainActivity`, the custom `ThermalView` canvas), minSdk 26.

## 1. Content descriptions
- Icon-only controls and images: `setContentDescription(...)`; purely decorative ones get `null` plus `setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)`.
- A clickable element describes the action ("Freeze image"), not the glyph.
- Custom canvas views (`ThermalView`): give it a content description of what it shows, and expose real actions as real Views - never touch-only.
- Text buttons already carry their label; no extra description.

## 2. Touch targets
- 48x48dp minimum for every interactive element (this app's buttons are 48dp tall - keep it).
- A smaller visual control pads its hit area, never enlarges the glyph.

## 3. Contrast (WCAG AA)
- 4.5:1 normal text, 3:1 large text and icons/control edges.
- Check base and pressed/toggled colors, not just the default (e.g. #8D8D8D on #101010 is ~5.7:1 - passes).
- Neutral gray text on a colored surface is always a finding.

## 4. Focus and semantics
- Focus order follows reading order (top-start to bottom-end).
- Compound rows merge into one accessible item via `AccessibilityNodeInfo` or by making children non-focusable.
- Custom states (on/off, active) are announced: `ViewCompat.setStateDescription(view, "On")`, or use `ToggleButton`/`Switch` semantics.
- Every custom view that handles touch calls `performClick()` on tap (lint `ClickableViewAccessibility`); `ThermalView` already does.

## 5. Headings
- Mark section titles so TalkBack can jump: `ViewCompat.setAccessibilityHeading(textView, true)`.

## 6. Keyboard and focus
- Focusable controls need a visible focus state; the custom button background currently defines only `state_pressed` - add `state_focused` when touching it.

## 7. Verification
- TalkBack walk-through on the device, then `./gradlew lintDebug` (catches content-description, touch-target and ClickableViewAccessibility issues).
- Contrast: compute the ratio, never eyeball it.
