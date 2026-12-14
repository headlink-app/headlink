package headlink.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.os.Bundle
import android.util.Log

/**
 * Solo debug: prueba si una app de música deja recorrer su biblioteca con la API pública `MediaBrowser` (la que usa
 * Android Auto para mostrar «Tus me gusta», recientes, playlists…). Anota en logcat (`HeadlinkBrowse`) la raíz y dos
 * niveles de hijos.
 *
 * ```
 * adb shell am broadcast -a headlink.app.DEBUG_BROWSE -p app.headlink \
 *   --es service com.spotify.music/com.spotify.mediabrowserservice.mediabrowserservice.SpotifyMediaBrowserService
 * adb logcat -s HeadlinkBrowse
 * ```
 * Extras opcionales: `--ez recent true` (pide la raíz de «recientes», como hace Android para reanudar),
 * `--ez offline true`, `--ez suggested true` (pistas estándar de `MediaBrowserService.BrowserRoot`).
 */
class DebugBrowseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val service = ComponentName.unflattenFromString(intent.getStringExtra("service") ?: return) ?: return
        val hints = Bundle().apply {
            if (intent.getBooleanExtra("recent", false)) putBoolean("android.service.media.extra.RECENT", true)
            if (intent.getBooleanExtra("offline", false)) putBoolean("android.service.media.extra.OFFLINE", true)
            if (intent.getBooleanExtra("suggested", false)) putBoolean("android.service.media.extra.SUGGESTED", true)
        }
        lateinit var browser: MediaBrowser
        browser = MediaBrowser(context.applicationContext, service, object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                val root = browser.root
                Log.i(TAG, "conectado: raíz «$root», extras ${browser.extras?.keySet()?.joinToString()}")
                walk(browser, root, 0)
            }
            override fun onConnectionSuspended() { Log.i(TAG, "conexión suspendida") }
            override fun onConnectionFailed() { Log.i(TAG, "conexión rechazada (onConnectionFailed)") }
        }, hints)
        Log.i(TAG, "conectando a $service con pistas ${hints.keySet()}")
        browser.connect()
    }

    private fun walk(browser: MediaBrowser, id: String, depth: Int) {
        browser.subscribe(id, object : MediaBrowser.SubscriptionCallback() {
            override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                Log.i(TAG, "${"  ".repeat(depth)}«$parentId»: ${children.size} elementos")
                children.take(12).forEach { item ->
                    val d = item.description
                    val kind = buildString {
                        if (item.isBrowsable) append("carpeta")
                        if (item.isPlayable) append(if (isEmpty()) "reproducible" else "+reproducible")
                    }
                    Log.i(TAG, "${"  ".repeat(depth + 1)}- ${d.title} · ${d.subtitle ?: ""} [$kind] icono=${d.iconUri != null || d.iconBitmap != null}")
                }
                if (depth < 1) children.filter { it.isBrowsable }.take(4).forEach { walk(browser, it.mediaId ?: return@forEach, depth + 1) }
            }
            override fun onError(parentId: String) { Log.i(TAG, "${"  ".repeat(depth)}«$parentId»: error al cargar") }
        })
    }

    companion object {
        private const val TAG = "HeadlinkBrowse"
    }
}
