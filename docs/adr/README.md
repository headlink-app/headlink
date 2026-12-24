# Architecture Decision Records

Significant design decisions are recorded here, one file per decision. Numbers are never reused (there is no 0006 or 0010).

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
| [0012](0012-home-widgets.md) | Home screen with resizable widgets | accepted |
| [0013](0013-music-view.md) | Our own music view, with the library of the user's app | accepted |
| [0014](0014-headapps.md) | Headapps: Headlink's own apps for the car | accepted |
| [0015](0015-update-notice.md) | New version notice from the website | accepted |
| [0016](0016-radio.md) | Radio Headapp: stations by country, tested every day | accepted |
| [0017](0017-full-screen-app-in-our-window.md) | With the bubble, the full screen app is drawn in our window | accepted |
| [0018](0018-tv.md) | TV Headapp: free channels by country | accepted |
| [0019](0019-safe-driving.md) | Safe driving: one setting for the whole app | accepted |
| [0020](0020-one-bar-three-places.md) | One bar, in three places | accepted |
| [0021](0021-car-or-phone-hands-free.md) | Hands-free through the car or the phone | accepted |
| [0022](0022-map.md) | Map Headapp: a co-pilot, not another navigator | accepted |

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
