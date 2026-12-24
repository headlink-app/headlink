package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle

/** Dónde está el auto, una vez por segundo y solo mientras el mapa está a la vista. No se guarda ni se registra. */
class MapPosition(private val context: Context, private val onFix: (Fix) -> Unit) {
    /** [bearing] es `null` si no se sabe hacia dónde va (detenido). */
    data class Fix(val at: MapMath.Point, val bearing: Double?, val mps: Double)

    private val lm = context.getSystemService(LocationManager::class.java)

    private val demoListener: (Fix?) -> Unit = { it?.let(onFix) }

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) { if (demo == null) onFix(fixOf(l)) }
        // Antes de Android 11 no traen cuerpo por defecto: sin ellos, apagar la ubicación cerraría la app.
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    @SuppressLint("MissingPermission")
    fun start() {
        demoListeners += demoListener
        demo?.let { return onFix(it) }
        if (!CarMotion.allowed(context)) return
        runCatching {
            lm.allProviders.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }?.let { onFix(fixOf(it).copy(bearing = null, mps = 0.0)) }
            if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER,
                    LocationRequest.Builder(PERIOD_MS).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(), context.mainExecutor, listener)
            } else lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, PERIOD_MS, 0f, listener, context.mainLooper)
        }.onFailure { SessionLog.log("Mapa: sin ubicación ($it)") }
    }

    fun stop() {
        demoListeners -= demoListener
        runCatching { lm.removeUpdates(listener) }
    }

    private fun fixOf(l: Location): Fix {
        val mps = if (l.hasSpeed()) l.speed.toDouble() else 0.0
        return Fix(MapMath.Point(l.latitude, l.longitude), if (l.hasBearing() && mps > 1.4) l.bearing.toDouble() else null, mps)
    }

    companion object {
        const val PERIOD_MS = 1000L

        /** Por qué no hay mapa todavía (texto para mostrar), o `null` si ya se sabe dónde está el auto. */
        fun waiting(context: Context, found: Boolean): Int? = when {
            found -> null
            demo == null && !CarMotion.allowed(context) -> R.string.car_map_no_permission
            else -> R.string.car_map_searching
        }

        private val demoListeners = mutableSetOf<(Fix?) -> Unit>()

        /** Solo para pruebas y capturas (`DEBUG_MAP`): una posición inventada en lugar de la real. */
        var demo: Fix? = null
            set(value) { field = value; demoListeners.toList().forEach { it(value) } }
    }
}
