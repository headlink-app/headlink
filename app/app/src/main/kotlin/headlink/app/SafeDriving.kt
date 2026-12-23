package headlink.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.ApplicationInfo

/**
 * Conducción segura (ADR 0019): un solo ajuste para todo Headlink, encendido de fábrica. Con el auto en marcha
 * no se abren las apps de video ni el espejo ([CarDisplay]), la TV queda solo con audio y no se edita el inicio.
 */
object SafeDriving {
    private const val PREFS = "driving"
    private const val KEY = "safe"

    /** Apps de video que no siempre se declaran como tales ante Android. */
    private val VIDEO_APPS = AppCatalog.YOUTUBE.toSet() + setOf(
        "com.google.android.apps.youtube.kids", "com.netflix.mediaclient", "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus", "com.wbd.stream", "com.zhiliaoapp.musically", "tv.twitch.android.app",
        "com.crunchyroll.crunchyroid", "com.plexapp.android", "org.videolan.vlc", "com.mxtech.videoplayer.ad",
    )

    fun isOn(context: Context): Boolean {
        val prefs = prefs(context)
        if (prefs.contains(KEY)) return prefs.getBoolean(KEY, true)
        // Antes era un ajuste de «TV»: se conserva lo elegido.
        return context.getSharedPreferences("tv", Context.MODE_PRIVATE).getBoolean("safeMode", true)
    }

    fun set(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY, on).apply()
        SessionLog.log("Conducción segura: ${if (on) "encendida" else "apagada, video también en marcha"}")
    }

    /** Desde el teléfono: apagarla pide confirmación. */
    fun toggle(activity: Activity, done: () -> Unit) {
        if (!isOn(activity)) { set(activity, true); return done() }
        AlertDialog.Builder(activity)
            .setTitle(activity.tr(R.string.phone_safe_confirm_title))
            .setMessage(activity.tr(R.string.phone_safe_confirm_message))
            .setPositiveButton(activity.tr(R.string.phone_safe_confirm_yes)) { _, _ -> set(activity, false); done() }
            .setNegativeButton(activity.tr(R.string.phone_action_cancel), null)
            .show()
    }

    fun isVideo(context: Context, pkg: String): Boolean = pkg in VIDEO_APPS || runCatching {
        context.packageManager.getApplicationInfo(pkg, 0).category == ApplicationInfo.CATEGORY_VIDEO
    }.getOrDefault(false)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
