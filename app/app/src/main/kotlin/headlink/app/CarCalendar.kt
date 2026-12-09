package headlink.app

import android.content.Context
import android.content.Intent
import android.provider.CalendarContract

/**
 * Calendario del sistema a un toque: tocar la hora o la fecha del dashboard abre la app de calendario en el auto.
 *
 * Las apps de calendario son las que se declaran como tal (`CATEGORY_APP_CALENDAR`, p. ej. Google Calendar) o las que
 * abren un día del calendario (`content://com.android.calendar/time`, tipo `time/epoch`, p. ej. el de Samsung).
 * Con una sola se abre esa; con varias, la primera vez se pregunta en el auto cuál usar ([preferred]) y se cambia
 * después desde la fila «Calendario» del teléfono.
 */
object CarCalendar {
    private const val PREFS = "calendar"
    private const val KEY_APP = "app"

    /** Paquetes de las apps de calendario con ícono, ordenados por nombre. */
    fun apps(context: Context): List<String> {
        val pm = context.packageManager
        val declared = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
        val day = Intent(Intent.ACTION_VIEW).setDataAndType(
            CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath(System.currentTimeMillis().toString()).build(),
            "time/epoch",
        )
        return (pm.queryIntentActivities(declared, 0) + pm.queryIntentActivities(day, 0))
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != context.packageName && pm.getLaunchIntentForPackage(it) != null }
            .sortedBy { label(context, it).lowercase() }
    }

    fun label(context: Context, pkg: String): String {
        val pm = context.packageManager
        return runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    }

    /** Nombres para elegir en el teléfono: si dos se llaman igual («Calendario» de Google y de Samsung), con la marca. */
    fun labels(context: Context, apps: List<String>): List<String> {
        val names = apps.map { label(context, it) }
        return apps.mapIndexed { i, pkg ->
            if (names.count { it == names[i] } < 2) names[i]
            else context.tr(R.string.session_calendar_with_brand, names[i], pkg.split('.').getOrElse(1) { pkg }.replaceFirstChar { it.uppercase() })
        }
    }

    /** La app elegida, si sigue instalada; o la única que haya. `null` = hay varias y no se eligió (o ninguna). */
    fun preferred(context: Context): String? {
        val apps = apps(context)
        val chosen = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_APP, null)
        return chosen?.takeIf { it in apps } ?: apps.singleOrNull()
    }

    /** Solo lo elegido a mano (no la única instalada). */
    fun chosen(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_APP, null)?.takeIf { it in apps(context) }

    /** `null` vuelve a preguntar en el auto. */
    fun setPreferred(context: Context, pkg: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_APP, pkg).apply()
    }
}
