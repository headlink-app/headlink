# Compatibility

Head units known to work (or not) with Headlink. Headlink talks to the head unit's built-in CarbitLink/EasyConn
receiver, so in principle any head unit that works with the CarbitLink phone app may work.

| Head unit / car | CarbitLink version | USB | Wi‑Fi | Notes | Reported by |
|---|---|:-:|:-:|---|---|
| Jetour X70 Plus (factory head unit, 1920×720) | ? (protocol studied against phone app 6.6.2) | Yes | Yes | Reference device. Dashboard, native apps, touch, steering-wheel keys; 30 fps. Plugging in USB while a Wi‑Fi session is active once froze the head unit. | maintainer |
| Aftermarket head unit, Android 8.1, 1024×600 | ? | ? | Yes, over the phone's hotspot | Works with **The phone's hotspot** (v0.3.1 or later), also with the hotspot turned on by Headlink; 30 fps. The other two Wi‑Fi modes didn't work on it. | [#10](https://github.com/headlink-app/headlink/issues/10) |

Legend: **Yes** works · **Partial** works with issues (see notes) · **No** does not work · **?** not tested.

## How to report your head unit

The phone app includes an opt-in **Compatibility report** that collects what the head unit says about itself, so
support for other models can be added.

1. In the phone app, go to the section **Help us with other head units** and turn on **Compatibility report**
   (off by default).
2. Connect to the car as usual (USB or Wi‑Fi) and use it for a session or two. With the option on, the session log
   also records the head unit's protocol messages, already sanitized.
3. Back in the same section, tap **Send report**. The app builds a plain-text report with the phone model, Android
   version and the technical lines (protocol, network, video) of your last sessions. It **never** includes MAC
   addresses, head-unit IDs, keys, touches, messages, opened apps or destinations.
4. Review the text, then choose **Open GitHub**: the report is copied to the clipboard and the
   [head-unit report](https://github.com/headlink-app/headlink/issues/new?template=head_unit_report.yml) issue form
   opens. Paste it there, add the car make/model/year and what worked. You can also share it by other means.

There is no server: nothing is sent unless you submit it yourself.
