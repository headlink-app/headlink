package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Headapp «Música» (ADR 0013): conecta con la app elegida ([MusicApps]) y muestra [MusicScreen]; si hay varias y no se
 * eligió, pregunta cuál. Es un lado de la pantalla partida ([RailScreen]) o, sin barra lateral o sin Shizuku, va en el
 * lugar de los widgets del inicio ([HomeView]). Conecta al aparecer y suelta la app al quitarse (la música sigue).
 */
@SuppressLint("ViewConstructor")
class MusicPanel(
    context: Context,
    host: Host,
) : HeadAppView(context, host) {

    private val body = FrameLayout(context)
    private var screen: MusicScreen? = null
    /** Cada conexión o consulta nueva invalida las respuestas de la anterior. */
    private var request = 0
    /** Lo dicho antes de terminar de conectar. */
    private var pendingSearch: Pair<String, Boolean>? = null

    init {
        isClickable = true
        if (host.framed) {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.bgTop, theme.bgBottom))
            theme.backdropView(context)?.let { addView(it, LayoutParams(MATCH, MATCH)) }
        }
        addView(body, LayoutParams(MATCH, MATCH).apply { if (host.framed) dp(MARGIN_DP).let { setMargins(it, it, it, it) } })
        body.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) post { fit() }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        start()
    }

    override fun onDetachedFromWindow() {
        request++
        screen = null
        body.removeAllViews()
        super.onDetachedFromWindow()
    }

    private fun fit() {
        val density = resources.displayMetrics.density
        if (body.width > 0) screen?.resize((body.width / density).toInt(), (body.height / density).toInt())
    }

    private fun start() {
        val chosen = MusicApps.chosen(context)
        if (chosen != null) return connect(chosen)
        val r = ++request
        message(context.tr(R.string.car_music_loading))
        MusicApps.sharing(context) { apps ->
            if (r != request) return@sharing
            when (apps.size) {
                0 -> message(context.tr(R.string.car_music_none))
                1 -> use(apps[0])
                else -> picker(apps)
            }
        }
    }

    private fun use(pkg: String) {
        MusicApps.choose(context, pkg)
        connect(pkg)
    }

    private fun connect(pkg: String, retry: Boolean = true) {
        val r = ++request
        message(context.tr(R.string.car_music_loading))
        val answer = { library: MusicLibrary? ->
            when {
                r != request -> { library?.close(); Unit }
                library == null -> refused(pkg)
                else -> show(library, retry)
            }
        }
        if (!MusicLibrary.connect(context, pkg, onReady = answer)) refused(pkg)
    }

    private fun show(library: MusicLibrary, retry: Boolean) {
        val pkg = library.pkg
        val s = MusicScreen(
            context, theme, library,
            card = { theme.cardView(context) },
            text = { size, color, bold -> theme.textView(context, size, color, bold) },
            onVoiceSearch = { host.listen(HeadApp.MUSIC) },
            onChooseApp = { choose() },
            onOpenApp = { host.openApp(pkg) },
            onSearchInApp = { query, play -> host.searchInApp(pkg, query, play) },
            onClose = host.close,
        )
        // La app se cerró o se actualizó: se conecta de nuevo una vez (conectar la vuelve a iniciar).
        library.onLost = { if (screen === s) { if (retry) connect(pkg, retry = false) else refused(pkg) } }
        body.removeAllViews()
        screen = s
        body.addView(s, LayoutParams(MATCH, MATCH))
        fit()
        s.alpha = 0f
        s.animate().alpha(1f).setDuration(WidgetBoard.ANIM_MS).start()
        pendingSearch?.let { (query, play) -> s.search(query, play) }
        pendingSearch = null
    }

    /** Busca lo dicho; con `play`, reproduce el primer resultado. */
    override fun say(query: String, play: Boolean): Boolean {
        val s = screen
        if (s != null) s.search(query, play) else pendingSearch = query to play
        return true
    }

    /** Del selector a la música, o una carpeta atrás. */
    override fun back(): Boolean {
        if (choosing && MusicApps.chosen(context) != null) { start(); return true }
        return screen?.back() == true
    }

    // ---- Elegir la app ----

    private var choosing = false

    private fun choose() {
        val r = ++request
        message(context.tr(R.string.car_music_loading))
        MusicApps.sharing(context) { apps -> if (r == request) picker(apps) }
    }

    /** Tarjetas grandes con las apps que comparten su biblioteca; tocar una la elige. */
    private fun picker(apps: List<String>) {
        val current = MusicApps.chosen(context)
        val card = theme.cardView(context).apply {
            addView(theme.textView(context, 20f, theme.fg, true).apply { text = context.tr(R.string.car_music_which) },
                LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) })
            addView(ScrollView(context).apply {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    apps.forEach { addView(appRow(it, it == current), LinearLayout.LayoutParams(MATCH, dp(72)).apply { bottomMargin = dp(8) }) }
                })
            }, LinearLayout.LayoutParams(MATCH, 0, 1f))
            if (current == null) addView(theme.textView(context, 14f, theme.muted).apply { text = context.tr(R.string.car_music_which_hint) },
                LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
            else addView(LinearLayout(context).apply {
                addView(pill(context.tr(R.string.car_back)) { start() }, LinearLayout.LayoutParams(WRAP, dp(52)).apply { marginEnd = dp(12) })
                addView(pill(context.tr(R.string.car_music_open_app)) { host.openApp(current) }, LinearLayout.LayoutParams(WRAP, dp(52)))
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8); bottomMargin = dp(4) })
        }
        replace(card)
        choosing = true
    }

    private fun appRow(pkg: String, selected: Boolean) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, dp(14), 0)
        background = GradientDrawable().apply {
            setColor(theme.cardDim)
            cornerRadius = dp(14) * theme.cornerScale
            if (selected) setStroke(dp(2), theme.fg)
        }
        addView(ImageView(context).apply { setImageDrawable(HeadApps.icon(context, pkg)) },
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(14) })
        addView(theme.textView(context, 19f, theme.fg, true).apply { text = HeadApps.label(context, pkg); maxLines = 1 },
            LinearLayout.LayoutParams(0, WRAP, 1f))
        setOnClickListener { use(pkg) }
    }

    // ---- Avisos ----

    private fun refused(pkg: String) {
        request++
        val name = HeadApps.label(context, pkg)
        message(context.tr(R.string.car_music_refused, name),
            context.tr(R.string.car_music_open_app) to { host.openApp(pkg) },
            context.tr(R.string.car_music_choose_other) to { choose() })
    }

    private fun message(text: String, vararg actions: Pair<String, () -> Unit>) = replace(theme.cardView(context).apply {
        gravity = Gravity.CENTER
        addView(theme.textView(context, 18f, theme.muted).apply { this.text = text; gravity = Gravity.CENTER })
        actions.forEach { (label, action) ->
            addView(pill(label, action), LinearLayout.LayoutParams(WRAP, dp(56)).apply { topMargin = dp(14) })
        }
    })

    private fun pill(label: String, action: () -> Unit) = theme.textView(context, 17f, theme.onAccent, true).apply {
        text = label
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(22), 0, dp(22), 0)
        background = GradientDrawable().apply { setColor(theme.accent); cornerRadius = dp(28) * theme.cornerScale }
        setOnClickListener { action() }
    }

    private fun replace(view: View) {
        choosing = false
        screen = null
        body.removeAllViews()
        body.addView(view, LayoutParams(MATCH, MATCH))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val MATCH = LayoutParams.MATCH_PARENT
        const val WRAP = LayoutParams.WRAP_CONTENT
        const val MARGIN_DP = 10
    }
}
