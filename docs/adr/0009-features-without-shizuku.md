# 0009 — Features without Shizuku: voice messages first; Shizuku Next on hold

- **Status:** accepted
- **Date:** 2026-12-05

## Context

An external design document ("Basic mode and Advanced mode") proposed separating what works without Shizuku (media,
navigation, messages, calls via official APIs) from what needs Shizuku (projecting apps), and switching to the
**Shizuku Next** fork.

Without Shizuku we already had: dashboard, music control (`MediaSession`), notifications card, voice commands, and
routes to saved places via intents to Maps/Waze. The most useful thing for driving was missing: **listening to and
replying to messages without looking at or touching the phone** (driver-safety rule).

About Shizuku: the test phone runs official Shizuku 13.6.0 (January 2026), which already starts by itself on a
trusted Wi‑Fi (ADR 0005). Its development is slow, but there is no announcement of abandonment. Shizuku Next keeps the
package and API (no code changes needed) and adds a watchdog and TCP mode, but: it is a community project with several
repos of the same name; installing it means uninstalling the official one (different signature) and pairing again; on
**Android 17** the watchdog forces TCP mode to stay on (debugging port open on every network, including the Wi‑Fi
Direct network with the car; it still asks to authorise the key on the phone); and it does not solve Samsung Auto
Blocker killing it. Its watchdog is not fully useful to us either: Shizuku only hands the binder to apps as they start
(limit noted in ADR 0005).

## Decision

1. **Messages read aloud and voice replies** without Shizuku, like Android Auto does: messages are read from
   notifications (`MessagingStyle`, same notification-access permission) and answered with the notification's "Reply"
   action (`RemoteInput`). The text is always repeated back and confirmation is asked before sending. Only the sender
   is shown on screen.
2. Next candidates without Shizuku: a turn-by-turn card read from the Maps notification, and optional video blocking
   while the car is moving (GPS speed).
3. **Do not** use SDKs/APIs that need third-party accounts, keys or quotas (Google Navigation SDK, Mapbox, YouTube
   Data API, Spotify App Remote): native apps already cover that, and these add accounts and costs.
4. **Shizuku Next is on hold**: we stay with the official one. If tried, it will be as an experiment on the phone
   (reboot → start in the car without Wi‑Fi) and documented as optional, never as a requirement. The code does not
   depend on the variant.
5. **Basic and advanced mode**: advanced = Shizuku running and permitted. Without Shizuku the app runs in basic mode
   (dock with an explanation, navigation on the phone with the turn-by-turn card, messages and voice). A phone setting,
   "Basic mode (without Shizuku)", forces it even when Shizuku is running, to test that experience. Implemented in
   `ShizukuBridge.forcedBasic` / `advanced()`: in forced mode the apps service is hidden (`service` = `null`) and the
   rest of the code behaves as without Shizuku.

## Consequences

- Messages work even when Shizuku is not running, with the screen off and without opening the app.
- Depends on each app publishing `MessagingStyle` and a reply action (WhatsApp, Telegram and Google Messages do); if
  there is no action, the message is only read.
- Automatically reading messages that arrive during the session may read something private aloud in front of
  passengers; touching the panel silences it, and it can be turned off from the car ("Read on arrival" switch in the
  notifications card), by voice or in the phone app.

## Alternatives considered

- Switch to Shizuku Next now: rejected for the time being (risks above, partial benefit).
- Open the chat in the car (already possible with Shizuku): requires reading and typing on screen; worse for driving.
