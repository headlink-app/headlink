# Wi‑Fi transport

> Status: 🟡 flow identified statically; the CarbitLink logs from the test phone contain no Wi‑Fi sessions.

## Findings

| # | Fact | Certainty | Source |
|---|------|:-------:|--------|
| 1 | The phone creates the network: Wi‑Fi Direct (`createGroup`) or local-only hotspot (`startLocalOnlyHotspot`) | 🔎 | `utils/WifiHotspotUtils` (`createAp`, `initCreateApType`) |
| 2 | The credentials (SSID, password, security type, phone IP) are sent to the car over **Bluetooth LE** | 🔎 | `ble_net/C27720b.java:341-380` |
| 3 | The car connects to `<phone-ip>:10921` / `:10920` (servers listen on all interfaces in Wi‑Fi mode) | 🔎 | `C28004u0.m51621I0(z10=true)` |
| 4 | The AP frequency can be chosen (`setPhoneApFrequency`) → likely cause of latency if it stays on 2.4 GHz | ❓ | `WifiHotspotUtils.setPhoneApFrequency` |
| 5 | **Manual hotspot mode (no BLE):** the user turns on the hotspot and connects the car from the head unit. The car advertises the mDNS service `_EasyConn._tcp.local.` (name `EC_MIRROR_<id>`, port **10930**) | ✅ | CarbitLink log, 2026-12-03 23:36:49 (`MDNSClient serviceResolved`); `sdk_communication/C29110t.java` |
| 6 | The phone searches only valid IPv4 interfaces (on the test phone: `swlan0`, the hotspot one), connects to `<car-ip>:10930` and sends ECP command `0x70000010` with JSON `{"phoneType", "packageName"}`; the car answers `{"status":"true"}` | ✅/🔎 | Log `connect to <car>:10930 … respone:OK`; `C29110t.f.preRequest/onResponse` |
| 7 | Then **the car connects to the phone** over plain TCP: `:10922` (PXC), `:10921` (control), `:10920` (data). Same protocol as over USB, without ADB (`transportType:2`) | ✅ | Log 23:36:50 `accept ctrl/data … address=/<car-ip>` |
| 8 | ECP header (ports 10930 and PXC 10922): 16 B LE = `i32 cmd`, `i32 totalLength` (includes header), `i32 cmd ^ totalLength`, `i32` (❓, 0); body UTF‑8 JSON | 🔎 | `sdk_communication/C29083i.java` (`m55261o`, `m55255h`) |

## Network announcement over Bluetooth LE (static analysis, 2026-12-06)

Its purpose is to let the car join the network immediately instead of waiting for its periodic scan
(project research notes, not published). Everything 🔎 unless stated otherwise.

| # | Fact | Certainty | Source |
|---|------|:-------:|--------|
| B1 | The **phone is the GATT client** (Nordic BLE library) and the car is the peripheral. Service `0000b360-d6d8-c7ec-bdf0-eab1bfc6bcbc` (or `fff0`/`6967`); write and notify characteristic: V1 `…b362`, V2 `…b363` (write) + `…b364` (notify), V3 `…b364` for both | 🔎 | `mm/InterfaceC27549a`, `mm/C27552d` (`isRequiredServiceSupportedV1/2/3`) |
| B2 | Frame: `0x24 ('$')`, `cmd`, `len = payload+4`, `payload`, `xor('$', cmd, len, payload…)`, `0x0A`. When a flag is set, the payload is Base64-encoded with a custom alphabet and the first byte of each group `^ 0x66` (fixed obfuscation, no key) | 🔎 | `po/C30800a.m59744b`, `uo/C32245c` |
| B3 | Greeting: 1 s after connecting, the phone sends `0x30` with JSON `{"phoneType":0,"phoneID":…}`; the car answers `0x30` (with "supports building the network"), `0x58` or `0x59` | 🔎 | `po/C30815p` (`handleMessage` 1, `m59900w`), `ro/C31211m` |
| B4 | If the car answers `0x58`/`0x59`, the phone **verifies the car's license** against Carbit's server and sends the result in `0x60` (`0` = OK, `1` = error). If verification fails and there is no local license, CarbitLink sends `0` anyway | 🔎 | `po/C30815p.d` (`onLicenseFailed` → `m59854H(…, 0)`), `dm/C24918d` |
| B5 | Network setup: the phone sends an empty `0x50`; the car answers `0x50` with a status JSON: `-2` authorization failure, `-1` pending, `0` network built by the car (followed by `0x53` with its details), `1` **the phone must create the network**, `2` use the phone's hotspot (+ frequency) | 🔎 | `po/C30815p.m59898u`, `ro/C31205g`, `po/C30801b` |
| B6 | Network details: `0x52` with JSON of `(ssid, password, auth, mac[, ip])`. ❓ R8 renamed the fields (`a`…`e`): the keys the car expects are unknown | 🔎/❓ | `po/C30815p.m59887P/Q`, `ro/C31210l` |
| B7 | The CarbitLink logs with this car contain **no BLE session at all** (only manual hotspot and USB): it is not confirmed that the head unit advertises the service | ✅ | CarbitLink logs from real-car sessions, 2026-12-04 (no `BleNetHelper`/`HudNSManager`) |
| B8 | **The Jetour head unit does not have this channel**: it advertises neither the services nor an iBeacon, and its MAC does not accept GATT over BLE (`status 147`, 3 out of 3) | ✅ | `BleProbe`, real-car session log, 2026-12-06 |

## Pending
- ~~Confirm with a BLE scan in the car~~ → it does not have it (B8); path ruled out for this head unit.
- MTU fragmentation and reassembly of received frames (`po/C30818s`, `po/C30806g`); real JSON keys for B5/B6.
- A real Wi‑Fi session with CarbitLink to confirm.
