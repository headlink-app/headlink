package headlink.app

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.widget.Toast

/**
 * Qué app de música usa la Headapp «Música» ([MusicPanel]). La elige el usuario y queda fija; si solo una comparte su
 * biblioteca, se usa esa sin preguntar. Se cambia en el panel (ícono de la app) o en el teléfono (Headapps → Música).
 *
 * Se buscan en el teléfono, sin lista fija: las que ofrecen biblioteca (`MediaBrowserService`) y dicen ser de música.
 * También la ofrecen apps que no lo son (mensajes, navegadores, video): esas solo si se eligen a mano en el teléfono.
 */
object MusicApps {
    private const val PREFS = "music_library"
    private const val KEY_APP = "app"

    /** Todas las que ofrecen biblioteca y tienen ícono, por nombre. */
    fun all(context: Context): List<String> = context.packageManager
        .queryIntentServices(Intent(MusicLibrary.SERVICE), 0)
        .filter { it.serviceInfo.exported }
        .map { it.serviceInfo.packageName }
        .distinct()
        .filter { it != context.packageName && context.packageManager.getLaunchIntentForPackage(it) != null }
        .sortedBy { HeadApps.label(context, it).lowercase() }

    /** Las de música que no se negaron hace poco (las que aún no se probaron, incluidas). */
    fun candidates(context: Context): List<String> {
        val players = context.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC), 0)
            .map { it.activityInfo.packageName }.toSet()
        val chosen = chosen(context)
        return all(context).filter { it == chosen || (isMusic(context, it, players) && !MusicLibrary.refused(context, it)) }
    }

    private fun isMusic(context: Context, pkg: String, players: Set<String>) = pkg in DockApps.MUSIC || pkg in players ||
        runCatching { context.packageManager.getApplicationInfo(pkg, 0).category }.getOrNull() == ApplicationInfo.CATEGORY_AUDIO

    fun chosen(context: Context): String? = prefs(context).getString(KEY_APP, null)
        ?.takeIf { context.packageManager.getLaunchIntentForPackage(it) != null }

    /** `null` vuelve a preguntar. La primera vez que hay app, «Música» se fija en la barra si queda lugar. */
    fun choose(context: Context, pkg: String?) {
        val first = pkg != null && !prefs(context).contains(KEY_APP)
        prefs(context).edit().putString(KEY_APP, pkg.orEmpty()).apply()
        SessionLog.log("Música: app elegida ${pkg ?: "(preguntar)"}")
        if (first) DockApps.pin(context, HeadApp.MUSIC.pkg)
    }

    /** Pregunta a la vez a cada app si comparte su biblioteca y avisa con las que sí (a lo sumo, unos segundos). */
    fun sharing(context: Context, onDone: (List<String>) -> Unit) {
        val apps = candidates(context)
        val yes = HashSet<String>()
        var left = apps.size
        if (left == 0) return onDone(emptyList())
        for (pkg in apps) {
            val answer = { library: MusicLibrary? ->
                if (library != null) yes += pkg
                library?.close()
                if (--left == 0) onDone(apps.filter { it in yes })
            }
            if (!MusicLibrary.connect(context, pkg, onReady = answer)) answer(null)
        }
    }

    /**
     * En el teléfono: todas las que ofrecen biblioteca, también las que no dicen ser de música. Al elegir se comprueba
     * que la comparta con Headlink; si no, queda la que estaba.
     */
    val setting = HeadAppSetting(
        R.drawable.ic_music, R.string.phone_music_app,
        value = { context -> chosen(context)?.let { HeadApps.label(context, it) } ?: context.tr(R.string.phone_music_app_ask) },
        change = { activity, done ->
            val apps = all(activity)
            AlertDialog.Builder(activity)
                .setTitle(activity.tr(R.string.phone_music_app))
                .setSingleChoiceItems(CarCalendar.labels(activity, apps).toTypedArray(), apps.indexOf(chosen(activity))) { dialog, i ->
                    dialog.dismiss()
                    val pkg = apps[i]
                    val answer = { library: MusicLibrary? ->
                        library?.close()
                        if (library != null) choose(activity, pkg)
                        else Toast.makeText(activity, activity.tr(R.string.car_music_refused, HeadApps.label(activity, pkg)), Toast.LENGTH_LONG).show()
                        done()
                    }
                    if (!MusicLibrary.connect(activity, pkg, onReady = answer)) answer(null)
                }
                .setNeutralButton(activity.tr(R.string.phone_calendar_ask_in_car)) { _, _ -> choose(activity, null); done() }
                .setNegativeButton(activity.tr(R.string.phone_action_cancel), null)
                .show()
        },
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
