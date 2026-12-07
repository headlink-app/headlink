# Architecture

## Vision

Many Chinese head units — including the one in the Jetour X70 Plus — ship without (or with limited) Android Auto and
CarPlay, but do support **CarbitLink / EasyConn**, a projection solution that streams the phone screen to the head unit
over Wi‑Fi or USB, with touch input sent back.

Headlink is an Android app that:

1. Speaks the CarbitLink protocol **from the phone side** — the head unit is not modified
   ([ADR 0001](adr/0001-replicate-phone-side.md)).
2. Uses that channel to show its **own dashboard** and the **phone's native apps** (Maps, Waze, YouTube, Spotify…)
   with good latency and touch control ([ADR 0007](adr/0007-native-apps-as-main-path.md)).

| In scope | Out of scope |
|---|---|
| Interoperability reverse engineering of the protocol | Modifying the head-unit firmware |
| Video, input and session handling | Distributing the CarbitLink APK or its code |
| Dashboard + native apps on the head unit | Android Auto projection (Google-certified head units only) |
| Other head units speaking the same protocol ([compatibility](compatibility.md)) | CarPlay (requires Apple's MFi authentication chip) |

Success criteria: dashboard and native apps on the head unit; Maps/Waze usable by touch; touch latency < 150 ms;
30 fps; automatic connection when getting into the car (Wi‑Fi) without touching the phone.

## Overview

```
┌──────────────────────────── Android phone ──────────────────────────────┐
│                                                                          │
│  ┌──────────────────────────────────┐                                    │
│  │ Own dashboard + native apps      │  (car-sized virtual display;       │
│  │ (+ mirror of the phone screen)   │   apps and mirror via Shizuku)     │
│  └────────────────┬─────────────────┘                                    │
│                   │ encoder input surface                                │
│                   ▼                                                      │
│  ┌──────────────────────────────┐                                        │
│  │ :app  VideoEncoder           │  MediaCodec H.264                      │
│  └──────────────┬───────────────┘                                        │
│  ┌──────────────▼───────────────┐                                        │
│  │ :core:protocol               │  framing, session, video/input channels│
│  └──────────────┬───────────────┘                                        │
│  ┌──────────────▼───────────────┐                                        │
│  │ :core:transport              │  Wi‑Fi (TCP) │ USB (AOA + ADB daemon)  │
│  └──────────────┬───────────────┘                                        │
└─────────────────┼────────────────────────────────────────────────────────┘
                  │
       ┌──────────▼──────────┐
       │ Head unit           │
       │ (CarbitLink receiver)│
       └─────────────────────┘
```

## Modules

| Module | Responsibility |
|---|---|
| `:app` | UI, permissions, foreground service, virtual displays, video encoder, Shizuku bridge, settings |
| `:core:transport` | Head-unit discovery and Wi‑Fi sockets; minimal ADB daemon over USB/AOA |
| `:core:protocol` | Message encoding/decoding and session state machine (package `headlink.protocol`) |
| `:tools:fake-car` | JVM fake head unit for testing without the car |

See [app/README.md](../app/README.md) for build instructions and per-file details.

## Principles

- The virtual display's resolution/DPI must match the head unit's (1920×720 on the Jetour); DPI is tuned per app
  ([ADR 0005](adr/0005-native-apps-with-shizuku.md)).
- `:core:protocol` has no Android dependencies so it can be tested on the JVM.
- Everything is controlled from the head unit; the phone is never touched while driving.

## Flows

1. Discovery and connection (Wi‑Fi / USB) — [Wi‑Fi transport](protocol/transport-wifi.md),
   [USB transport](protocol/transport-usb.md), [ADR 0002](adr/0002-dual-transport.md),
   [ADR 0004](adr/0004-dedicated-wifi-network.md).
2. Handshake and capability negotiation — [PXC](protocol/pxc.md).
3. Video streaming — [video](protocol/video.md); audio goes over the car's Bluetooth ([audio](protocol/audio.md)).
4. Touch and steering-wheel key events — [input](protocol/input.md).
5. Reconnection and shutdown — automatic start on the car's Bluetooth
   ([ADR 0008](adr/0008-start-on-car-bluetooth.md)).

The full protocol reference is in [docs/protocol](protocol/README.md); decisions are in [docs/adr](adr/README.md).
