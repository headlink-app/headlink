# 0012 — Home screen with resizable widgets

- **Status:** accepted
- **Date:** 2026-12-21

## Context

The car home screen (`HomeView`) had fixed cards: music and shortcuts on the left, the microphone in the middle and
notifications on the right. The adaptive panel ([ADR 0011](0011-adaptive-car-ui.md)) stretched them to each screen,
but they could not be moved, resized or joined by others, and tall screens left empty space.

## Decision

1. **Grid from the canvas.** Between the top bar and the bar with the apps ([0020](0020-one-bar-three-places.md)), cells of
   about 190×100 dp with a 14 dp gap; 6×4 on a 1920×720 head unit with the bar on a side.
2. **Widgets with allowed sizes** in cells. Each widget lays its content out from its size in dp (short, narrow,
   tall, wide).
3. **Free placement.** Each widget keeps its cell and size. A dropped widget stays where it was dropped; widgets that
   are not in the way stay put; those in the way move to the nearest free spot, then shrink, and if they still do not
   fit they are removed on release (they come back with *Add*). While the gesture lasts, everything is computed from
   the layout at its start, so moving back undoes it.
4. **One layout per grid shape** (`cols×rows`). The default layout is placed in order: by columns on wide screens
   (same as the previous home screen), by rows on portrait ones.
5. **Editing in the car** with a long press: drag to move, the corner to resize, the size chip for the next size,
   × to remove, *Add*, *Default* and *Done*. **Blocked while moving:** with the location permission, when the phone's
   last known location reports more than 5 km/h (passive, no extra battery); without it, editing is not blocked.
6. **~250 ms animation** (`ChangeBounds`), short and without blur, since every frame is encoded and sent to the car.
7. **MVP widgets:** Music, Voice, Notifications and Shortcuts, plus **Next event** from the phone's calendar
   (calendar permission granted on the phone) with *Go* to its address in the chosen navigation app. Added later:
   **Favorite contacts** (starred on the phone, two taps to call) and **Headapps** ([0014](0014-headapps.md)).
   - The **Map** is in the default layout, where the microphone was (voice is already in the bar). If the Map Headapp is
     off, the microphone takes its place. Layouts already edited are kept.
   - The music widget is called **Media**: it also shows the radio and the TV picture. Without notification access it
     controls what was started from the Headapps; the access is only needed for music started elsewhere.
   - While an app covers the home screen, its widgets rest.
8. The grid engine is pure Kotlin (`headlink.app.widgets`), unit tested on the JVM.

## Consequences

- New widgets only need a view, their sizes and how they adapt.
- The animation briefly raises video traffic; measured with `[stats]`.

## Alternatives considered

- **Order plus first free spot:** tried in a mockup; a widget could not be left lower down (it always snapped up).
- **Smaller cells:** more freedom, but more odd sizes to design for each widget.
- **Editing only on the phone:** safer but less direct; it can be added later.
