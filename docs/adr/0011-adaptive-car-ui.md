# 0011 — Car UI that adapts to the head unit's resolution

- **Status:** accepted (phases A, B and C in v0.2.0; D covered by [0012](0012-home-widgets.md) and [0020](0020-one-bar-three-places.md))
- **Date:** 2026-12-14

## Context

The car UI was drawn at a fixed 240 dpi, designed for 1920×720 (= 1280×480 dp, the Jetour X70 Plus). On other
resolutions the panels overlap or leave empty space: we measured 10 head unit resolutions with `fake-car`.
[Issue #10](https://github.com/headlink-app/headlink/issues/10) (an aftermarket head unit over USB) asked for it:
"the panels overlap, if that could be adjustable". The home screen uses fixed dp sizes (`HomeView`: 370 dp cards on
each side, 480 dp tall) and needs about 1100 × 480 dp.

## Decision

In phases:

- **A. Automatic density** (`CarScale`): the largest density that leaves at least 480 dp of height and 960 dp of
  width, `min(height × 160 / 480, width × 160 / 960)`. 1920×720 stays at 240 dpi; 1024×600 → 171; 800×480 and
  800×600 → 133; 1280×720 → 213; 1920×1080 → 320. It is used by the home screen, the side bar, split screen, the apps' displays, the bubble and
  the stats overlay.
- **C. Interface size** on the phone: Automatic, 90, 80 or 70 % of the automatic density. With the car connected
  the car UI is rebuilt right away (without the startup animation). Larger sizes are not offered because the home
  screen does not fit in less than 480 dp of height.
- **B. The home screen shares out the canvas** (`HomeView.applySize`): the side cards narrow (370 → 290 dp) so it
  fits in 960 dp; on narrow cards the shortcuts put the icon above the label, the song title uses two lines and the
  notifications header gets smaller. Extra height goes to the music card (and a little to the shortcuts and the mic);
  almost-square and portrait screens (width/height < 1.55: 4:3, 1304×920) use a **two-column grid**: voice on top
  and shortcuts below on the left, music and notifications on the right; with a lot of height the music card
  becomes large album art on top with the title centered below. The
  notifications card shows as many as fit (up to 9) and the dock as many apps as fit. Checked with `fake-car` at 13
  resolutions.
- **D. Portrait screens**: solved by the widget grid, which has a default layout for each shape, and by the bar at the
  bottom.

## Consequences

- ➕ None of the measured resolutions overlap; 1920×720 looks exactly as before (`CarScaleTest`).
- ➖ On narrow screens everything is a bit smaller than on the Jetour (1024×600: 960 dp wide instead of 1280).
- ➖ Changing the size while connected goes back to the home screen (apps stay open on the phone).

## Alternatives considered

- Density from the height only (`height × 160 / 480`): fixes the height, but 1024×600 is then 819 dp wide and the
  cards still overlap.
- Manual size only: every user would have to experiment; the automatic value already fits every measured size.
- Using the density the head unit reports: not reliable (a BAIC BJ30 reports `"dpi": 0`).
