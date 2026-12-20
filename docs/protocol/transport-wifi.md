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

## Wireless modes: who creates the network (static analysis, 2026-12-17)

CarbitLink knows four ways to set up the network. The head unit picks one, either over the BLE channel (B5) or with
the **QR code** shown on its connection screen. Everything 🔎 unless stated otherwise.

| # | Mode | Who creates the network | How the phone learns about it | Headlink | Source |
|---|------|------|------|:-----:|------|
| M1 | Phone's network (Wi‑Fi Direct or hotspot) | Phone; the head unit joins | The head unit saves it once (or gets it over BLE, B5 = `1`/`2`) | ✅ (Jetour) | `WifiHotspotUtils`; findings 1–7 |
| M2 | **Head unit's network** | Head unit (access point); **the phone joins** | QR whose `action` has bit **512**, plus `ssid`, `pwd`, `ip` and `sn`; or BLE B5 = `0` + `0x53` | 🟡 (2026-12-17) | `fragment/HWQrFragment.m52566D0`, `utils/WifiApConnectHelper.connect`, `utils/WifiNetworkOwner` |
| M3 | Wi‑Fi Direct towards the head unit | The head unit is a P2P peer; the phone connects with PBC | QR with `name` (P2P name) and `ip`, without bit 512; or P2P discovery | ⚪ | `C28006u2.m51680K` (`p2p_qr_ip_<name>`) |
| M4 | BLE announcement | Any of the above | QR with bit **128** in `action` and `bm` (Bluetooth MAC) → GATT channel (B1–B6) | ⚪ (the Jetour lacks it, B8) | `HWQrFragment.m52603B0`, `BleConnectPresenter` |

M2 in detail:

- The QR is a link `http(s)://www.carbit.com.cn/…?action=…&ssid=…&pwd=…&ip=…&sn=…` (`action` = integers separated by
  `|`). CarbitLink rejects other domains and requires `ssid` and `pwd`. `sn` becomes the car UUID
  (`ClientVerify.setCarUUID`).
- Needs Android 10+ (`ap_version_below` before that) and Wi‑Fi turned on (`cannot_open_wifi`).
- Joins with `WifiNetworkSpecifier` (SSID + WPA2) and a `NetworkRequest` **without** `NET_CAPABILITY_INTERNET`, so the
  phone keeps its mobile data. Android shows a dialog the first time.
- Once the network is up, CarbitLink binds its sockets to it (`C29110t.m55389M(network)`) and greets
  `<QR ip>:10930` through that network's interface (`connectByAp`). From then on it is the same as M1: the head unit
  connects to 10922/10921/10920.
- Saves `ap_reconnect_ssid/pwd/ip`; when the app comes back it opens a 5-minute window that scans every 3 s and
  rejoins when it sees the SSID.

Headlink (2026-12-17): **Who creates the Wi‑Fi network** row on the phone. With "The head unit", type the name and
password, or paste the QR text (CarbitLink link or standard `WIFI:S:…;P:…;;` format). The head unit's IP comes from
the QR, the gateway, or mDNS plus a subnet sweep (`CarApLink`). Not yet tested with such a head unit.

Headlink (2026-12-18): third mode, **the phone's hotspot** (M1 with the phone's regular hotspot, for older
aftermarket head units). Android does not let an app turn that hotspot on (`startLocalOnlyHotspot` changes name and
password every time), so the user turns it on and the head unit saves it once. The hotspot is recognized **without
relying on the interface name** (on Xiaomi it is `wlan2` with a random `10.x.x.x/24` subnet, which the
`swlan`/`ap`/`softap` name filter missed): it is a Wi‑Fi interface with IPv4 that is not the link of a network the
phone joined (`CarDiscovery.hotspotsAmong`). Note: since Android 15 the phone's own hotspot **is also listed as a
`ConnectivityManager` network** (✅ `swlan0` on the test phone, Android 17), with the `LOCAL_NETWORK` capability and
no default route; so only networks with a default route and without `LOCAL_NETWORK` count as joined. In this mode no Wi‑Fi Direct group is created (it
clashed with the hotspot: "busy"), `:10930` is swept on the hotspot subnet and the log counts the devices that answer,
to tell "nobody joined" from "devices joined but none listens on 10930". The other two modes are unchanged.
✅ fake-car with a Mac on the phone's hotspot (sweep, hello and video at ~26 fps), and the phone-network mode
unchanged (2026-12-18). ✅ **Real head unit** ([#10](https://github.com/headlink-app/headlink/issues/10): aftermarket
Android 8.1, 1024×600, Xiaomi phone on Android 17, `wlan2`): PXC, control and data over the hotspot, steady 30 fps
after a first minute with send stalls; Wi‑Fi Direct and the head unit's network did not work with it (2026-12-18). That head unit **does not listen on :10930**: it connects by itself to the hotspot gateway (the phone) on 10922/10921/10920, with no mDNS or hello ✅. With Shizuku, Headlink can turn the hotspot on (the `tethering` binder, `ITetheringConnector.startTethering`, the shell's `TETHER_PRIVILEGED` permission; it uses the saved configuration) ✅ on the test phone. Setting `connectivityScope = 2` (`CONNECTIVITY_SCOPE_LOCAL`, Android 12+) in the request starts the same hotspot without sharing internet (`LocalHotspotState`, no upstream), so the head unit does not use mobile data ✅ on the test phone.

## Pending
- ~~Confirm with a BLE scan in the car~~ → it does not have it (B8); path ruled out for this head unit.
- MTU fragmentation and reassembly of received frames (`po/C30818s`, `po/C30806g`); real JSON keys for B5/B6.
- A real Wi‑Fi session with CarbitLink to confirm.
