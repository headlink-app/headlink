# 0017 — With the bubble, the full screen app is drawn in our window

- **Status:** accepted
- **Date:** 2026-12-22

## Context

With the bubble menu, the full screen app sent its display straight to the encoder, which doesn't reliably repeat frames
when the image is still. The video stayed alive only because the bubble, a floating window, kept redrawing. Apps that
hide floating windows, such as Settings, removed it and the video dropped to 0 fps.

## Decision

The app is drawn in a `TextureView` of our own window (`AppScreen`), as the split screen and the bar already did. The
bubble, its menu, the voice panel and the statistics are views of that window, which is the encoder's only producer for
the whole session.

## Consequences

- ➕ The video doesn't depend on what the app does.
- ➕ No more producer changes in the encoder, the source of other freezes.
- ➖ One more GPU composition; not measured on slow phones.

## Alternatives considered

- **Reconnecting the surface when frames stop:** it sometimes stayed at 0 fps.
- **A floating window the app can't hide:** that is an Android protection; we don't work around it.
