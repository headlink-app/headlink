# 0005 — Native apps (YouTube) on the car screen via Shizuku

- **Status:** accepted (2026-12-04)
- **Context:** the WebView video mode ([ADR 0003](0003-projection-modes.md), option 1) looks like a web page and has no
  comfortable full screen. The goal is to show the user's installed YouTube app in the car, with the phone screen off.
  A regular app cannot launch other apps on its private virtual display.

## Decision

Use **Shizuku** (`shell` permissions, uid 2000) with our own *UserService* (`AppDisplayService`) running in a `shell`
process that does the same as `scrcpy --new-display`:

1. Create a `VirtualDisplay` on the input surface of our `VideoEncoder` with the flags
   `PUBLIC | OWN_CONTENT_ONLY | DESTROY_CONTENT_ON_REMOVAL | TRUSTED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED |
   TOUCH_FEEDBACK_DISABLED | OWN_FOCUS` (context with the `com.android.shell` identity).
2. `am start --display <id> -n <package>/<activity>`.
3. Car touches → `InputManager.injectInputEvent` with `setDisplayId` (reflection). Car BACK → `KEYCODE_BACK`.
4. Car HOME → the encoder switches back to the dashboard display (`VirtualDisplay.setSurface`); the app stays alive.

Interface: `app/app/src/main/aidl/headlink/app/IAppDisplay.aidl`. App side: `ShizukuBridge`, `CarDisplay`.

## Screen off

Verified (2026-12-04, Samsung Galaxy S25 Ultra, SDK 37):

- On the app's private display, YouTube is placed but never resumed (`visible=false`, `INITIALIZING`).
- On the `shell` display with the phone asleep, the system keeps it in display group 0 (`displayGroupId 0`, despite
  `OWN_DISPLAY_GROUP`) with `state OFF` → the app does not draw (23 frames, then it stops).
- **Solution (like `scrcpy --turn-screen-off`):** in app mode, `FULL_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP` keeps the
  system awake and the `shell` service turns off **only the physical panel** with
  `SurfaceControl.setDisplayPowerMode(token, OFF)` (tokens via `DisplayControl` from `services.jar` on Android 14+).
  Result: 900/900 frames, tapping a video → full-screen playback.

## Consequences

- Shizuku must be running: after a phone reboot it is started from the Shizuku app (wireless debugging) or over adb
  (`libshizuku.so`). The Shizuku permission for Headlink is granted once.
- In app mode the system is awake with a black panel: the phone's touchscreen is still active (in a pocket it only
  reaches the lock screen if a secure lock is set). Returning to the dashboard releases the wake lock and the phone
  sleeps after its normal timeout. The power button puts the system to sleep and stops the video.
- Audio comes out of the phone → car Bluetooth.
- No ad blocking and no app modification: whatever app the user has installed is shown. The same path works for any
  app (Netflix, Spotify, maps…).
- Uses hidden APIs (may break with Android updates; only affects this mode).

## Progress

- 2026-12-04: **Apps** launcher in the dashboard (grid of installed apps; favourites first: YouTube, Maps, Waze,
  Spotify, YouTube Music). Replaces the WebView video mode (removed).
- 2026-12-04: the S25 encoder **does not repeat frames** despite `KEY_REPEAT_PREVIOUS_FRAME_AFTER`: with a still image
  the video stops. The car window is redrawn every 100 ms.
- 2026-12-04: **with the phone asleep, Android also stops drawing on the dashboard display** (the earlier test only
  lasted a few seconds). The whole car session now uses a wake lock + physical panel off via Shizuku. Without Shizuku
  the panel stays on, dimmed.
- If the Shizuku server restarts, it only hands its binder to its own app; Headlink gets it when Headlink's process
  starts (see "automatic reconnection" below).
- 2026-12-04: **Samsung Auto Blocker kills Shizuku.** If turned off, by default it turns itself back on after 30 min.
  When it does, it blocks USB **and wireless** debugging and `shizuku_server` dies. Its automatic re-enable must be
  turned off in its settings (observed in real-car tests).
- 2026-12-05: **Close** button in the notification. It does not break Shizuku: the binder arrives every time the app
  process starts, so closing and reopening (even if Android kills the process) reconnects the apps service. The only
  case that still requires restarting the app is Shizuku restarting while the app is open (limit below).
- 2026-12-04: **automatic reconnection** (`ShizukuBridge.install`). If Shizuku dies, the car returns to the dashboard
  and shows "Shizuku stopped". When Shizuku comes back, the apps service reconnects and the panel is turned off again,
  without touching the phone. Tested: killing `shizuku_server` is detected instantly; if only the service process
  (`app.headlink:apps`) dies, it reconnects in ~2 s.
  **Limit:** the Shizuku server only sends the binder when the app process *starts* (`BinderSender: Uid … starts`).
  If Shizuku comes back while the app is open, the app must be restarted. `tools/shizuku.sh` does `force-stop` +
  `start` (previously `revoke`/`grant` of the permission, which in practice also killed the app).
