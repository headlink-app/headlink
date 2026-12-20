package headlink.app

import android.content.Context
import headlink.transport.wifi.CarDiscovery

/**
 * Opciones del modo hotspot ([WifiMode.HOTSPOT]):
 * - **Encender el hotspot solo** ([enabled]). Android no deja a las apps encender el hotspot normal; con Shizuku sí
 *   ([IAppDisplay.setHotspot], binder `tethering` con el permiso del shell). Al arrancar el modo Wi‑Fi (Bluetooth del
 *   auto o abrir Headlink) se enciende el hotspot de siempre, con su nombre, clave y banda guardados, así el radio se
 *   une solo. Al cerrar se apaga **solo si lo encendió Headlink**: si el usuario ya lo tenía encendido, se deja.
 * - **Sin compartir datos móviles** ([noData], solo con la anterior): el hotspot que enciende Headlink es local
 *   (`CONNECTIVITY_SCOPE_LOCAL`): el radio se conecta pero no usa internet del teléfono. Un hotspot encendido a mano
 *   siempre comparte internet.
 * Sin Shizuku todo sigue como antes (encenderlo a mano). Las dos, apagadas por defecto.
 */
object PhoneHotspot {
    private const val KEY = "hotspotAuto"
    private const val KEY_NO_DATA = "hotspotNoData"
    /** Entre apagar y volver a encender al cambiar de modo (el apagado no espera respuesta). */
    private const val RESTART_DELAY_MS = 1_500L
    /** Código de [IAppDisplay.setHotspot] cuando este Android no tiene hotspot local (ver `AppDisplayService`). */
    private const val HOTSPOT_NO_LOCAL = -3

    /** El hotspot lo encendió Headlink en esta sesión (se apaga al cerrar). */
    @Volatile private var ours = false
    /** Si el que encendió Headlink es local (sin compartir internet). */
    @Volatile private var oursLocal = false

    private fun prefs(context: Context) = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY, on).apply()

    fun noData(context: Context): Boolean = prefs(context).getBoolean(KEY_NO_DATA, false)

    fun setNoData(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY_NO_DATA, on).apply()

    /** ¿Está encendido el hotspot del teléfono? (una interfaz Wi‑Fi con IPv4 que no es la de una red a la que se unió). */
    fun isOn(context: Context): Boolean =
        CarDiscovery.hotspotsAmong(CarDiscovery.candidateInterfaces(), WifiCarLinker.joinedInterfaces(context)).isNotEmpty()

    /**
     * Al arrancar el modo hotspot: lo enciende si la opción está activa, hay Shizuku y estaba apagado. Si ya lo había
     * encendido Headlink en el otro modo (con o sin datos móviles), lo apaga y lo vuelve a encender en el elegido.
     */
    fun turnOnIfWanted(context: Context) {
        if (WifiMode.get(context) != WifiMode.HOTSPOT || !enabled(context)) return
        val local = noData(context)
        if (ours && oursLocal == local) return
        val restart = ours
        val app = context.applicationContext
        Thread({
            if (!restart && isOn(app)) {
                SessionLog.log("[hotspot] Encendido automático: el hotspot ya estaba encendido (no se apagará al cerrar)")
                return@Thread
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { ShizukuBridge.withService(anyMode = true) { svc ->
                if (svc == null) {
                    SessionLog.log("[hotspot] Encendido automático: sin Shizuku; hay que encender el hotspot a mano")
                    return@withService
                }
                Thread({ start(svc, local, restart) }, "hotspot-on").start()
            } }
        }, "hotspot-check").start()
    }

    private fun start(svc: IAppDisplay, local: Boolean, restart: Boolean) {
        if (restart) {
            SessionLog.log("[hotspot] Se reinicia el hotspot ${mode(local)}")
            runCatching { svc.setHotspot(false, false) }
            ours = false
            Thread.sleep(RESTART_DELAY_MS)
        }
        val result = runCatching { svc.setHotspot(true, local) }.getOrElse { -2 }
        when {
            result == 0 -> {
                ours = true
                oursLocal = local
                SessionLog.log("[hotspot] Encendido automático: hotspot encendido vía Shizuku ${mode(local)}")
            }
            local && result == HOTSPOT_NO_LOCAL -> {
                SessionLog.log("[hotspot] Este Android no tiene hotspot sin internet: se enciende compartiendo datos móviles")
                start(svc, local = false, restart = false)
            }
            else -> SessionLog.log("[hotspot] Encendido automático falló (código $result); hay que encenderlo a mano")
        }
    }

    private fun mode(local: Boolean) = if (local) "sin compartir datos móviles" else "compartiendo datos móviles"

    /**
     * Al cerrar la red o salir del modo hotspot: lo apaga si lo encendió Headlink. Llamada rápida (no espera el
     * resultado), para poder hacerla antes de soltar el servicio de Shizuku.
     */
    fun turnOffIfOurs() {
        if (!ours) return
        ours = false
        val svc = ShizukuBridge.connectedService ?: return SessionLog.log("[hotspot] No se pudo apagar el hotspot: Shizuku ya no está")
        runCatching { svc.setHotspot(false, false) }
            .onSuccess { SessionLog.log("[hotspot] Hotspot apagado (lo había encendido Headlink)") }
            .onFailure { SessionLog.log("[hotspot] No se pudo apagar el hotspot: ${it.message}") }
    }
}
