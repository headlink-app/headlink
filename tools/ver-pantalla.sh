#!/usr/bin/env bash
# Muestra en la Mac, en vivo, lo que el teléfono transmite al autoradio, y permite tocarlo:
# clic/arrastre = toque del auto, H = inicio, B = atrás.
# Usa el auto falso (app/tools/fake-car) por adb y ffmpeg para decodificar.
# Requisitos: teléfono por USB con depuración, app Headlink abierta, ffmpeg (brew install ffmpeg).
# El teléfono atiende a un "auto" a la vez: si hay pruebas en curso (tools/probar.sh), otro visor o el autoradio
# conectado, avisa y espera; se abre solo al quedar libre (Ctrl+C para no esperar).
#
# Uso: tools/ver-pantalla.sh [ANCHOxALTO] [más opciones de fake-car]   (por defecto 1920x720, la Jetour)
# Resoluciones de radios conocidas (ADR 0011): 1920x720, 1280x480, 1280x720, 1920x1080, 1024x600, 1024x536,
# 800x480, 800x600, 1024x768, 1304x920, 768x1024 y 600x1024 (verticales). Cada cambio de tamaño es una conexión nueva (con la animación).
set -euo pipefail
cd "$(dirname "$0")/../app"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"

# Quién está usando el teléfono como auto (vacío = nadie).
ocupado() {
  if pgrep -f '[Pp]ython[0-9.]* tools/probar/probar\.py' >/dev/null || pgrep -f '^[^ ]*bash [^ ]*tools/probar\.sh' >/dev/null; then
    echo "Hay pruebas en curso (tools/probar.sh)"
  elif pgrep -f 'headlink\.fakecar\.MainKt' >/dev/null; then
    echo "Ya hay otro visor o auto falso abierto"
  # Conexiones establecidas (01) en los puertos 10920 y 10921 del teléfono.
  elif adb shell cat /proc/net/tcp /proc/net/tcp6 2>/dev/null </dev/null | awk '$2 ~ /:2AA[89]$/ && $4 == "01" { si = 1 } END { exit !si }'; then
    echo "El teléfono ya está conectado a un auto"
  fi
}

esperar_libre() {
  local quien antes=""
  while quien=$(ocupado); [[ -n $quien ]]; do
    [[ $quien == "$antes" ]] || echo "$quien: espero a que termine y abro el visor (Ctrl+C para salir)."
    antes=$quien
    sleep 2
  done
  [[ -z $antes ]] || echo "Listo, abro el visor."
}

esperar_libre # antes de compilar: rehacer el auto falso estorba al que está abierto
./gradlew -q :tools:fake-car:installDist </dev/null
esperar_libre # por si algo empezó mientras compilaba
for p in 10922 10921 10920; do adb forward tcp:$p tcp:$p >/dev/null; done
size=()
if [[ ${1:-} =~ ^([0-9]+)x([0-9]+)$ ]]; then
  size=(--width "${BASH_REMATCH[1]}" --height "${BASH_REMATCH[2]}")
  shift
fi
exec tools/fake-car/build/install/fake-car/bin/fake-car --frames 0 --view 1 ${size[@]+"${size[@]}"} "$@"
