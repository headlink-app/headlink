#!/usr/bin/env bash
# Muestra en la Mac, en vivo, lo que el teléfono transmite al autoradio, y permite tocarlo:
# clic/arrastre = toque del auto, H = inicio, B = atrás.
# Usa el auto falso (app/tools/fake-car) por adb y ffmpeg para decodificar.
# Requisitos: teléfono por USB con depuración, app Headlink abierta, ffmpeg (brew install ffmpeg).
# Nota: el teléfono atiende a un "auto" a la vez; no usar con el autoradio real conectado.
#
# Uso: tools/ver-pantalla.sh [ANCHOxALTO] [más opciones de fake-car]   (por defecto 1920x720, la Jetour)
# Resoluciones de radios conocidas (ADR 0011): 1920x720, 1280x480, 1280x720, 1920x1080, 1024x600, 1024x536,
# 800x480, 800x600, 1024x768, 1304x920, 768x1024 y 600x1024 (verticales). Cada cambio de tamaño es una conexión nueva (con la animación).
set -euo pipefail
cd "$(dirname "$0")/../app"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
./gradlew -q :tools:fake-car:installDist
for p in 10922 10921 10920; do adb forward tcp:$p tcp:$p >/dev/null; done
size=()
if [[ ${1:-} =~ ^([0-9]+)x([0-9]+)$ ]]; then
  size=(--width "${BASH_REMATCH[1]}" --height "${BASH_REMATCH[2]}")
  shift
fi
exec tools/fake-car/build/install/fake-car/bin/fake-car --frames 0 --view 1 ${size[@]+"${size[@]}"} "$@"
