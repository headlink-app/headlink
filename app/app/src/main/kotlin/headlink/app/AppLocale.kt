package headlink.app

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Idioma de la interfaz: el del sistema (por defecto) o uno elegido en la fila «Idioma» del teléfono, entre los mismos
 * del README: inglés, español, ruso, árabe y chino simplificado. Los textos están en `res/values*` (inglés en
 * `values`, el que se usa si el sistema está en otro idioma).
 *
 * Los textos se piden con [tr] (`context.tr(R.string.x)`), que siempre usa el idioma elegido sea cual sea el contexto
 * (Activity, servicio, Presentation del auto): cambiarlo en el teléfono se ve en el auto al momento (el inicio se
 * rehace, como al cambiar de tema). Las Activities además envuelven su contexto con [wrap] (`attachBaseContext`) para
 * los textos del sistema (botones de diálogos) y las fechas. Las órdenes por voz y lo que se lee en voz alta siguen
 * en español.
 */
object AppLocale {
    data class Language(val tag: String, val name: String)

    /** Con su nombre en su propio idioma, para encontrarlo aunque la interfaz esté en otro. */
    val LANGUAGES = listOf(
        Language("en", "English"),
        Language("es", "Español"),
        Language("ru", "Русский"),
        Language("ar", "العربية"),
        Language("zh-CN", "中文（简体）"),
    )

    private const val PREFS = "locale"
    private const val KEY = "language"

    /** Etiqueta elegida, o null = la del sistema. */
    fun chosen(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.takeIf { t -> LANGUAGES.any { it.tag == t } }

    fun setChosen(context: Context, tag: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
    }

    /** Idioma del sistema, para la voz (reconocimiento y lectura), que no sigue al de la interfaz. */
    fun system(): Locale = android.content.res.Resources.getSystem().configuration.locales[0]

    @Volatile private var cached: Pair<String?, android.content.res.Resources>? = null

    /** Recursos en el idioma elegido (se rehacen solo al cambiarlo). */
    fun resources(context: Context): android.content.res.Resources {
        val tag = chosen(context)
        cached?.let { (t, res) -> if (t == tag) return res }
        val res = wrap(context.applicationContext ?: context).resources
        cached = tag to res
        return res
    }

    /** [base] con el idioma elegido; sin elección, tal cual (el del sistema). */
    fun wrap(base: Context): Context {
        val tag = chosen(base) ?: return base.also { Locale.setDefault(system()) }
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }
}

/** Texto de la interfaz en el idioma elegido ([AppLocale]). */
fun Context.tr(id: Int, vararg args: Any): String = AppLocale.resources(this).getString(id, *args)

/** Plural de la interfaz en el idioma elegido. */
fun Context.trPlural(id: Int, count: Int, vararg args: Any): String = AppLocale.resources(this).getQuantityString(id, count, *args)
