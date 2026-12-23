package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/**
 * Lanzador de apps para la pantalla del auto (ADR 0005): lista las apps instaladas; al tocar una se abre en el
 * display `shell` vía Shizuku. Arriba van las útiles en el auto (mapas, música); las fijadas en la barra del inicio
 * ([DockApps]) llevan borde del acento, y mantener presionada una app la fija o desfija ([DockMenu]).
 *
 * Con los colores y el fondo del tema elegido ([HomeTheme]): cada app es una tarjeta grande (fácil de acertar en una
 * parada) con su ícono y nombre. Las [HeadApps] van en su propia sección, encima de las del teléfono y con las mismas
 * tarjetas. Arriba, un botón grande para volver (Inicio, o Cerrar en el selector de un panel de
 * la pantalla dividida, que usa menos columnas y su propio título).
 */
@SuppressLint("ViewConstructor")
class AppsScreen(
    context: Context,
    private val onHome: () -> Unit,
    /** Título de arriba; `null` = «Apps». */
    title: String? = null,
    private val columns: Int = 7,
    /** El botón de arriba vuelve al inicio (o, con `false`, cierra el selector). */
    closeIsHome: Boolean = true,
    /** Solo estas apps (por paquete, una tarjeta por app), p. ej. para elegir el calendario; `null` = todas. */
    private val only: Set<String>? = null,
    /** Con las [HeadApps] en su propia sección arriba; no en los selectores que solo admiten apps del teléfono. */
    private val headApps: Boolean = false,
    private val onLaunch: (component: String) -> Unit,
) : FrameLayout(context) {

    private data class App(val label: String, val component: String, val icon: Drawable)

    private val theme = HomeTheme.current(context)
    private val monoFilter = theme.monochrome?.let { (dark, light) -> LcdBackground.monochrome(dark, light) }
    private var apps: List<App> = emptyList()
    private val adapter = Adapter()
    private val count = text(16f, theme.muted)
    /** Apps fijadas en la barra del inicio: van con el borde del acento. */
    private var pinned: Set<String> = emptySet()

    /** Lo que se ve, de arriba abajo: un título de sección (`String`) o una fila de apps (`List<App>`). */
    private var rows: List<Any> = emptyList()

    /** Al volver a abrir el lanzador: lo fijado y las Headapps activadas pudieron cambiar desde la barra o el teléfono. */
    fun refreshPinned() {
        pinned = DockApps.pinned(context).toSet()
        val own = if (headApps) HeadApps.enabled(context).mapNotNull { app ->
            HeadApps.icon(context, app.pkg)?.let { App(context.tr(app.label), app.component, it) }
        } else emptyList()
        rows = if (own.isEmpty()) apps.chunked(columns)
            else listOf(HeadApps.NAME) + own.chunked(columns) + context.tr(R.string.car_apps_phone) + apps.chunked(columns)
        adapter.notifyDataSetChanged()
    }

    init {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.bgTop, theme.bgBottom))
        theme.backdropView(context)?.let { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(SIDE_DP), dp(10), dp(SIDE_DP), dp(10))
            addView(backButton(closeIsHome), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(56)))
            addView(text(26f, theme.fg, bold = true).apply {
                text = title ?: context.tr(R.string.car_apps)
                setPadding(dp(20), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(count)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76)))
        column.addView(ListView(context).apply {
            divider = null
            selector = GradientDrawable().apply { setColor(Color.TRANSPARENT) } // el destello lo pone cada tarjeta
            clipToPadding = false
            setPadding(dp(SIDE_DP), dp(4), dp(SIDE_DP), dp(SIDE_DP - GAP_DP))
            adapter = this@AppsScreen.adapter
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(column)
        // Etiquetas e íconos de todas las apps tardan: se cargan fuera del hilo principal (y se reusan).
        val cached = cache
        if (cached != null) {
            show(cached)
        } else {
            Thread({
                val t0 = System.currentTimeMillis()
                val loaded = loadApps()
                cache = loaded
                SessionLog.log("Apps: ${loaded.size} apps cargadas en ${System.currentTimeMillis() - t0} ms")
                post { show(loaded) }
            }, "apps-loader").start()
        }
    }

    private fun show(all: List<App>) {
        val list = only?.let { pkgs -> all.filter { it.component.substringBefore('/') in pkgs }.distinctBy { it.component.substringBefore('/') } } ?: all
        apps = list
        count.text = if (only != null) "" else context.trPlural(R.plurals.car_apps_count, list.size, list.size)
        refreshPinned()
    }

    /** Botón grande para volver: «⌂ Inicio» en el lanzador, «✕ Cerrar» en el selector de la pantalla dividida. */
    private fun backButton(home: Boolean) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(18), 0, dp(22), 0)
        val fill = theme.dockButton.takeIf { Color.alpha(it) > 0x80 } ?: theme.accent
        val radius = dp(28) * theme.cornerScale.coerceAtLeast(0.15f)
        val base: Drawable = if (theme.gel && Color.alpha(fill) == 0xFF) GelDrawable(fill, radius = radius)
            else GradientDrawable().apply { setColor(fill); cornerRadius = radius }
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(0x60, 0xFF, 0xFF, 0xFF)), base, null)
        val fg = if (fill == theme.accent) theme.onAccent else theme.dockIcon
        addView(View(context).apply { with(Icons) { setIcon(if (home) R.drawable.ic_home else R.drawable.ic_close, dp(28), fg) } },
            LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) })
        addView(text(18f, fg, bold = true).apply { text = if (home) context.tr(R.string.car_home) else context.tr(R.string.car_close) })
        setOnClickListener { onHome() }
    }

    private fun loadApps(): List<App> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map {
                val component = "${it.activityInfo.packageName}/${it.activityInfo.name}"
                App(it.loadLabel(pm).toString(), component, it.loadIcon(pm))
            }
            .sortedWith(compareBy({ favoriteRank(it.component) }, { it.label.lowercase() }))
    }

    private fun favoriteRank(component: String): Int {
        val pkg = component.substringBefore('/')
        val i = FAVORITES.indexOf(pkg)
        return if (i >= 0) i else FAVORITES.size
    }

    /** Tarjeta de una app: fondo de tarjeta del tema (las fijadas en la barra con borde del acento) y destello al tocar. */
    private fun tileBackground(pinned: Boolean): Drawable {
        val radius = dp(18) * theme.cornerScale
        val base = GradientDrawable().apply {
            setColor(theme.card)
            cornerRadius = radius
            when {
                pinned -> setStroke(dp(2), theme.glow ?: theme.accent)
                theme.glass -> setStroke(dp(1), theme.cardStroke ?: Color.argb(0x40, 0xFF, 0xFF, 0xFF))
            }
        }
        val ripple = Color.argb(0x50, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent))
        return RippleDrawable(ColorStateList.valueOf(ripple), base, null)
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is String) 0 else 1
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = false // se tocan las tarjetas, no la fila

        @Suppress("UNCHECKED_CAST")
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = when (val row = rows[position]) {
            is String -> ((convertView as? TextView) ?: text(18f, theme.muted, bold = true).apply { setPadding(dp(4), dp(4), dp(4), dp(10)) })
                .apply { text = row }
            else -> ((convertView as? LinearLayout) ?: emptyRow()).also { view ->
                val list = row as List<App>
                for (i in 0 until columns) bind(view.getChildAt(i) as LinearLayout, list.getOrNull(i))
            }
        }

        private fun emptyRow() = LinearLayout(context).apply {
            setPadding(0, 0, 0, dp(GAP_DP))
            repeat(columns) { i ->
                addView(cell(), LinearLayout.LayoutParams(0, dp(TILE_H_DP), 1f).apply { if (i > 0) marginStart = dp(GAP_DP) })
            }
        }

        private fun cell() = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(10), dp(8), dp(8))
            addView(ImageView(context), LinearLayout.LayoutParams(dp(64), dp(64)))
            addView(text(15f, theme.fg).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }

        private fun bind(cell: LinearLayout, app: App?) {
            cell.visibility = if (app == null) View.INVISIBLE else View.VISIBLE // mantiene el ancho de las demás
            if (app == null) return
            val pkg = app.component.substringBefore('/')
            cell.background = tileBackground(pkg in pinned)
            // Los íconos se reusan entre lanzadores (caché): el filtro del tema se pone (o quita) en cada uso.
            app.icon.colorFilter = monoFilter
            (cell.getChildAt(0) as ImageView).setImageDrawable(app.icon)
            (cell.getChildAt(1) as TextView).text = app.label
            cell.setOnClickListener {
                SessionLog.log("Apps: abrir $pkg")
                onLaunch(app.component)
            }
            // Mantener presionada: fijarla o desfijarla en la barra del inicio (no en los selectores).
            if (only == null) cell.setOnLongClickListener { DockMenu.show(this@AppsScreen, pkg) { refreshPinned() }; true }
        }
    }

    private fun text(sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = sizeSp
        setTextColor(color)
        typeface = when {
            theme.font != null -> theme.typeface(context)
            theme.mono -> Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
            bold -> Typeface.DEFAULT_BOLD
            else -> Typeface.DEFAULT
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        /** Lista ya cargada: abrir el selector de un panel no vuelve a leer todas las apps. */
        @Volatile
        private var cache: List<App>? = null

        const val SIDE_DP = 24
        const val GAP_DP = 14
        const val TILE_H_DP = 124

        /** Primero lo útil en el auto (si está instalado). */
        val FAVORITES = listOf(
            HomeView.YOUTUBE,
            "com.google.android.apps.maps",
            "com.waze",
            "com.spotify.music",
            AppCatalog.YT_MUSIC.first(),
            HomeView.CHATGPT,
        )
    }
}
