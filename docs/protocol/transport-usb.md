# USB transport (AOA + ADB)

> Status: 🟡 handshake identified; ✅ usage confirmed in real logs (2026-12-03).

## Findings

| # | Fact | Certainty | Source |
|---|------|:-------:|--------|
| 1 | The head unit is the USB host and switches the phone into accessory mode (AOA): `manufacturer=Carbit`, `model=CarbitDriverOversea`, `version=1.0` | ✅ | `res/xml/accessory_filter.xml`; log `AccessoryManager closeAccessory:UsbAccessory[...]` |
| 2 | A **minimal ADB daemon** (`jadbd`) runs on top of the accessory fd: the car acts as the ADB client | 🔎 | `libjadbd.so` (`AOATransport`, `TransportBase`, `AgentStream`, `SockStream`) |
| 3 | Handshake: the car sends `CNXN` (version `0x01000000` or `0x01000001`, `maxdata`, payload `host::<uuid>`). The phone answers `CNXN` with the same version, the car's `maxdata` (or 4096 for the old version) and the banner `device::ro.product.name=jadbd;…` | 🔎 | `TransportBase::handleConn`, `AOATransport::buildConnection` |
| 4 | **No ADB authentication** (there is no `AUTH` handling) | 🔎 | no `AUTH` strings/paths in `libjadbd.so` |
| 5 | Streams: `OPEN "tcp:<port>"` → socket to `127.0.0.1:<port>`; `OPEN "localabstract:<name>"` → local socket; anything else → rejected | 🔎 | `SockStream::createTcpSock/createLocalSock`, string `unsupported socket name` |
| 6 | In a real session the car opened `127.0.0.1:10921` (control) and `:10920` (data) through this tunnel | ✅ | CarbitLink log from a real-car session, 2026-12-03 (accept ctrl/data from 127.0.0.1) |
| 7 | The ADB header is the standard one: 6 × u32 LE (`cmd, arg0, arg1, len, crc, magic = cmd ^ 0xFFFFFFFF`) | 🔎 | `buildConnection` checks `cmd ^ magic == 0xFFFFFFFF` |

## Implication for our app

Implement a minimal ADB daemon in Kotlin on top of the accessory's `ParcelFileDescriptor`: `CNXN`, `OPEN` (only `tcp:`), `OKAY`, `WRTE`, `CLSE`. ADB is a public, documented protocol.

## Open questions
- Exact banner contents and whether the car validates it.
- What the car does with the `uuid` in `host::` (the app forwards it to Java via `gJAdbdOnUuidReceivedID`).
