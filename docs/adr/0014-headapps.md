# 0014 — Headapps: Headlink's own apps for the car

- **Status:** accepted
- **Date:** 2026-12-21

## Context

The music view ([0013](0013-music-view.md)) lived inside the home screen and could not sit next to Maps. We need our own
kind of app, different from widgets.

## Decision

1. A **Headapp** is one of Headlink's own apps, inside the same APK, used like any other: an icon in the bar and in
   *Apps*, full screen or one side of the split screen, with the same rules. "Headapps" is a name and is not translated.
2. **Difference from a widget:** a widget shows one thing on the home screen; a Headapp takes a screen or a side and is
   navigated inside.
3. **Headlink draws them** (`HeadAppView`), with no virtual display or activity: a separate activity would share the
   package of the phone app, and Headlink moves apps between displays by package.
4. **They follow the car's theme** and are rebuilt when it changes.
5. **Turned on, off and set up on the phone**, under *Headapps*.
6. **Public APIs and each app's permission only.**
7. **One tap away:** a row at the top of *More* and a *Headapps* home widget, which resumes the last song, station or
   channel when it has room to show it.

To add one: an entry in `HeadApp`, its `HeadAppView` and, if needed, its `HeadAppSetting`s.

## Consequences

- Split screen needs Shizuku and the bar (the other app is a real one). With the bubble or without Shizuku, a Headapp
  opens in place of the widgets.

## Alternatives considered

- **An activity on a Shizuku display:** clashes because of the package (point 3).
