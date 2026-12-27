<div align="center">

<h1><img src="docs/media/logo.png" alt="Headlink" width="520"></h1>

**Your phone's apps on your car's Chinese head unit. No Android Auto, no CarPlay, no dongle.**

[![CI](https://img.shields.io/github/actions/workflow/status/headlink-app/headlink/ci.yml?branch=main&label=CI)](https://github.com/headlink-app/headlink/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/headlink-app/headlink?include_prereleases)](https://github.com/headlink-app/headlink/releases)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

English · [Español](README.es.md) · [Русский](README.ru.md) · [العربية](README.ar.md) · [简体中文](README.zh-CN.md)

<img src="docs/media/demo.gif" alt="Headlink in the car: it starts, shows the home screen and the next turn, opens Maps with the radio next to it and changes theme; recorded from the stream the phone sends to the car" width="720">

</div>

Many Chinese cars ship head units that only speak **CarbitLink / EasyConn**, a closed projection protocol, instead of
Android Auto or CarPlay. Headlink is an open-source Android app that speaks that protocol from the phone side, so the
head unit shows **a dashboard built for the car and the real apps on your phone**: Google Maps, Waze, YouTube,
Spotify, anything you have installed. It works over **USB or Wi‑Fi**, while your phone's screen stays off.

> **Status:** early, but used daily on a **Jetour X70 Plus (2023)**. Other CarbitLink/EasyConn head units will
> probably work and need testing. [Help us add yours](#help-support-more-head-units).

## Features

- **Native apps on the car screen** (via [Shizuku](https://shizuku.rikka.app/)): YouTube, Maps, Waze, Spotify… with
  touch, pinch-to-zoom and an on-screen keyboard.
- **Split screen**: two apps side by side (navigation + music); drag the divider to ⅓ · ½ · ⅔, or against an edge
  to keep one app full screen.
- **Headapps**, our own apps made for the car, full screen or next to Maps:
  - **Music**: covers, playlists, queue and voice search, for music apps that share their library with other apps
    (Spotify and the official YouTube Music don't; those open as native apps).
  - **Radio**: live stations by country, tested every day.
  - **TV**: free channels by country, only those we can trace to the channel itself, tested every day.
  - **Map**: follows the car in your theme's colors, with the street you are on, an approximate street number where
    the map has them, one-way arrows, gas stations and parking. Maps or Waze still give the route.
- **A home screen you arrange**: map, music, radio and TV, notifications, shortcuts, next calendar event, favorite contacts and
  Headapps as widgets. Press and hold to move, resize, add or remove them. Themes included.
- **One bar everywhere**: your apps, voice and Home on the left, on the right or at the bottom. Drag it to where you
  want it, or use a floating bubble instead.
- **Safe driving**: while the car is moving, video apps don't open and TV is audio only. On by default.
- **Turn-by-turn** from Maps or Waze, always in view.
- **Voice from the car**: "navigate to…", "open Spotify", "read my messages", "call Ana" (asks before calling);
  messages read aloud with voice reply.
- **Phone screen off**: everything is controlled from the head unit; nothing to touch on the phone while driving.
- **Your choice of hands-free** (experimental, needs Shizuku): take calls with the car's microphone and speakers, or
  with the phone's so the car's call screen doesn't cover Headlink.
- **[Fits your head unit's screen](#supported-screens)**: the car UI scales to the resolution the head unit asks for,
  wide or portrait, with an adjustable interface size on the phone.
- **USB or Wi‑Fi**: Wi‑Fi uses a dedicated Wi‑Fi Direct network (5 GHz, or 2.4 GHz for older head units), so your
  phone keeps its own internet. H.264 at 30 fps with near-zero latency.
- **Basic mode without Shizuku**: home screen, Headapps, navigation card, messages and voice.
- **Update notice**: the phone app tells you when there is a new version. You can turn it off.
- **Developer friendly**: a `fake-car` simulator lets you develop and test without a car.

<img src="docs/media/split-screen.jpg" alt="Split screen on the car: the Radio Headapp on the left, a Google Maps route on the right" width="720">

<img src="docs/media/home.jpg" alt="The Headlink home screen with its widgets: music, map, notifications, shortcuts, Headapps, next event and favorite contacts (example data)" width="720">

## How it works

```
 Phone                                                       Head unit (CarbitLink / EasyConn)
┌──────────────────────────────────────────┐                ┌─────────────────────────────┐
│ Dashboard + native apps                  │                │                             │
│ (virtual display sized to the car screen)│── H.264 ──────▶│ shows the video stream      │
│                                          │                │                             │
│ Headlink: protocol + encoder + Shizuku   │◀─ touch/keys ──│ sends touches and buttons   │
└──────────────────────────────────────────┘  USB or Wi‑Fi  └─────────────────────────────┘
```

The head unit already knows how to receive video and send touch events with the CarbitLink protocol. Headlink
reimplements the phone side of that protocol (documented in [`docs/protocol`](docs/protocol/README.md)) and renders
its dashboard and your apps on a virtual display the size of the car screen.

## Requirements

- Android phone with **Android 10+** (12+ for auto-start with the car's Bluetooth).
- A head unit with **CarbitLink / EasyConn** (often shown as "Carbit" or "EasyConnection" on the head unit).
- **[Shizuku](https://shizuku.rikka.app/)** to open native apps on the car screen (optional: basic mode works without it).

## Install

1. Download the latest APK from [Releases](https://github.com/headlink-app/headlink/releases) and install it.
2. Open Headlink and accept the permissions. Optionally set up Shizuku with the in-app guide.
3. **USB:** plug the phone into the car. **Wi‑Fi:** in the head unit's Wi‑Fi settings, join the
   `DIRECT-hl-Headlink-XXXX` network once (name and password are under **Wi‑Fi network for the car**), then open the Carbit app on the
   head unit. If your head unit creates **its own** Wi‑Fi network instead (its connection screen shows a network
   name and password, or a QR code), set **Who creates the Wi‑Fi network → The head unit** and enter that network
   (experimental). Older head units that only join a phone's hotspot: choose **The phone's hotspot**, turn on the
   phone's hotspot and join it once from the head unit's Wi‑Fi settings. With Shizuku, turn on
   **Turn the hotspot on automatically** and Headlink turns the hotspot on and off for you; add **Don't share mobile data** so the head unit doesn't use your mobile data.
4. Optional, off by default: link **Auto start** with your car's Bluetooth so Headlink opens by itself (useful if
   your head unit keeps looking for Wi‑Fi after it boots).

> [!IMPORTANT]
> **"Blocked by Play Protect"?** Headlink is new, it is installed outside Google Play and it asks for notification
> access (to read messages aloud), so Play Protect may warn about it or block it. Headlink is open source and every
> release is signed with the [Headlink key](SECURITY.md#verifying-a-release-apk). You don't need to install any
> certificate:
>
> - In the warning, tap **More details → Install anyway**.
> - If that option isn't there: in **Play Store → your profile → Play Protect → Settings**, turn off **Scan apps with
>   Play Protect**, install Headlink and turn it back on.
> - In some countries Android blocks apps from outside Google Play that ask for notification access, with no way to
>   continue. There, install it from a computer with [adb](https://developer.android.com/tools/adb):
>   `adb install headlink-<version>.apk`.
>
> We are asking Google to review Headlink so these warnings go away.

> [!TIP]
> **Wi‑Fi: open Headlink before starting the car.** Head units look for known networks right after booting and then
> only every few minutes. If the network is already up, the car connects in about 6 seconds. If it takes long, open
> the head unit's Wi‑Fi settings and stay there until it joins.

> [!NOTE]
> The app (phone and car screen) is available in English, Spanish, Russian, Arabic and Simplified Chinese; it follows
> the phone's language or the one you pick in **Language**. Voice commands are Spanish only for now
> ([help wanted](CONTRIBUTING.md)).

## Supported screens

Headlink adapts the car UI to the resolution your head unit asks for: the cards, the voice button, the album art and the app bar resize to use the whole screen. These are the sizes we have tested, with examples of head units that use them:

| Resolution | Screen | Head units (examples) | Status |
|---|---|---|---|
| **1920×720** | Wide 8:3 (10.25", 12.3") | Jetour X70 Plus | ✅ Tested in the car |
| **1280×480** | Wide 8:3 | CarbitLink standard size | ✅ Tested in the simulator |
| **1920×1080** | 16:9 | BAIC BJ30 (large screen) | ✅ Tested in the simulator |
| **1280×720** | 16:9 | CarbitLink standard size | ✅ Tested in the simulator |
| **1024×600** | ~16:9, 9–10" (very common) | Aftermarket head units | ✅ Tested on a real head unit |
| **1024×536** | ~16:9, 9–10" (very common) | Geely Emgrand (EC-KY-4350) | ✅ Tested in the simulator |
| **800×480** | Small, 7" | Aftermarket 7" head units | ✅ Tested in the simulator |
| **800×600** | 4:3 | Aftermarket 4:3 head units | ✅ Tested in the simulator |
| **1024×768** | 4:3 | CarbitLink standard size | ✅ Tested in the simulator |
| **1304×920** | Almost square | Arcfox αS5 | ✅ Tested in the simulator |
| **768×1024 · 600×1024** | Portrait | CarbitLink standard size | ✅ Tested in the simulator |

Is your car or head unit not here, or does it ask for another size? It will most likely work too: please [send a compatibility report](#help-support-more-head-units) so we can add it to the list. You can also make the UI smaller on the phone (**Interface size in the car**).

## Help support more head units

Head units announce different screen sizes, codecs and features. If yours is not a Jetour X70 Plus:

1. In Headlink, under **Help us with other head units**, turn on **Compatibility report**.
2. Connect to your car once (USB or Wi‑Fi), even if it doesn't fully work.
3. Tap **Send report** and review the text. It contains your phone model and the technical lines of your sessions
   (protocol, network, video). MAC addresses, head-unit IDs, keys, touches, messages and destinations are removed.
   Nothing is sent automatically.
4. Paste it into a [head unit report](https://github.com/headlink-app/headlink/issues/new?template=head_unit_report.yml).

See the [compatibility list](docs/compatibility.md).

## Build from source

```bash
cd app
./gradlew test                       # JVM tests: protocol, transport, app logic
./gradlew :app:installDebug          # install on a connected phone
./gradlew :tools:fake-car:installDist
# simulated head unit: see app/README.md for all options
```

| Path | What |
|---|---|
| `app/app` | Android app: UI, encoder, Shizuku bridge, car dashboard |
| `app/core/protocol` | CarbitLink/EasyConn protocol (pure JVM, tested) |
| `app/core/transport` | USB (AOA + ADB tunnel) and Wi‑Fi transports |
| `app/tools/fake-car` | Head unit simulator for development |
| `docs/protocol` | Protocol specification |
| `docs/adr` | Architecture decision records |

## FAQ

**Is this Android Auto?** No. Android Auto only projects to head units certified by Google. Headlink uses the
CarbitLink/EasyConn protocol the head unit already has.

**CarPlay / iPhone?** No. CarPlay requires Apple's MFi authentication chip.

**Do I need root?** No. Shizuku uses Android's own developer permissions (wireless debugging or one ADB command).

**Is it affiliated with Carbit, EasyConn or Jetour?** No. It is an independent interoperability project.

## Contributing

Protocol findings, head unit reports, translations and code are all welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md)
first. For security issues, see [SECURITY.md](SECURITY.md).

## Legal and safety

Headlink is an independent project for **interoperability** with hardware you own. It contains no code or binaries
from CarbitLink/EasyConn. CarbitLink, EasyConn, Jetour, Android Auto, CarPlay and the app names above are trademarks
of their respective owners. Don't handle your phone while driving, and follow your local laws. See
[docs/legal.md](docs/legal.md).

Icons: [Material Symbols](https://github.com/google/material-design-icons) by Google (Apache 2.0). Font of the Headlink theme: [Audiowide](https://fonts.google.com/specimen/Audiowide) by Astigmatic (SIL OFL 1.1).

## License

[Apache License 2.0](LICENSE)
