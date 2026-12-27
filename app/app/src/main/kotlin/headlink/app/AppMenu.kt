package headlink.app

import android.content.Context

/**
 * Cómo se cambia de app con apps abiertas en el auto: la **barra** fija del inicio ([RailScreen], por
 * defecto), en el lugar que diga [HomeDock], o la **bolita** flotante ([AppScreen]). Se elige en el teléfono.
 */
object AppMenu {
    enum class Style(val key: String) { BAR("bar"), BALL("ball") }

    private const val PREFS = "nav"
    private const val KEY = "style"

    /** Lo que no sea la bolita es la barra: también `rail_left` y `rail_right`, de antes de la 0.6. */
    fun style(context: Context): Style = if (prefs(context).getString(KEY, null) == Style.BALL.key) Style.BALL else Style.BAR

    fun set(context: Context, style: Style) = prefs(context).edit().putString(KEY, style.key).apply()

    /**
     * Las apps van junto a la barra. Sin Shizuku, siempre: solo se abren las [HeadApps], que dibuja Headlink, y la bolita
     * es para apps de verdad (ADR 0014).
     */
    fun rail(context: Context) = style(context) == Style.BAR || !ShizukuBridge.advanced()

    fun label(context: Context, style: Style) = context.tr(when (style) {
        Style.BALL -> R.string.phone_app_menu_ball
        Style.BAR -> R.string.phone_app_menu_bar
    })

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
