package headlink.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader

/**
 * Solo debug: datos de ejemplo para las capturas de pantalla y el GIF del README (sin notificaciones ni música
 * reales del teléfono). Requiere el permiso DUMP (lo tiene `adb shell`):
 *
 * ```
 * adb shell am broadcast -a headlink.app.DEBUG_DEMO -p app.headlink            # notificaciones, citas y canción de ejemplo
 * adb shell am broadcast -a headlink.app.DEBUG_DEMO -p app.headlink --ez clear true
 * adb shell am broadcast -a headlink.app.DEBUG_DEMO -p app.headlink --es opens android.settings.DISPLAY_SETTINGS   # solo una, que abre esa pantalla de Ajustes
 * ```
 * La navegación de ejemplo se pone aparte con `DEBUG_NAV` ([DebugNavReceiver]).
 */
class DebugDemoReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra("clear", false)) {
            CarNotifications.demo = null
            CarEvents.demo = null
            MediaControl.demo = null
            return
        }
        intent.getStringExtra("opens")?.let { action ->
            val opens = PendingIntent.getActivity(context, 0, Intent(action).setPackage(SETTINGS), PendingIntent.FLAG_IMMUTABLE)
            CarNotifications.demo = listOf(CarNotifications.Item("demo:opens", SETTINGS, "Prueba", action, System.currentTimeMillis(), intent = opens))
            return
        }
        val now = System.currentTimeMillis()
        val min = 60_000L
        fun item(pkg: String, title: String, text: String, ago: Long) =
            CarNotifications.Item("demo:$pkg", pkg, title, text, now - ago * min)
        CarNotifications.demo = listOf(
            item("com.google.android.apps.messaging", "Alex", "On my way, see you at 8", 2),
            item("com.google.android.calendar", "Dentist", "Today 17:30 · Main St 120", 25),
            item("com.google.android.gm", "Weekly update", "Your trip summary is ready", 60),
            item("com.google.android.apps.youtube.music", "New release", "A new album from an artist you follow", 180),
        )
        CarEvents.demo = listOf(
            CarEvents.Event("Dentist", now + 45 * min, now + 105 * min, "120 Main St"),
            CarEvents.Event("Dinner with Alex", now + 180 * min, now + 270 * min, "Pier 7"),
        )
        MediaControl.demo = MediaControl.NowPlaying(
            title = "Night Drive", artist = "Neon Coast", app = "Spotify", playing = true, art = art(),
            progress = 0.38f, packageName = "com.spotify.music", positionMs = 81_000, durationMs = 214_000,
        )
    }

    private companion object { const val SETTINGS = "com.android.settings" }

    /** Carátula inventada: cielo degradado con un sol a franjas. */
    private fun art(): Bitmap {
        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, size.toFloat(), Color.rgb(20, 10, 60), Color.rgb(200, 40, 120), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
        p.shader = LinearGradient(0f, 60f, 0f, 200f, Color.rgb(255, 220, 80), Color.rgb(255, 60, 140), Shader.TileMode.CLAMP)
        c.drawCircle(128f, 150f, 80f, p)
        p.shader = null
        p.color = Color.rgb(20, 10, 60)
        var y = 160f
        var h = 4f
        while (y < 230f) { c.drawRect(0f, y, size.toFloat(), y + h, p); y += 16f; h += 2f }
        p.color = Color.rgb(10, 5, 30)
        c.drawRect(0f, 200f, size.toFloat(), size.toFloat(), p)
        return bmp
    }
}
