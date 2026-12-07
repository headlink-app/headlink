#!/usr/bin/env bash
# Muestra en la Mac, en vivo, lo que el teléfono transmite al autoradio, y permite tocarlo:
# clic/arrastre = toque del auto, H = inicio, B = atrás.
# Usa el auto falso (app/tools/fake-car) por adb y ffmpeg para decodificar.
# Requisitos: teléfono por USB con depuración, app Headlink abierta, ffmpeg (brew install ffmpeg).
# Nota: el teléfono atiende a un "auto" a la vez; no usar con el autoradio real conectado.
set -euo pipefail
cd "$(dirname "$0")/../app"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
./gradlew -q :tools:fake-car:installDist
for p in 10922 10921 10920; do adb forward tcp:$p tcp:$p >/dev/null; done
exec tools/fake-car/build/install/fake-car/bin/fake-car --frames 0 --view 1
