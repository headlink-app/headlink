# 0013 — Our own music view, with the library of the user's app

- **Status:** accepted; where it is shown, replaced by [0014](0014-headapps.md)
- **Date:** 2026-12-21

## Context

We want to search songs, pick playlists and control music on a large screen made for the car instead of a stretched
phone app. Android has a public API for that (`MediaBrowserService`), but each app decides who can see its library:
Spotify and the official YouTube Music don't accept Headlink.

## Decision

1. **One generic view, not one per app.** `MusicLibrary` connects to any app that offers its library (`MusicApps` finds
   them on the phone, without a fixed list). The user picks one and it stays; if there is only one, it is used.
   `MusicScreen` draws what the app publishes: sections as tabs, folders, queue, search, seek and up to two of the app's
   own buttons.
2. **Only with the app's permission.** We introduce ourselves as Headlink. If the app refuses, the user can open it or
   pick another. No borrowed signatures, no impersonation, no patched apps.
3. **Search by voice**, no keyboard in the car.
4. In half of the split screen it shows only what is playing; a button shows or hides the library.
5. **Visualizations** (`MusicVisual`): equalizer, spiral and kaleidoscope in the theme's colors. They measure the
   phone's sound output with Android's `Visualizer`.
6. Works without Shizuku.

## Consequences

- With apps that don't share their library nothing changes: the app itself opens.
- Lists may come from the internet and fail: they are kept 30 min in memory and retried.

## Alternatives considered

- **Spotify Web API:** its terms forbid voice control and limit the number of users.
- **Reading and tapping the real app through Shizuku:** slow, and it breaks with every redesign.
