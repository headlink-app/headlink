# PXC / ECP channel (session state, port 10922)

> Status: 🟢 minimal implementation (`PxcServer`) and ✅ working in the car without CarbitLink (USB and Wi‑Fi, 2026-12-04).

The car uses this channel to know what the phone app is doing. **If it receives `APPSTATUS_BACKGROUND`, it closes the
video channel** (✅ seen in the car on 2026-12-03, observed in a real-car session).

## Format

16 B little-endian ECP header (`sdk_communication/C29083i`):

| Offset | Type | Field |
|---:|---|---|
| 0 | i32 | `cmd` |
| 4 | i32 | total length (header + body) |
| 8 | i32 | `cmd xor totalLength` (checked on read) |
| 12 | i32 | ❓ reserved (0) |

Body: UTF‑8 JSON (or empty). Responses use `cmd + 1`. Odd `cmd` values arriving as requests are
discarded. Some commands have no response (`AbstractC29070d1.m55192f`: `0x40010`, `0x30020/30/40`,
`0x102B0` and all of `0x60xxxxxx`). For commands it does not implement, CarbitLink answers `0x80000010` with no body.

## Connections

The car opens several sockets to 10922. Each one starts with an empty header that states its type, and the phone
answers with the same header with `cmd + 1` (`C29099n0.c.m55345a`):

| Type | Direction | Use |
|---|---|---|
| `0x10000` C2P | car → phone | The car asks (CLIENT_INFO, car info, heartbeats) |
| `0x20000` P2C | phone → car | The phone sends its state; the car answers |
| `0x30000`, `0x33000` | ❓ | Not seen with this car |

## Observed messages (USB and Wi‑Fi sessions, 2026-12-03)

| cmd | Dir. | Name (CarbitLink) | Body / notes | Certainty |
|---|---|---|---|:-:|
| `0x00010010` | C2P | `ECP_C2P_CLIENT_INFO` | JSON with the car's identity and capabilities (`HUID`, `channel`, `supportConnect`, `transportType`…). Response: phone info | ✅ |
| `0x00010020` | C2P | `ECP_C2P_ENABLE_DOWNLOAD_PHONE_AUDIO` | `{autoChangeToBT, music, talkie, tts, vr}`; if we answer "not supported" the car retries | ✅ |
| `0x00010040` | C2P | `ECP_C2P_ENABLE_DOWNLOAD_PHONE_HUD` | | ✅ |
| `0x000103A0` | C2P | — | CarbitLink answers "not supported" | ✅ |
| `0x00010400` | C2P | `ECP_C2P_CAR_BLUETOOTH_INFO` | | ✅ |
| `0x00010430` | C2P | — | `{"status":false}` ~every 2 s | ✅ |
| `0x00010450` | C2P | — | Time synchronization | ✅ |
| `0x00010460` | C2P | `ECP_C2P_CAR_INFO` | | ✅ |
| `0x000104A0`, `0x000104C0` | C2P | — | | ✅ |
| `0x000103E0` | C2P | — | `client_set` and the car's serial number | ✅ |
| `0x00010370` | C2P | — | 1–3 KB, ❓ | ✅ |
| `0x000103A0` | C2P | — | Access details for a car update server (values not documented) | ✅ |
| `0x70000000` | C2P | heartbeat | No body, ~every 3 s; response `0x70000001` | ✅ |
| `0x00020020` | P2C | APPSTATUS (foreground) | `{"displayRotation":0,"width":1080,"height":2340,"enableAccessibility":false,"enableAOAHid":true,"mode":2}` ~1/s | ✅ |
| `0x00020030` | P2C | `ECP_P2C_APPSTATUS_BACKGROUND` | Same JSON; the car stops the video | ✅ |
| `0x000201C0`, `0x00020280`, `0x00020290` | P2C | — / — / `ECP_P2C_SEND_OTA_RESULT` | Not needed for mirroring (❓) | ✅ |

## CLIENT_INFO response

CarbitLink answers (`ECP_C2P_CLIENT_INFO.m54953h0`) with `pxcVersion` `1.0.2`, `phoneUUID`, brand, model, Android
version, `package`, `versionCode`, `token`, `supportH264IFrame`, `supportFunction`, **`pubkey` and `encryptedHUID`**
(RSA with its key) and `appVersionFingerPrint`.

Our app does **not** send `pubkey`, `encryptedHUID` or `appVersionFingerPrint`: they are CarbitLink's cryptographic
material and we do not replicate them. ❓ Hypothesis: the car only echoes `encryptedHUID` in ConfigCapture (both are
172 characters long) so that CarbitLink can verify itself. ✅ **Confirmed (2026-12-04):** without those fields
the car sends ConfigCapture with an empty identity and streams anyway; the car does not authenticate the phone.

## Wi‑Fi greeting (car port 10930)

See [transport-wifi.md](transport-wifi.md): `0x70000010` with `{"phoneType":"Android","packageName":…}` → `0x70000011 {"status":true}` (✅ boolean on this car).

## Implementation

`app/core/protocol/.../Ecp.kt` (`EcpPacket`, `EcpCommand`) and `PxcServer.kt`. Tests: `PxcServerTest`.
