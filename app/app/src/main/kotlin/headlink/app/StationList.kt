package headlink.app

import android.content.Context
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

/** Una emisora de radio o un canal de TV. */
class Station(val id: String, val name: String, val url: String, val logo: String?, val genres: List<String>, val bitrate: Int = 0) {
    val words = VoiceCommand.normalize(name)
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url).put("bitrate", bitrate)
        .put("logo", logo ?: JSONObject.NULL).put("genres", JSONArray(genres))
}

/** Emisoras de la Headapp «Radio» (ADR 0016), que arma `tools/radio/build.py`. */
object RadioStations : StationList("radio", "Radio", HeadApp.RADIO, BuildConfig.RADIO_URL, setOf("radio", "la", "el", "emisora", "estacion", "fm", "am")) {
    override val genres = linkedMapOf(
        "news" to R.string.radio_genre_news, "talk" to R.string.radio_genre_talk, "sports" to R.string.radio_genre_sports,
        "hits" to R.string.radio_genre_hits, "pop" to R.string.radio_genre_pop, "rock" to R.string.radio_genre_rock,
        "latin" to R.string.radio_genre_latin, "electronic" to R.string.radio_genre_electronic, "urban" to R.string.radio_genre_urban,
        "oldies" to R.string.radio_genre_oldies, "jazz" to R.string.radio_genre_jazz, "classical" to R.string.radio_genre_classical,
        "folk" to R.string.radio_genre_folk, "religious" to R.string.radio_genre_religious,
    )
}

/** Canales de la Headapp «TV» (ADR 0018), que arma `tools/tv/build.py`. */
object TvChannels : StationList("tv", "TV", HeadApp.TV, BuildConfig.TV_URL, setOf("canal", "tv", "tele", "television", "la", "el", "de", "en", "vivo")) {
    override val genres = linkedMapOf(
        "general" to R.string.tv_genre_general, "news" to R.string.radio_genre_news, "public" to R.string.tv_genre_public,
        "sports" to R.string.radio_genre_sports, "movies" to R.string.tv_genre_movies, "entertainment" to R.string.tv_genre_entertainment,
        "music" to R.string.tv_genre_music, "kids" to R.string.tv_genre_kids, "culture" to R.string.tv_genre_culture,
        "religious" to R.string.tv_genre_religious,
    )
}

/**
 * Lista por país que se arma y se prueba cada día en GitHub y se publica en la web (`radio/PE.json`, `tv/PE.json`). Aquí se
 * baja la del país elegido, como máximo una vez al día, y se guarda para la próxima.
 */
