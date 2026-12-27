# 0020 — One bar, in three places

- **Status:** accepted
- **Date:** 2026-12-22

## Context

The home screen had a dock and the apps had a side bar: two views with different buttons, and only the home one could go
at the bottom.

## Decision

1. **The same bar** (`CarBar`) on the home screen and with apps, on the left, on the right or at the bottom.
   It is the default; the floating bubble can be chosen on the phone and stays for those who chose it.
2. **Automatic** until the user chooses: on the side of wide screens (width/height ≥ 1.55), at the bottom of portrait and
   almost-square ones. Choosing on the phone or dragging the bar fixes it.
3. **The main app is the one next to the bar** (at the bottom, the left one). The second app splits the screen; another
   one replaces the main app; tapping the main app switches between full screen and the pair; tapping the other one swaps
   them.
4. Apps that don't fit are under *More*, with all apps, the phone mirror and *Close apps*.

## Consequences

- On a 1920×720 screen the bar takes 7.5 % of the width on a side or 15 % of the height at the bottom, hence the default.
- On portrait screens two apps are still side by side, and narrow. Stacking them is pending.
