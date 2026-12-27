package headlink.app

import android.content.Context
import headlink.app.widgets.WidgetGrid

/**
 * Diseño del inicio con widgets (ADR 0012): uno por forma de cuadrícula (`cols×rows`), así cambiar de radio o de
 * tamaño de interfaz no pisa el de la otra pantalla. Sin diseño guardado, el por defecto ([defaults]).
 */
object HomeLayout {
    private const val PREFS = "home_widgets"

    fun load(context: Context, g: WidgetGrid.Grid): List<WidgetGrid.Item> {
        val saved = WidgetGrid.decode(prefs(context).getString(g.key, null)) ?: return defaults(context, g)
        // Por si el guardado no encaja (otra versión): se reacomoda sin perder nada que entre.
        return WidgetGrid.settle(saved, g).filter { !it.out }.map { it.item }
    }

    fun defaults(context: Context, g: WidgetGrid.Grid) = WidgetGrid.defaults(g, map = HeadApps.enabled(context, HeadApp.MAP))

    fun save(context: Context, g: WidgetGrid.Grid, items: List<WidgetGrid.Item>) =
        prefs(context).edit().putString(g.key, WidgetGrid.encode(items)).apply()

    fun reset(context: Context, g: WidgetGrid.Grid) = prefs(context).edit().remove(g.key).apply()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