abstract class StationList(
    /** Ajustes guardados y carpeta de las listas. */
    private val key: String,
    /** Para el registro. */
    val tag: String,
    private val app: HeadApp,
    private val url: String,
    /** Palabras que no cuentan al buscar por voz. */
    private val filler: Set<String>,
) {
    /** Las claves que escribe el recolector, en el orden en que se muestran. */
    abstract val genres: Map<String, Int>

    // ---- País ----

    /** El elegido o, si no, el propio. */
    fun country(context: Context): String = prefs(context).getString(COUNTRY, null) ?: homeCountry(context)

    /** El país propio: el de la línea del teléfono (sin usar la ubicación) o el de su idioma. */
    private fun homeCountry(context: Context): String {
        val phone = context.getSystemService(TelephonyManager::class.java)
        return listOf(phone?.networkCountryIso, phone?.simCountryIso, Locale.getDefault().country)
            .firstOrNull { it?.length == 2 }?.uppercase(Locale.ROOT) ?: "US"
    }

    fun setCountry(context: Context, code: String) {
        prefs(context).edit().putString(COUNTRY, code).apply()
        SessionLog.log("$tag: país $code")
    }

    fun countryName(context: Context, code: String): String =
        Locale.Builder().setRegion(code).build().getDisplayCountry(AppLocale.resources(context).configuration.locales[0]).ifEmpty { code }

    /** Países con emisoras (código y cuántas): el propio, el elegido y los demás por nombre; `null` si no se pudo bajar. */
    fun countries(context: Context, onDone: (List<Pair<String, Int>>?) -> Unit) = fetch(context, "index") { json ->
        onDone(json?.let {
            runCatching {
                val all = it.getJSONObject("countries")
                all.keys().asSequence().map { code -> code to all.getInt(code) }.sortedBy { (code, _) -> VoiceCommand.normalize(countryName(context, code)) }.toList()
                    .let { sorted -> firstCountries(sorted, homeCountry(context), country(context)) }
            }.getOrNull()
        })
    }

    /** Sube al principio el país propio y después el elegido, para no buscarlos en la lista larga. */
    internal fun firstCountries(all: List<Pair<String, Int>>, home: String, chosen: String): List<Pair<String, Int>> {
        val first = listOf(home, chosen).distinct().mapNotNull { code -> all.firstOrNull { it.first == code } }
        return first + (all - first.toSet())
    }

    // ---- Emisoras ----

    @Volatile private var loaded: Pair<String, List<Station>>? = null

    /** Las del país actual, por popularidad, en el hilo principal; `null` si no hay lista guardada ni internet. */
    fun load(context: Context, onDone: (List<Station>?) -> Unit) {
        val code = country(context)
        loaded?.takeIf { it.first == code }?.let { return onDone(it.second) }
        fetch(context, code) { json ->
            val list = json?.let(::parse)
            if (list != null) loaded = code to list
            onDone(list)
        }
    }

    fun parse(json: JSONObject): List<Station>? = runCatching {
        val a = json.getJSONArray("stations")
        (0 until a.length()).mapNotNull { station(a.getJSONObject(it)) }
    }.getOrNull()

    private fun station(o: JSONObject): Station? {
        val url = o.optString("url")
        if (!url.startsWith("https://") || o.optString("id").isEmpty()) return null
        val genres = o.optJSONArray("genres")
        return Station(o.getString("id"), o.optString("name"), url, o.optString("logo").takeIf { it.startsWith("https://") },
            (0 until (genres?.length() ?: 0)).map { genres!!.getString(it) }, o.optInt("bitrate"))
    }

    /** Las que tienen todas las palabras dichas («radio» no cuenta, salvo que sea lo único); primero las que empiezan así. */
    fun search(list: List<Station>, spoken: String): List<Station> {
        val all = VoiceCommand.normalize(spoken).split(' ').filter { it.isNotEmpty() }
        val words = all.filter { it !in filler }.ifEmpty { all }
        if (words.isEmpty()) return emptyList()
        val joined = words.joinToString("")
        return list.filter { s -> s.words.split(' ').let { own -> words.all { w -> own.any { it.startsWith(w) } } } || joined in s.words.replace(" ", "") }
            .sortedBy { s -> if (s.words.split(' ').filter { it !in filler }.joinToString("").startsWith(joined)) 0 else 1 }
    }

    /** Suena, o está por sonar (lo anota [StationService]). */
    @Volatile var playing = false

    // ---- Favoritas y última: se guardan enteras, así siguen aunque salgan de la lista o se cambie de país ----

    fun favorites(context: Context): List<Station> = saved(context, FAVORITES)

    fun isFavorite(context: Context, id: String) = favorites(context).any { it.id == id }

    fun toggleFavorite(context: Context, s: Station) {
        val now = favorites(context)
        save(context, FAVORITES, if (now.any { it.id == s.id }) now.filter { it.id != s.id } else now + s)
    }

    fun last(context: Context): Station? = saved(context, LAST).firstOrNull()
    fun setLast(context: Context, s: Station) = save(context, LAST, listOf(s))

    fun byId(context: Context, id: String): Station? =
        (loaded?.second.orEmpty() + favorites(context) + listOfNotNull(last(context))).firstOrNull { it.id == id }

    /** Las que ya están en memoria: las favoritas primero. */
    fun known(context: Context): List<Station> = (favorites(context) + loaded?.second.orEmpty()).distinctBy { it.id }

    private fun saved(context: Context, what: String): List<Station> = runCatching {
        val a = JSONArray(prefs(context).getString(what, "[]"))
        (0 until a.length()).mapNotNull { station(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun save(context: Context, what: String, list: List<Station>) =
        prefs(context).edit().putString(what, JSONArray(list.map { it.toJson() }).toString()).apply()

    // ---- Descarga ----

    /** Lo guardado si es de hoy; si no, lo baja, y si no se puede, lo guardado aunque sea viejo. */
    private fun fetch(context: Context, name: String, onDone: (JSONObject?) -> Unit) {
        val base = context.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        thread(name = "$key-list", isDaemon = true) {
            val file = File(base.filesDir, "$key/$name.json")
            val age = System.currentTimeMillis() - file.lastModified()
            fun read() = runCatching { JSONObject(file.readText()) }.getOrNull()
            val fresh = if (age in 0 until DAY_MS) read() else null
            val json = fresh ?: runCatching {
                val text = download(base, "$url$name.json")
                JSONObject(text).also { file.parentFile?.mkdirs(); file.writeText(text) }
            }.onSuccess { SessionLog.log("$tag: lista $name actualizada (${it.optString("updated")})") }
                .onFailure { SessionLog.log("$tag: no se pudo bajar la lista $name (${it.javaClass.simpleName})") }.getOrNull() ?: read()
            main.post { onDone(json) }
        }
    }

    private fun download(context: Context, url: String): String = URL(url).openConnection().run {
        connectTimeout = TIMEOUT_MS
        readTimeout = TIMEOUT_MS
        setRequestProperty("User-Agent", "Headlink") // sin el modelo del teléfono
        DataUsage.read(context, this@StationList.app, this).also { require(it.size < MAX_BYTES) }.toString(Charsets.UTF_8)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(key, Context.MODE_PRIVATE)

    private companion object {
        const val COUNTRY = "country"
        const val FAVORITES = "favorites"
        const val LAST = "last"
        const val DAY_MS = 24 * 3_600_000L
        const val TIMEOUT_MS = 10_000
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}
