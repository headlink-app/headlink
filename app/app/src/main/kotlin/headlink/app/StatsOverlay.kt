package headlink.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/**
 * Recuadro con [StreamStats] en la pantalla del auto (arriba a la izquierda, semitransparente, no recibe toques).
 * Se activa o desactiva desde la pantalla del teléfono.
 */
object StatsOverlay {
    private const val PREFS = "stats"
    private const val KEY = "overlay"

    fun enabled(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    /** Vista del recuadro; tamaño fijo con la densidad del dashboard aunque el display tenga otra. */
    fun view(context: Context): TextView {
        val density = CarDisplay.DEFAULT_DPI / 160f
        fun px(dp: Int) = (dp * density).toInt()
        return TextView(context).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 12f * density)
            setTextColor(Color.WHITE)
            setShadowLayer(2f, 0f, 0f, Color.BLACK)
            background = GradientDrawable().apply {
                setColor(Color.argb(0xA0, 0, 0, 0))
                cornerRadius = px(8).toFloat()
            }
            setPadding(px(8), px(5), px(8), px(5))
            elevation = px(30).toFloat()
            isClickable = false
            isFocusable = false
        }
    }

    /** Ventana superpuesta en un display de apps de Shizuku (mismo permiso que la bolita: SYSTEM_ALERT_WINDOW). */
    class Window(context: Context, val displayId: Int) : AutoCloseable {
        private val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
            ?: error("display $displayId no visible para la app")
        private val ctx = context.createDisplayContext(display)
        private val wm = ctx.getSystemService(WindowManager::class.java)
        private val text = view(ctx)
        private var added = false

        fun show(value: String) {
            text.text = value
            if (added) return
            val margin = (8 * CarDisplay.DEFAULT_DPI / 160f).toInt()
            wm.addView(text, WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = margin
                y = margin
            })
            added = true
        }

        override fun close() {
            if (added) quietly { wm.removeView(text) }
            added = false
        }
    }
}
