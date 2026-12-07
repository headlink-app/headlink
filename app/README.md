# app/

Gradle project (Kotlin, AGP 9.5 / Kotlin 2.5).

```bash
cd app
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"   # JDK 21
./gradlew test                                   # JVM tests (protocol + ADB)
./gradlew :app:installDebug                      # install the app on the connected phone
./gradlew :tools:fake-car:installDist            # fake head unit for testing without the car
```

## Modules

| Module | Contents |
|---|---|
| `:core:protocol` | CarbitLink mirror protocol in pure Kotlin (JVM): packets, messages, `MirrorServer`, PXC, video channel, multi-touch tracking |
| `:core:transport` | `AdbDaemon` (minimal ADB daemon for USB/AOA) and `CarDiscovery` (Wi‑Fi discovery and greeting) |
| `:app` | Foreground service, dashboard, virtual displays, video encoder, Shizuku bridge, phone settings screen |
| `:tools:fake-car` | Fake head unit (JVM) that speaks the protocol, saves the video to `.h264` or shows it live |

## `:core:protocol`

Package `headlink.protocol`. Validated against the original CarbitLink app with `fake-car` (see
[video](../docs/protocol/video.md)).

| File | What it does |
|---|---|
| `Command.kt` | `REQ_*` / `RLY_*` / error codes and names for logs |
| `Packet.kt` | 8-byte LE header (`u16 cmd`, `u16 len`, `u32 token`) and packet |
| `PacketIo.kt` | `PacketReader` (tolerates partial reads) and `PacketWriter` |
| `Messages.kt` | `ConfigCaptureRequest`, `ConfigCaptureReply`, `ScreenEvent`, `VideoCodec`, `TouchAction`, `KeyCode` |
| `CarMessage.kt` | Parses a head-unit `Packet` into a typed message |
| `VideoChannel.kt` | `VideoFrame`, `VideoFrameSource`, `VideoFrameWriter` (`u32 LE len` + Annex‑B) |
| `MirrorServer.kt` | Control (:10921) and data (:10920) servers |
| `Ecp.kt`, `PxcServer.kt` | ECP/PXC codes and the PXC server on :10922 ([PXC](../docs/protocol/pxc.md)) |
| `TouchTracker.kt` | Turns per-finger `ScreenEvent`s into multi-finger Android gestures (pinch) |

## Trying the app

- **Without a car:** stop CarbitLink if installed (`adb shell am force-stop net.easyconn.carman.wws`), open the app,
  `adb forward` ports 10920/10921/10922 and run `fake-car`, or use `tools/ver-pantalla.sh` to watch and touch the
  stream on your computer.
- **In the car (USB):** with CarbitLink stopped or disabled, when the cable is plugged in Android offers to open
  Headlink for the `Carbit / CarbitDriverOversea` accessory.
- **In the car (Wi‑Fi):** the head unit joins the phone's `DIRECT-hl-Headlink-XXXX` network
  ([ADR 0004](../docs/adr/0004-dedicated-wifi-network.md)).

Logs are written to `/sdcard/Android/data/app.headlink/files/logs/`.
