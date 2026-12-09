# Input channel (touch and keys)

> Status: 🟡 single finger and keys ✅; two fingers ✅ in the car's logs and ✅ pinch-to-zoom on the real car (YouTube and Google Maps, 2026-12-09).
> See the evidence rules in `AGENTS.md`.

## Findings

| # | Fact | Certainty | Source |
|---|------|:-------:|--------|
| 1 | `REQ_SCREEN_EVENT`: LE body `type, x, y, slot, keyValue` (5 × i16) + optional `timeSpan` i64; `type` 1 = UP, 2 = DOWN, 3 = MOVE, 4 = KEY | ✅ | `Protocol.ReqScreenEvent`; session logs; `core/protocol/Messages.kt` |
| 2 | Keys (`type` 4): 1042 HOME, 1043 MENU, 1044 BACK | ✅ | session logs, `KeyCode` |
| 3 | The car announces `touchMode=0` (no multi-touch) in `ConfigCaptureRequest` | ✅ | real-car session log, 2026-12-05 ("car config") |
| 4 | Even so, it sends the 2nd finger with `slot=1`. Two-finger sequence: `DOWN s0` · `DOWN s0` (repeated) · `DOWN s1` · moves · `UP s0` · `UP s1` · `UP s0` (with finger 1's position) | ✅ (DOWN/UP); 🔎 MOVE with `slot` (not logged) | real-car session logs, 2026-12-05 (one of them over Wi‑Fi) |
| 5 | CarbitLink injects with per-finger state (ignores a repeated DOWN and MOVE/UP for a finger already up; `POINTER_DOWN/UP` with index), but **only if `touchMode & 1`**: with this car it forces `slot=0`, so pinch does not work even with CarbitLink | 🔎 | jadx `common/base/C28001t1.m51572n`, `Protocol.ReqConfigCapture.isSupportMiltPoint()` |

## Our implementation

`TouchTracker` (`:core:protocol`) applies CarbitLink's logic but always uses the `slot`; `CarDisplay` injects
`MotionEvent`s with all fingers (`IAppDisplay.touchPointers`) into the full-screen app, the split-screen panes
and the mirror. `fake-car --pinch "cx,cy,d1>d2@frame"` reproduces the car's sequence; in the viewer,
trackpad pinch or ⌥ + drag.

## Open questions

- Do the car's MOVE events carry each finger's `slot`? (expected yes; add a MOVE log if pinch fails in the car).
- Does it send more than two fingers? (from the 3rd on they are ignored, like CarbitLink does).
