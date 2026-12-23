# tools/

| Script | Use |
|---|---|
| `shizuku.sh` | Fallback: start the Shizuku server on the phone over adb and restart Headlink so it receives the Shizuku connection. Normally Shizuku starts by itself on boot ([ADR 0005](../docs/adr/0005-native-apps-with-shizuku.md)). |
| `ver-pantalla.sh` | Watch the stream sent to the car live on your computer, and touch it (click/drag = touch, `H` = home, `B` = back). Uses `fake-car` over adb and ffmpeg; do not use it while the real head unit is connected. |
| `radio/build.py` | Collects radio stations from public sources, tests that they really play and writes one JSON per country for the app's Radio. `.github/workflows/radio.yml` runs it every day; `--countries PE,CL` limits it and `--self-test` checks it. Corrections go in `radio/extra.json`. |
| `tv/build.py` | The same for the app's TV: free channels with evidence that the channel itself publishes the stream, tested by downloading real video. `.github/workflows/tv.yml` runs it every day. Additions (with the page where the channel publishes it) and removals (a channel's owner asks for it) go in `tv/extra.json`. |
| `site/build.py` | Builds the localized home pages of headlink-app.dev (`site/index.html`, `site/es/`, `site/ru/`, `site/ar/`, `site/zh/`) from `site/template.html` and `site/strings/<lang>.json`. Run it after changing either; `--check` fails if a page is out of date or a language misses a key. |
