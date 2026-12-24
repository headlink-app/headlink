package headlink.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon

/**
 * Solo debug: publica (o quita) una notificación de navegación falsa para probar [CarNavigation] con `fake-car`.
 * Requiere el permiso DUMP (lo tiene `adb shell`):
 *
 * ```
 * adb shell am broadcast -a headlink.app.DEBUG_NAV -p app.headlink --es title "300 m" --es text "Gira a la derecha" --es sub "12 min · 21:40"
 * adb shell am broadcast -a headlink.app.DEBUG_NAV -p app.headlink --es distance "'300 m'" --es title "'300 m · Turn right'"
 * adb shell am broadcast -a headlink.app.DEBUG_NAV -p app.headlink --ez exit true   # con el botón «Salir»
 * adb shell am broadcast -a headlink.app.DEBUG_NAV -p app.headlink --ez clear true
 * adb shell am broadcast -a headlink.app.DEBUG_CLOSE -p app.headlink   # lo mismo que «Cerrar» en la notificación
 * adb shell am broadcast -a headlink.app.DEBUG_MAP -p app.headlink --es at 37.7793,-122.4193 --ef bearing 80 --ef mps 12   # el mapa en una posición inventada, que avanza sola; sin `at`, la real
 * adb shell am broadcast -a headlink.app.DEBUG_MAP -p app.headlink --es route "'lat,lon;lat,lon;…'" --ef mps 14 --ef error 8   # recorre esas calles, más lento en las curvas, y vuelve a empezar (tools/simular-ruta.sh); error: metros que se desvía el GPS
 * adb shell am broadcast -a headlink.app.DEBUG_SPEED -p app.headlink --ef mps 15   # velocidad del auto inventada, para la conducción segura; sin mps, la real; --ez safe false la apaga
 * ```
 */
class DebugNavReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "headlink.app.DEBUG_CLOSE") {
            context.startService(Intent(context, MirrorService::class.java).setAction("headlink.app.CLOSE"))
            return
        }
        if (intent.action == "headlink.app.DEBUG_MAP") {
            main.removeCallbacksAndMessages(null)
            intent.getStringExtra("route")?.let { return drive(it, intent.getFloatExtra("mps", 14f).toDouble(), intent.getFloatExtra("error", 0f).toDouble()) }
            val at = intent.getStringExtra("at")?.split(',')?.mapNotNull { it.toDoubleOrNull() }
            if (at?.size != 2) { MapPosition.demo = null; return }
            val mps = intent.getFloatExtra("mps", 0f).toDouble()
            val bearing = intent.getFloatExtra("bearing", 0f).toDouble()
            var point = MapMath.Point(at[0], at[1])
            main.post(object : Runnable {
                override fun run() {
                    MapPosition.demo = MapPosition.Fix(point, bearing.takeIf { mps > 0 }, mps)
                    if (mps == 0.0) return
                    point = MapMath.ahead(point, bearing, mps)
                    main.postDelayed(this, 1000)
                }
            })
            return
        }
        if (intent.action == "headlink.app.DEBUG_SPEED") {
            if (intent.hasExtra("safe")) return SafeDriving.set(context, intent.getBooleanExtra("safe", true))
            Parked.demo = intent.getFloatExtra("mps", -1f).takeIf { it >= 0 }
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        if (intent.getBooleanExtra("clear", false)) return nm.cancel(ID)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Prueba de navegación", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_go)
            .setLargeIcon(Icon.createWithResource(context, R.drawable.ic_go))
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setOngoing(true)
            .setContentTitle(intent.getStringExtra("title") ?: "300 m")
            .setContentText(intent.getStringExtra("text") ?: "Gira a la derecha hacia Av. Arequipa")
            .setSubText(intent.getStringExtra("sub") ?: "12 min · 4,2 km · 21:40")
            // Como Maps: distancia sola en shortCriticalText y repetida al inicio del título.
            .addExtras(android.os.Bundle().apply { intent.getStringExtra("distance")?.let { putString("android.shortCriticalText", it) } })
            .apply {
                // Como «Salir de la navegación» de Maps: quita la notificación.
                if (intent.getBooleanExtra("exit", false)) {
                    val clear = Intent(context, DebugNavReceiver::class.java).setAction(intent.action).putExtra("clear", true)
                    val pending = android.app.PendingIntent.getBroadcast(context, 0, clear, android.app.PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, "Salir", pending).build())
                }
            }
            .build()
        nm.notify(ID, n)
    }

    private fun drive(text: String, cruise: Double, error: Double) {
        val route = text.split(';').mapNotNull { p -> p.split(',').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 2 }?.let { MapMath.Point(it[0], it[1]) } }
        if (route.size < 2) return SessionLog.log("Mapa (prueba): ruta vacía")
        var gone = 0.0
        var mps = 0.0
        main.post(object : Runnable {
            override fun run() {
                val (at, bearing) = MapMath.along(route, gone) ?: run { gone = 0.0; mps = 0.0; MapMath.along(route, 0.0)!! }
                // Como el GPS entre edificios: se corre de a poco hacia un lado y el otro, y el rumbo tiembla.
                val drift = error * Math.sin(gone / 90)
                val seen = if (error == 0.0) at else MapMath.ahead(at, bearing + 90, drift)
                val heading = if (error == 0.0) bearing else (bearing + 6 * Math.sin(gone / 25) + 360) % 360
                MapPosition.demo = MapPosition.Fix(seen, heading.takeIf { mps > 1.4 }, mps)
                // Cuánto se dobla en lo que viene: frena antes de la curva y acelera de a poco al salir.
                val bend = (1..5).maxOf { i ->
                    MapMath.along(route, gone + i * 12)?.let { Math.abs(((it.second - bearing) % 360 + 540) % 360 - 180) } ?: 0.0
                }
                val wanted = if (bend > 50) 5.0 else if (bend > 20) 9.0 else cruise
                mps = if (wanted < mps) maxOf(wanted, mps - 4) else minOf(cruise, wanted, mps + 2)
                gone += mps
                main.postDelayed(this, 1000)
            }
        })
    }

    private companion object {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        const val CHANNEL = "debug_nav"
        const val ID = 9001
    }
}
