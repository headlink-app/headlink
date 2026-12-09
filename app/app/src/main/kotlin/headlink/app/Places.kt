package headlink.app

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Destinos guardados para la tarjeta *Navegar* del auto (Casa / Trabajo). Las direcciones se escriben una vez en el
 * teléfono ([PlacesActivity], con el auto detenido) y quedan solo en el teléfono.
 *
 * La app de navegación se elige en el teléfono ([preferredApp]) entre Google Maps y Waze (las únicas soportadas,
 * [NAV_APPS]); por defecto Google Maps y, si no está, Waze.
 *
 * Google Maps no expone sus lugares guardados: su atajo "Casa/Trabajo" apunta a una actividad interna (no exportada)
 * y `destination=Casa`/`home` en un enlace se toma como búsqueda literal. Por eso se usa la dirección propia con el
 * enlace público `google.navigation:q=…`. Sin dirección, si está Waze, se usan sus favoritos con el enlace
 * documentado `waze://?favorite=home|work`.
 */
object Places {
    const val HOME = "home"
    const val WORK = "work"

    const val MAPS = "com.google.android.apps.maps"
    const val WAZE = "com.waze"

    fun get(context: Context, which: String): String =
        context.getSharedPreferences("places", Context.MODE_PRIVATE).getString(which, null).orEmpty()

    fun set(context: Context, which: String, address: String) {
        context.getSharedPreferences("places", Context.MODE_PRIVATE).edit().putString(which, address.trim()).apply()
    }

    /** Nombre del lugar en el idioma de la app («Casa» / «Trabajo»). */
    fun label(context: Context, which: String) =
        context.tr(if (which == HOME) R.string.session_place_home else R.string.session_place_work)

    data class NavApp(val pkg: String, val label: String)

    private const val KEY_APP = "nav_app"

    /**
     * Solo Google Maps y Waze: cada app de navegación tiene sus particularidades (cómo arrancar la ruta sola, qué publica
     * su notificación), así que no se da soporte a otras (2026-12-05).
     */
    val NAV_APPS = listOf(NavApp(MAPS, "Google Maps"), NavApp(WAZE, "Waze"))

    /** App de navegación elegida en el teléfono (Casa y Trabajo), o `null` = la primera instalada de [NAV_APPS]. */
    fun preferredApp(context: Context): String? =
        context.getSharedPreferences("places", Context.MODE_PRIVATE).getString(KEY_APP, null)
            ?.takeIf { isNavApp(it) && installed(context, it) }

    fun setPreferredApp(context: Context, pkg: String?) {
        context.getSharedPreferences("places", Context.MODE_PRIVATE).edit().putString(KEY_APP, pkg).apply()
        SessionLog.log("App de navegación: ${pkg ?: "automática"}")
    }

    fun isNavApp(pkg: String) = NAV_APPS.any { it.pkg == pkg }

    /** App con la que se navega: la de la pantalla dividida ([prefer]), la elegida, Maps o Waze (instaladas). */
    fun appFor(context: Context, prefer: String? = null): String? =
        listOf(prefer?.takeIf(::isNavApp), preferredApp(context), MAPS, WAZE).firstOrNull { it != null && installed(context, it) }

    /** Ficha de la app en Google Play (para instalar Maps o Waze). */
    fun storeIntent(pkg: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun storeWebIntent(pkg: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Enlace y app para ir a `which`, o `null` si no hay cómo (sin dirección y sin Waze). */
    fun route(context: Context, which: String, prefer: String? = null): Pair<String, String>? {
        val address = get(context, which)
        if (address.isNotEmpty()) return routeTo(context, address, prefer)
        // Sin dirección: los favoritos de Waze (si se navega con Waze o no se eligió otra app).
        val app = appFor(context, prefer)
        val wazeOk = installed(context, WAZE) && (app == WAZE || preferredApp(context) == null)
        return if (wazeOk) "waze://?favorite=$which" to WAZE else null
    }

    /**
     * Enlace y app para ir a una dirección o lugar libre ("aeropuerto", "Larcomar"), o `null` sin app de navegación.
     * `prefer`: la app a usar si está instalada (p. ej. la que ya está en la pantalla dividida).
     */
    fun routeTo(context: Context, address: String, prefer: String? = null): Pair<String, String>? {
        val pkg = appFor(context, prefer) ?: return null
        val q = Uri.encode(address)
        val uri = if (pkg == WAZE) "$WAZE_SEARCH$q&navigate=yes" // se completa con coordenadas: ver wazeUri
            else "google.navigation:q=$q&mode=d"
        return uri to pkg
    }

    /** El enlace de Waze aún no tiene coordenadas (ver [wazeUri]). */
    fun needsCoordinates(uri: String) = uri.startsWith(WAZE_SEARCH)

    /**
     * Enlace de Waze que arranca la ruta sola: con `q=<dirección>` Waze abre la ficha del lugar («Ver rutas») e ignora
     * `navigate=yes`; con coordenadas (`ll=`) sí navega de una vez (2026-12-05). La dirección se convierte con el
     * Geocoder de Android (se recuerda por dirección; Casa y Trabajo se convierten al guardarlas). Si no se encuentra,
     * queda la búsqueda. Bloquea: fuera del hilo principal.
     */
    fun wazeUri(context: Context, address: String): String =
        coordinates(context, address)?.let { "waze://?ll=$it&navigate=yes" } ?: "$WAZE_SEARCH${Uri.encode(address)}&navigate=yes"

    /** «lat,lon» de una dirección: escrita así, recordada o del Geocoder; `null` si no se encontró. Bloquea. */
    fun coordinates(context: Context, address: String): String? {
        val key = address.trim()
        coordinatesOf(key)?.let { return it }
        val cache = context.getSharedPreferences("geocode", Context.MODE_PRIVATE)
        cache.getString(key, null)?.let { return it }
        if (!android.location.Geocoder.isPresent()) return null
        @Suppress("DEPRECATION")
        val found = runCatching {
            android.location.Geocoder(context, java.util.Locale.getDefault()).getFromLocationName(key, 1)
        }.getOrNull()?.firstOrNull() ?: return null
        val ll = String.format(java.util.Locale.US, "%.6f,%.6f", found.latitude, found.longitude)
        cache.edit().putString(key, ll).apply()
        return ll
    }

    /** «-12.0453, -77.0311» → «-12.0453,-77.0311»; `null` si no son coordenadas. */
    fun coordinatesOf(text: String): String? =
        COORDS.matchEntire(text.trim())?.let { m -> "${m.groupValues[1]},${m.groupValues[2]}" }

    private const val WAZE_SEARCH = "waze://?q="
    private val COORDS = Regex("(-?\\d{1,2}\\.\\d+)\\s*,\\s*(-?\\d{1,3}\\.\\d+)") // con decimales: «Calle 12, 345» es una dirección

    fun installed(context: Context, pkg: String) = context.packageManager.getLaunchIntentForPackage(pkg) != null
}
