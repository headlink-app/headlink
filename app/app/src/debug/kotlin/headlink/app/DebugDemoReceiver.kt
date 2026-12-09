package headlink.app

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
 * adb shell am broadcast -a headlink.app.DEBUG_DEMO -p app.headlink            # notificaciones y canción de ejemplo
 * adb shell am broadcast -a headlink.app.DEBUG_DEMO -p app.headlink --ez clear true
 * ```
 * La navegación de ejemplo se pone aparte con `DEBUG_NAV` ([DebugNavReceiver]).
 */
class DebugDemoReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra("clear", false)) {
            CarNotifications.demo = null
            MediaControl.demo = null
            return
        }
        val now = System.currentTimeMillis()
        val min = 60_000L
        fun item(pkg: String, title: String, text: String, ago: Long) =
            CarNotifications.Item("demo:$pkg", pkg, title, text, now - ago * min)
        CarNotifications.demo = listOf(
            item("com.whatsapp", "Alex", "On my way, see you at 8", 2),
            item("com.google.android.calendar", "Dentist", "Today 17:30 · Main St 120", 25),
            item("com.google.android.gm", "Weekly update", "Your trip summary is ready", 60),
            item("com.spotify.music", "New release", "A new album from an artist you follow", 180),
        )
        MediaControl.demo = MediaControl.NowPlaying(
            title = "Night Drive", artist = "Neon Coast", app = "Spotify", playing = true, art = art(),
            progress = 0.38f, packageName = "com.spotify.music", positionMs = 81_000, durationMs = 214_000,
        )
    }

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
