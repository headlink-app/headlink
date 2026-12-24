package headlink.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** Headapp «Radio» (ADR 0016). */
@SuppressLint("ViewConstructor")
class RadioPanel(context: Context, host: Host) :
    StationPanel(context, host, HeadApp.RADIO, RadioStations, RadioService::class.java, R.string.car_radio_which_country) {
    companion object {
        val setting = countrySetting(RadioStations, R.string.phone_radio_country)
    }
}

/** Las emisoras o canales de un [StationService] en la vista de música ([MusicScreen]) y el selector de país. */
@SuppressLint("ViewConstructor")
abstract class StationPanel(
    context: Context, host: Host, private val app: HeadApp, private val stations: StationList,
    private val service: Class<out StationService>, private val whichCountry: Int,
) : HeadAppView(context, host) {

    /** Lo que va en el lugar de la carátula («TV»: la imagen). */
    protected open val video: View? = null

    private val body = FrameLayout(context)
    private var screen: MusicScreen? = null
    private var request = 0
    private var choosing = false

    init {
        isClickable = true
        if (host.framed) {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.bgTop, theme.bgBottom))
            theme.backdropView(context)?.let { addView(it, LayoutParams(MATCH, MATCH)) }
        }
        addView(body, LayoutParams(MATCH, MATCH).apply { if (host.framed) dp(10).let { setMargins(it, it, it, it) } })
        body.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) post { fit() } }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); start() }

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
        val r = ++request
        message(context.tr(R.string.car_music_loading))
        MusicLibrary.connect(context, context.packageName, service) { library ->
            when {
                r != request -> library?.close()
                library == null -> message(context.tr(R.string.car_music_error)) { start() }
                else -> show(library)
            }
        }
    }

    private fun show(library: MusicLibrary) {
        val s = MusicScreen(
            context, theme, library,
            card = { theme.cardView(context) },
            text = { size, color, bold -> theme.textView(context, size, color, bold) },
            onVoiceSearch = { host.listen(app) },
            onChooseApp = { choose() },
            onOpenApp = null,
            onSearchInApp = null,
            onClose = host.close,
            badge = stations.country(context),
            badgeLabel = whichCountry,
            glyph = app.glyph,
            app = app,
            video = video,
            cover = ::cover,
        )
        library.onLost = { if (screen === s) start() }
        replace(s)
        screen = s
        fit()
    }

    private var covered: View? = null

    /** La imagen en grande: con otra app al lado llena solo este lado; si no, toda la pantalla del auto. */
    private fun cover(view: View?, leave: (() -> Unit)?) {
        covered?.let { (it as FrameLayout).removeAllViews(); removeView(it) }
        covered = null
        if (view == null || !host.shared()) return host.cover(view, leave)
        covered = FrameLayout(context).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            isClickable = true
            addView(view, LayoutParams(MATCH, MATCH))
        }.also { addView(it, LayoutParams(MATCH, MATCH)) }
    }

    /** Deja la pantalla completa, si la hay. */
    protected fun leaveFull() { screen?.setFull(false) }

    /** «Busca …» muestra las que coinciden; «pon …» toca la primera, o `false` si no es una emisora. */
    override fun say(query: String, play: Boolean): Boolean {
        if (play) return playSpoken(context, stations, service, query)
        screen?.search(query) ?: return false
        return true
    }

    override fun back(): Boolean {
        if (choosing) { start(); return true }
        return screen?.back() == true
    }

    // ---- País ----

    private fun choose() {
        val r = ++request
        message(context.tr(R.string.car_music_loading))
        stations.countries(context) { all ->
            if (r != request) return@countries
            if (all.isNullOrEmpty()) message(context.tr(R.string.car_music_error)) { choose() } else picker(all)
        }
    }

    private fun picker(all: List<Pair<String, Int>>) {
        val current = stations.country(context)
        replace(theme.cardView(context).apply {
            addView(theme.textView(context, 20f, theme.fg, true).apply { text = context.tr(whichCountry) },
                LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) })
            addView(ScrollView(context).apply {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    all.forEach { (code, count) -> addView(countryRow(code, count, code == current), LinearLayout.LayoutParams(MATCH, dp(60)).apply { bottomMargin = dp(8) }) }
                })
            }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        })
        choosing = true
    }

    private fun countryRow(code: String, count: Int, selected: Boolean) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), 0, dp(18), 0)
        background = GradientDrawable().apply {
            setColor(theme.cardDim)
            cornerRadius = dp(14) * theme.cornerScale
            if (selected) setStroke(dp(2), theme.fg)
        }
        addView(theme.textView(context, 19f, theme.fg, true).apply { text = stations.countryName(context, code); maxLines = 1 }, LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(theme.textView(context, 16f, theme.muted).apply { text = count.toString() })
        setOnClickListener { stations.setCountry(context, code); start() }
    }

    private fun message(text: String, retry: (() -> Unit)? = null) = replace(theme.cardView(context).apply {
        gravity = Gravity.CENTER
        addView(theme.textView(context, 18f, theme.muted).apply { this.text = text; gravity = Gravity.CENTER })
        retry?.let { action -> setOnClickListener { action() } }
    })

    private fun replace(view: View) {
        choosing = false
        screen = null
        body.removeAllViews()
        body.addView(view, LayoutParams(MATCH, MATCH))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MATCH = LayoutParams.MATCH_PARENT
        private const val WRAP = LayoutParams.WRAP_CONTENT

        /** Pone la dicha si está entre las del país (ya cargadas) o las favoritas. */
        fun playSpoken(context: Context, stations: StationList, service: Class<out StationService>, query: String): Boolean {
            val s = stations.search(stations.known(context), query).firstOrNull() ?: return false
            StationService.play(context, service, s)
            return true
        }

        fun countrySetting(stations: StationList, title: Int) = HeadAppSetting(
            R.drawable.ic_public, title,
            value = { context -> stations.countryName(context, stations.country(context)) },
            change = { activity, done ->
                stations.countries(activity) { all ->
                    if (activity.isDestroyed) return@countries
                    if (all.isNullOrEmpty()) return@countries android.widget.Toast.makeText(activity, activity.tr(R.string.phone_radio_no_list), android.widget.Toast.LENGTH_LONG).show()
                    AlertDialog.Builder(activity)
                        .setTitle(activity.tr(title))
                        .setSingleChoiceItems(all.map { (code, n) -> "${stations.countryName(activity, code)} ($n)" }.toTypedArray(),
                            all.indexOfFirst { it.first == stations.country(activity) }) { d, i ->
                            d.dismiss()
                            stations.setCountry(activity, all[i].first)
                            done()
                        }
                        .setNegativeButton(activity.tr(R.string.phone_action_cancel), null)
                        .show()
                }
            },
        )
    }
}
