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
 * adb shell am broadcast -a headlink.app.DEBUG_NAV -p app.headlink --ez clear true
 * adb shell am broadcast -a headlink.app.DEBUG_CLOSE -p app.headlink   # lo mismo que «Cerrar» en la notificación
 * ```
 */
class DebugNavReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "headlink.app.DEBUG_CLOSE") {
            context.startService(Intent(context, MirrorService::class.java).setAction("headlink.app.CLOSE"))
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
            .build()
        nm.notify(ID, n)
    }

    private companion object {
        const val CHANNEL = "debug_nav"
        const val ID = 9001
    }
}
