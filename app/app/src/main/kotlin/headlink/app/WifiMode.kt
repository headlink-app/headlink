package headlink.app

import android.content.Context

/**
 * Cómo se arma la red Wi‑Fi con el radio (el USB funciona siempre, con cualquiera de estos):
 *
 * - [PHONE]: el teléfono crea su propia red Wi‑Fi Direct y el radio se une ([CarWifiNetwork]). Por defecto.
 * - [CAR]: el radio crea la red y el teléfono se une ([CarApLink]).
 * - [HOTSPOT]: el hotspot de siempre del teléfono, encendido por el usuario; el radio lo guarda una vez y Headlink lo
 *   busca dentro ([WifiCarLinker] con `hotspotMode`). Para radios viejos que solo se unen al hotspot (issue #10).
 *
 * Se guarda en la preferencia `wifiMode` con los mismos valores que antes (`phone`/`car`), más `hotspot`.
 */
enum class WifiMode(val key: String) {
    PHONE("phone"),
    CAR("car"),
    HOTSPOT("hotspot");

    companion object {
        private const val KEY = "wifiMode"

        private fun prefs(context: Context) = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)

        fun get(context: Context): WifiMode =
            prefs(context).getString(KEY, null).let { v -> entries.firstOrNull { it.key == v } } ?: PHONE

        fun set(context: Context, mode: WifiMode) = prefs(context).edit().putString(KEY, mode.key).apply()
    }
}
