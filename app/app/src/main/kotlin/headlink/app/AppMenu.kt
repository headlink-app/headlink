package headlink.app

import android.content.Context

/**
 * Cómo se cambia de app con apps abiertas en el auto: la **bolita** flotante ([AppScreen], por defecto) o la **barra**
 * fija del inicio ([RailScreen]), en el lugar que diga [HomeDock]. Se elige en el teléfono.
 */
object AppMenu {
    enum class Style(val key: String) { BALL("ball"), BAR("bar") }

    private const val PREFS = "nav"
    private const val KEY = "style"

    /** Hasta la 0.5 la barra guardaba también su lado (`rail_left`, `rail_right`), que [HomeDock] ya tenía. */
    fun style(context: Context): Style = when (prefs(context).getString(KEY, null)) {
        Style.BAR.key, "rail_left", "rail_right" -> Style.BAR
        else -> Style.BALL
    }

    fun set(context: Context, style: Style) = prefs(context).edit().putString(KEY, style.key).apply()

    fun rail(context: Context) = style(context) == Style.BAR

    fun label(context: Context, style: Style) = context.tr(when (style) {
        Style.BALL -> R.string.phone_app_menu_ball
        Style.BAR -> R.string.phone_app_menu_bar
    })

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
