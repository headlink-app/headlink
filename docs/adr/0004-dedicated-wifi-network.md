# 0004 — Dedicated Wi‑Fi network for the head unit (Wi‑Fi Direct) and automatic connection

- **Status:** accepted (2026-12-04)

## Context

Over Wi‑Fi the head unit needs a network shared with the phone. Initially we used the system hotspot, which has to be
turned on by hand. The goal is for the connection to happen automatically when getting into the car (audio already
goes over Bluetooth).

Android constraints: a regular app **cannot turn on the system hotspot** (`startTethering` is a system API) and there
is only one hotspot configuration. `LocalOnlyHotspot` changes its name and password every time, so the head unit
cannot remember it.

## Decision

1. **Own network over Wi‑Fi Direct** (`CarWifiNetwork`): a group with a fixed name `DIRECT-hl-Headlink-XXXX`, a fixed
   password (both generated once) and 5 GHz (`WifiP2pConfig.Builder`, Android 10+). The phone is the access point
   (`192.168.49.1`); the head unit sees it as a regular Wi‑Fi network and saves it. This is what CarbitLink does with
   `createGroup`. The phone keeps using its normal Wi‑Fi/mobile data at the same time (verified on a Galaxy S25).
2. **Automatic start:** associate the head unit's Bluetooth with `CompanionDeviceManager` so Android wakes the app when
   the car connects, then create the network and wait for the head unit. See
   [ADR 0008](0008-start-on-car-bluetooth.md).
3. No-code fallback: a phone automation such as "car Bluetooth connected → turn on hotspot".

## Consequences

- `CarDiscovery` treats `p2p*` interfaces as our own network (it scans them and accepts head-unit connections there).
- Permission `NEARBY_WIFI_DEVICES` (Android 13+, no location) or location (Android 12 and lower).
- Risks: the head unit might not accept `DIRECT-` networks or not reconnect by itself; the group might not coexist
  with an active hotspot (`BUSY`). In real-car tests the dashboard over Wi‑Fi and automatic reconnection worked.