- 2026-12-04: **floating home/back button** (draggable) over apps: our own `TYPE_APPLICATION_OVERLAY` window on the
  apps display; `SYSTEM_ALERT_WINDOW` declared and granted with `appops` via Shizuku. It is also redrawn every 100 ms
  so the encoder does not stall on a still image.
- 2026-12-04: **keyboard in the car**: needs `SHOULD_SHOW_SYSTEM_DECORATIONS` on the display and
  `IWindowManager.setDisplayImePolicy(id, LOCAL)` (direct `window` binder; `WindowManagerGlobal` fails in
  `app_process`). Without it the keyboard went to the (off) phone screen.
- 2026-12-04: the home/back button becomes a **bubble** (AssistiveTouch style, same as in split screen): top centre by
  default, draggable, remembers its position; tapping it expands home / close / back with an animation. The window only
  widens while the menu is open (it does not steal touches from the app) and after 5 s it turns semi-transparent instead
  of hiding, so the first touch is no longer lost.
- 2026-12-04: **Shizuku without a computer**. Shizuku 13.6.0 (release notes: *"Support auto start without root on
  Android13+ when connected to a trusted WiFi"*) uses the "Start on boot" option; it requires pairing once over
  wireless debugging. Once started it stays alive until the next reboot, also without Wi‑Fi in the car (what killed it
  was Samsung Auto Blocker, now without re-enable). The app shows Shizuku's status on the phone and, if an app is
  requested from the car without Shizuku, posts a notification that opens Shizuku.
- 2026-12-04: **Shizuku starts by itself after a reboot**, without a computer: paired once over wireless debugging,
  "Start on boot" enabled and the home Wi‑Fi as a trusted network. After the reboot, `shizuku_server` (uid shell)
  appeared ~90 s after power-on and the app connected to its service. `tools/shizuku.sh` remains as a fallback.
- 2026-12-04: `viewOn(slot, uri, pkg)`: opens a link (`am start -a VIEW -d … -p …`) on the apps display; used by the
  saved-places shortcuts of the *Navigate* card to open Maps already navigating.
- 2026-12-04: **"back" on an app's first screen** left the display empty and black (there is no launcher without
  system decorations). After each "back" or touch we query `getAllRootTaskInfosOnDisplay` (via Shizuku,
  `hasVisibleTask`): no visible tasks → back to the dashboard; in split screen, that side's picker opens. Tested with
  Maps (bubble back) and with the car's BACK key (`fake-car --key 1044@frame`). Polled every 100 ms for 1.5 s: BACK to
  dashboard ~0.25 s (previously, with a single 0.7 s wait, ~0.9 s).
- 2026-12-04: **per-app density**: at 240 dpi the display is 1280×480 dp and YouTube thinks it is a phone in landscape:
  it forces full screen and its exit-full-screen button does nothing. YouTube now runs at 192 dpi (720 px = 600 dp,
  tablet class): it shows video + list and enters/exits full screen correctly (tested with `input -d`). Other apps stay
  at 240 dpi; changed with `setSlotDpi` (`VirtualDisplay.resize`). The bubble uses a fixed size.
- 2026-12-04: **Spotify and YouTube Music also at 192 dpi**. In Spotify, "now playing" (with lyrics) is an activity
  locked to portrait (`NowPlayingActivity`, `USER_PORTRAIT`) that Android shows as a letterboxed column. In the tablet
  layout it is a side panel that expands to full screen in landscape. Rejected:
  `am compat enable OVERRIDE_ANY_ORIENTATION_TO_USER` and `wm set-ignore-orientation-request`: at 480 dp tall Android
  still honours the requested orientation (it only ignores it on screens ≥ 600 dp).
- 2026-12-04: `SHOULD_SHOW_SYSTEM_DECORATIONS` removed: with that flag Samsung drew its (DeX-style) taskbar at the
  bottom of the display and apps like Maps did not use the full height. The local IME policy **is enough** for the
  keyboard to appear on the app's display (tested in split screen with Maps).
- 2026-12-04: the wake lock becomes `SCREEN_BRIGHT`: with `SCREEN_DIM` apps dimmed after ~25 s without touches.
- 2026-12-04: YouTube previously opened on the phone (portrait) and moved to the car kept its phone home screen: one
  giant video instead of the grid. `launchFreshOn` reopens it from scratch (`--activity-clear-task`) only if its task
  is on another display; if it was already in the car (e.g. with a video playing), it is just brought to front.
  Verified in the viewer: 3 columns at 192 dpi.
- 2026-12-22: the full-screen app and its bubble are now **drawn in our own window** (`AppScreen`, a `TextureView` that
  feeds the apps display), like split screen and the side bar already did. Apps that hide overlays (Android Settings)
  removed the bubble, and with it the redraw that kept the encoder running: the car image froze. Our window is now the
  only producer of the encoder.
