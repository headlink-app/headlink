package headlink.app

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Carátulas de la vista de música ([MusicScreen]): `content:`, `https:` o un recurso de la app, reducidas y con caché. */
object ArtLoader {
    private const val MAX_BYTES = 6 * 1024 * 1024
    private const val NET_TIMEOUT_MS = 6_000
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** `true` = es un ícono de la app (se puede pintar con el color del tema), no una carátula. */
    fun isIcon(uri: Uri) = uri.scheme == ContentResolver.SCHEME_ANDROID_RESOURCE

    /**
     * Avisa en el hilo principal con la imagen de unos [sizePx] (enseguida si está en caché) o `null` si no se pudo.
     * [wanted] se consulta antes de bajarla: una fila que ya se desplazó no gasta datos. [app]: a quién se le cuentan ([DataUsage]).
     */
    fun load(context: Context, uri: Uri, sizePx: Int, wanted: () -> Boolean, app: HeadApp? = null, onDone: (Drawable?) -> Unit) {
        val base = context.applicationContext
        val key = "$uri@$sizePx"
        cache.get(key)?.let { return onDone(BitmapDrawable(base.resources, it)) }
        pool.execute {
            if (!wanted()) return@execute
            val result: Drawable? = runCatching {
                if (isIcon(uri)) resource(base, uri)
                else decode(bytes(base, uri, app), sizePx)?.let { cache.put(key, it); BitmapDrawable(base.resources, it) }
            }.getOrNull()
            main.post { onDone(result) }
        }
    }

    private fun bytes(context: Context, uri: Uri, app: HeadApp?): ByteArray {
        val input = if (uri.scheme == "https") (URL(uri.toString()).openConnection() as HttpURLConnection).run {
            connectTimeout = NET_TIMEOUT_MS
            readTimeout = NET_TIMEOUT_MS
            inputStream
        } else context.contentResolver.openInputStream(uri)
        return input!!.use { s ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = s.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (app != null && uri.scheme == "https") DataUsage.add(context, app, n.toLong())
                require(out.size() <= MAX_BYTES) { "imagen demasiado grande" }
            }
            out.toByteArray()
        }
    }

    private fun decode(data: ByteArray, sizePx: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        o.inSampleSize = (minOf(o.outWidth, o.outHeight) / sizePx).coerceAtLeast(1)
        o.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(data, 0, data.size, o)
    }

    /** `android.resource://paquete/tipo/nombre` o `…/id`. */
    private fun resource(context: Context, uri: Uri): Drawable? {
        val pkg = uri.authority ?: return null
        val res = context.packageManager.getResourcesForApplication(pkg)
        val path = uri.pathSegments
        val id = if (path.size == 1) path[0].toInt() else res.getIdentifier(path[1], path[0], pkg)
        return res.getDrawable(id, null)?.mutate()
    }
}
