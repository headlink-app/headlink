# 0008 — Automatic start on the car's Bluetooth (CompanionDeviceManager)

- **Status:** accepted
- **Date:** 2026-12-04

## Context

For daily use, getting into the car required opening the app on the phone so that `MirrorService` brings up the head
unit's Wi‑Fi Direct network ([ADR 0004](0004-dedicated-wifi-network.md)). That goes against the rule of not touching
the phone while driving. The phone already connects to the head unit's Bluetooth by itself (calls and music), so that
connection signals that the car is on.

## Decision

Use the public **CompanionDeviceManager** API:

1. **Associate once**, with the car parked. In the app, the *"Link car Bluetooth"* button opens the system dialog. The
   user picks the head unit's Bluetooth there; already paired devices appear in the list. Long-pressing the button
   removes the association.
2. **Request presence events** for that association with `startObservingDevicePresence`. From Android 16 the
   `ObservingDevicePresenceRequest` variant is used. The app requests them again every time it opens, since the call
   is idempotent.
3. Android binds **`CarPresenceService`** (`CompanionDeviceService`) when that Bluetooth device connects or
   disconnects, even if the app is closed:
   - On **connect**, it starts `MirrorService` in Wi‑Fi mode or, if it is already running, cancels the pending stop.
   - On **disconnect**, `MirrorService` stops **60 s** later if the Bluetooth has not come back, in case it was just a
     short drop. Over USB, stopping is still driven by the accessory disconnecting.
4. Permissions: all three are **normal** (granted at install time):
   - `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`
   - `REQUEST_COMPANION_RUN_IN_BACKGROUND`
   - `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`

   A companion association is one of the documented exemptions that allow starting a foreground service from the
   background.

No device profile is used (`setDeviceProfile`). `DEVICE_PROFILE_AUTOMOTIVE_PROJECTION` requires a permission reserved
for system apps, which is outside what the project accepts.

## Consequences

- Once associated, the app starts by itself when getting into the car, without touching the phone. Shizuku already
  starts by itself when the phone boots ([ADR 0005](0005-native-apps-with-shizuku.md)).
- Requires Android 12 or newer; on older versions the button just says so.
- In the car, the Bluetooth event arrives with the phone screen off (2026-12-05).
- If the phone connects to the car's Bluetooth but not to the head unit's Wi‑Fi, the Wi‑Fi Direct network stays up
  until 60 s after the car is turned off.

## Alternatives considered

- **`ACL_CONNECTED` receiver:** cannot be registered in the manifest since Android 8, and a foreground service cannot
  be started from the background either.
- **Always-on service listening for Bluetooth:** drains battery, leaves a permanent notification and Samsung kills it.
- **External automation (Samsung Modes and Routines, Tasker):** works, but adds steps outside the app. Kept as a
  fallback.
