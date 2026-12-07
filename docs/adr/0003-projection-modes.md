# 0003 — Three projection modes with the phone screen off

- **Status:** accepted (2026-12-04)
- **Context:** the head unit should be usable with the phone in a pocket and its screen off, with three modes
  chosen from the car: **own dashboard**, **native apps** (e.g. YouTube) and **screen mirror**.
  Android Auto was ruled out on 2026-12-04: Android Auto only projects to Google-certified head units and car apps
  only render in Google hosts, so Headlink uses native apps via Shizuku instead
  ([ADR 0007](0007-native-apps-as-main-path.md)).

## Core idea

The car only sees a 1920×720 H.264 stream and sends touches back. What changes between modes is **where the video
comes from** and **where the touches go**. None of that needs the phone's physical screen, except the mirror.

```
                 ┌── Dashboard: own UI on a private VirtualDisplay ───────► MediaCodec ─┐
car ◄── H.264 ───┼── Native apps: shell virtual display (Shizuku) ────────► MediaCodec ─┼── MirrorServer
                 └── Mirror: virtual display mirroring display 0 (Shizuku) ► MediaCodec ─┘
car ──► touches ──► active mode (own views / injection via Shizuku)
```

## Modes

| Mode | Screen off? | How | Main risk |
|---|:-:|---|---|
| **Dashboard** | Yes | Private `DisplayManager.createVirtualDisplay` on the encoder's input surface; our UI is drawn there with `Presentation`. Car touches are dispatched to our views. | Low: all our own code. |
| **Native apps** | Yes | Virtual display created by the Shizuku `shell` service; `am start --display`; injected touches ([ADR 0005](0005-native-apps-with-shizuku.md)). | Medium: Shizuku must be running. |
| **Mirror** | Panel off, phone awake | Virtual display that mirrors display 0, created through Shizuku (like scrcpy); see "Progress". | Medium: depends on hidden APIs. |

## Third-party apps (YouTube) from the dashboard

A regular app **cannot launch other apps** on a private virtual display; Android only allows that on public/trusted
displays, which need system permissions. Options considered:

1. Embedded player in the dashboard (WebView). No special permissions — later dropped (see "Progress").
2. Native apps on the car display via **Shizuku** (shell permissions via wireless debugging):
   `am start --display <id>`. Works with any app. **Chosen.**
3. Mirror with the screen on.

## Switching modes

From the car: the dashboard is the home screen; the steering-wheel HOME key (`KeyCode` 1042) always returns to it.
The phone is never touched (driver-safety rule).

## Video while driving

The user decided (2026-12-04) that video stays available while the car is moving, to entertain passengers (CarbitLink
already allows it). It is not blocked by speed. The driver must not watch it; responsibility lies with the user.

## Audio

Whether the protocol carries audio is still open. Simple fallback: Bluetooth A2DP from the phone to the car, which
already works and does not depend on the mode.

## Suggested order

1. Common engine: virtual display → encoder → `MirrorServer` (replaces the test pattern).
2. Basic dashboard (clock, media via any app's `MediaSession`, mode buttons) with the screen off.
3. Mirror.
4. YouTube (as a native app, see ADR 0005).

## Progress

- 2026-12-04: steps 1–2 done. `CarDisplay` (private virtual display + `Presentation`) → `VideoEncoder` →
  `MirrorServer`. **Tested with the phone screen off** (dozing): the dashboard is streamed. Desktop viewer:
  `tools/ver-pantalla.sh`.
- 2026-12-04: the WebView video mode only worked with the screen on (the renderer freezes when it is off). Replaced by
  native YouTube via Shizuku → [ADR 0005](0005-native-apps-with-shizuku.md).
- 2026-12-05: **mirror without MediaProjection.** MediaProjection asks for consent on the phone in every session
  (against the rule of controlling everything from the car) and needs the screen on. Since we already have the
  Shizuku `shell` service, the mirror works like scrcpy: `DisplayManager.createVirtualDisplay(name, w, h,
  displayIdToMirror=0, surface)` (hidden API) on the encoder surface, touches injected into display 0 after undoing
  scale and letterboxing, and the physical panel stays off (`setDisplayPowerMode`). While mirroring the phone is locked
  to landscape (`user_rotation`) and restored afterwards. If the phone is locked, the car sees the lock screen (always
  portrait) and it can be unlocked by touching the car screen. No accessibility service, no certificates. The mirror
  lives inside the dashboard (`MirrorScreen`, like split screen): a `TextureView` with the phone's exact aspect ratio
  (it adapts on rotation) and, instead of black bars, large buttons on the sides (Home, Voice, Back | Phone, Recents).
  Verified with fake-car, locked and unlocked: touches land correctly in portrait 332×720 and landscape 1560×720.
