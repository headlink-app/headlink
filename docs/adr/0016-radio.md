# 0016 — Radio Headapp: stations by country, tested every day

- **Status:** accepted
- **Date:** 2026-12-22

## Context

Public station lists include dead ones, and nobody should try them one by one in a car.

## Decision

1. **Sources:** Radio Browser (public domain), Wikidata (CC0) and `tools/radio/extra.json` (our corrections). HTTPS only.
2. **The audio is tested, not the link:** `tools/radio/build.py` opens every station and requires real audio. Failures
   get a second try. Duplicates are merged and up to 400 per country are kept, by popularity.
3. **One file per country** plus an index, on headlink-app.dev.
4. **Every day, on GitHub** (`radio.yml`): the lists go to the `radio-data` branch, always a single commit. If a country
   suddenly loses more than half of its stations, its previous list is kept for up to a week.
5. **The app downloads only the chosen country's list**, at most once a day. The first country comes from the phone line
   or language, not from the location.
6. **Media3 (ExoPlayer)** plays it: Android's `MediaPlayer` could not open some HLS stations.
7. **To the rest of Headlink, `RadioService` is one more music app**, so the music view, the home widget and voice work
   with it.
8. It stops when Headlink is closed, a minute after the car leaves (some head units drop the projection while they show the
   reverse camera) and when the audio output is disconnected. During that minute it is muted if it would play through the
   phone's speaker.

## Consequences

- It uses mobile data: about 58 MB per hour at 128 kbps.
- Each station sees the listener's IP address, as with any internet radio.
- Stations are tested from GitHub's servers: one that only opens from its own country may be missing. Fix it in
  `extra.json`.

## Alternatives considered

- **Asking Radio Browser from the app:** untested stations, and its server would see every user.
- **Lists inside the APK:** they get old.
