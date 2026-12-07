# 0002 — Support both USB and Wi‑Fi transports

- **Status:** accepted
- **Date:** 2026-12-04

## Context

The head unit supports USB connections (confirmed in real logs) and, according to the code, Wi‑Fi. High latency over
Wi‑Fi had been noticed with another phone. Both transports end up at the same TCP servers on the phone (`:10921`
control, `:10920` data).

## Decision

`:core:transport` exposes a single abstraction (the control and data servers) and two ways to reach them:

1. **USB**: a minimal in-app ADB daemon over AOA that forwards `OPEN tcp:N` to `127.0.0.1:N`. Implemented first
   (confirmed in the car, lower latency).
2. **Wi‑Fi**: the phone's hotspot / Wi‑Fi Direct group on 5 GHz. Implemented second (see
   [ADR 0004](0004-dedicated-wifi-network.md) and [Wi‑Fi transport](../protocol/transport-wifi.md)).

## Consequences

- ➕ `:core:protocol` and the session logic do not depend on the transport.
- ➕ USB needs neither the system ADB nor special permissions: Android hands over the AOA file descriptor.
- ➖ We maintain our own ADB daemon (limited to CNXN/OPEN/OKAY/WRTE/CLSE).
- ➖ Wi‑Fi required additional reverse engineering.

## Alternatives considered

- Wi‑Fi only: rejected as the first option because of the perceived latency and the extra work.
- USB only: rejected; both options are wanted.
