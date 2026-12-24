package headlink.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.widget.FrameLayout

/**
 * **Headapps** (ADR 0014): apps propias de Headlink, hechas para el auto y dentro del mismo APK. Se usan como una app
 * más: ícono en la barra y en «Apps», y un lado de la pantalla partida junto a una app de verdad ([RailScreen]). A
 * diferencia de un widget, ocupan una pantalla o un lado, y se navega dentro de ellas.
 *
 * No tienen display ni actividad: las dibuja Headlink. Para la barra y los lados llevan un paquete y un componente
 * inventados, que Android no conoce; por eso el nombre, el ícono y el componente de cualquier app se piden aquí.
 *
 * Una nueva: sumarla a esta lista, con su vista en [create]. Todas siguen el tema de Headlink ([HeadAppView.theme]) y
 * comparten el marco del ícono ([HeadApps.icon]), para distinguirse de las apps del teléfono.
 */
enum class HeadApp(id: String, val label: Int, val about: Int, val glyph: Int) {
    MUSIC("music", R.string.headapp_music, R.string.phone_headapp_music_about, R.drawable.ic_library_music) {
        override fun create(context: Context, host: HeadAppView.Host) = MusicPanel(context, host)
        override fun settings() = listOf(MusicApps.setting)
        override fun last(context: Context) = MusicApps.chosen(context)?.let { MediaControl.title(context, it) }
        override fun resume(context: Context) { MusicApps.chosen(context)?.let { MediaControl.play(context, it) } }
    },
    RADIO("radio", R.string.headapp_radio, R.string.phone_headapp_radio_about, R.drawable.ic_radio) {
        override fun create(context: Context, host: HeadAppView.Host) = RadioPanel(context, host)
        override fun settings() = listOf(RadioPanel.setting)
        override fun last(context: Context) = RadioStations.last(context)?.name
        override fun resume(context: Context) = StationService.resume(context, RadioService::class.java, RadioStations)
    },
    TV("tv", R.string.headapp_tv, R.string.phone_headapp_tv_about, R.drawable.ic_live_tv) {
        override fun create(context: Context, host: HeadAppView.Host) = TvPanel(context, host)
        override fun settings() = listOf(TvPanel.setting)
        override fun last(context: Context) = TvChannels.last(context)?.name
        override fun resume(context: Context) = StationService.resume(context, TvService::class.java, TvChannels)
    },
    MAP("map", R.string.headapp_map, R.string.phone_headapp_map_about, R.drawable.ic_map) {
        override fun create(context: Context, host: HeadAppView.Host) = MapPanel(context, host)
        override fun settings() = listOf(MapPanel.setting)
    };

    val pkg = "${HeadApps.PREFIX}$id"
    val component = "$pkg/.Main"

    abstract fun create(context: Context, host: HeadAppView.Host): HeadAppView

    /** Sus ajustes en el teléfono ([HeadAppsActivity]). */
    open fun settings(): List<HeadAppSetting> = emptyList()

    /** Lo último que se escuchó o vio en ella (canción, emisora, canal), o `null` si no hay. */
    open fun last(context: Context): String? = null

    /** Sigue con [last]; si ya suena, no hace nada. */
    open fun resume(context: Context) {}
}

/**
 * Un ajuste de una Headapp: una fila que muestra cómo está ([value]) y al tocarla lo cambia (`done` = refrescar). Con [on]
 * lleva un interruptor.
 */
class HeadAppSetting(
    val icon: Int, val title: Int, val value: (Context) -> String,
    val change: (Activity, done: () -> Unit) -> Unit,
)

/** Vista de una Headapp. Empieza al aparecer en pantalla y suelta lo que use al quitarse. */
@SuppressLint("ViewConstructor")
abstract class HeadAppView(context: Context, protected val host: Host) : FrameLayout(context) {
    /** Colores, letra, esquinas y fondo: los del inicio. Si el tema cambia, la pantalla crea la vista de nuevo. */
    val theme: HomeTheme = HomeTheme.current(context)

