package headlink.app;

import android.view.Surface;

// Servicio que corre como `shell` vía Shizuku (ADR 0005): display del auto que acepta otras apps.
interface IAppDisplay {
    // Crea (una vez) el display sobre la superficie del encoder; devuelve su displayId.
    int create(in Surface surface, int width, int height, int dpi) = 1;
    // Cambia la superficie (null = el display sigue vivo pero no dibuja en el encoder).
    void setSurface(in Surface surface) = 2;
    // Abre `component` (paquete/actividad) en el display; devuelve la salida de `am start`.
    String launch(String component) = 3;
    oneway void touch(int action, float x, float y, long downTime) = 4;
    oneway void key(int keyCode) = 5;
    void release() = 6;
    // Apaga/enciende solo el panel físico del teléfono (el sistema sigue "despierto", como scrcpy --turn-screen-off).
    void setPanelOn(boolean on) = 7;
    // Permite a `pkg` dibujar ventanas superpuestas (botón flotante en el display de apps).
    void grantOverlay(String pkg) = 8;
    // Pantalla dividida: displays adicionales por "slot" (1, 2…). El slot 0 es el de create()/launch()/touch().
    int createSlot(int slot, in Surface surface, int width, int height, int dpi) = 9;
    void setSlotSurface(int slot, in Surface surface) = 10;
    String launchOn(int slot, String component) = 11;
    oneway void touchOn(int slot, int action, float x, float y, long downTime) = 12;
    oneway void keyOn(int slot, int keyCode) = 13;
    // Cambia la densidad de un display ya creado (mismo tamaño). Para dar a cada app la densidad que le conviene.
    void setSlotDpi(int slot, int dpi) = 14;
    // ¿Queda alguna app visible en el display del slot? (tras "atrás" en la última pantalla queda vacío y negro)
    boolean hasVisibleTask(int slot) = 15;
    // Abre un enlace (ACTION_VIEW) con la app `pkg` en el display del slot. P. ej. google.navigation:q=…
    String viewOn(int slot, String uri, String pkg) = 16;
    // «Pon X»: intent MEDIA_PLAY_FROM_SEARCH (el mismo del Asistente) a `pkg` en el display del slot; la app busca y reproduce.
    String playFromSearchOn(int slot, String query, String pkg) = 17;
    // Volcado de la interfaz del display del slot (`uiautomator dump --windows`, solo ese display) para tocar el
    // primer resultado de una búsqueda por voz. Vacío si falla.
    String dumpUi(int slot) = 18;
    // Como launchOn, pero si la app tiene su tarea en OTRO display (p. ej. la pantalla del teléfono, adonde Android la
    // movió al desconectarse el auto) la reabre desde cero: algunas apps (YouTube) no rearman su diseño al cambiar de
    // pantalla. Si ya estaba en este display, la trae al frente sin tocarla.
    String launchFreshOn(int slot, String component) = 19;
    // Despierta el sistema (`input keyevent KEYCODE_WAKEUP`): tras apagar el teléfono con el botón, Android duerme
    // todos los displays y el auto queda en negro, aunque tengamos un wake lock.
    void wake() = 20;
    // Abre `component` en el display del slot conservando su estado: si la app ya está en OTRO display del auto
    // (pantalla completa ↔ pantalla dividida) mueve su tarea (`am display move-stack`) en vez de relanzarla; si está en
    // la pantalla del teléfono y `relayout`, la reabre desde cero (como launchFreshOn); si no, como launchOn.
    String moveOrLaunchOn(int slot, String component, boolean relayout) = 21;
    // «Cerrar apps»: `am force-stop` a las apps abiertas en el auto en esta sesión y a las que tengan tareas en los
    // displays del auto (menos `keep`), y `am kill-all` para el resto de procesos en segundo plano. Devuelve los
    // paquetes cerrados.
    List<String> closeApps(in List<String> keep) = 22;
    // Espejo: display que copia la pantalla del teléfono (como scrcpy) sobre `surface`, con el teléfono en horizontal
    // mientras dure (se restaura al soltarlo). Sin MediaProjection: no pide nada en el teléfono. Si ya existe, cambia
    // su superficie y tamaño (p. ej. al girar el teléfono).
    void createMirror(in Surface surface, int width, int height) = 23;
    void releaseMirror() = 24;
    // Toque en el espejo (píxeles de su superficie) → pantalla del teléfono, deshaciendo el escalado.
    oneway void touchMirror(int action, float x, float y, long downTime) = 25;
    oneway void keyMirror(int keyCode) = 26;
    /** Primera línea de /proc/stat (CPU de todo el teléfono; una app normal no puede leerla). */
    String cpuStat() = 27;
    /** Deja sonar o silencia a una app (app op PLAY_AUDIO): la guía de voz de Maps/Waze mientras se navega. */
    String setAppAudio(String pkg, boolean allowed) = 28;
    /** Permite o no a una app pasar a imagen en imagen (app op PICTURE_IN_PICTURE). */
    String setAppPip(String pkg, boolean allowed) = 29;

    // Toque con varios dedos (pellizco): action con índice (MotionEvent), un id y posición por dedo.
    // target: slot del display (0 = pantalla completa, 1/2 = dividida) o -1 = espejo del teléfono.
    oneway void touchPointers(int target, int action, in int[] ids, in float[] xs, in float[] ys, long downTime) = 30;
    // Enciende o apaga el hotspot del teléfono (el de siempre: su nombre y clave guardados) con el servicio de
    // tethering, como la tecla de Ajustes rápidos. Con `local`, sin compartir internet (CONNECTIVITY_SCOPE_LOCAL: el
    // radio no usa los datos móviles). Encender espera el resultado (0 = sin error, códigos TETHER_ERROR_*; -1 = sin
    // respuesta); apagar no espera y devuelve -1.
    int setHotspot(boolean on, boolean local) = 31;
    // Motivo del último apagado de la pantalla (PowerManager.GO_TO_SLEEP_REASON_*: 2 tiempo de espera, 4 botón de
    // encendido); -1 si no se pudo leer. Una app normal no puede (pide DEVICE_POWER).
    int lastSleepReason() = 32;
    // Cierra una app (`am force-stop`): una de video que no se pudo pausar al arrancar el auto.
    oneway void stopApp(String pkg) = 33;
    // Manos libres (ADR 0021): quita o devuelve las llamadas del Bluetooth al auto, como «Llamadas» en los ajustes del
    // dispositivo; la música sigue. `address` vacía = el auto conectado. Devuelve su dirección, "" si no está conectado
    // o null si falló.
    String setCarCalls(String address, boolean onCar) = 34;
    // Voz de las llamadas por el altavoz del teléfono (solo con el auto `address` conectado), o deja de forzarlo.
    boolean setCallSpeaker(String address, boolean on) = 35;
    void destroy() = 16777114;
}
