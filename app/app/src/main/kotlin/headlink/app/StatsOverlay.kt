package headlink.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.widget.TextView

/**
 * Recuadro con [StreamStats] en la pantalla del auto (arriba a la izquierda, semitransparente, no recibe toques).
 * Apagado de fábrica; se activa desde la pantalla del teléfono.
 */
object StatsOverlay {
    private const val PREFS = "stats"
    private const val KEY = "overlay"

    fun enabled(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    /** Vista del recuadro; tamaño fijo con la densidad del dashboard aunque el display tenga otra. */
    fun view(context: Context): TextView {
        val density = CarScale.current / 160f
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
}
