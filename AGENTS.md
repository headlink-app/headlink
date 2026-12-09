# AGENTS.md

Guide for AI coding agents (Claude Code, Codex, Cursor…) and humans working on this repo. Read it before changing code.

## Context

Headlink replicates the **phone side of the CarbitLink / EasyConn projection protocol** so an Android phone can show its
own car dashboard and native apps (through Shizuku) on Chinese head units, over USB or Wi‑Fi, without the CarbitLink
app. Reference car: **Jetour X70 Plus (2023)**.

- Protocol spec: [`docs/protocol`](docs/protocol/README.md). Decisions: [`docs/adr`](docs/adr/README.md).
- Architecture: [`docs/architecture.md`](docs/architecture.md). Head units: [`docs/compatibility.md`](docs/compatibility.md).

## Layout

| Path | What |
|---|---|
| `app/app` | Android app (`headlink.app`, applicationId `app.headlink`): service, encoder, car dashboard, Shizuku bridge |
| `app/core/protocol` | Protocol (`headlink.protocol`): packets, PXC, control/data channels. Pure JVM, unit tested |
| `app/core/transport` | Transports (`headlink.transport`): USB AOA + ADB tunnel, Wi‑Fi discovery |
| `app/tools/fake-car` | Head unit simulator (`headlink.fakecar`) |
| `tools/` | Helper scripts (start Shizuku over adb, watch the stream live) |

## Rules

1. **No third-party code or binaries**: no CarbitLink/EasyConn APKs, decompiled sources, `.so` files or raw captures.
   Docs cite only minimal facts (constants, field names, class names) as evidence.
2. **Evidence first**: every protocol fact in `docs/protocol` states its source and certainty:
   `✅ confirmed` (seen in a capture or on a real car) · `🔎 inferred` (static analysis) · `❓ hypothesis`.
3. **No personal data** anywhere in the repo (MACs, head-unit IDs, device names, locations, logs). Logs shared
   publicly go through the compatibility report (`CompatReport`), which sanitizes them.
4. **Driver safety**: the app must never require touching the phone while driving; everything is controlled from the
   head unit.
5. **Real hardware**: never run destructive commands against a head unit (flashing, `rm`, writing partitions).
6. **UI**: no emojis. Icons are **Material Symbols Rounded** (filled, Apache 2.0) as vector drawables in
   `app/app/src/main/res/drawable/ic_*.xml`, from
   `google/material-design-icons/symbols/web/<name>/materialsymbolsrounded/<name>_fill1_24px.svg`, applied with
   `Icons.setIcon`. Typographic symbols (→, «», ·) are fine; third-party content is shown as is.
7. **Architecture decisions** → new ADR in `docs/adr/`. Protocol discoveries → update `docs/protocol/` in the same change.
8. Identifiers in English; new docs in English. Existing code comments are mostly Spanish and may stay.
9. **Every new UI string must ship in all supported languages** (the README languages: English, Spanish, Russian,
   Arabic and Simplified Chinese). Never hard-code visible text: add it to `res/values*/strings_<group>.xml`
   (English in `values/`, the fallback; plus `values-es`, `values-ru`, `values-ar`, `values-zh-rCN`) with the **same keys
   in all five files**, and read it with `context.tr(R.string.x)` / `trPlural` (`AppLocale.kt`), never `getString`.
   Use positional formats (`%1$s`) and `<plurals>` for counts. A change with a string missing in any language is not
   done. Exceptions: developer logs (`SessionLog`), the compatibility report and everything voice-related (commands,
   examples and text read aloud), which stays in Spanish for now. Adding a README language means adding it to the app
   too (`AppLocale.LANGUAGES` and its `values-*` folder).

## Commands

```bash
cd app && ./gradlew test                                  # JVM tests (protocol, transport, app logic)
cd app && ./gradlew :app:installDebug :tools:fake-car:installDist
adb forward tcp:10921 tcp:10921 && adb forward tcp:10920 tcp:10920 \
  && app/tools/fake-car/build/install/fake-car/bin/fake-car --out /tmp/x.h264
#   fake-car: --frames N --touches 0 --tap "x,y@frame;…" --drag "x1,y1>x2,y2@frame"
#             --pinch "cx,cy,d1>d2@frame" --key "1044@frame" (BACK; 1042 HOME)
adb shell am force-stop net.easyconn.carman.wws          # free ports 10920/10921 if CarbitLink is installed
./tools/shizuku.sh                                        # start Shizuku over adb
./tools/ver-pantalla.sh                                   # watch the stream sent to the car live (ffplay)
```
