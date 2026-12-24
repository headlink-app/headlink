package headlink.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import java.net.URLConnection
import java.text.DateFormat
import java.util.Date
import java.util.zip.GZIPInputStream

/**
 * Cuántos datos móviles bajan las Headapps que usan internet, desde una fecha que se puede restablecer
 * ([DataUsageActivity]). Lo que llega por Wi-Fi no se cuenta. Se guarda solo en el teléfono.
 */
object DataUsage {
    /** Música no está: lo que suena lo baja la app de música. */
    val FEATURES = listOf(HeadApp.TV, HeadApp.RADIO, HeadApp.MAP)

    private val pending = HashMap<HeadApp, Long>()
    private val handler = Handler(Looper.getMainLooper())

    /** Llegan muchos por segundo y de varios hilos: se guardan juntos, [SAVE_MS] después del primero. */
    @Synchronized fun add(context: Context, app: HeadApp, bytes: Long) {
        if (bytes <= 0 || !onMobile(context)) return
        if (pending.isEmpty()) context.applicationContext.let { handler.postDelayed({ save(it) }, SAVE_MS) }
        pending[app] = (pending[app] ?: 0) + bytes
    }

    @Volatile private var mobile: Boolean? = null

    /** Internet sale ahora por la red móvil. Se pregunta una vez y después avisa Android. */
    private fun onMobile(context: Context): Boolean = mobile ?: context.getSystemService(ConnectivityManager::class.java).let { cm ->
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, now: NetworkCapabilities) { mobile = isMobile(now) }
        })
        isMobile(cm.getNetworkCapabilities(cm.activeNetwork)).also { mobile = it }
    }

    private fun isMobile(c: NetworkCapabilities?) = c?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

    @Synchronized fun of(context: Context, app: HeadApp): Long {
        save(context)
        return prefs(context).getLong(app.pkg, 0)
    }

    fun total(context: Context) = FEATURES.sumOf { of(context, it) }

    /** Desde cuándo se cuenta. La primera vez, desde ahora. */
    @Synchronized fun since(context: Context): Long {
        val p = prefs(context)
        if (!p.contains(SINCE)) p.edit().putLong(SINCE, System.currentTimeMillis()).apply()
        return p.getLong(SINCE, 0)
    }

    @Synchronized fun reset(context: Context) {
        pending.clear()
        prefs(context).edit().clear().putLong(SINCE, System.currentTimeMillis()).apply()
    }

    @Synchronized private fun save(context: Context) {
        if (pending.isEmpty()) return
        since(context)
        val p = prefs(context)
        p.edit().apply { pending.forEach { (app, bytes) -> putLong(app.pkg, p.getLong(app.pkg, 0) + bytes) } }.apply()
        pending.clear()
    }

    // ---- Para mostrar ----

    fun size(context: Context, bytes: Long): String = Formatter.formatFileSize(AppLocale.wrap(context), bytes)

    fun sinceText(context: Context): String = context.tr(R.string.phone_usage_since,
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, AppLocale.resources(context).configuration.locales[0]).format(Date(since(context))))

    /** Lo que responde una dirección, contando lo que de verdad bajó: comprimido, si el servidor lo permite. */
    fun read(context: Context, app: HeadApp, connection: URLConnection): ByteArray {
        connection.setRequestProperty("Accept-Encoding", "gzip")
        val raw = connection.getInputStream().use { it.readBytes() }
        add(context, app, raw.size.toLong())
        return if (connection.contentEncoding == "gzip") GZIPInputStream(raw.inputStream()).use { it.readBytes() } else raw
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("mobile_data", Context.MODE_PRIVATE)

    private const val SINCE = "since"
    private const val SAVE_MS = 3_000L
}