    /** Lo que una Headapp le pide a la pantalla donde está. */
    class Host(
        /** Tiene un lado propio (dibuja su fondo); `false` = va en el lugar de los widgets del inicio. */
        val framed: Boolean,
        /** Escuchar algo para esa Headapp (llega por [say]). */
        val listen: (HeadApp) -> Unit,
        /** Abrir una app del teléfono en el auto. */
        val openApp: (pkg: String) -> Unit,
        /** Ir a un destino con Maps o Waze: `nav:home`, `nav:work` o `navto:<dirección>\n<nombre>`. */
        val navigate: (mode: String) -> Unit,
        /** Buscar en una app del teléfono, abriéndola en el auto; con `play`, reproduce el primer resultado. */
        val searchInApp: (pkg: String, query: String, play: Boolean) -> Unit,
        /** `null` = sin botón de cerrar (en la pantalla partida se cierra como cualquier app). */
        val close: (() -> Unit)?,
        /**
         * Poner una vista de la Headapp sobre toda la pantalla del auto, barra incluida (`null` = quitarla). `leave` llega
         * si la pantalla la necesita para otra cosa (Inicio, otra app): hay que recuperar la vista.
         */
        val cover: (view: android.view.View?, leave: (() -> Unit)?) -> Unit,
        /** Hay otra app al lado: lo que se amplíe, solo en su lado. */
        val shared: () -> Boolean = { false },
    )

    /** Atrás del auto; `false` si ya está en su primera pantalla (y entonces se cierra). */
    open fun back(): Boolean = false

    /** Lo dicho con esta Headapp a la vista: buscarlo o, con `play`, reproducirlo. `false` = no es para ella. */
    open fun say(query: String, play: Boolean): Boolean = false
}

object HeadApps {
    /** Nombre de la familia: es marca, no se traduce. */
    const val NAME = "Headapps"
    const val PREFIX = "headapp."

    /** La Headapp de un paquete o componente, o `null` si es una app del teléfono. */
    fun of(component: String?): HeadApp? =
        component?.takeIf { it.startsWith(PREFIX) }?.substringBefore('/')?.let { pkg -> HeadApp.entries.firstOrNull { it.pkg == pkg } }

    // ---- Activadas (se eligen en el teléfono; todas, de fábrica) ----

    fun enabled(context: Context, app: HeadApp) = prefs(context).getBoolean("on:${app.pkg}", true)

    fun enabled(context: Context): List<HeadApp> = HeadApp.entries.filter { enabled(context, it) }

    /** Desactivada no está en el auto (barra, «Apps», pantalla partida), pero conserva su lugar en la barra y sus ajustes. */
    fun setEnabled(context: Context, app: HeadApp, on: Boolean) {
        prefs(context).edit().putBoolean("on:${app.pkg}", on).apply()
        SessionLog.log("Headapps: ${app.pkg} ${if (on) "activada" else "desactivada"}")
    }

    private fun prefs(context: Context) = context.getSharedPreferences("headapps", Context.MODE_PRIVATE)

    // ---- Datos de cualquier app de la barra, sea Headapp o del teléfono ----

    /** Componente con el que se abre `pkg`, o `null` si no está instalada (o no tiene ícono, o es una Headapp desactivada). */
    fun launcher(context: Context, pkg: String): String? = if (pkg.startsWith(PREFIX)) of(pkg)?.takeIf { enabled(context, it) }?.component
        else context.packageManager.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()

    fun label(context: Context, pkg: String): String = of(pkg)?.let { context.tr(it.label) }
        ?: runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)

    /** Las Headapps llevan los colores del tema del auto; sin `theme` (en el teléfono), el verde fósforo de la marca. */
    fun icon(context: Context, pkg: String, theme: HomeTheme? = HomeTheme.current(context)): Drawable? {
        val app = of(pkg) ?: return runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
        val density = context.resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        val fg = theme?.onAccent ?: BRAND_GREEN
        val frame = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            if (theme != null) intArrayOf(theme.accent, theme.accent) else intArrayOf(BRAND_TOP, BRAND_BOTTOM)).apply {
            cornerRadius = 14f * density * (theme?.cornerScale ?: 1f)
            setSize(dp(48f), dp(48f))
        }
        // El borde va hacia adentro: es lo que tienen en común y lo que no lleva ninguna app del teléfono.
        val ring = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = 11f * density * (theme?.cornerScale ?: 1f)
            setStroke(dp(1.5f).coerceAtLeast(1), fg)
        }
        val glyph = context.getDrawable(app.glyph)!!.mutate().apply { setTint(fg) }
        return LayerDrawable(arrayOf(frame, ring, glyph)).apply {
            dp(3f).let { setLayerInset(1, it, it, it, it) }
            setLayerSize(2, dp(26f), dp(26f))
            setLayerGravity(2, Gravity.CENTER)
        }
    }

    // Los del ícono de Headlink (res/drawable/ic_launcher_*).
    private const val BRAND_GREEN = 0xFF3CFF7A.toInt()
    private const val BRAND_TOP = 0xFF0A1F16.toInt()
    private const val BRAND_BOTTOM = 0xFF020805.toInt()
}
