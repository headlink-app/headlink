package headlink.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager

/**
 * ¿Se está moviendo el auto? Para bloquear la edición del inicio mientras se maneja (ADR 0012, regla 6). Usa la
 * última posición que ya conoce el teléfono (la piden Maps, Waze…), sin pedir ubicación propia: no gasta batería.
 * Sin permiso de ubicación o sin una posición reciente con velocidad, se considera detenido.
 */
object CarMotion {
    /** 5 km/h en m/s. */
    private const val MOVING_MPS = 1.4f
    private const val FRESH_MS = 30_000L

    fun allowed(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Con [SafeDriving] apagada no se bloquea nada. */
    fun moving(context: Context): Boolean {
        if (!SafeDriving.isOn(context) || !allowed(context)) return false
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        val now = System.currentTimeMillis()
        return runCatching {
            lm.allProviders.mapNotNull { lm.getLastKnownLocation(it) }
                .filter { now - it.time < FRESH_MS && it.hasSpeed() }
                .maxByOrNull { it.time }
                ?.let { it.speed > MOVING_MPS } ?: false
        }.getOrDefault(false)
    }
}
