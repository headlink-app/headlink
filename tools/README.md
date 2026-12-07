# tools/

| Script | Use |
|---|---|
| `shizuku.sh` | Fallback: start the Shizuku server on the phone over adb and restart Headlink so it receives the Shizuku connection. Normally Shizuku starts by itself on boot ([ADR 0005](../docs/adr/0005-native-apps-with-shizuku.md)). |
| `ver-pantalla.sh` | Watch the stream sent to the car live on your computer, and touch it (click/drag = touch, `H` = home, `B` = back). Uses `fake-car` over adb and ffmpeg; do not use it while the real head unit is connected. |
