package headlink.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

/**
 * Aviso de versiones nuevas (ADR 0015): la web publica `version.json` con la última versión y la app lo consulta, como
 * máximo una vez al día, al abrirse en el teléfono. No envía nada del usuario ni descarga o instala por su cuenta:
 * «Descargar» abre el APK oficial en el navegador. Solo se muestra en el teléfono, nunca en el auto.
 */
object UpdateCheck {
    enum class Status { IDLE, CHECKING, DONE, FAILED }

    data class Release(val version: String, val apk: String, val page: String)

    /** Resultado de la última búsqueda de esta sesión; la pantalla lo lee en su refresco. */
    @Volatile var status = Status.IDLE
        private set

    fun current(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    /** Las versiones de desarrollo llevan otra firma: el APK oficial no se puede instalar encima. */
    fun supported(context: Context) = parts(current(context)) != null && !current(context).endsWith("-dev")

    fun enabled(context: Context) = prefs(context).getBoolean(ON, true)

    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ON, on).apply()

    /** La versión nueva que ya se conoce, aunque se haya omitido; `null` si estamos al día. */
    fun newer(context: Context): Release? {
        if (!supported(context)) return null
        val release = prefs(context).getString(LATEST, null)?.let(::parse) ?: return null
        return release.takeIf { isNewer(it.version, current(context)) }
    }

    /** La que se muestra en la tarjeta: [newer], salvo que el aviso esté apagado o se haya omitido esa versión. */
    fun toShow(context: Context): Release? =
        newer(context)?.takeIf { enabled(context) && it.version != prefs(context).getString(SKIPPED, null) }

    fun skip(context: Context, release: Release) = prefs(context).edit().putString(SKIPPED, release.version).apply()

    /** Al abrir la app: busca si el aviso está encendido y ya pasó un día (una hora si la última vez falló). */
    fun checkIfDue(context: Context) {
        if (enabled(context) && isDue(prefs(context).getLong(NEXT, 0), System.currentTimeMillis())) check(context)
    }

    /** «Buscar ahora»: también vuelve a mostrar una versión omitida. */
    fun checkNow(context: Context) {
        prefs(context).edit().remove(SKIPPED).apply()
        check(context)
    }

    private fun check(context: Context) {
        if (!supported(context) || status == Status.CHECKING) return
        status = Status.CHECKING
        val app = context.applicationContext
        thread(name = "update-check", isDaemon = true) {
            val json = runCatching { download() }
            val release = json.getOrNull()?.let(::parse)
            val wait = if (release != null) DAY_MS else HOUR_MS
            prefs(app).edit().apply {
                putLong(NEXT, System.currentTimeMillis() + wait)
                if (release != null) putString(LATEST, json.getOrNull())
            }.apply()
            SessionLog.log(
                if (release != null) "Actualizaciones: la última es ${release.version} (instalada ${current(app)})"
                else "Actualizaciones: no se pudo buscar (${json.exceptionOrNull()?.javaClass?.simpleName ?: "respuesta no válida"})"
            )
            status = if (release != null) Status.DONE else Status.FAILED
        }
    }

    private fun download(): String = URL(BuildConfig.UPDATE_URL).openConnection().run {
        connectTimeout = TIMEOUT_MS
        readTimeout = TIMEOUT_MS
        // El User-Agent por defecto de Android incluye el modelo del teléfono.
        setRequestProperty("User-Agent", "Headlink")
        getInputStream().use { String(it.readNBytesCompat(MAX_BYTES), Charsets.UTF_8) }
    }

    /** `InputStream.readNBytes` pide Android 13. */
    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (out.size() < max) {
            val n = read(buffer, 0, minOf(buffer.size, max - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * El APK, siempre en un navegador: con un `VIEW` a secas, la app de GitHub se queda con el enlace y su descarga no
     * termina (visto en el S25). El selector elige quién lo abre; el enlace llega entero.
     */
    fun download(context: Context, release: Release) {
        val browser = Intent(Intent.ACTION_VIEW, Uri.parse(release.apk)).apply {
            selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        runCatching { context.startActivity(browser) }.onFailure { open(context, release.apk) }
    }

    fun open(context: Context, url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { SessionLog.log("Actualizaciones: no hay navegador para abrir $url") }
    }

    /** `null` si falta algo o si un enlace no es del repo oficial. */
    fun parse(json: String): Release? = runCatching {
        val o = JSONObject(json)
        Release(o.getString("version"), o.getString("apk"), o.getString("page"))
    }.getOrNull()?.takeIf { parts(it.version) != null && it.apk.startsWith(RELEASES) && it.page.startsWith(RELEASES) }

    /** Compara `X.Y.Z` como números; una candidata (`X.Y.Z-rc1`) va antes que su versión final. */
    fun isNewer(latest: String, installed: String): Boolean {
        val a = parts(latest) ?: return false
        val b = parts(installed) ?: return false
        for (i in a.indices) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    /** Mayor, menor, arreglo y candidata (la final cuenta como la candidata más alta). */
    private fun parts(version: String): List<Int>? {
        val m = VERSION.matchEntire(version) ?: return null
        val (major, minor, patch, suffix) = m.destructured
        val rc = if (suffix.isEmpty()) Int.MAX_VALUE else suffix.filter(Char::isDigit).toIntOrNull() ?: 0
        return listOf(major, minor, patch).map { it.toIntOrNull() ?: return null } + rc
    }

    /** También toca si la próxima fecha quedó muy lejos porque el reloj del teléfono estaba mal. */
    fun isDue(next: Long, now: Long) = now >= next || next - now > DAY_MS

    private fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    private val VERSION = Regex("""(\d+)\.(\d+)\.(\d+)(-[0-9A-Za-z.]+)?""")
    private const val RELEASES = "https://github.com/${CompatReport.REPO}/releases/"
    private const val ON = "on"
    private const val LATEST = "latest"
    private const val SKIPPED = "skipped"
    private const val NEXT = "next"
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val HOUR_MS = 60 * 60 * 1000L
    private const val TIMEOUT_MS = 10_000
    private const val MAX_BYTES = 8 * 1024
}
