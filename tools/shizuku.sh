#!/usr/bin/env bash
# Arranca el servidor de Shizuku en el teléfono conectado por adb (ADR 0005).
# Hay que repetirlo tras cada reinicio del teléfono (o si adb se reinicia).
set -euo pipefail
dir=$(adb shell pm path moe.shizuku.privileged.api | head -1 | sed 's/package://; s/base.apk//' | tr -d '\r')
[ -n "$dir" ] || { echo "Shizuku no está instalado en el teléfono" >&2; exit 1; }
adb shell "${dir}lib/arm64/libshizuku.so"
sleep 1
adb shell ps -A | grep -q shizuku_server && echo "Shizuku en ejecución ✅" || { echo "Shizuku no arrancó" >&2; exit 1; }

# Shizuku solo entrega su conexión (binder) a una app cuando el proceso de esa app ARRANCA (log del servidor:
# "BinderSender: Uid … starts" → "send binder to user app …"). Si Headlink ya estaba abierta, no la recibe:
# hay que reiniciarla. (La lista "Aplicaciones autorizadas" de Shizuku puede mostrar 0 igual; no importa.)
if adb shell pm path app.headlink >/dev/null 2>&1; then
  adb shell am force-stop app.headlink
  adb shell am start -n app.headlink/headlink.app.MainActivity >/dev/null
  echo "Headlink reiniciada para recibir la conexión de Shizuku ✅"
fi
