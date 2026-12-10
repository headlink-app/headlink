# tools/

| Script | Use |
|---|---|
| `shizuku.sh` | Fallback: start the Shizuku server on the phone over adb and restart Headlink so it receives the Shizuku connection. Normally Shizuku starts by itself on boot ([ADR 0005](../docs/adr/0005-native-apps-with-shizuku.md)). |
| `ver-pantalla.sh` | Watch the stream sent to the car live on your computer, and touch it (click/drag = touch, `H` = home, `B` = back). Uses `fake-car` over adb and ffmpeg; do not use it while the real head unit is connected. |
| `site/build.py` | Builds the localized home pages of headlink-app.dev (`site/index.html`, `site/es/`, `site/ru/`, `site/ar/`, `site/zh/`) from `site/template.html` and `site/strings/<lang>.json`. Run it after changing either; `--check` fails if a page is out of date or a language misses a key. |
