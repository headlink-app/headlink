# Architecture Decision Records

Significant design decisions are recorded here, one file per decision. Numbers are never reused (there is no 0006).

| ADR | Title | Status |
|---|---|---|
| [0001](0001-replicate-phone-side.md) | Replicate the phone side of the CarbitLink protocol | accepted |
| [0002](0002-dual-transport.md) | Support both USB and Wi‑Fi transports | accepted |
| [0003](0003-projection-modes.md) | Three projection modes with the phone screen off | accepted |
| [0004](0004-dedicated-wifi-network.md) | Dedicated Wi‑Fi network for the head unit (Wi‑Fi Direct) | accepted |
| [0005](0005-native-apps-with-shizuku.md) | Native apps on the car screen via Shizuku | accepted |
| [0007](0007-native-apps-as-main-path.md) | Native apps as the main path (no Android Auto) | accepted |
| [0008](0008-start-on-car-bluetooth.md) | Automatic start on the car's Bluetooth (CompanionDeviceManager) | accepted |
| [0009](0009-features-without-shizuku.md) | Features without Shizuku: voice messages first | accepted |
| [0011](0011-adaptive-car-ui.md) | Car UI that adapts to the head unit's resolution | accepted |

## Template

Copy this into `NNNN-short-title.md` with the next free number and add a row to the table above.

```markdown
# NNNN — Title

- **Status:** proposed | accepted | superseded by NNNN
- **Date:** YYYY-MM-DD

## Context

What problem are we solving, and what constraints apply?

## Decision

What we decided to do.

## Consequences

- ➕ Benefits.
- ➖ Costs and risks.

## Alternatives considered

- Option — why it was rejected.
```
