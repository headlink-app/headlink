package headlink.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.session.MediaControllerCompat

/**
 * Biblioteca de una app de música (listas, álbumes, búsqueda) con la API pública de Android (`MediaBrowserService`),
 * para la vista de música propia ([MusicScreen], ADR 0013). Cada app decide a quién se la muestra: si no acepta a
 * Headlink se abre la app de siempre. Sin Shizuku. Todo en el hilo principal.
 */
class MusicLibrary private constructor(context: Context, val pkg: String, service: ComponentName) {

    /** Distingue las bibliotecas de una misma app (Radio y TV). */
    val id: String = service.flattenToShortString()

    private lateinit var browser: MediaBrowserCompat
    private val handler = Handler(Looper.getMainLooper())
    private var onReady: ((MusicLibrary?) -> Unit)? = null
    /** La conexión se cortó después de abrir (la app se cerró o se actualizó). */
    var onLost: (() -> Unit)? = null

    lateinit var controller: MediaControllerCompat
        private set
    val root: String get() = browser.root
    val canSearch: Boolean get() = browser.extras?.getBoolean(SEARCH_SUPPORTED, false) == true

    private val timeout = Runnable { finish(ok = false) }

    init {
        browser = MediaBrowserCompat(context.applicationContext, service, object : MediaBrowserCompat.ConnectionCallback() {
            override fun onConnected() {
                val ready = runCatching { controller = MediaControllerCompat(context.applicationContext, browser.sessionToken) }.isSuccess
                if (ready) (controller.mediaController as? android.media.session.MediaController)?.let(MediaControl::share)
                remember(context, pkg, ready)
                finish(ready)
            }
            override fun onConnectionFailed() {
                remember(context, pkg, false)
                finish(ok = false)
            }
            override fun onConnectionSuspended() { onLost?.invoke() }
        }, null)
    }

    private fun finish(ok: Boolean) {
        handler.removeCallbacks(timeout)
        val done = onReady ?: return
        onReady = null
        SessionLog.log("Música: biblioteca de $pkg ${if (ok) "disponible" else "no disponible"}")
        if (!ok) close()
        done(if (ok) this else null)
    }

    fun close() {
        onLost = null
        onReady = null
        handler.removeCallbacks(timeout)
        runCatching { browser.disconnect() }
    }

    /** Contenido de una carpeta; `null` si la app dio error. Puede volver a llamar si la app actualiza la lista. */
    fun open(id: String, onItems: (List<MediaItem>?) -> Unit) = browser.subscribe(id, object : MediaBrowserCompat.SubscriptionCallback() {
        override fun onChildrenLoaded(parentId: String, children: MutableList<MediaItem>) = onItems(children.toList())
        override fun onError(parentId: String) = onItems(null)
    })

    fun leave(id: String) { runCatching { browser.unsubscribe(id) } }

    fun search(query: String, onItems: (List<MediaItem>?) -> Unit) = browser.search(query, null, object : MediaBrowserCompat.SearchCallback() {
        override fun onSearchResult(query: String, extras: Bundle?, items: MutableList<MediaItem>) = onItems(items.toList())
        override fun onError(query: String, extras: Bundle?) = onItems(null)
    })

    fun play(item: MediaItem) {
        val id = item.mediaId ?: return
        controller.transportControls.playFromMediaId(id, item.description.extras)
    }

    companion object {
        const val SERVICE = "android.media.browse.MediaBrowserService"
        private const val SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"
        private const val PREFS = "music_library"
        private const val TIMEOUT_MS = 4_000L
        /** Una app que no aceptó se vuelve a probar pasado este tiempo (p. ej. faltaba iniciar sesión) o si se actualiza. */
        private const val RETRY_MS = 24 * 3_600_000L

        private fun service(context: Context, pkg: String): ComponentName? =
            context.packageManager.queryIntentServices(Intent(SERVICE).setPackage(pkg), 0)
                .firstOrNull { it.serviceInfo.exported || pkg == context.packageName }?.let { ComponentName(pkg, it.serviceInfo.name) }

        /**
         * Conecta con la biblioteca de `pkg` y avisa con ella, o con `null` si no la comparte. Devuelve `false` (sin
         * avisar) si no tiene biblioteca. `own`: cuál de las de Headlink.
         */
        fun connect(context: Context, pkg: String, own: Class<*>? = null, onReady: (MusicLibrary?) -> Unit): Boolean {
            val service = own?.let { ComponentName(context, it) } ?: service(context, pkg) ?: return false
            val library = MusicLibrary(context, pkg, service)
            library.onReady = onReady
            library.handler.postDelayed(library.timeout, TIMEOUT_MS)
            return runCatching { library.browser.connect() }.isSuccess.also { if (!it) library.close() }
        }

        /** Hace poco dijo que no (y no se actualizó desde entonces). */
        fun refused(context: Context, pkg: String): Boolean {
            val at = prefs(context).getLong("no:$pkg", 0L)
            return System.currentTimeMillis() - at < RETRY_MS && at > updatedAt(context, pkg)
        }

        private fun remember(context: Context, pkg: String, ok: Boolean) = prefs(context).edit()
            .putLong("no:$pkg", if (ok) 0L else System.currentTimeMillis()).apply()

        private fun updatedAt(context: Context, pkg: String) =
            runCatching { context.packageManager.getPackageInfo(pkg, 0).lastUpdateTime }.getOrDefault(0L)

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
