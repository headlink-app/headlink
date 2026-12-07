package headlink.app

import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View

/**
 * Íconos de Material Symbols (Rounded, relleno; Google, Apache 2.0) en `res/drawable/ic_*.xml`, vectoriales y nítidos a
 * cualquier tamaño. Reemplazan a los emojis/símbolos en los botones del auto.
 */
object Icons {
    /** Dibuja el ícono centrado encima de la vista (sus textos/fondos siguen igual), de [sizePx] y color [color]. */
    fun View.setIcon(res: Int, sizePx: Int, color: Int = Color.WHITE) {
        if (this is android.widget.TextView) text = ""
        val d = context.getDrawable(res)!!.mutate().apply { setTint(color) }
        foreground = LayerDrawable(arrayOf(d)).apply {
            setLayerGravity(0, Gravity.CENTER)
            setLayerSize(0, sizePx, sizePx)
        }
    }

}
