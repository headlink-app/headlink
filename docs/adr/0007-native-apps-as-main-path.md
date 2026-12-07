# 0007 — Native apps as the main path (no Android Auto)

- **Status:** accepted
- **Date:** 2026-12-04

## Context

Android Auto only projects to Google-certified head units, and car apps (Car App Library) only render in Google
hosts. Neither is available to an independent project, and the head unit speaks the CarbitLink protocol, not Android
Auto.

**Native apps via Shizuku** ([ADR 0005](0005-native-apps-with-shizuku.md)), on the other hand, already work: any
installed app opens on a car-sized virtual display, unmodified, with the phone screen off.

## Decision

The main path for apps in the car is **native apps via Shizuku**, next to our own dashboard. Android Auto is not
pursued.

Principles:
- Apps are shown exactly as the user has them installed: **they are not modified or patched**.
- **No third-party keys, credentials or permissions** are used to impersonate other software.
- Everything is controlled from the head unit (driver-safety rule).

## Consequences

- ➕ Works with **any** app (Maps, Waze, YouTube, Spotify, Netflix…), without depending on Google.
- ➕ Reuses everything already built: virtual display, encoder/CarbitLink pull, touches, keyboard, home/back buttons.
- ➖ Apps show their phone UI, not one designed for driving. The experience needs work (scale/DPI, orientation, large
  buttons) to be usable at 1920×720.
- ➖ Depends on Shizuku: it has to be started after each phone reboot (automatically on a trusted Wi‑Fi, or with
  `tools/shizuku.sh`), and Samsung Auto Blocker must stay permanently off.

## Alternatives considered

- Android Auto: rejected (only projects to Google-certified head units).
- Own Car App Library host: rejected (car apps only render in Google hosts).
- Intermediate hardware with Android Auto: more hardware; out of scope for now.
