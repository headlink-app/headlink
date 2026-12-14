package headlink.app

import android.content.Context

/**
 * Cómo se cambia de app con apps abiertas en el auto: la **bolita** flotante ([FloatingNav], por defecto) o la
 * **barra lateral** fija ([RailScreen]), a la izquierda o a la derecha (lado del conductor). Se elige en el teléfono.
 */
object AppMenu {
    enum class Style(val key: String) { BALL("ball"), RAIL_LEFT("rail_left"), RAIL_RIGHT("rail_right") }

    private const val PREFS = "nav"
    private const val KEY = "style"

    fun style(context: Context): Style =
        prefs(context).getString(KEY, null).let { v -> Style.entries.firstOrNull { it.key == v } } ?: Style.BALL

    fun set(context: Context, style: Style) = prefs(context).edit().putString(KEY, style.key).apply()

    fun rail(context: Context) = style(context) != Style.BALL

    fun railOnRight(context: Context) = style(context) == Style.RAIL_RIGHT

    fun label(context: Context, style: Style) = context.tr(when (style) {
        Style.BALL -> R.string.phone_app_menu_ball
        Style.RAIL_LEFT -> R.string.phone_app_menu_rail_left
        Style.RAIL_RIGHT -> R.string.phone_app_menu_rail_right
    })

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
