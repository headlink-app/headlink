package headlink.app

import android.content.Context

/**
 * Dónde va la barra del auto ([CarBar]), la misma en el inicio y en las apps ([RailScreen]): a la izquierda, a la derecha
 * o abajo. Mientras no se elija, depende de la pantalla del auto: a un costado en las anchas (el alto es lo que falta) y
 * abajo en las verticales o casi cuadradas. Se elige en el teléfono o arrastrando la barra en el auto.
 */
object HomeDock {
    enum class Position(val key: String) { LEFT("left"), RIGHT("right"), BOTTOM("bottom") }

    private const val PREFS = "home_dock"
    private const val KEY_POSITION = "position"
    private const val KEY_TALL = "tall"
    private const val KEY_MAIN_RIGHT = "main_right"
    /** Ancho/alto desde el que una pantalla es ancha (16:9, 1024×600, 1920×720…; 4:3 no). */
    private const val WIDE_RATIO = 1.55f
    /** Cuánto más cerca de otro borde hay que soltar la barra para que se mude (fracción de la pantalla). */
    private const val STAY = 0.1f

    /** Lo elegido por el usuario; `null` = automático. */
    fun chosen(context: Context): Position? =
        prefs(context).getString(KEY_POSITION, null).let { v -> Position.entries.firstOrNull { it.key == v } }

    fun position(context: Context): Position =
        chosen(context) ?: if (prefs(context).getBoolean(KEY_TALL, false)) Position.BOTTOM else Position.LEFT

    /** `null` = automático. */
    fun setPosition(context: Context, position: Position?) {
        prefs(context).edit().apply {
            if (position == null) remove(KEY_POSITION) else putString(KEY_POSITION, position.key)
            if (position == Position.LEFT || position == Position.RIGHT) putBoolean(KEY_MAIN_RIGHT, position == Position.RIGHT)
        }.apply()
    }

    /** La pantalla del auto conectado, para el automático. */
    fun noteScreen(context: Context, width: Int, height: Int) =
        prefs(context).edit().putBoolean(KEY_TALL, isTall(width, height)).apply()

    fun isTall(width: Int, height: Int) = width < height * WIDE_RATIO

    /**
     * Con dos apps, lado de la principal: el que está junto a la barra. Con la barra abajo las dos la tocan: es la
     * izquierda, o la derecha si la barra viene de allí (así mudarla no cambia las apps de lugar).
     */
    fun mainRight(context: Context): Boolean = when (position(context)) {
        Position.LEFT -> false
        Position.RIGHT -> true
        Position.BOTTOM -> prefs(context).getBoolean(KEY_MAIN_RIGHT, false)
    }

    /** Dónde queda la barra si se suelta en (`x`, `y`), fracciones de la pantalla: el borde más cercano, con ventaja para el actual. */
    fun targetAt(x: Float, y: Float, current: Position): Position {
        val distance = mapOf(Position.LEFT to x, Position.RIGHT to 1f - x, Position.BOTTOM to 1f - y)
        return Position.entries.minBy { distance.getValue(it) - if (it == current) STAY else 0f }
    }

    /** Clave del lugar, para notar un cambio hecho en el teléfono. */
    fun key(context: Context) = position(context).key

    fun label(context: Context, position: Position?) = context.tr(when (position) {
        null -> R.string.phone_home_dock_auto
        Position.LEFT -> R.string.phone_home_dock_left
        Position.RIGHT -> R.string.phone_home_dock_right
        Position.BOTTOM -> R.string.phone_home_dock_bottom
    })

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
