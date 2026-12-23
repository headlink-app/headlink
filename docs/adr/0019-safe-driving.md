# 0019 — Safe driving: one setting for the whole app

- **Status:** accepted
- **Date:** 2026-12-22

## Context

The TV hid its image while driving, but YouTube and the phone mirror still showed video.

## Decision

1. **One switch** on the phone, on by default. Turning it off asks for confirmation.
2. **While moving, video apps and the mirror don't open.** If they were open when the car starts moving, they are paused
   and removed; an app that can't be paused is closed. Maps, music and messages don't change. TV opens with audio only.
3. **A video app** is one that declares itself as such to Android (`CATEGORY_VIDEO`) or is in a short list.
4. Editing the home screen is also blocked while moving.
5. **Moving or parked** (`Parked`): speed from the phone's GPS and, without GPS, vibration. When in doubt, no video.
   After driving it waits 30 s, so video doesn't appear at every traffic light.

## Consequences

- The GPS stays on while the car is connected. The position is not used or saved.
- It doesn't cover video inside other apps (a browser, a chat) or games.
- Without GPS and with the engine running, vibration might keep video closed; not measured in the car yet.

## Alternatives considered

- **Covering the app and keeping its audio:** there was no way to pause or control the video under the cover.
