# Video channel

> Status: 🟡 encapsulation confirmed against the original app; alternative modes still missing (JPEG, "movie mode" with timestamps).

## Findings

| # | Fact | Certainty | Source |
|---|------|:-------:|--------|
| 1 | The data channel is TCP `:10920` (over USB it arrives through the ADB tunnel `tcp:10920`) | ✅ | Real logs 2026-12-03; `MirrorServer` |
| 2 | *Pull* model: the car sends a `0x72 REQ_RV_DATA_NEXT` header (8 B, no body) for every frame it wants | ✅ | Real logs; fake-car against CarbitLink |
| 3 | Response: `u32 LE length` + frame bytes. **No** 8 B control-protocol header | ✅ | fake-car against CarbitLink (150 frames decoded) |
| 4 | Length `0` = no frame ready; the car asks again | ✅ | fake-car against CarbitLink (4 empty out of 154 requests) |
| 5 | H.264 frames in Annex‑B (`00 00 00 01`), one per response | ✅ | ffprobe on the fake-car output |
| 6 | SPS/PPS (NAL 7/8) go in a response of their own, right before the keyframe | ✅ | fake-car against CarbitLink |
| 7 | Real session: 1920×720, H.264 High, ~36 fps chosen by the phone, 4 Mbps requested by the car | ✅ | Real logs 2026-12-03 |
| 8 | The phone decides the fps: the car requests with `fps=0` and over USB it pulled ~40/s when ~40 were available; whether it supports 60 is untested | ✅ / ❓ | Real-car sessions (project research notes, not published) |
| 8 | There are modes with a per-frame timestamp ("movie mode"), disabled in the real session | 🔎 | Static (encoder classes in `net.easyconn.carman`) |

## Open questions

- What does the car do if we answer with a size different from the one requested?
- Does the car tolerate a long GOP (keyframe every >1 s)? Our PoC uses 1 s.
- Exact format of the timestamp mode and of the JPEG codec (not used by this head unit).

## Detail

```
car → phone   [0x72 0x00][0x00 0x00][00 00 00 00]      (header, bodyLen=0)
phone → car   [len u32 LE][len bytes Annex-B]           (len=0 ⇒ no frame)
```

Implementation: `VideoFrameWriter` in `app/core/protocol/.../VideoChannel.kt`. Verification tool:
`app/tools/fake-car` (fake car that requests N frames and saves them to `.h264`).

Cross-validation (2026-12-03, Samsung test phone, via `adb forward`):

| Server | Result in fake-car |
|----------|-----------------------|
| Original CarbitLink | 150 frames, H.264 High 1920×720, 22.6 fps, decodes with ffmpeg (phone UI) |
| Our app (`headlink.app`) | 150 frames, H.264 High 1920×720, 29.9 fps, test pattern + touches received |
