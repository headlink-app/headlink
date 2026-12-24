package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * Vista de música de Headlink (ADR 0013): lo que suena (carátula, avance y controles grandes) y, al lado, la biblioteca
 * de la app ([MusicLibrary]): sus secciones, la cola y la búsqueda por voz. La muestra [MusicPanel].
 *
 * No sabe nada de cada app: las secciones, los botones propios (me gusta, aleatorio…) y si se puede adelantar los
 * publica la app. En paneles angostos (media pantalla) o verticales se ve solo lo que suena, con la carátula grande; un
 * botón muestra la biblioteca debajo. Tocar la carátula la cambia por una vista dinámica ([MusicVisual]).
 */
@SuppressLint("ViewConstructor")
class MusicScreen(
    context: Context,
    private val theme: HomeTheme,
    private val library: MusicLibrary,
    private val card: () -> LinearLayout,
    private val text: (size: Float, color: Int, bold: Boolean) -> TextView,
    private val onVoiceSearch: () -> Unit,
    private val onChooseApp: () -> Unit,
    /** `null` = la biblioteca es de Headlink ([RadioService]): no hay otra app que abrir. */
    private val onOpenApp: (() -> Unit)?,
    /** La biblioteca no encontró nada (o su búsqueda falla): buscar en la app. */
    private val onSearchInApp: ((query: String, play: Boolean) -> Unit)?,
    /** `null` = sin botón de cerrar. */
    private val onClose: (() -> Unit)?,
    /** Texto en lugar del ícono de la app (el país, en «Radio»). */
    private val badge: String? = null,
    private val badgeLabel: Int = R.string.car_music_which,
    /** Cuando no hay carátula. */
    private val glyph: Int = R.drawable.ic_music,
    /** La Headapp a la que se le cuentan los datos de las imágenes ([DataUsage]), si no son de otra app. */
    private val app: HeadApp? = null,
    /** Imagen en vivo («TV») en el lugar de la carátula, a 16:9; tocarla la pasa a pantalla completa (o a todo su lado) y de vuelta. */
    private val video: View? = null,
    /** Poner la imagen en grande, tapando lo demás ([StationPanel]). */
    private val cover: (View?, (() -> Unit)?) -> Unit = { _, _ -> },
) : LinearLayout(context) {

    private sealed interface Page {
        val title: String
        data class Folder(val id: String, override val title: String) : Page
        data class Search(override val title: String) : Page
        data class Queue(override val title: String) : Page
    }

    private class Row(val description: MediaDescriptionCompat, val browsable: Boolean, val playable: Boolean, val action: () -> Unit, val play: () -> Unit, val queueId: Long? = null)

    private val monoFilter = theme.monochrome?.let { (dark, light) -> LcdBackground.monochrome(dark, light) }
    private val controller get() = library.controller

    // ---- Lo que suena ----
    private val art = ImageView(context).apply {
        colorFilter = monoFilter
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = rounded(theme.cardDim, 14f)
        clipToOutline = true
    }
    private val visual = MusicVisual(context, theme) { playing() }
    private val stageName = text(16f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(7), dp(16), dp(7))
        background = GradientDrawable().apply { setColor(Color.argb(0xB0, 0, 0, 0)); cornerRadius = dp(20).toFloat() }
        alpha = 0f
    }
    private val hideName = Runnable { stageName.animate().alpha(0f).setDuration(400).start() }
    /** La carátula grande o, en su lugar, la vista dinámica; tocarla pasa a la siguiente. */
    private val stage = FrameLayout(context).apply {
        background = rounded(theme.cardDim, 14f)
        clipToOutline = true
        if (video != null) {
            setOnClickListener { setFull(!full) }
            return@apply
        }
        addView(visual, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(0x90, 0, 0, 0)) }
            with(Icons) { setIcon(R.drawable.ic_graphic_eq, dp(22), Color.WHITE) }
        }, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(8), dp(8)) })
        addView(stageName, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = dp(12) })
        contentDescription = context.tr(R.string.car_music_view_change)
        setOnClickListener { nextVisual() }
    }
    private val title = text(22f, theme.fg, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val artist = text(16f, theme.muted, false).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val elapsed = text(13f, theme.muted, false).apply { maxLines = 1 }
    private val total = text(13f, theme.muted, false).apply { maxLines = 1; gravity = Gravity.END }
    private var seeking = false
    private val prefs = context.getSharedPreferences("music_view", Context.MODE_PRIVATE)
    private val seek = SeekBar(context).apply {
        max = SEEK_MAX
        val color = ColorStateList.valueOf(theme.fg)
        progressTintList = color
        thumbTintList = color
        progressBackgroundTintList = ColorStateList.valueOf(theme.muted)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) elapsed.text = clock(duration() * progress / SEEK_MAX)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                controller.transportControls.seekTo(duration() * bar.progress / SEEK_MAX)
            }
        })
    }
    private val playPause = View(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.accent) }
        setOnClickListener {
            if (playing()) controller.transportControls.pause() else controller.transportControls.play()
        }
    }
    private val extraLeft = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }
    private val extraRight = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE }
    private var shownArt: Any? = null
    private var shownQueueItem: Long? = null

    // ---- Biblioteca ----
    private var tabs: List<MediaItem> = emptyList()
    /** Página de abajo de todo: la pestaña elegida; encima, las carpetas abiertas o la búsqueda. */
    private val stack = ArrayList<Page>()
    private var rows: List<Row> = emptyList()
    private val header = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val message = text(17f, theme.muted, false).apply {
        gravity = Gravity.CENTER
        // «No se pudo cargar»: tocar el aviso lo intenta de nuevo.
        setOnClickListener {
            val page = stack.lastOrNull()
            if (page is Page.Search) onSearchInApp?.invoke(page.title, false)
            else if (failed) { if (page != null) show(page) else loadRoot() }
        }
    }
    private var failed = false
    private val adapter = Adapter()
    private val list = GridView(context).apply {
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        horizontalSpacing = dp(10)
        verticalSpacing = dp(4)
        selector = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
        overScrollMode = OVER_SCROLL_NEVER
        setOnItemClickListener { _, _, i, _ -> rows.getOrNull(i)?.action?.invoke() }
    }

    private val callback = object : MediaControllerCompat.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadataCompat?) { refreshNow(); adapter.notifyDataSetChanged() }
        override fun onPlaybackStateChanged(state: PlaybackStateCompat?) {
            refreshNow()
            visual.wake()
            if (stack.lastOrNull() is Page.Queue && state?.activeQueueItemId != shownQueueItem) {
                shownQueueItem = state?.activeQueueItemId
                adapter.notifyDataSetChanged()
            }
        }
        override fun onQueueChanged(queue: MutableList<android.support.v4.media.session.MediaSessionCompat.QueueItem>?) {
            buildHeader()
            if (stack.lastOrNull() is Page.Queue) showQueue()
        }
    }
    private val tick = object : Runnable {
        override fun run() { refreshProgress(); postDelayed(this, 1_000) }
    }

    init {
        list.adapter = adapter
        isClickable = true
        loadRoot()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        controller.registerCallback(callback)
        refreshNow()
        post(tick)
    }

    override fun onDetachedFromWindow() {
        // Después: ahora mismo la ventana está quitando vistas.
        if (full) android.os.Handler(android.os.Looper.getMainLooper()).post { cover(null, null) }
        full = false
        removeCallbacks(tick)
        removeCallbacks(hideName)
        waiting?.let(::removeCallbacks)
        controller.unregisterCallback(callback)
        library.close()
        super.onDetachedFromWindow()
    }

    // ---- Diseño ----

    private var laidOut = 0 to 0
    /** Panel bajo (la Jetour tiene 480 dp de alto): la franja de lo que suena, más chica para que entren más filas. */
    private var low = false
    /** Biblioteca angosta (1024×600): pestañas más chicas para que entren junto a los botones. */
    private var narrow = false
    /** Un tercio de la pantalla: «Abrir la app» pasa al selector de apps, para que entren las pestañas. */
    private var compact = false

    /** Arma la pantalla para `w`×`h` dp: lo que suena a la izquierda, o arriba si no hay ancho. */
    fun resize(w: Int, h: Int) {
        if (laidOut == w to h) return
        laidOut = w to h
        layoutNow(w, h)
    }

    private fun layoutNow(w: Int, h: Int) {
        if (full) return // la imagen está en toda la pantalla; al volver se arma con el tamaño de entonces
        listOf(art, stage, title, artist, elapsed, total, seek, playPause, extraLeft, extraRight, header, list, message)
            .forEach { (it.parent as? ViewGroup)?.removeView(it) }
        removeAllViews()
        wide = w >= WIDE_FROM_DP && w > h
        if (!libraryShown()) {
            low = false
            orientation = VERTICAL
            addView(nowFocus(w, h), LayoutParams(MATCH, MATCH))
            refreshNow()
            return
        }
        low = !wide && h < LOW_BELOW_DP
        val flatH = when {
            w < COMPACT_BELOW_DP -> COMPACT_H_DP
            low -> LOW_H_DP
            else -> FLAT_H_DP
        }
        orientation = if (wide) HORIZONTAL else VERTICAL
        val nowW = if (wide) (w * 0.34f).toInt().coerceIn(280, 400) else w
        val now = if (wide) nowTall(nowW, h) else if (w < COMPACT_BELOW_DP) nowCompact() else nowFlat(flatH)
        val browserW = if (wide) w - nowW - GAP_DP else w
        addView(now, if (wide) LayoutParams(dp(nowW), LayoutParams.MATCH_PARENT) else LayoutParams(LayoutParams.MATCH_PARENT, dp(flatH)))
        addView(browserCard(), (if (wide) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f) else LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            .apply { if (wide) marginStart = dp(GAP_DP) else topMargin = dp(GAP_DP) })
        narrow = browserW < NARROW_BELOW_DP
        compact = browserW < COMPACT_BELOW_DP
        list.numColumns = ((browserW - 28) / MIN_ROW_W_DP).coerceIn(1, 3)
        buildHeader()
        refreshNow()
    }

    // ---- Biblioteca a la vista o no, y qué se ve en el lugar de la carátula ----

    private var wide = false
    /** Solo la imagen, en grande. */
    private var full = false

    fun setFull(on: Boolean) {
        if (on == full) return
        full = on
        if (on) {
            (stage.parent as? ViewGroup)?.removeView(stage)
            stage.background = null
            stage.clipToOutline = false
            cover(fillStage(laidOut.second)) { setFull(false) }
        } else {
            cover(null, null)
            stage.background = rounded(theme.cardDim, 14f)
            stage.clipToOutline = true
            layoutNow(laidOut.first, laidOut.second)
        }
    }

    /** Con ancho, la biblioteca va al lado; en un lado de la pantalla partida, escondida hasta que se pida. */
    private fun libraryShown() = prefs.getBoolean(if (wide) LIBRARY_WIDE else LIBRARY_NARROW, wide)

    private fun showLibrary(on: Boolean) {
        if (on == libraryShown()) return
        prefs.edit().putBoolean(if (wide) LIBRARY_WIDE else LIBRARY_NARROW, on).apply()
        layoutNow(laidOut.first, laidOut.second)
        for (i in 0 until childCount) getChildAt(i).apply { alpha = 0f; animate().alpha(1f).setDuration(WidgetBoard.ANIM_MS).start() }
    }

    private fun libraryButton() = libraryShown().let { on ->
        round(R.drawable.ic_library_music, context.tr(if (on) R.string.car_music_library_hide else R.string.car_music_library_show), accent = on) { showLibrary(!on) }
    }

    private fun nextVisual() {
        val kinds = MusicVisual.Kind.entries
        val kind = kinds[(visual.kind.ordinal + 1) % kinds.size]
        prefs.edit().putString(VISUAL, kind.name).apply()
        setVisual(kind)
        stageName.text = if (kind == MusicVisual.Kind.COVER || visual.allowed()) context.tr(kind.label) else context.tr(R.string.car_music_view_permission)
        stageName.animate().cancel()
        stageName.alpha = 1f
        removeCallbacks(hideName)
        postDelayed(hideName, 1_600)
    }

    private fun setVisual(kind: MusicVisual.Kind) {
        visual.kind = kind
        art.visibility = if (kind == MusicVisual.Kind.COVER) VISIBLE else INVISIBLE
    }

    /** Pone la carátula en el escenario, cuadrada y entera, de `size` dp. */
    private fun fillStage(size: Int): View {
        (art.parent as? ViewGroup)?.removeView(art)
        if (video != null) {
            (video.parent as? ViewGroup)?.removeView(video)
            stage.addView(art.apply { visibility = VISIBLE; scaleType = ImageView.ScaleType.FIT_CENTER }, FrameLayout.LayoutParams(dp(size / 2), dp(size / 2), Gravity.CENTER))
            stage.addView(video, FrameLayout.LayoutParams(MATCH, MATCH))
            art.setOnClickListener(null)
            art.isClickable = false
            return stage
        }
        stage.addView(art, 0, FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER))
        art.setOnClickListener(null)
        art.isClickable = false
        setVisual(runCatching { MusicVisual.Kind.valueOf(prefs.getString(VISUAL, null) ?: "") }.getOrDefault(MusicVisual.Kind.COVER))
        return stage
    }

    /** Carátula chica junto a la biblioteca: tocarla vuelve a la grande. */
    private fun smallArt() = art.apply {
        visibility = VISIBLE
        setOnClickListener { showLibrary(false) }
    }

    /** Solo lo que suena: carátula (o vista dinámica) lo más grande posible, textos con el botón de la biblioteca y controles. */
    private fun nowFocus(w: Int, h: Int) = card().apply {
        val pad = 12
        setPadding(dp(pad), dp(pad), dp(pad), dp(8))
        title.gravity = Gravity.START
        artist.gravity = Gravity.START
        val stageH = (h - FOCUS_REST_DP).coerceAtLeast(64)
        addView(fillStage(minOf(w - 2 * pad, stageH)), LayoutParams(MATCH, 0, 1f))
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(title, LayoutParams(MATCH, WRAP))
                addView(artist, LayoutParams(MATCH, WRAP))
            }, LayoutParams(0, WRAP, 1f))
            addView(libraryButton(), LayoutParams(dp(HEADER_DP), dp(HEADER_DP)).apply { marginStart = dp(8) })
            onClose?.let { close -> addView(round(R.drawable.ic_close, context.tr(R.string.car_close)) { close() }, LayoutParams(dp(HEADER_DP), dp(HEADER_DP)).apply { marginStart = dp(8) }) }
        }, LayoutParams(MATCH, dp(FOCUS_TEXT_DP)).apply { topMargin = dp(6) })
        addView(progressRow(), LayoutParams(MATCH, dp(26)))
        addView(controls(), LayoutParams(MATCH, dp(PLAY_DP)))
    }

    /** Carátula grande arriba y todo lo demás debajo, centrado. */
    private fun nowTall(w: Int, h: Int) = card().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(18), dp(16), dp(18), dp(12))
        val size = minOf(w - 36, h - NOW_REST_DP).coerceAtLeast(64)
        title.gravity = Gravity.CENTER_HORIZONTAL
        artist.gravity = Gravity.CENTER_HORIZONTAL
        val stageW = if (video != null) minOf(w - 36, (h - NOW_REST_DP) * 16 / 9).coerceAtLeast(64) else size
        val stageH = if (video != null) stageW * 9 / 16 else size
        addView(fillStage(stageH), LayoutParams(dp(stageW), dp(stageH)))
        addView(title, LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        addView(artist, LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
        addView(View(context), LayoutParams(1, 0, 1f))
        addView(progressRow(), LayoutParams(MATCH, dp(32)))
        addView(controls(), LayoutParams(MATCH, dp(PLAY_DP)))
    }

    /** Una franja: carátula a la izquierda; título, avance y controles a su derecha. */
    private fun nowFlat(h: Int) = card().apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val pad = if (low) 10 else 14
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        title.gravity = Gravity.START
        artist.gravity = Gravity.START
        addView(smallArt(), LayoutParams(dp(h - 2 * pad), dp(h - 2 * pad)))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                addView(LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(title, LayoutParams(MATCH, WRAP))
                    addView(artist, LayoutParams(MATCH, WRAP))
                }, LayoutParams(0, WRAP, 1f))
                addView(libraryButton(), LayoutParams(dp(HEADER_DP), dp(HEADER_DP)).apply { marginStart = dp(8) })
            }, LayoutParams(MATCH, WRAP))
            addView(View(context), LayoutParams(1, 0, 1f))
            addView(progressRow(), LayoutParams(MATCH, dp(if (low) 24 else 28)))
            addView(controls(), LayoutParams(MATCH, dp(playSize())))
        }, LayoutParams(0, MATCH, 1f).apply { marginStart = dp(if (low) 12 else 18) })
    }

    /** Un tercio de la pantalla: carátula chica con los textos al lado, y debajo el avance y los controles a todo el ancho. */
    private fun nowCompact() = card().apply {
        setPadding(dp(12), dp(10), dp(12), dp(8))
        title.gravity = Gravity.START
        artist.gravity = Gravity.START
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(smallArt(), LayoutParams(dp(COMPACT_ART_DP), dp(COMPACT_ART_DP)))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(title, LayoutParams(MATCH, WRAP))
                addView(artist, LayoutParams(MATCH, WRAP))
            }, LayoutParams(0, WRAP, 1f).apply { marginStart = dp(12) })
            addView(libraryButton(), LayoutParams(dp(HEADER_DP), dp(HEADER_DP)).apply { marginStart = dp(8) })
        }, LayoutParams(MATCH, dp(COMPACT_ART_DP)))
        addView(progressRow(), LayoutParams(MATCH, 0, 1f))
        addView(controls(), LayoutParams(MATCH, dp(playSize())))
    }

    private fun playSize() = if (low) LOW_PLAY_DP else PLAY_DP

    private fun progressRow() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(elapsed, LayoutParams(dp(44), WRAP))
        addView(seek, LayoutParams(0, MATCH, 1f))
        addView(total, LayoutParams(dp(44), WRAP))
    }

    private fun controls() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        fun side() = LayoutParams(0, MATCH, 1f)
        addView(extraLeft, side())
        addView(iconButton(R.drawable.ic_previous) { controller.transportControls.skipToPrevious() }, side())
        addView(playPause, LayoutParams(dp(playSize()), dp(playSize())))
        addView(iconButton(R.drawable.ic_next) { controller.transportControls.skipToNext() }, side())
        addView(extraRight, side())
    }

    private fun iconButton(icon: Int, action: () -> Unit) = View(context).apply {
        with(Icons) { setIcon(icon, dp(32), theme.fg) }
        setOnClickListener { action() }
    }

    private fun browserCard() = card().apply {
        setPadding(dp(14), dp(12), dp(14), dp(8))
        addView(header, LayoutParams(MATCH, dp(HEADER_DP)))
        addView(FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(message, FrameLayout.LayoutParams(MATCH, MATCH))
        }, LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(8) })
    }

    /** Pestañas (o Atrás y el título de la carpeta) y, al final, buscar, abrir la app y cerrar. */
    private fun buildHeader() {
        header.removeAllViews()
        val page = stack.lastOrNull()
        if (stack.size > 1) {
            header.addView(round(R.drawable.ic_back, context.tr(R.string.car_back)) { back() }, LayoutParams(dp(HEADER_DP), dp(HEADER_DP)))
            header.addView(text(20f, theme.fg, true).apply { text = page?.title; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                LayoutParams(0, WRAP, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
        } else {
            header.addView(android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    tabs.forEach { t ->
                        val label = t.description.title?.toString().orEmpty()
                        addView(tab(label, (page as? Page.Folder)?.id == t.mediaId) { go(Page.Folder(t.mediaId.orEmpty(), label)) }, tabParams())
                    }
                    if (!controller.queue.isNullOrEmpty()) {
                        val label = context.tr(R.string.car_music_queue)
                        addView(tab(label, page is Page.Queue) { go(Page.Queue(label)) }, tabParams())
                    }
                })
                // La elegida siempre a la vista, aunque no entren todas.
                val row = getChildAt(0) as LinearLayout
                post { (0 until row.childCount).map(row::getChildAt).firstOrNull { it.isSelected }?.let { scrollTo((it.right - width).coerceAtLeast(0).coerceAtMost(it.left), 0) } }
            }, LayoutParams(0, MATCH, 1f))
        }
        if (library.canSearch) header.addView(round(R.drawable.ic_search, context.tr(R.string.car_music_search), accent = true) { onVoiceSearch() }, roundParams())
        header.addView(if (badge != null) badgeButton(badge) else appButton(), roundParams())
        if (!compact) onOpenApp?.let { open -> header.addView(round(R.drawable.ic_open_in_new, context.tr(R.string.car_music_open_app)) { open() }, roundParams()) }
        if (wide) header.addView(libraryButton(), roundParams())
        onClose?.let { close -> header.addView(round(R.drawable.ic_close, context.tr(R.string.car_close)) { close() }, roundParams()) }
    }

    /** Ícono de la app de música: dice de quién es la biblioteca y tocarlo la cambia. */
    private fun appButton() = ImageView(context).apply {
        colorFilter = monoFilter
        val pad = dp(5)
        setPadding(pad, pad, pad, pad)
        setImageDrawable(HeadApps.icon(context, library.pkg))
        contentDescription = context.tr(R.string.car_music_which)
        setOnClickListener { onChooseApp() }
    }

    private fun badgeButton(label: String) = text(15f, theme.fg, true).apply {
        text = label
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.cardDim) }
        contentDescription = context.tr(badgeLabel)
        setOnClickListener { onChooseApp() }
    }

    private fun tab(label: String, selected: Boolean, action: () -> Unit) = text(if (compact) 13f else if (narrow) 15f else 17f, if (selected) theme.onAccent else theme.fg, true).apply {
        text = label
        gravity = Gravity.CENTER
        maxLines = 1
        isSelected = selected
        val pad = dp(if (compact) 8 else if (narrow) 12 else 18)
        setPadding(pad, 0, pad, 0)
        background = rounded(if (selected) theme.accent else theme.cardDim, 24f)
        setOnClickListener { action() }
    }

    private fun tabParams() = LayoutParams(WRAP, dp(HEADER_DP)).apply { marginEnd = dp(if (compact) 4 else if (narrow) 6 else 10) }

    private fun round(icon: Int, label: String, accent: Boolean = false, action: () -> Unit) = View(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (accent) theme.accent else theme.cardDim) }
        with(Icons) { setIcon(icon, dp(26), if (accent) theme.onAccent else theme.fg) }
        contentDescription = label
        setOnClickListener { action() }
    }

    private fun roundParams() = LayoutParams(dp(HEADER_DP), dp(HEADER_DP)).apply { marginStart = dp(if (narrow) 4 else 8) }

    // ---- Navegar por la biblioteca ----

    /** Las secciones de la raíz son las pestañas; si la app no las separa en carpetas, la raíz es una sola lista. */
    private fun loadRoot() {
        say(R.string.car_music_loading)
        library.open(library.root) { items ->
            if (stack.isNotEmpty()) return@open
            val folders = items.orEmpty().filter { it.isBrowsable && it.mediaId != null }
            if (items.isNullOrEmpty()) return@open say(if (items == null) R.string.car_music_error else R.string.car_music_empty)
            tabs = if (folders.size == items.size) folders.take(MAX_TABS) else emptyList()
            library.leave(library.root)
            // Se vuelve a la pestaña donde se estaba (p. ej. tras Inicio o al cambiar de lado).
            val first = tabs.firstOrNull { it.mediaId == lastTab[library.id] } ?: tabs.firstOrNull()
            go(if (first != null) Page.Folder(first.mediaId!!, first.description.title?.toString().orEmpty()) else Page.Folder(library.root, ""))
            // La página principal suele venir de internet y a veces no llega: antes que esperar, la pestaña siguiente.
            val opened = stack.last()
            val next = tabs.firstOrNull { it.mediaId != first?.mediaId } ?: return@open
            postDelayed({
                if (isAttachedToWindow && stack.lastOrNull() === opened && rows.isEmpty()) {
                    SessionLog.log("Música: la pestaña no contesta, se abre otra")
                    go(Page.Folder(next.mediaId!!, next.description.title?.toString().orEmpty()))
                }
            }, FIRST_TAB_MS)
        }
    }

    /** Cambia de pestaña (reemplaza todo lo abierto). */
    private fun go(page: Page) {
        leaveCurrent()
        if (page is Page.Folder) lastTab[library.id] = page.id
        stack.clear()
        stack += page
        show(page)
    }

    private fun push(page: Page) {
        leaveCurrent()
        // Una búsqueda nueva reemplaza a la anterior: Atrás vuelve a la biblioteca, no a cada búsqueda.
        if (page is Page.Search) while (stack.size > 1) stack.removeAt(stack.size - 1)
        stack += page
        show(page)
    }

    /** Vuelve una carpeta atrás; `false` si ya estaba en una pestaña. */
    fun back(): Boolean {
        if (full) { setFull(false); return true }
        if (!libraryShown()) return false
        if (stack.size <= 1) {
            // En un lado de la pantalla, Atrás primero guarda la biblioteca.
            if (wide) return false
            showLibrary(false)
            return true
        }
        leaveCurrent()
        stack.removeAt(stack.size - 1)
        show(stack.last())
        return true
    }

    /** Busca en la biblioteca; con `play`, además reproduce el primer resultado que se pueda («pon …»). */
    fun search(query: String, play: Boolean = false) {
        playFirst = play
        if (!play && laidOut.first > 0) { setFull(false); showLibrary(true) }
        push(Page.Search(query))
    }

    private var playFirst = false

    private fun leaveCurrent() { (stack.lastOrNull() as? Page.Folder)?.let { library.leave(it.id) } }

    private fun show(page: Page) {
        buildHeader()
        if (page is Page.Queue) return showQueue()
        val key = when (page) {
            is Page.Folder -> "${library.id}/${page.id}"
            else -> "${library.id}?${page.title}"
        }
        // Lo de hace un rato aparece enseguida y no se cambia bajo el dedo: lo nuevo queda para la próxima vez.
        val saved = recent[key]?.takeIf { onOpenApp != null && System.currentTimeMillis() - it.first < KEEP_MS }?.second
        if (saved != null) setRows(saved.map(::row), top = true) else say(R.string.car_music_loading)
        request(page, tries = if (saved != null) 1 else if (page is Page.Search) 2 else MAX_TRIES) { items ->
            if (!items.isNullOrEmpty()) recent[key] = System.currentTimeMillis() to items
            if (page is Page.Search && playFirst) {
                playFirst = false
                val first = items?.firstOrNull { it.isPlayable }
                if (first != null) library.play(first) else {
                    // «Pon …» se cumple igual, como sin la Headapp: en la app de siempre.
                    SessionLog.log("Música: sin resultados en la biblioteca, se busca en la app")
                    onSearchInApp?.invoke(page.title, true)
                }
            }
            if (saved == null) when {
                page is Page.Search && items.isNullOrEmpty() -> say(if (onSearchInApp != null) R.string.car_music_not_found else R.string.car_music_empty)
                items == null -> say(R.string.car_music_error)
                items.isEmpty() -> say(R.string.car_music_empty)
                else -> setRows(items.map(::row), top = message.visibility == VISIBLE)
            }
        }
    }

    private var waiting: Runnable? = null

    /**
     * Pide el contenido de una página. Algunas apps lo traen de internet y a veces no contestan: pasado [ANSWER_MS] se
     * vuelve a pedir, y tras [tries] intentos se avisa con `null`.
     */
    private fun request(page: Page, tries: Int, onItems: (List<MediaItem>?) -> Unit) {
        waiting?.let(::removeCallbacks)
        val asked = android.os.SystemClock.elapsedRealtime()
        val retry = Runnable {
            if (stack.lastOrNull() !== page) return@Runnable
            SessionLog.log("Música: ${library.pkg} no contestó en ${ANSWER_MS / 1000} s (quedan ${tries - 1} intentos)")
            if (page is Page.Folder) library.leave(page.id)
            if (tries > 1) request(page, tries - 1, onItems) else onItems(null)
        }
        waiting = retry
        val answer = { items: List<MediaItem>? ->
            if (stack.lastOrNull() === page) {
                removeCallbacks(retry)
                SessionLog.log("Música: ${items?.size ?: "error,"} elementos en ${android.os.SystemClock.elapsedRealtime() - asked} ms")
                if (page is Page.Search && items != null && items.isEmpty() && tries > 1) {
                    // Recién conectada, la app a veces contesta vacío a una búsqueda que sí tiene resultados.
                    val again = Runnable { if (stack.lastOrNull() === page) request(page, tries - 1, onItems) }
                    waiting = again
                    postDelayed(again, EMPTY_SEARCH_MS)
                } else onItems(items)
            }
        }
        if (page is Page.Folder) library.open(page.id, answer) else library.search(page.title, answer)
        postDelayed(retry, ANSWER_MS)
    }

    private fun showQueue() {
        val queue = controller.queue.orEmpty()
        if (queue.isEmpty()) return say(R.string.car_music_empty)
        val play = { id: Long -> controller.transportControls.skipToQueueItem(id) }
        val first = message.visibility == VISIBLE || rows.isEmpty()
        setRows(queue.map { q -> Row(q.description, browsable = false, playable = true, { play(q.queueId) }, { play(q.queueId) }, q.queueId) }, top = first)
    }

    private fun row(item: MediaItem): Row {
        val play = {
            SessionLog.log("Música: reproducir desde la biblioteca de ${library.pkg}")
            library.play(item)
        }
        val open = { push(Page.Folder(item.mediaId.orEmpty(), item.description.title?.toString().orEmpty())) }
        return Row(item.description, item.isBrowsable, item.isPlayable, if (item.isBrowsable) open else play, play)
    }

    private fun setRows(new: List<Row>, top: Boolean) {
        rows = new
        message.visibility = GONE
        list.visibility = VISIBLE
        adapter.notifyDataSetChanged()
        if (top) list.setSelection(0)
    }

    private fun say(res: Int) {
        failed = res == R.string.car_music_error
        rows = emptyList()
        adapter.notifyDataSetChanged()
        list.visibility = GONE
        message.text = context.tr(res)
        message.visibility = VISIBLE
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int) = rows[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View =
            ((convert as? RowView) ?: RowView()).apply { bind(rows[i]) }
    }

    /** Una fila: carátula, título y detalle; si se abre y además se reproduce entera, con su ▶ aparte. */
    private inner class RowView : LinearLayout(context) {
        private val image = ImageView(context).apply { background = rounded(theme.cardDim, 10f); clipToOutline = true }
        private val name = text(17f, theme.fg, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val detail = text(14f, theme.muted, false).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val play = View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.cardDim) }
            with(Icons) { setIcon(R.drawable.ic_play, dp(26), theme.fg) }
            isFocusable = false // si no, la fila deja de recibir el toque
        }
        private var wanted: android.net.Uri? = null

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ROW_DP))
            addView(image, LayoutParams(dp(ROW_ART_DP), dp(ROW_ART_DP)).apply { marginEnd = dp(12) })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(name)
                addView(detail)
            }, LayoutParams(0, WRAP, 1f))
            addView(play, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        }

        fun bind(row: Row) {
            val d = row.description
            name.text = d.title
            detail.text = d.subtitle
            detail.visibility = if (d.subtitle.isNullOrBlank()) GONE else VISIBLE
            val current = if (row.queueId != null) row.queueId == controller.playbackState?.activeQueueItemId
                else d.mediaId != null && d.mediaId?.substringAfter('|') == controller.metadata?.description?.mediaId
            // El acento de algunos temas es oscuro: la que suena se marca con la barra de color, no con el texto.
            background = if (current) rounded(theme.cardDim, 12f) else null
            play.visibility = if (row.browsable && row.playable) VISIBLE else GONE
            play.setOnClickListener { row.play() }
            val uri = d.iconUri
            wanted = uri
            placeholder(row.browsable)
            when {
                d.iconBitmap != null -> cover(android.graphics.drawable.BitmapDrawable(resources, d.iconBitmap), icon = false)
                uri != null -> ArtLoader.load(context, uri, dp(ROW_ART_DP), { wanted == uri }, app) { image ->
                    if (wanted == uri && image != null) cover(image, ArtLoader.isIcon(uri))
                }
            }
        }

        private val plainBack = image.background
        private val logoBack = android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE)

        private fun placeholder(folder: Boolean) {
            image.setImageDrawable(null)
            if (image.background === logoBack) image.background = plainBack
            with(Icons) { image.setIcon(if (folder) R.drawable.ic_library_music else glyph, dp(26), theme.muted) }
        }

        private fun cover(d: Drawable, icon: Boolean) {
            image.foreground = null
            image.colorFilter = if (icon) null else monoFilter
            // Los logos de las emisoras suelen ser anchos: enteros, sobre blanco.
            val logo = badge != null && !icon
            if (logo) image.background = logoBack
            image.scaleType = if (icon || logo) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            val pad = if (icon) dp(13) else 0
            image.setPadding(pad, pad, pad, pad)
            image.setImageDrawable(if (icon) d.apply { setTint(theme.fg) } else d)
        }
    }

    // ---- Lo que suena: datos ----

    private fun playing() = controller.playbackState?.state.let {
        it == PlaybackStateCompat.STATE_PLAYING || it == PlaybackStateCompat.STATE_BUFFERING || it == PlaybackStateCompat.STATE_CONNECTING
    }

    private fun duration() = controller.metadata?.getLong(MediaMetadataCompat.METADATA_KEY_DURATION)?.coerceAtLeast(0) ?: 0L

    private fun refreshNow() {
        val meta = controller.metadata
        val d = meta?.description
        title.text = d?.title ?: context.tr(R.string.car_nothing_playing)
        artist.text = meta?.getString(MediaMetadataCompat.METADATA_KEY_ARTIST) ?: d?.subtitle ?: ""
        with(Icons) { playPause.setIcon(if (playing()) R.drawable.ic_pause else R.drawable.ic_play, dp(34), theme.onAccent) }
        val bitmap = meta?.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART) ?: meta?.getBitmap(MediaMetadataCompat.METADATA_KEY_ART) ?: d?.iconBitmap
        val uri = d?.iconUri
        val key: Any? = bitmap ?: uri
        if (key != shownArt || (key == null && art.foreground == null)) {
            shownArt = key
            art.setImageDrawable(null)
            art.foreground = null
            when {
                bitmap != null -> art.setImageBitmap(bitmap)
                uri != null -> ArtLoader.load(context, uri, dp(320), { shownArt == uri }, app) { if (shownArt == uri) art.setImageDrawable(it) }
                else -> with(Icons) { art.setIcon(glyph, dp(56), theme.muted) }
            }
        }
        val actions = controller.playbackState?.customActions.orEmpty()
        extra(extraLeft, actions.getOrNull(0))
        extra(extraRight, actions.getOrNull(1))
        refreshProgress()
    }

    /** Botones propios de la app (me gusta, aleatorio…) con su mismo ícono. */
    private fun extra(view: ImageView, action: PlaybackStateCompat.CustomAction?) {
        val icon = action?.let {
            runCatching { context.packageManager.getResourcesForApplication(library.pkg).getDrawable(it.icon, null)?.mutate() }.getOrNull()
        }
        view.visibility = if (icon != null) VISIBLE else INVISIBLE
        view.contentDescription = action?.name
        view.setImageDrawable(icon?.apply { setTint(theme.fg) })
        view.setOnClickListener { action?.let { controller.transportControls.sendCustomAction(it, it.extras) } }
    }

    private fun refreshProgress() {
        if (seeking) return
        val state = controller.playbackState
        val length = duration()
        val can = length > 0 && state != null && state.actions and PlaybackStateCompat.ACTION_SEEK_TO != 0L
        seek.isEnabled = can
        seek.thumb?.alpha = if (can) 255 else 0
        var position = state?.position ?: 0L
        if (state?.state == PlaybackStateCompat.STATE_PLAYING) {
            position += ((android.os.SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        }
        position = position.coerceIn(0L, length)
        seek.progress = if (length > 0) (position * SEEK_MAX / length).toInt() else 0
        elapsed.text = if (length > 0) clock(position) else ""
        total.text = if (length > 0) clock(length) else ""
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius * theme.cornerScale * resources.displayMetrics.density
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val MATCH = LayoutParams.MATCH_PARENT
        const val WRAP = LayoutParams.WRAP_CONTENT
        const val SEEK_MAX = 1000
        const val GAP_DP = 14
        const val PLAY_DP = 60
        const val HEADER_DP = 48
        const val ROW_DP = 70
        const val ROW_ART_DP = 54
        /** Ancho mínimo de una fila; con el doble, dos columnas. */
        const val MIN_ROW_W_DP = 290
        /** Desde este ancho, lo que suena va al costado. */
        const val WIDE_FROM_DP = 640
        const val NARROW_BELOW_DP = 560
        const val FLAT_H_DP = 172
        /** Por debajo de este alto (sin lugar al costado), franja y botón más chicos. */
        const val LOW_BELOW_DP = 560
        const val LOW_H_DP = 142
        const val LOW_PLAY_DP = 50
        /** Más angosto que esto, los controles no entran junto a la carátula. */
        const val COMPACT_BELOW_DP = 480
        const val COMPACT_H_DP = 160
        const val COMPACT_ART_DP = 60
        /** Alto que no es carátula en la tarjeta de lo que suena: relleno, textos, avance y controles. */
        const val NOW_REST_DP = 196
        /** Alto que no es carátula cuando la biblioteca está escondida. */
        const val FOCUS_REST_DP = 166
        const val FOCUS_TEXT_DP = 54
        const val LIBRARY_WIDE = "libraryWide"
        const val LIBRARY_NARROW = "libraryNarrow"
        const val VISUAL = "visual"
        const val MAX_TABS = 5
        const val ANSWER_MS = 6_000L
        const val EMPTY_SEARCH_MS = 1_200L
        const val FIRST_TAB_MS = 4_000L
        const val MAX_TRIES = 3
        /** Cuánto sirve una lista ya cargada para mostrarla sin esperar. */
        const val KEEP_MS = 30 * 60_000L
        /** Última pestaña de cada app. */
        val lastTab = HashMap<String, String>()
        /** Últimas listas cargadas (también al cerrar y volver a abrir la vista): hora y contenido. */
        val recent = object : LinkedHashMap<String, Pair<Long, List<MediaItem>>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<MediaItem>>>) = size > 30
        }
    }
}
