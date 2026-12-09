# Carbit / EasyConn protocol

> Living specification. Every fact carries a certainty level and a source: `✅ confirmed` (seen in a capture or at runtime) · `🔎 inferred` (static analysis only) · `❓ hypothesis`.

![Phone and head unit: the car opens three TCP connections to the phone (10922 PXC, 10921 control, 10920 video), over USB or Wi‑Fi](../media/protocol-diagram.png)

## Index

- [transport-wifi.md](transport-wifi.md) — discovery, ports, sockets
- [transport-usb.md](transport-usb.md) — AOA / ADB / bulk
- [pxc.md](pxc.md) — PXC / ECP session-state channel (port 10922)
- [messages.md](messages.md) — framing, headers, message types
- [video.md](video.md) — codec, resolution, flow control
- [audio.md](audio.md) — channels, format
- [input.md](input.md) — multi-touch, hardware keys

## Current summary

| Aspect | Value | Certainty | Source |
|---|---|:-:|---|
| Wi‑Fi transport | Not located. `libECSocksServer.so` = SOCKS5 + DNS proxy (shared internet) | 🔎 | project research notes, 2026-12-03 (not published) |
| USB transport | Android Open Accessory (`manufacturer=Carbit`, `model=CarbitDriverOversea`) + user-space adbd (`JAdbd`, `libjadbd.so`) | 🔎 | `res/xml/accessory_filter.xml`, `JAdbd.initJAdbd` |
| Projection SDK | `com.easyconn.epsdk.EPSDK` → `libEPSDK.so` | 🔎 | JNI exports |
| Control messages | `ECP_C2P_*` / `ECP_P2C_*` family ("PXC"), 54 names recovered | 🔎 | strings in `sdk_communication` |
| Port(s) | ? | ❓ | — |
| Handshake | ? — messages `CLIENT_INFO`, `CAR_INFO`, `CAR_SUPPORT_CMDS` | ❓ | strings |
| Authentication | Hints: `HARDWARE_AUTH_STATE`, `CHECK_CAR_UUID`, `DOWNLOAD_CAR_UUID_LICENSE`, `CHECK_SN`, RSA | 🔎 | strings, `libhud_protocol.so` |
| Video | Encoder in `libJNICodec.so` (`encodeFrame`, `encodeYUVFrame`), source via `EPSDK.registerVideoSource` | 🔎 | JNI exports |
| Audio | Configurable PCM (`EPTypes.EPAudioInfo`), types TTS/VR/TALKIE/MUSIC; `ECP_P2C_AUDIO_START/STOP` | 🔎 | `EPTypes.java` |
| Input | `IEPScreenEventHandle`, `ECP_C2P_SEND_BTN_EVENT_TO_PHONE` | 🔎 | `com.easyconn.epsdk` |

