<div align="center">

<h1><img src="docs/media/logo.png" alt="Headlink" width="520"></h1>

**Las apps de tu teléfono en el radio chino de tu auto. Sin Android Auto, sin CarPlay, sin adaptador.**

[![CI](https://img.shields.io/github/actions/workflow/status/headlink-app/headlink/ci.yml?branch=main&label=CI)](https://github.com/headlink-app/headlink/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/headlink-app/headlink?include_prereleases)](https://github.com/headlink-app/headlink/releases)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

[English](README.md) · Español · [Русский](README.ru.md) · [العربية](README.ar.md) · [简体中文](README.zh-CN.md)

<img src="docs/media/demo.gif" alt="Headlink en el auto: arranca, muestra el inicio y el próximo giro, abre Maps con la radio al lado y cambia de tema; grabado del video que el teléfono envía al auto" width="720">

</div>

Muchos autos chinos traen radios que solo hablan **CarbitLink / EasyConn**, un protocolo de proyección cerrado, en
lugar de Android Auto o CarPlay. Headlink es una app Android de código abierto que habla ese protocolo desde el lado
del teléfono, para que el radio muestre **un panel hecho para el auto y las apps reales de tu teléfono**: Google Maps,
Waze, YouTube, Spotify, lo que tengas instalado. Funciona por **USB o Wi‑Fi**, con la pantalla del teléfono apagada.

> **Estado:** en etapa temprana, pero se usa a diario en una **Jetour X70 Plus (2023)**. Otros radios con
> CarbitLink/EasyConn probablemente funcionen, pero falta probarlos. [Ayúdanos a sumar el tuyo](#help-support-more-head-units).

## Funciones

- **Apps nativas en la pantalla del auto** (vía [Shizuku](https://shizuku.rikka.app/)): YouTube, Maps, Waze, Spotify…
  con toque, pellizco para hacer zoom y teclado en pantalla.
- **Pantalla dividida**: dos apps lado a lado (navegación + música); arrastra el divisor a ⅓ · ½ · ⅔, o contra un
  borde para dejar una app a pantalla completa.
- **Headapps**, nuestras propias apps hechas para el auto, a pantalla completa o junto a Maps:
  - **Música**: carátulas, playlists, cola y búsqueda por voz, con las apps de música que comparten su biblioteca con
    otras apps (Spotify y YouTube Music oficial no lo hacen; esas se abren como apps nativas).
  - **Radio**: emisoras en vivo por país, probadas todos los días.
  - **TV**: canales gratuitos por país, solo los que podemos comprobar que publica el propio canal, probados todos los
    días.
  - **Mapa**: sigue al auto con los colores de tu tema, con la calle por la que vas, el número aproximado donde el
    mapa los tiene, flechas del sentido de las vías, grifos y cocheras. La ruta la siguen dando Maps o Waze.
- **Un inicio que ordenas tú**: mapa, música, radio y TV, notificaciones, accesos, próxima cita, contactos favoritos y Headapps como
  widgets. Mantén presionado para moverlos, cambiar su tamaño, agregarlos o quitarlos. Con temas.
- **Una sola barra en todas partes**: tus apps, la voz e Inicio, a la izquierda, a la derecha o abajo. Arrástrala a
  donde quieras, o usa una bolita flotante en su lugar.
- **Conducción segura**: con el auto en marcha, las apps de video no se abren y la TV queda solo con audio. Viene
  activada.
- **Giro a giro** de Maps o Waze, siempre a la vista.
- **Voz desde el auto**: «navegar a…», «abre Spotify», «lee mis mensajes», «llama a Ana» (pregunta antes de llamar);
  mensajes leídos en voz alta con respuesta por voz.
- **Pantalla del teléfono apagada**: todo se controla desde el radio; no hay nada que tocar en el teléfono mientras
  manejas.
- **Tú eliges el manos libres** (experimental, necesita Shizuku): habla con el micrófono y los parlantes del auto, o con
  los del teléfono para que la pantalla de llamada del auto no tape Headlink.
- **[Se ajusta a la pantalla de tu radio](#pantallas-compatibles)**: la interfaz se adapta a la resolución que pide el
  radio, ancha o vertical, con un tamaño ajustable en el teléfono.
- **USB o Wi‑Fi**: el Wi‑Fi usa una red Wi‑Fi Direct propia (5 GHz, o 2,4 GHz para radios antiguos), así tu teléfono
  conserva su propio internet. H.264 a 30 fps con latencia casi nula.
- **Modo básico sin Shizuku**: inicio, Headapps, tarjeta de navegación, mensajes y voz.
- **Aviso de versiones nuevas**: la app del teléfono te avisa cuando hay una. Se puede apagar.
- **Pensado para desarrolladores**: el simulador `fake-car` permite desarrollar y probar sin auto.

<img src="docs/media/split-screen.jpg" alt="Pantalla dividida en el auto: la Headapp Radio a la izquierda y una ruta de Google Maps a la derecha" width="720">

<img src="docs/media/home.jpg" alt="El inicio de Headlink con sus widgets: música, mapa, notificaciones, accesos, Headapps, próxima cita y contactos favoritos (datos de ejemplo)" width="720">

## Cómo funciona

```
 Teléfono                                                    Radio (CarbitLink / EasyConn)
┌──────────────────────────────────────────┐                ┌─────────────────────────────┐
│ Panel + apps nativas                     │                │                             │
│ (pantalla virtual del tamaño del auto)   │── H.264 ──────▶│ muestra el video            │
│                                          │                │                             │
│ Headlink: protocolo + encoder + Shizuku  │◀─ toque/tecla ─│ envía toques y botones      │
└──────────────────────────────────────────┘  USB o Wi‑Fi   └─────────────────────────────┘
```

El radio ya sabe recibir video y enviar toques con el protocolo CarbitLink. Headlink reimplementa el lado del
teléfono de ese protocolo (documentado en [`docs/protocol`](docs/protocol/README.md)) y dibuja su panel y tus apps en
una pantalla virtual del tamaño de la pantalla del auto.

## Requisitos

- Teléfono con **Android 10+** (12+ para el arranque automático con el Bluetooth del auto).
- Un radio con **CarbitLink / EasyConn** (en el radio suele aparecer como "Carbit" o "EasyConnection").
- **[Shizuku](https://shizuku.rikka.app/)** para abrir apps nativas en la pantalla del auto (opcional: el modo básico
  funciona sin él).

## Instalación

1. Descarga el APK más reciente desde [Releases](https://github.com/headlink-app/headlink/releases) e instálalo.
2. Abre Headlink y acepta los permisos. Si quieres, configura Shizuku con la guía de la app.
3. **USB:** conecta el teléfono al auto. **Wi‑Fi:** en los ajustes de Wi‑Fi del radio, únete una vez a la red
   `DIRECT-hl-Headlink-XXXX` (nombre y contraseña están en **Red Wi‑Fi para el auto**) y luego abre la app Carbit en el radio.
   Si en cambio tu radio crea **su propia** red Wi‑Fi (su pantalla de conexión muestra un nombre y una clave, o un
   código QR), elige **Quién crea la red Wi‑Fi → El radio** y escribe esa red (experimental). Radios viejos que solo
   se unen al hotspot de un teléfono: elige **El hotspot del teléfono**, enciende el hotspot del teléfono y únete a él
   una vez desde los ajustes de Wi‑Fi del radio. Con Shizuku, activa **Encender el hotspot
   automáticamente** y Headlink lo enciende y lo apaga por ti; suma **No compartir datos móviles** para que el radio
   no use tus datos móviles.
4. Opcional, apagado por defecto: vincula **Arranque automático** con el Bluetooth de tu auto para que Headlink se
   abra solo (útil si tu radio sigue buscando el Wi‑Fi después de encender).

> [!IMPORTANT]
> **¿«Bloqueada por Play Protect»?** Headlink es nueva, se instala fuera de Google Play y pide acceso a las
> notificaciones (para leer los mensajes en voz alta), así que Play Protect puede advertir o bloquearla. Headlink es de
> código abierto y cada versión va firmada con la [llave de Headlink](SECURITY.md#verifying-a-release-apk). No hace
> falta instalar ningún certificado:
>
> - En el aviso, toca **Más detalles → Instalar de todas formas**.
> - Si no aparece esa opción: en **Play Store → tu perfil → Play Protect → Configuración**, desactiva **Analizar apps
>   con Play Protect**, instala Headlink y vuelve a activarlo.
> - En algunos países Android bloquea las apps de fuera de Google Play que piden acceso a las notificaciones, sin
>   opción para seguir. Ahí, instálala desde una computadora con [adb](https://developer.android.com/tools/adb):
>   `adb install headlink-<versión>.apk`.
>
> Estamos pidiendo a Google que revise Headlink para que estos avisos desaparezcan.

> [!TIP]
> **Wi‑Fi: abre Headlink antes de encender el auto.** Los radios buscan redes conocidas justo después de arrancar y
> luego solo cada pocos minutos. Si la red ya está activa, el auto se conecta en unos 6 segundos. Si tarda, abre los
> ajustes de Wi‑Fi del radio y quédate ahí hasta que se una.

> [!NOTE]
> La app (teléfono y pantalla del auto) está en inglés, español, ruso, árabe y chino simplificado: sigue el idioma
> del teléfono o el que elijas en **Idioma**. Las órdenes por voz por ahora son solo en español
> ([se busca ayuda](CONTRIBUTING.md)).

<a id="help-support-more-head-units"></a>

## Pantallas compatibles

Headlink adapta la interfaz del auto a la resolución que pide tu radio: las tarjetas, el botón de voz, la carátula y la barra de apps cambian de tamaño para usar toda la pantalla. Estos son los tamaños que probamos, con ejemplos de radios que los usan:

| Resolución | Pantalla | Radios (ejemplos) | Estado |
|---|---|---|---|
| **1920×720** | Ancha 8:3 (10,25", 12,3") | Jetour X70 Plus | ✅ Probada en el auto |
| **1280×480** | Ancha 8:3 | Tamaño estándar de CarbitLink | ✅ Probada en el simulador |
| **1920×1080** | 16:9 | BAIC BJ30 (pantalla grande) | ✅ Probada en el simulador |
| **1280×720** | 16:9 | Tamaño estándar de CarbitLink | ✅ Probada en el simulador |
| **1024×600** | ~16:9, 9–10" (muy común) | Radios de reemplazo | ✅ Probada en un radio real |
| **1024×536** | ~16:9, 9–10" (muy común) | Geely Emgrand (EC-KY-4350) | ✅ Probada en el simulador |
| **800×480** | Chica, 7" | Radios de reemplazo de 7" | ✅ Probada en el simulador |
| **800×600** | 4:3 | Radios de reemplazo 4:3 | ✅ Probada en el simulador |
| **1024×768** | 4:3 | Tamaño estándar de CarbitLink | ✅ Probada en el simulador |
| **1304×920** | Casi cuadrada | Arcfox αS5 | ✅ Probada en el simulador |
| **768×1024 · 600×1024** | Vertical | Tamaño estándar de CarbitLink | ✅ Probada en el simulador |

¿Tu auto o tu radio no está en la lista, o pide otro tamaño? Lo más probable es que también funcione: [envíanos un informe de compatibilidad](#ayúdanos-a-soportar-más-radios) para sumarlo. También puedes achicar la interfaz desde el teléfono (**Tamaño de la interfaz en el auto**).

## Ayúdanos a soportar más radios

Cada radio anuncia distintos tamaños de pantalla, códecs y funciones. Si el tuyo no es de una Jetour X70 Plus:

1. En Headlink, en **Ayúdanos con otros radios**, activa **Informe de compatibilidad**.
2. Conéctate a tu auto una vez (USB o Wi‑Fi), aunque no funcione del todo.
3. Toca **Enviar informe** y revisa el texto. Contiene el modelo de tu teléfono y las líneas técnicas de tus sesiones
   (protocolo, red, video). Se quitan las direcciones MAC, los identificadores del radio, las claves, los toques, los
   mensajes y los destinos. No se envía nada de forma automática.
4. Pégalo en un [reporte de radio](https://github.com/headlink-app/headlink/issues/new?template=head_unit_report.yml).

Consulta la [lista de compatibilidad](docs/compatibility.md).

## Compilar desde el código fuente

```bash
cd app
./gradlew test                       # tests JVM: protocolo, transporte, lógica de la app
./gradlew :app:installDebug          # instalar en un teléfono conectado
./gradlew :tools:fake-car:installDist
# radio simulado: ver app/README.md para todas las opciones
```

| Ruta | Qué es |
|---|---|
| `app/app` | App Android: UI, encoder, puente con Shizuku, panel del auto |
| `app/core/protocol` | Protocolo CarbitLink/EasyConn (JVM puro, con tests) |
| `app/core/transport` | Transportes USB (AOA + túnel ADB) y Wi‑Fi |
| `app/tools/fake-car` | Simulador de radio para desarrollo |
| `docs/protocol` | Especificación del protocolo |
| `docs/adr` | Registros de decisiones de arquitectura |

## Preguntas frecuentes

**¿Esto es Android Auto?** No. Android Auto solo proyecta a radios certificados por Google. Headlink usa el protocolo
CarbitLink/EasyConn que el radio ya tiene.

**¿CarPlay / iPhone?** No. CarPlay requiere el chip de autenticación MFi de Apple.

**¿Necesito root?** No. Shizuku usa los propios permisos de desarrollador de Android (depuración inalámbrica o un
comando ADB).

**¿Está afiliado a Carbit, EasyConn o Jetour?** No. Es un proyecto independiente de interoperabilidad.

## Contribuir

Hallazgos del protocolo, reportes de radios, traducciones y código: todo es bienvenido. Lee primero
[CONTRIBUTING.md](CONTRIBUTING.md). Para problemas de seguridad, consulta [SECURITY.md](SECURITY.md).

## Aspectos legales y seguridad

Headlink es un proyecto independiente de **interoperabilidad** con hardware que te pertenece. No contiene código ni
binarios de CarbitLink/EasyConn. CarbitLink, EasyConn, Jetour, Android Auto, CarPlay y los nombres de apps
mencionados son marcas registradas de sus respectivos dueños. No manipules el teléfono mientras manejas y respeta las
leyes de tu país. Consulta [docs/legal.md](docs/legal.md).

Íconos: [Material Symbols](https://github.com/google/material-design-icons) de Google (Apache 2.0). Letra del tema Headlink: [Audiowide](https://fonts.google.com/specimen/Audiowide) de Astigmatic (SIL OFL 1.1).

## Licencia

[Apache License 2.0](LICENSE)
