package headlink.app

import android.content.Context
import headlink.transport.wifi.CarDiscovery

/**
 * Opción del modo hotspot ([WifiMode.HOTSPOT]): **encender el hotspot solo**. Android no deja a las apps encender el
 * hotspot normal; con Shizuku sí ([IAppDisplay.setHotspot], binder `tethering` con el permiso del shell). Al arrancar
 * el modo Wi‑Fi (Bluetooth del auto o abrir Headlink) se enciende el hotspot de siempre, con su nombre y clave, así el
 * radio se une solo. Al cerrar se apaga **solo si lo encendió Headlink**: si el usuario ya lo tenía encendido, se deja.
 * Sin Shizuku todo sigue como antes (encenderlo a mano). Apagada por defecto.
 */
object PhoneHotspot {
    private const val KEY = "hotspotAuto"

    /** El hotspot lo encendió Headlink en esta sesión (se apaga al cerrar). */
    @Volatile private var ours = false

    private fun prefs(context: Context) = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY, on).apply()

    /** ¿Está encendido el hotspot del teléfono? (una interfaz Wi‑Fi con IPv4 que no es la de una red a la que se unió). */
    fun isOn(context: Context): Boolean =
        CarDiscovery.hotspotsAmong(CarDiscovery.candidateInterfaces(), WifiCarLinker.joinedInterfaces(context)).isNotEmpty()

    /** Al arrancar el modo hotspot: lo enciende si la opción está activa, hay Shizuku y estaba apagado. */
    fun turnOnIfWanted(context: Context) {
        if (WifiMode.get(context) != WifiMode.HOTSPOT || !enabled(context) || ours) return
        val app = context.applicationContext
        Thread({
            if (isOn(app)) {
                SessionLog.log("[hotspot] Encendido automático: el hotspot ya estaba encendido (no se apagará al cerrar)")
                return@Thread
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { ShizukuBridge.withService(anyMode = true) { svc ->
                if (svc == null) {
                    SessionLog.log("[hotspot] Encendido automático: sin Shizuku; hay que encender el hotspot a mano")
                    return@withService
                }
                Thread({
                    val result = runCatching { svc.setHotspot(true) }.getOrElse { -2 }
                    if (result == 0) {
                        ours = true
                        SessionLog.log("[hotspot] Encendido automático: hotspot encendido vía Shizuku")
                    } else {
                        SessionLog.log("[hotspot] Encendido automático falló (código $result); hay que encenderlo a mano")
                    }
                }, "hotspot-on").start()
            } }
        }, "hotspot-check").start()
    }

    /**
     * Al cerrar la red o salir del modo hotspot: lo apaga si lo encendió Headlink. Llamada rápida (no espera el
     * resultado), para poder hacerla antes de soltar el servicio de Shizuku.
     */
    fun turnOffIfOurs() {
        if (!ours) return
        ours = false
        val svc = ShizukuBridge.connectedService ?: return SessionLog.log("[hotspot] No se pudo apagar el hotspot: Shizuku ya no está")
        runCatching { svc.setHotspot(false) }
            .onSuccess { SessionLog.log("[hotspot] Hotspot apagado (lo había encendido Headlink)") }
            .onFailure { SessionLog.log("[hotspot] No se pudo apagar el hotspot: ${it.message}") }
    }
}
