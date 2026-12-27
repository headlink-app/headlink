package headlink.app

import kotlin.math.roundToInt

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import headlink.app.widgets.ContactTiles
import headlink.app.widgets.HeadAppTiles
import headlink.app.widgets.WidgetGrid

/**
 * Pantalla de inicio en el auto (1920×720 = 1280×480 dp): barra de estado arriba, micrófono grande al centro, música
 * y accesos de navegación a la izquierda, notificaciones a la derecha y un dock abajo. Colores y estilo según
 * [HomeTheme] (se elige con ◐).
 *
 * [onMode] recibe "YouTube", "Apps", "app:<paquete/actividad>" o los modos aún no listos.
 */
class HomeView(
    context: Context,
    private val theme: HomeTheme = HomeTheme.current(context),
    /** Se pide recrear la vista cuando cambia el tema (hora o botón ◐). */
    private val onThemeChange: () -> Unit = {},
    private val onMode: (String) -> Unit = {},
) : FrameLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val pm = context.packageManager

    private val clock = text(if (theme.thinFont) 30f else 26f, theme.fg, bold = !theme.thinFont).apply {
        if (theme.thinFont) typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        theme.typeface(context)?.let { typeface = it }
        theme.clockGlow?.let { setShadowLayer(dp(10).toFloat(), 0f, 0f, it) }
    }
    /** Hora en 7 segmentos (tema Tablero 80) en lugar de [clock]. */
    private val faceClock: View? = when (theme.clockStyle) {
        HomeTheme.ClockStyle.SEGMENT -> SegmentClock(context, theme.fg)
        HomeTheme.ClockStyle.PIXEL -> PixelClock(context, theme.fg)
        HomeTheme.ClockStyle.TEXT -> null
    }
    /** Filtro para pasar carátulas e íconos a la paleta del tema (LCD), o null. */
    private val monoFilter = theme.monochrome?.let { (dark, light) -> LcdBackground.monochrome(dark, light) }
    private val battery = text(18f, theme.muted)
    private val dateLabel = text(18f, theme.muted)
    private val connection = text(18f, theme.muted)
    private val notifList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    /** Headapp en el lugar de los widgets, mientras está abierta. */
    private var headApp: HeadAppView? = null
    /** Una vista de una Headapp sobre toda la pantalla ([HeadAppView.Host.cover]). */
    var cover: (View?, (() -> Unit)?) -> Unit = { _, _ -> }
    val openedHeadApp: HeadApp? get() = headApp?.tag as? HeadApp
    private var headAppArea = intArrayOf(0, 0, 0, 0)
    private var shownNotifs: List<CarNotifications.Item>? = null
    private var shownTurn: CarNavigation.Turn? = null
    // Barra de navegación (ver navStrip); declaradas antes del init que arma el dock.
    private lateinit var navStrip: View
    private val navIcon = android.widget.ImageView(context).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }
    private val navDistance = text(32f, theme.fg, bold = true).apply { maxLines = 1 }
    private val navManeuver = text(20f, theme.fg, bold = true).apply {
        maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 0.92f)
    }
    private val navSub = text(17f, theme.muted).apply { maxLines = 1 }
    private val navProgress = ProgressLine(context, theme.accent, Color.argb(0x33, 0x80, 0x80, 0x80))
    private lateinit var navExit: View
    private val voiceButtons = mutableListOf<Pair<View, TextView>>()
    private var voiceShown: Pair<Boolean, Boolean>? = null
    private lateinit var stripButtons: View

    // ---- Barra del inicio (HomeDock): a un costado o abajo ----
    private lateinit var topBarView: View
    /** Pie del inicio mientras se guía: la barra de navegación ([navStrip]). */
    private lateinit var footView: View
    /** Barra del inicio: la misma barra que la de las apps ([CarBar]). */
    private lateinit var railView: CarBar
    /** Lo elegido en [HomeDock] la última vez que se armó el inicio (para seguir un cambio hecho en el teléfono). */
    private var shownDock: String? = null
    /** Guiando: la barra de navegación ocupa el pie y los widgets se achican. */
    private var railNavLaid = false
    /** Mientras se arrastra el dock: dónde va a quedar. */
    private val dropZone = View(context).apply {
        background = GradientDrawable().apply {
            setColor(Color.argb(0x33, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)))
            setStroke(dp(3), theme.accent)
            cornerRadius = dp(18).toFloat()
        }
        visibility = GONE
        elevation = dp(30).toFloat()
    }

    // Secciones que cambian de tamaño con el lienzo (applySize, ADR 0011).
    private lateinit var stage: View
    private lateinit var mediaView: LinearLayout
    private lateinit var shortcutsView: View
    private lateinit var sideView: View
    private lateinit var micButton: View
    private lateinit var micRing: View
    /** «Toca y habla» y los ejemplos bajo el micrófono (se ocultan si el widget es chico). */
    private lateinit var micTexts: View
    private lateinit var micExamples: View
    private lateinit var eventView: LinearLayout
    private lateinit var board: WidgetBoard
    private lateinit var tvWidget: TvWidget
    /** Encabezado de las notificaciones («NOTIFICACIONES» y «Leer al llegar»), oculto en el widget bajo. */
    private lateinit var notifHeader: View
    /** Fila de carátula y título de la música, y los controles (en el widget bajo, solo el play chico). */
    private lateinit var mediaHeader: LinearLayout
    private lateinit var mediaControls: View
    /** Título y artista; separador flexible; columna derecha de la forma ancha (carátula a la izquierda). */
    private val mediaTexts = LinearLayout(context)
    private val mediaSpacer = View(context)
    private val mediaRight = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var mediaWide: Boolean? = null
    private val compactPlay = View(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.fg) }
        setOnClickListener { MediaControl.playPause(context) }
        visibility = GONE
    }
    /** Citas mostradas y forma del widget (para rehacerlo solo si cambia algo). */
    private var shownEvents: Pair<List<CarEvents.Event>, Boolean>? = null
    private var eventSize = 0 to 0
    private var eventsLoadedAt = 0L
    private var events: List<CarEvents.Event> = emptyList()
    private lateinit var contactsView: LinearLayout
    private lateinit var headAppsView: LinearLayout
    /** Favoritos mostrados y si había permiso; `null` = rehacer el widget. */
    private var shownFavorites: Pair<List<Contacts.Favorite>, Boolean>? = null
    private var contactsSize = 0 to 0
    private var headAppsSize = 0 to 0
    private var shownHeadApps: List<Pair<HeadApp, String?>>? = null
    private var favoritesLoadedAt = 0L
    private var favorites: List<Contacts.Favorite>? = null
    /** Favorito tocado una vez: el segundo toque, antes de [CONFIRM_CALL_MS], llama. */
    private var armedFavorite: Long? = null
    private val disarmFavorite = Runnable { armFavorite(null) }
    /** Fotos ya leídas, por URI. */
    private var favoritePhotos: Map<String, android.graphics.Bitmap> = emptyMap()
    private var laidOut: Pair<Int, Int>? = null

    private val shortcutsRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        listOf(
            Triple(R.drawable.ic_home, context.tr(R.string.car_place_home)) { onMode("nav:${Places.HOME}") },
            Triple(R.drawable.ic_work, context.tr(R.string.car_place_work)) { onMode("nav:${Places.WORK}") },
            Triple(R.drawable.ic_assistant_direction, context.tr(R.string.car_go_to)) { onMode("voice:dest") },
        ).forEachIndexed { i, (icon, label, action) ->
            val accent = i == 2
            val fg = if (accent) theme.onAccent else theme.fg
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = when {
                    accent && theme.gel -> GelDrawable(theme.accent, radius = dp(14).toFloat() * theme.cornerScale)
                    else -> rounded(if (accent) theme.accent else theme.cardDim, 14f)
                }
                contentDescription = label
                setOnClickListener { action() }
                addView(View(context).apply { with(Icons) { setIcon(icon, dp(24), fg) } }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) })
                addView(text(16f, fg, bold = true).apply { text = label; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(10) })
        }
    }

    private val notifTitle = text(if (theme.font != null) 13f else 14f, theme.muted, bold = true)
    private val autoReadLabel = text(14f, theme.muted, bold = true)
    /** Notificaciones que entran en la tarjeta (applySize). */
    private var notifRows = CarNotifications.MAX

    /** Interruptor de la lectura automática de mensajes: «Leer al llegar» + toggle; toda la zona es tocable. */
    private val autoReadSwitch = ToggleSwitch(context, onColor = theme.accent, offColor = Color.argb(0x55, 0x80, 0x80, 0x80))
    private val autoReadToggle = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), 0, dp(4), 0)
        contentDescription = context.tr(R.string.car_auto_read_desc)
        addView(autoReadLabel.apply { text = context.tr(R.string.car_auto_read); maxLines = 1 }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        addView(autoReadSwitch, LinearLayout.LayoutParams(dp(52), dp(30)))
        setOnClickListener { onMode("autoread"); updateAutoReadToggle() }
    }
    private var autoReadShown: Boolean? = null

    private val art = ImageView(context).apply {
        colorFilter = monoFilter
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = rounded(theme.cardDim, 12f)
        clipToOutline = true
    }
    private val mediaTitle = text(20f, theme.fg, bold = true).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        // Títulos con palabras largas (p. ej. en mayúsculas): cortar con guion y no a mitad de palabra sin aviso.
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_FULL
        breakStrategy = android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
        textLocale = Locale("es")
    }
    private val mediaArtist = text(17f, theme.muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    /** Paquete de la app que suena (lo que abre tocar la carátula o el título). */
    private var mediaPackage: String? = null
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = android.content.res.ColorStateList.valueOf(theme.fg)
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(theme.cardDim)
    }
    private val playPause = View(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.fg) }
        setOnClickListener { MediaControl.playPause(context) }
    }

    private val toast = text(20f, theme.dockIcon).apply {
        background = rounded(theme.dock or 0xFF000000.toInt(), 24f)
        setPadding(dp(24), dp(10), dp(24), dp(10))
        gravity = Gravity.CENTER
        maxWidth = dp(TOAST_MAX_DP)
        // Las tarjetas tienen sombra (elevación): sin esto el aviso quedaba detrás de ellas y cortado (2026-12-09).
        // Por debajo del panel de voz (24 dp), que lo cubre todo mientras se escucha.
        elevation = dp(16).toFloat()
        visibility = GONE
    }

    /** Panel de voz (🎤): cubre el dashboard mientras se escucha; tocarlo cancela. */
    private val voiceText = text(30f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(40), dp(16), dp(40), 0)
    }
    private val voiceHint = text(18f, Color.argb(0xB0, 0xFF, 0xFF, 0xFF)).apply {
        gravity = Gravity.CENTER
        text = COMMAND_HINT
        setPadding(dp(40), dp(18), dp(40), 0)
    }
    private val voiceMic = text(48f, Color.WHITE).apply {
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.accent) }
        with(Icons) { setIcon(R.drawable.ic_mic, dp(60)) }
    }
    private val voicePanel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.argb(0xE6, 0x08, 0x0A, 0x0E))
        // Las tarjetas tienen sombra (elevación): sin esto quedarían dibujadas encima del panel.
        elevation = dp(24).toFloat()
        visibility = GONE
        isClickable = true
        addView(voiceMic, LinearLayout.LayoutParams(dp(120), dp(120)))
        addView(voiceText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(voiceHint, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setOnClickListener { onMode("voice:cancel") }
    }
    private val pulse = android.animation.ObjectAnimator.ofPropertyValuesHolder(
        voiceMic,
        android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.12f),
        android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.12f),
    ).apply {
        duration = 600
        repeatCount = android.animation.ValueAnimator.INFINITE
        repeatMode = android.animation.ValueAnimator.REVERSE
    }

    /** Selector de temas (botón ◐): panel desde la derecha con miniaturas. */
    private val themeDrawer = ThemeDrawer(context) { choice ->
        HomeTheme.setChoice(context, choice)
        SessionLog.log("Tema: ${choice.name}")
        onThemeChange()
    }

    /** Idioma de la interfaz ([AppLocale]): si cambia en el teléfono, el inicio se rehace como con el tema. */
    private val language = AppLocale.chosen(context)
    private val uiLocale = AppLocale.resources(context).configuration.locales[0]
    private val clockFormat = SimpleDateFormat("HH:mm", uiLocale)
    private val dateFormat = SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(uiLocale, "EEEdMMM"), uiLocale)

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1_000)
        }
    }

    init {
        val backdrop = theme.backdropView(context)
        if (backdrop != null) addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        else background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.bgTop, theme.bgBottom))

        topBarView = topBar()
        addView(topBarView, LayoutParams(LayoutParams.MATCH_PARENT, dp(TOP_DP), Gravity.TOP))
        navStrip = navStrip()
        footView = FrameLayout(context).apply {
            setBackgroundColor(theme.dock)
            addView(navStrip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        addView(footView, LayoutParams(LayoutParams.MATCH_PARENT, dp(DOCK_DP), Gravity.BOTTOM))
        railView = railDock()
        addView(railView, LayoutParams(dp(RAIL_DP), LayoutParams.MATCH_PARENT, Gravity.START))
        addView(dropZone, LayoutParams(0, 0, Gravity.TOP or Gravity.START))
        // Widgets (ADR 0012): música, mapa, accesos, notificaciones y próxima cita en una cuadrícula editable.
        // Encima de la barra y el dock (su barra de edición tapa la de arriba), pero solo toma los toques de los widgets.
        stage = micStage()
        mediaView = mediaCard()
        tvWidget = TvWidget(context, theme) { openDockApp(HeadApp.TV.component) }
        shortcutsView = shortcutsCard()
        sideView = sideCard()
        eventView = eventCard()
        contactsView = card()
        headAppsView = card()
        board = WidgetBoard(
            context, theme,
            contents = mapOf(
                WidgetGrid.Kind.MUSIC to FrameLayout(context).apply { addView(mediaView, LayoutParams(-1, -1)); addView(tvWidget, LayoutParams(-1, -1)) },
                WidgetGrid.Kind.PLACES to shortcutsView, WidgetGrid.Kind.VOICE to stage,
                WidgetGrid.Kind.EVENT to eventView, WidgetGrid.Kind.NOTIFICATIONS to sideView,
                WidgetGrid.Kind.CONTACTS to contactsView, WidgetGrid.Kind.HEADAPPS to headAppsView,
                WidgetGrid.Kind.MAP to MapWidget(context, theme) { if (HeadApps.enabled(context, HeadApp.MAP)) onMode("bar:${HeadApp.MAP.component}") },
            ),
            adapt = ::adaptWidget,
            toast = ::showToast,
            text = { size, color, bold -> text(size, color, bold) },
        )
        board.onEditChange = { relayout() }
        addView(board, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(voicePanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(toast, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(DOCK_DP + 16)
        })
        addView(themeDrawer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    // ---- Secciones ----

    /**
     * Barra superior simétrica: batería y conexión con el auto a la izquierda, hora y fecha al centro exacto, tema a
     * la derecha (los dos lados con el mismo peso).
     */
    private fun topBar() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // Mismo margen que las tarjetas: la batería y los botones redondos quedan alineados con sus bordes.
        setPadding(dp(SIDE_DP), 0, dp(SIDE_DP), 0)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            addView(View(context).apply { with(Icons) { setIcon(R.drawable.ic_battery, dp(22), theme.muted) } },
                LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(4) })
            addView(battery)
            addView(connection, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(18) })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0)
            // Hora y fecha: tocarlas abre el calendario del teléfono (CarCalendar).
            contentDescription = context.tr(R.string.car_open_calendar)
            setOnClickListener { onMode("calendar") }
            faceClock?.let { addView(it, LinearLayout.LayoutParams(dp(124), dp(38))) } ?: addView(clock)
            addView(dateLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(14) })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(roundButton(R.drawable.ic_palette, context.tr(R.string.car_choose_theme)) { themeDrawer.open(animate = true) },
                LinearLayout.LayoutParams(dp(ROUND_DP), dp(ROUND_DP)).apply { marginEnd = dp(12) })
            addView(roundButton(R.drawable.ic_grid_view, context.tr(R.string.car_edit_open)) { closeHeadApp(); board.enterEdit() },
                LinearLayout.LayoutParams(dp(ROUND_DP), dp(ROUND_DP)))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
    }

    /** Botón redondo de la barra de arriba (tema, editar el inicio), con fondo de tarjeta para que se vea su borde. */
    private fun roundButton(icon: Int, label: String, action: () -> Unit) = View(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.cardDim) }
        with(Icons) { setIcon(icon, dp(22), theme.fg) }
        contentDescription = label
        setOnClickListener { action() }
    }

    /**
     * Música, compacta: carátula (tocarla, o el título, abre en el auto la app que está sonando), título y
     * artista · app; barra fina y controles.
     */
    private fun mediaCard() = card().apply {
        val openApp = View.OnClickListener { openPlayingApp() }
        mediaHeader = LinearLayout(context)
        addView(mediaHeader.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(art.apply { setOnClickListener(openApp) }, LinearLayout.LayoutParams(dp(ART_DP), dp(ART_DP)))
            addView(mediaTexts.apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, 0, 0)
                setOnClickListener(openApp)
                addView(mediaTitle)
                addView(mediaArtist, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            addView(compactPlay, LinearLayout.LayoutParams(dp(PLAY_DP), dp(PLAY_DP)).apply { marginStart = dp(10) })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ART_DP)))
        addView(mediaSpacer, LinearLayout.LayoutParams(1, 0, 1f))
        addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)))
        mediaControls = LinearLayout(context)
        addView((mediaControls as LinearLayout).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(control(R.drawable.ic_previous) { MediaControl.previous(context) }, controlParams())
            addView(playPause, LinearLayout.LayoutParams(dp(PLAY_DP), dp(PLAY_DP)).apply { marginStart = dp(18); marginEnd = dp(18) })
            addView(control(R.drawable.ic_next) { MediaControl.next(context) }, controlParams())
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(PLAY_DP)).apply { topMargin = dp(10) })
    }

    /**
     * Accesos de navegación: Casa, Trabajo e «Ir a…» (pregunta el destino por voz). Mientras Maps o Waze guían, la
     * tarjeta pasa a las opciones de navegación ([navButtons]) y la indicación va en la barra de abajo ([navStrip]).
     */
    private fun shortcutsCard() = card().apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(12), dp(12), dp(12), dp(12))
        addView(shortcutsRow, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        navButtons = navButtons()
        addView(navButtons, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
    }

    /**
     * Guiando (los dos modos): en lugar de Casa/Trabajo/«Ir a…», la guía de voz (silenciar/activar, con Shizuku), «Ir
     * a…» (otro destino por voz) y «Salir» (la acción «Salir de la navegación» de la notificación).
     */
    private lateinit var navButtons: LinearLayout
    private fun navButtons() =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = GONE
            addView(voiceButton(label = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            addView(pill(R.drawable.ic_assistant_direction, context.tr(R.string.car_go_to), accent = true) { onMode("voice:dest") },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(10) })
            navExit = pill(R.drawable.ic_close, context.tr(R.string.car_exit), accent = false) { onMode("navexit") }
            addView(navExit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(10) })
        }

    /** Botón de la guía de voz de la navegación; [refreshVoice] cambia ícono y texto según esté silenciada. */
    private fun voiceButton(label: Boolean): View {
        val icon = View(context)
        val text = text(17f, theme.fg, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        val button = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(theme.cardDim, 14f)
            contentDescription = context.tr(R.string.car_voice_guidance)
            setOnClickListener { onMode("navvoice"); refreshVoice() }
            addView(icon, LinearLayout.LayoutParams(dp(26), dp(26)))
            if (label) addView(text, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = dp(8) })
        }
        voiceButtons += button to text
        return button
    }

    private fun refreshVoice() {
        val state = CarNavigation.voiceMuted to ShizukuBridge.advanced()
        if (state == voiceShown) return
        voiceShown = state
        val (muted, available) = state
        voiceButtons.forEach { (button, label) ->
            val iconView = (button as android.view.ViewGroup).getChildAt(0)
            with(Icons) { iconView.setIcon(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume, dp(26), theme.fg) }
            label.text = if (muted) context.tr(R.string.car_voice_muted) else context.tr(R.string.car_voice)
            // Sin Shizuku no se puede silenciar a Maps: el botón queda atenuado (al tocarlo lo explica).
            button.alpha = if (available) 1f else 0.45f
        }
        adaptNavButtons()
    }

    /** Cambia entre los accesos y las opciones de navegación, y llena la barra (cada segundo, con el resto del dashboard). */
    private fun refreshTurn() {
        val turn = CarNavigation.current
        refreshVoice()
        if (turn == shownTurn) return
        shownTurn = turn
        navButtons.visibility = if (turn != null) VISIBLE else GONE
        shortcutsRow.visibility = if (turn == null) VISIBLE else GONE
        refreshDock()
        if (turn == null) return
        if (!turn.hasTurns) return showRouteWithoutTurns(turn)
        val icon = turn.icon?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
        // La flecha de Maps llega negra (para fondo claro): se pinta con el color del tema.
        if (icon != null && (turn.iconTint || turn.pkg == Places.MAPS)) icon.mutate().setTint(theme.fg)
        navIcon.setImageDrawable(icon)
        navIcon.visibility = if (icon != null) VISIBLE else GONE
        navDistance.text = turn.distance
        navDistance.visibility = if (turn.distance.isEmpty()) GONE else VISIBLE
        navManeuver.text = turn.maneuver.ifEmpty { turn.title.ifEmpty { turn.text } }
        navSub.text = turn.sub
        navSub.visibility = if (turn.sub.isEmpty()) GONE else VISIBLE
        navProgress.progress = turn.progress
        showNavExit(turn.exit != null)
    }

    /**
     * Waze navega pero no publica los giros: la barra dice con qué app y a dónde,
     * con el ícono de la app. Tocarla abre la app en el auto (Shizuku) o explica que no hay indicaciones.
     */
    private fun showRouteWithoutTurns(turn: CarNavigation.Turn) {
        val pm = context.packageManager
        val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(turn.pkg, 0)).toString() }.getOrDefault(turn.pkg)
        navIcon.setImageDrawable(runCatching { pm.getApplicationIcon(turn.pkg) }.getOrNull())
        navIcon.visibility = if (navIcon.drawable != null) VISIBLE else GONE
        navDistance.visibility = GONE
        navManeuver.text = if (turn.destination.isNotEmpty()) context.tr(R.string.car_navigating_with_to, label, turn.destination)
            else context.tr(R.string.car_navigating_with, label)
        navSub.text = context.tr(R.string.car_no_turn_info, label)
        navSub.visibility = VISIBLE
        navProgress.progress = null
        showNavExit(turn.exit != null)
    }

    /**
     * Tocar la música del inicio: la Headapp «Música» si lo que suena es su app (o no suena nada); si suena otra, esa app
     * (YouTube va por su modo propio, como en el dock).
     */
    private fun openPlayingApp() {
        val pkg = mediaPackage
        if (pkg == context.packageName) return onMode("bar:${StationService.latest.component}")
        val chosen = MusicApps.chosen(context)
        if (pkg == null && !HeadApps.enabled(context, HeadApp.MUSIC)) return
        if (HeadApps.enabled(context, HeadApp.MUSIC) && (pkg == null || pkg == chosen || (chosen == null && pkg in MusicApps.candidates(context)))) return onMode("music")
        val component = pkg?.let(::launchable) ?: return showToast(context.tr(R.string.car_cannot_open_app))
        onMode(if (pkg == YOUTUBE) "YouTube" else "app:$component")
    }

    // ---- Headapps en el lugar de los widgets (ADR 0014) ----

    /** Con la bolita no hay lados para las Headapps: van aquí ([CarDisplay] lo decide). */
    fun openHeadApp(app: HeadApp) {
        if (headApp?.tag == app) return
        closeHeadApp()
        val panel = app.create(context, HeadAppView.Host(
            framed = false,
            listen = { onMode("voice:${it.pkg}") },
            openApp = { pkg -> launchable(pkg)?.let { closeHeadApp(); onMode("app:$it") } },
            navigate = { onMode(it) },
            searchInApp = { pkg, query, play -> closeHeadApp(); onMode("search:$pkg\n${if (play) 1 else 0}\n$query") },
            close = { closeHeadApp() },
            cover = { view, leave -> cover(view, leave) },
        ))
        panel.tag = app
        headApp = panel
        showBoard()
        addView(panel, indexOfChild(board) + 1, LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
        placeHeadApp()
    }

    private fun placeHeadApp() {
        val panel = headApp ?: return
        val (left, top, w, h) = headAppArea
        panel.layoutParams = (panel.layoutParams as LayoutParams).apply { leftMargin = dp(left); topMargin = dp(top); width = dp(w); height = dp(h) }
    }

    private fun closeHeadApp() {
        val panel = headApp ?: return
        headApp = null
        removeView(panel)
        showBoard()
    }

    // ---- Descanso ----

    private var covered = false
    private val rest = Runnable { covered = true; showBoard() }

    /** Hay una app encima: tapados, los widgets no trabajan (el mapa, la TV). Espera a que termine de aparecer. */
    fun setCovered(on: Boolean) {
        handler.removeCallbacks(rest)
        if (on) handler.postDelayed(rest, REST_MS) else { covered = false; showBoard() }
    }

    private fun showBoard() {
        board.visibility = if (headApp != null) GONE else if (covered) INVISIBLE else VISIBLE
    }

    /** Lo dicho, para la Headapp abierta; `false` si no hay o no es para ella. */
    fun say(query: String, play: Boolean): Boolean = headApp?.say(query, play) == true

    /** Atrás del auto: una carpeta atrás en la vista de música; `false` si no hay nada que cerrar. */
    fun back(): Boolean {
        val panel = headApp ?: return false
        if (!panel.back()) closeHeadApp()
        return true
    }

    /**
     * Tarjeta derecha: notificaciones recientes del teléfono, una por app. Tocar una abre en el auto lo mismo que
     * en el teléfono (el chat de WhatsApp, el correo…); deslizarla a la izquierda o derecha la descarta.
     */
    private fun sideCard() = card().apply {
        notifHeader = LinearLayout(context)
        addView((notifHeader as LinearLayout).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
            addView(notifTitle.apply {
                text = context.tr(R.string.car_notifications)
                // Audiowide (Headlink) ya es ancha: con espaciado quedaba pegada a «Leer al llegar».
                letterSpacing = if (theme.font != null) 0f else 0.08f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(2), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(autoReadToggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)))
        })
        addView(notifList, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }


    private fun updateAutoReadToggle() {
        val on = CarMessages.autoRead(context)
        if (on == autoReadShown) return
        val first = autoReadShown == null
        autoReadShown = on
        autoReadSwitch.setOn(on, animate = !first)
    }

    /** Redibuja la lista solo si cambió; cada segundo se actualiza la hora relativa de lo ya mostrado. */
    private fun refreshNotifications() {
        refreshTurn()
        updateAutoReadToggle() // también cambia por voz o desde la app del teléfono
        val items = CarNotifications.items.take(notifRows)
        if (items == shownNotifs && notifList.childCount > 0) return
        shownNotifs = items
        notifList.removeAllViews()
        if (items.isEmpty()) {
            notifList.addView(text(16f, theme.muted).apply {
                text = if (MediaControl.hasAccess(context)) context.tr(R.string.car_no_new_notifications) else context.tr(R.string.car_allow_notification_access)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
            return
        }
        items.forEach { n ->
            notifList.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(icon(n.pkg, 36), LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(16f, theme.fg, bold = true).apply { text = n.title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    if (n.text.isNotEmpty()) addView(text(14f, theme.muted).apply { text = n.text; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                // La hora, a la altura del título (como en las notificaciones de Android), no entre las dos líneas.
                addView(text(13f, theme.muted).apply { text = ago(n.time); setPadding(dp(8), dp(4), 0, 0) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.TOP })
                // Mensajes: leerlo en voz alta (y responder por voz) sin abrir la app.
                if (CarMessages.isMessage(n.key)) addView(View(context).apply {
                    with(Icons) { setIcon(R.drawable.ic_volume, dp(26), theme.accent) }
                    contentDescription = context.tr(R.string.car_read_aloud)
                    setOnClickListener { onMode("read:${n.key}") }
                }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
                setOnClickListener {
                    when {
                        n.intent != null -> onMode("notif:${n.key}") // abre lo mismo que en el teléfono (p. ej. el chat)
                        else -> launchable(n.pkg)?.let { onMode("app:$it") } ?: showToast(context.tr(R.string.car_cannot_open_app))
                    }
                }
                swipeToDismiss(this) { CarNotifications.dismiss(n); refreshNotifications() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(NOTIF_ROW_DP)))
        }
    }

    /**
     * Deslizar [row] de lado la arrastra con el dedo y se desvanece; soltarla pasado [SWIPE_FRACTION] del ancho (o con
     * un gesto rápido) la saca de la tarjeta y llama a [onDismiss]. Si no, vuelve a su lugar. Un toque sin arrastre
     * sigue siendo un clic.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun swipeToDismiss(row: View, onDismiss: () -> Unit) {
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var downAt = 0L
        var dragging = false
        row.setOnTouchListener { v, e ->
            val dx = e.rawX - downX
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; downAt = e.eventTime; dragging = false
                    v.isPressed = true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!dragging && kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(e.rawY - downY)) {
                        dragging = true
                        v.isPressed = false
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) {
                        v.translationX = dx
                        v.alpha = 1f - (kotlin.math.abs(dx) / v.width).coerceAtMost(1f) * 0.8f
                    }
                }
                android.view.MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    if (!dragging) {
                        if (kotlin.math.abs(e.rawY - downY) < slop) v.performClick()
                    } else {
                        val speed = kotlin.math.abs(dx) / ((e.eventTime - downAt).coerceAtLeast(1)) // px/ms
                        if (kotlin.math.abs(dx) > v.width * SWIPE_FRACTION || speed > SWIPE_FLING_PX_MS * resources.displayMetrics.density) {
                            v.animate().translationX(if (dx > 0) v.width.toFloat() else -v.width.toFloat()).alpha(0f)
                                .setDuration(SWIPE_ANIM_MS).withEndAction(onDismiss).start()
                        } else {
                            v.animate().translationX(0f).alpha(1f).setDuration(SWIPE_ANIM_MS).start()
                        }
                    }
                    dragging = false
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.animate().translationX(0f).alpha(1f).setDuration(SWIPE_ANIM_MS).start()
                    dragging = false
                }
            }
            true
        }
    }

    private fun ago(time: Long): String {
        val min = (System.currentTimeMillis() - time) / 60_000
        return when {
            min < 1 -> context.tr(R.string.car_time_now)
            min < 60 -> context.tr(R.string.car_minutes_short, min)
            min < 24 * 60 -> context.tr(R.string.car_hours_short, min / 60)
            else -> clockFormat.format(Date(time))
        }
    }

    /**
     * Guiando (los dos modos): la barra de abajo muestra la indicación completa en grande y el avance en la ruta;
     * tocarla la lee en voz alta. Las opciones (voz, «Ir a…», «Salir») van en la tarjeta de accesos ([navButtons]).
     * Con Shizuku, al final, «Mapa» (abre la app de navegación en el auto).
     */
    private fun navStrip() = FrameLayout(context).apply {
        visibility = GONE
        addView(navProgress, LayoutParams(LayoutParams.MATCH_PARENT, dp(4), Gravity.TOP))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(4), dp(20), 0)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = context.tr(R.string.car_repeat_instruction)
                setOnClickListener { onMode("navsay") }
                addView(navIcon, LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginEnd = dp(14) })
                addView(navDistance, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = dp(16) })
                addView(navManeuver, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(navSub, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { marginStart = dp(16) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            stripButtons = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(pill(R.drawable.ic_map, context.tr(R.string.car_map), accent = false) {
                    shownTurn?.let { t -> launchable(t.pkg)?.let { onMode("app:$it") } }
                }.apply { setPadding(dp(16), 0, dp(18), 0) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(60)))
            }
            addView(stripButtons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = dp(20) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Botón redondeado con ícono y texto, como los accesos Casa/Trabajo/«Ir a…». */
    private fun pill(icon: Int, label: String, accent: Boolean, action: () -> Unit) = LinearLayout(context).apply {
        val fg = if (accent) theme.onAccent else theme.fg
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(8), 0, dp(10), 0)
        background = when {
            accent && theme.gel -> GelDrawable(theme.accent, radius = dp(14).toFloat() * theme.cornerScale)
            else -> rounded(if (accent) theme.accent else theme.cardDim, 14f)
        }
        contentDescription = label
        setOnClickListener { action() }
        addView(View(context).apply { with(Icons) { setIcon(icon, dp(24), fg) } }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) })
        addView(text(17f, fg, bold = true).apply { text = label; maxLines = 1 })
    }

    private var footShown: String? = null

    /** ¿Entra la barra de navegación? Con la barra abajo en una pantalla baja, no: el giro va en la barra ([CarBar.headTurn]). */
    private fun stripFits() = HomeDock.position(context) != HomeDock.Position.BOTTOM || (laidOut?.second ?: 0) >= STRIP_FROM_DP

    /**
     * Pie de navegación y modo básico (sin Shizuku o forzado en el teléfono, ADR 0009): sin él la barra muestra solo las
     * Headapps (las dibuja Headlink) y un botón que explica qué hay.
     */
    private fun refreshDock() {
        val basic = CarBar.basicText(context)
        val strip = shownTurn != null && stripFits()
        if (railNavLaid != strip) relayout()
        val key = "$basic|$strip"
        if (key == footShown) return
        footShown = key
        navStrip.visibility = if (strip) VISIBLE else GONE
        stripButtons.visibility = if (basic.isEmpty()) VISIBLE else GONE
        railView.setBasic(basic)
    }

    // ---- Barra del inicio (HomeDock) ----

    /**
     * La misma barra que la de las apps ([CarBar], maqueta `barra-auto`), con los
     * mismos botones en el mismo lugar. La hora, el tema y editar van en la barra de arriba.
     */
    private fun railDock() = CarBar(context, this, inApps = false, listener = object : CarBar.Listener {
        override fun onApp(pkg: String, component: String) = openDockApp(component)
        override fun onHome() = closeHeadApp() // ya en el inicio: vuelve a los widgets
        override fun onVoice() = onMode("voice")
        override fun onAction(action: CarBar.Action) = onMode(when (action) {
            CarBar.Action.ALL_APPS -> "Apps"
            CarBar.Action.SPLIT -> "split"
            CarBar.Action.MIRROR -> "mirror"
            CarBar.Action.CLOSE_APPS -> "closeall"
        })
        override fun onHint(text: String) = showToast(text)
        override fun onDragStart() = startDockDrag()
        override fun onDragMove(dx: Float, dy: Float, rawX: Float, rawY: Float) = moveDockDrag(dx, dy, rawX, rawY)
        override fun onDragEnd(dx: Float, dy: Float, rawX: Float, rawY: Float, cancel: Boolean) = endDockDrag(rawX, rawY, cancel)
    })

    private fun closeMore() = railView.closeMore()

    /** Apps del riel: las abiertas detrás del inicio llevan su raya tenue (tocarlas vuelve todo como estaba). */
    private fun refreshRailApps() {
        railView.setState(emptySet(), CarBar.kept)
        railView.refresh()
    }

    /** Vuelve a repartir el inicio con lo elegido en [HomeDock] (cambio en el teléfono, arrastre o navegación). */
    private fun relayout(enter: Boolean = false) {
        closeMore()
        val (w, h) = laidOut ?: return
        applySize(w, h, animate = true)
        if (!enter) return
        // La barra entra deslizándose desde su borde.
        when (HomeDock.position(context)) {
            HomeDock.Position.LEFT -> railView.translationX = -dp(RAIL_DP).toFloat()
            HomeDock.Position.RIGHT -> railView.translationX = dp(RAIL_DP).toFloat()
            HomeDock.Position.BOTTOM -> railView.translationY = dp(BAR_ROW_DP).toFloat()
        }
        railView.animate().translationX(0f).translationY(0f).setDuration(WidgetBoard.ANIM_MS).start()
        topBarView.alpha = 0f
        topBarView.animate().alpha(1f).setDuration(WidgetBoard.ANIM_MS).start()
    }

    // ---- Arrastrar la barra (al otro costado o abajo) ----

    private var dragTarget: HomeDock.Position? = null

    private fun startDockDrag() {
        closeMore()
        railView.animate().cancel()
        railView.elevation = dp(16).toFloat()
        railView.alpha = 0.92f
        dragTarget = null
    }

    private fun moveDockDrag(dx: Float, dy: Float, rawX: Float, rawY: Float) {
        railView.translationX = dx
        railView.translationY = dy
        val target = dockTargetAt(rawX, rawY)
        if (target == dragTarget) return
        dragTarget = target
        val lp = dropZone.layoutParams as LayoutParams
        val m = dp(6)
        val row = target == HomeDock.Position.BOTTOM
        lp.leftMargin = m + if (target == HomeDock.Position.RIGHT) width - dp(RAIL_DP) else 0
        lp.topMargin = m + if (row) height - dp(BAR_ROW_DP) else 0
        lp.width = (if (row) width else dp(RAIL_DP)) - 2 * m
        lp.height = (if (row) dp(BAR_ROW_DP) else height) - 2 * m
        dropZone.layoutParams = lp
        if (dropZone.visibility != VISIBLE) {
            dropZone.visibility = VISIBLE
            dropZone.alpha = 0f
            dropZone.animate().alpha(1f).setDuration(120).start()
        }
    }

    private fun endDockDrag(rawX: Float, rawY: Float, cancel: Boolean) {
        dropZone.visibility = GONE
        val current = HomeDock.position(context)
        val target = if (cancel) current else dockTargetAt(rawX, rawY)
        if (target == current) {
            railView.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(WidgetBoard.ANIM_MS)
                .withEndAction { railView.elevation = 0f }.start()
            return
        }
        railView.translationX = 0f
        railView.translationY = 0f
        railView.alpha = 1f
        railView.elevation = 0f
        HomeDock.setPosition(context, target)
        SessionLog.log("Inicio: barra → ${target.key} (arrastrada en el auto)")
        relayout(enter = true)
    }

    private fun dockTargetAt(rawX: Float, rawY: Float): HomeDock.Position {
        val loc = IntArray(2).also { getLocationOnScreen(it) }
        return HomeDock.targetAt((rawX - loc[0]) / width.coerceAtLeast(1), (rawY - loc[1]) / height.coerceAtLeast(1), HomeDock.position(context))
    }

    /**
     * Toque en una app del riel o del dock: lo decide [CarDisplay] con las mismas reglas que en la barra de las apps
     * (si quedó abierta, vuelve todo como estaba; si no, a pantalla completa; ChatGPT en su chat de voz).
     */
    private fun openDockApp(component: String) = onMode("bar:$component")

    /**
     * Botón grande de voz en el centro, con ejemplos de órdenes debajo. Tocar en cualquier parte de la zona sirve:
     * manejando, mejor un blanco grande.
     */
    private fun micStage() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        contentDescription = context.tr(R.string.car_voice_command)
        setOnClickListener { onMode("voice") }
        val ring = FrameLayout(context).apply {
            val glow = theme.glow
            if (glow != null) addView(EnergyRing(context, glow, pulse = theme.pulseRing), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            else background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(0x33, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent))) }
            // Gel: el halo late despacio, como el botón por defecto de Aqua.
            if (theme.throb && glow == null) {
                val throb = android.animation.ObjectAnimator.ofInt(background, "alpha", 0x50, 0xFF).apply {
                    duration = 900
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    repeatMode = android.animation.ValueAnimator.REVERSE
                }
                addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) = throb.start()
                    override fun onViewDetachedFromWindow(v: View) = throb.cancel()
                })
            }
            micButton = text(64f, theme.onAccent)
            addView(micButton.apply {
                gravity = Gravity.CENTER
                background = if (theme.gel) GelDrawable(theme.accent, oval = true, stroke = theme.micStroke, strokeWidth = dp(3).toFloat())
                else GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(theme.accent)
                    theme.micStroke?.let { setStroke(dp(3), it) }
                }
                with(Icons) { setIcon(R.drawable.ic_mic, dp(76), theme.onAccent) }
                elevation = dp(6).toFloat()
            }, LayoutParams(dp(BIG_MIC_DP), dp(BIG_MIC_DP), Gravity.CENTER))
        }
        micRing = ring
        addView(ring, LinearLayout.LayoutParams(dp(BIG_MIC_DP + 36), dp(BIG_MIC_DP + 36)))
        // Con la cuadrícula de fondo (Synthwave, Headlink) las líneas cruzaban el texto: va sobre una placa oscura.
        val plate = if (theme.backdrop == HomeTheme.Backdrop.GRID || theme.backdrop == HomeTheme.Backdrop.NEON_GRID)
            Color.argb(0xB8, Color.red(theme.bgBottom), Color.green(theme.bgBottom), Color.blue(theme.bgBottom)) else null
        micTexts = LinearLayout(context)
        addView((micTexts as LinearLayout).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            plate?.let { background = rounded(it, 14f); setPadding(dp(14), 0, dp(14), dp(8)) }
            addView(text(22f, theme.fg, bold = true).apply {
                text = context.tr(R.string.car_tap_and_speak)
                gravity = Gravity.CENTER
                setPadding(0, if (plate != null) dp(6) else dp(14), 0, 0)
            })
            micExamples = text(15f, theme.muted).apply {
                text = "«Llévame a casa» · «Pon Soda Stereo» · «Abre Waze»" // voz: queda en español (ejemplos de órdenes)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), 0)
            }
            addView(micExamples)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            if (plate != null) topMargin = dp(8)
        })
    }

    // ---- Tamaño (ADR 0011) ----


    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val w = (MeasureSpec.getSize(widthMeasureSpec) / density).roundToInt()
        val h = (MeasureSpec.getSize(heightMeasureSpec) / density).roundToInt()
        if (w > 0 && h > 0 && laidOut != w to h) {
            laidOut = w to h
            applySize(w, h)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * Reparte el lienzo (`w`×`h` dp) según [HomeDock]: la barra a un costado (y la de arriba a su lado) o abajo; guiando,
     * la barra de navegación al pie si entra ([stripFits]). En el resto, la cuadrícula de widgets ([WidgetBoard],
     * ADR 0012); cada widget se adapta a su tamaño en [adaptWidget].
     */
    private fun applySize(w: Int, h: Int, animate: Boolean = false) {
        val position = HomeDock.position(context)
        val bottom = position == HomeDock.Position.BOTTOM
        val right = position == HomeDock.Position.RIGHT
        val nav = shownTurn != null && stripFits()
        val barH = if (bottom) BAR_ROW_DP else 0
        shownDock = HomeDock.key(context)
        railNavLaid = nav
        val leftInset = if (position == HomeDock.Position.LEFT) RAIL_DP else 0
        val rightInset = if (right) RAIL_DP else 0

        railView.onRight = right
        railView.headTurn = !stripFits()
        railView.inRow = bottom
        railView.layoutParams = LayoutParams(if (bottom) LayoutParams.MATCH_PARENT else dp(RAIL_DP), if (bottom) dp(BAR_ROW_DP) else LayoutParams.MATCH_PARENT,
            if (bottom) Gravity.BOTTOM else if (right) Gravity.END else Gravity.START)
        footView.visibility = if (nav) VISIBLE else GONE
        listOf(topBarView, footView).forEach { v ->
            (v.layoutParams as LayoutParams).apply { leftMargin = dp(leftInset); rightMargin = dp(rightInset) }
        }
        (footView.layoutParams as LayoutParams).bottomMargin = dp(barH)

        val fullHeight = h - TOP_DP - barH - 2 * CARD_GAP_DP
        board.setInsets(leftInset, rightInset)
        headAppArea = intArrayOf(leftInset + SIDE_DP, TOP_DP + CARD_GAP_DP, w - leftInset - rightInset - 2 * SIDE_DP, fullHeight - (if (nav) DOCK_DP else 0))
        placeHeadApp()
        board.setArea(
            leftDp = leftInset + SIDE_DP, topDp = TOP_DP + CARD_GAP_DP,
            widthDp = w - leftInset - rightInset - 2 * SIDE_DP,
            heightDp = fullHeight - (if (nav) DOCK_DP else 0),
            ratio = w.toFloat() / h,
            shapeHeightDp = fullHeight,
            animate = animate,
        )

        refreshRailApps()
        footShown = null
        refreshDock()
        requestLayout()
    }

    /** Adapta el contenido de un widget a su tamaño (`w`×`h` dp, ya sin la separación entre celdas). */
    private fun adaptWidget(kind: WidgetGrid.Kind, w: Int, h: Int) = when (kind) {
        WidgetGrid.Kind.VOICE -> adaptVoice(w, h)
        WidgetGrid.Kind.MUSIC -> adaptMusic(w, h)
        WidgetGrid.Kind.NOTIFICATIONS -> adaptNotifications(w, h)
        WidgetGrid.Kind.PLACES -> adaptPlaces(w, h)
        WidgetGrid.Kind.EVENT -> { eventSize = w to h; shownEvents = null; refreshEvent() }
        WidgetGrid.Kind.CONTACTS -> { contactsSize = w to h; shownFavorites = null; refreshContacts() }
        WidgetGrid.Kind.HEADAPPS -> { headAppsSize = w to h; shownHeadApps = null; refreshHeadApps() }
        WidgetGrid.Kind.MAP -> Unit // se adapta solo
    }

    /** Micrófono: grande y fácil de tocar; con alto, «Toca y habla» y, con más lugar, los ejemplos. */
    private fun adaptVoice(w: Int, h: Int) {
        val label = h >= 200 && w >= 150
        val examples = w >= 330 && h >= 280
        val textH = if (!label) 0 else if (examples) GRID_MIC_TEXT_DP else 56
        val mic = minOf(w * 0.62f, (h - textH) * 0.72f, MAX_MIC_DP.toFloat()).roundToInt().coerceAtLeast(40)
        (micButton.layoutParams as LayoutParams).apply { width = dp(mic); height = dp(mic) }
        with(Icons) { micButton.setIcon(R.drawable.ic_mic, dp(mic * 76 / BIG_MIC_DP), theme.onAccent) }
        val ring = mic + (mic * 0.24f).roundToInt()
        (micRing.layoutParams as LinearLayout.LayoutParams).apply { width = dp(ring); height = dp(ring) }
        micTexts.visibility = if (label) VISIBLE else GONE
        micExamples.visibility = if (examples) VISIBLE else GONE
    }

    /**
     * Música: baja (una fila: carátula, título y play chico), alta y angosta («reproduciendo ahora», carátula grande
     * arriba) o la de siempre (carátula y título arriba, barra y controles abajo).
     */
    private fun adaptMusic(w: Int, h: Int) {
        val compact = h < COMPACT_BELOW_DP
        // Ancha (la 2×2 de la Jetour): carátula grande a la izquierda, del alto de la tarjeta; título, barra y controles
        // a su derecha.
        val wide = !compact && w >= h * WIDE_MEDIA_RATIO
        val tall = !compact && !wide && h >= TALL_MEDIA_DP && w < h * 1.45f
        arrangeMedia(wide)
        val pad = if (compact) 12 else if (wide) 20 else 18
        mediaView.setPadding(dp(if (wide) 20 else 18), dp(pad), dp(if (wide) 20 else 18), dp(if (compact) 12 else if (wide) 20 else 14))
        val art = when {
            compact -> h - 24
            wide -> h - 40
            tall -> minOf(h - TALL_MEDIA_RESERVE_DP, (w * TALL_ART_OF_SIDE).roundToInt())
            // Carátula y título arriba: la carátula llena el alto que dejan la barra y los controles (sin pasar del 42 % del
            // ancho), para que no quede un hueco en el medio en las tarjetas más altas (p. ej. 2×3 en 1304×920).
            else -> minOf(h - NORMAL_MEDIA_RESERVE_DP, (w * MAX_ART_OF_SIDE).roundToInt()).coerceAtLeast(56)
        }
        progress.visibility = if (compact) GONE else VISIBLE
        mediaControls.visibility = if (compact) GONE else VISIBLE
        compactPlay.visibility = if (compact) VISIBLE else GONE
        (this.art.layoutParams as LinearLayout.LayoutParams).apply { width = dp(art); height = dp(art) }
        mediaTitle.textSize = if (wide) 24f else 20f
        mediaArtist.textSize = if (wide) 18f else 17f
        mediaTitle.gravity = if (tall) Gravity.CENTER_HORIZONTAL else Gravity.START
        mediaArtist.gravity = mediaTitle.gravity
        // Angosta: el título puede ir en dos líneas en vez de cortarse en «Nada en re…».
        mediaTitle.maxLines = if (!compact && (tall || w < STACK_BELOW_DP)) 2 else 1
        if (wide) { mediaTexts.setPadding(0, 0, 0, 0); return }
        val header = mediaHeader
        header.orientation = if (tall) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        header.gravity = if (tall) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        (header.layoutParams as LinearLayout.LayoutParams).height = if (tall) LayoutParams.WRAP_CONTENT else dp(art)
        mediaTexts.layoutParams = if (tall) LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
            else LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        mediaTexts.setPadding(if (tall) 0 else dp(14), 0, 0, 0)
    }

    /** Reordena la tarjeta de música entre la forma ancha (dos columnas) y las demás (carátula y título arriba). */
    private fun arrangeMedia(wide: Boolean) {
        if (mediaWide == wide) return
        mediaWide = wide
        listOf(art, mediaTexts, compactPlay, mediaHeader, mediaSpacer, progress, mediaControls, mediaRight)
            .forEach { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        if (wide) {
            mediaView.orientation = LinearLayout.HORIZONTAL
            mediaView.gravity = Gravity.CENTER_VERTICAL
            mediaView.addView(art, LinearLayout.LayoutParams(dp(ART_DP), dp(ART_DP)))
            mediaRight.addView(mediaTexts, LinearLayout.LayoutParams(match, wrap))
            mediaRight.addView(mediaSpacer, LinearLayout.LayoutParams(1, 0, 1f))
            mediaRight.addView(progress, LinearLayout.LayoutParams(match, dp(4)))
            mediaRight.addView(mediaControls, LinearLayout.LayoutParams(match, dp(PLAY_DP)).apply { topMargin = dp(12) })
            mediaView.addView(mediaRight, LinearLayout.LayoutParams(0, match, 1f).apply { marginStart = dp(22) })
        } else {
            mediaView.orientation = LinearLayout.VERTICAL
            mediaView.gravity = Gravity.NO_GRAVITY
            mediaHeader.addView(art, LinearLayout.LayoutParams(dp(ART_DP), dp(ART_DP)))
            mediaHeader.addView(mediaTexts, LinearLayout.LayoutParams(0, match, 1f))
            mediaHeader.addView(compactPlay, LinearLayout.LayoutParams(dp(PLAY_DP), dp(PLAY_DP)).apply { marginStart = dp(10) })
            mediaView.addView(mediaHeader, LinearLayout.LayoutParams(match, dp(ART_DP)))
            mediaView.addView(mediaSpacer, LinearLayout.LayoutParams(1, 0, 1f))
            mediaView.addView(progress, LinearLayout.LayoutParams(match, dp(4)))
            mediaView.addView(mediaControls, LinearLayout.LayoutParams(match, dp(PLAY_DP)).apply { topMargin = dp(10) })
        }
    }

    /** Notificaciones: tantas como entren; en el widget bajo, una sola y sin encabezado. */
    private fun adaptNotifications(w: Int, h: Int) {
        val compact = h < COMPACT_BELOW_DP
        notifHeader.visibility = if (compact) GONE else VISIBLE
        sideView.setPadding(dp(18), dp(if (compact) 8 else 18), dp(18), dp(if (compact) 8 else 14))
        val rows = if (compact) 1 else ((h - 32 - NOTIF_HEADER_DP) / NOTIF_ROW_DP).coerceIn(1, CarNotifications.MAX)
        if (rows != notifRows) { notifRows = rows; shownNotifs = null; notifList.removeAllViews() }
        // Tarjeta angosta: «NOTIFICACIONES» y «Leer al llegar» más chicos para que entren los dos.
        val narrow = w < STACK_BELOW_DP
        notifTitle.textSize = if (narrow) 12f else if (theme.font != null) 13f else 14f
        notifTitle.letterSpacing = if (narrow || theme.font != null) 0f else 0.08f
        autoReadLabel.textSize = if (narrow) 12f else 14f
    }

    /**
     * Accesos (o, guiando, las opciones de navegación): en fila si el widget es ancho, en columna si es alto; con
     * menos lugar quedan Casa e «Ir a…», o solo «Ir a…». En botones angostos, el ícono va sobre el texto.
     */
    private fun adaptPlaces(w: Int, h: Int) {
        val row = w >= h * 1.6f
        // 105 dp por botón: en las 16:9 (2 celdas ≈ 356 dp) entran Casa, Trabajo e «Ir a…» con el ícono arriba.
        val fit = (if (row) (w - 24) / PLACE_MIN_DP else (h - 24) / 64).coerceIn(1, 3)
        val stacked = row && (w - 24 - (fit - 1) * 10) / fit < 140
        val card = shortcutsView as LinearLayout
        card.orientation = if (row) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        placesSize = w to h
        listOf(shortcutsRow, navButtons).forEach { group ->
            group.orientation = if (row) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            group.layoutParams = if (row) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            for (i in 0 until group.childCount) {
                val b = group.getChildAt(i)
                b.layoutParams = (if (row) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)).apply {
                    if (i > 0) { if (row) marginStart = dp(10) else topMargin = dp(10) }
                }
            }
        }
        // Casa (0), Trabajo (1), «Ir a…» (2): con dos lugares se va Trabajo; con uno, solo «Ir a…».
        for (i in 0 until shortcutsRow.childCount) {
            shortcutsRow.getChildAt(i).visibility = when {
                fit >= 3 -> VISIBLE
                fit == 2 -> if (i == 1) GONE else VISIBLE
                else -> if (i == 2) VISIBLE else GONE
            }
            val pill = shortcutsRow.getChildAt(i) as LinearLayout
            pill.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            val iconSize = dp(if (stacked) 26 else 24)
            pill.getChildAt(0).layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                if (stacked) bottomMargin = dp(6) else marginEnd = dp(8)
            }
            pill.getChildAt(1).layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        // El primero visible no lleva margen.
        val firstShown = (0 until shortcutsRow.childCount).firstOrNull { shortcutsRow.getChildAt(it).visibility == VISIBLE }
        firstShown?.let { (shortcutsRow.getChildAt(it).layoutParams as LinearLayout.LayoutParams).apply { marginStart = 0; topMargin = 0 } }
        adaptNavButtons()
    }

    private var placesSize = 0 to 0

    private fun showNavExit(on: Boolean) {
        if ((navExit.visibility == VISIBLE) == on) return
        navExit.visibility = if (on) VISIBLE else GONE
        adaptNavButtons()
    }

    /**
     * Voz, «Ir a…» y Salir según el lugar que le toca a cada uno: texto al lado del ícono, debajo, o solo el ícono
     * centrado (en una celda no entran los tres textos). En columna solo si cada botón queda con alto para tocarlo.
     */
    private fun adaptNavButtons() {
        val (w, h) = placesSize
        if (w == 0) return
        val shown = (0 until navButtons.childCount).map { navButtons.getChildAt(it) }.filter { it.visibility != GONE }
        fun each(total: Int, gap: Int) = (total - 24 - (shown.size - 1) * gap) / shown.size
        val row = w >= h * 1.6f || each(h, 10) < NAV_TOUCH_DP
        val gap = if (row && each(w, 10) < NAV_NARROW_DP) 6 else 10
        val bw = if (row) each(w, gap) else w - 24
        val bh = if (row) h - 24 else each(h, gap)
        // El texto más largo decide por los tres (cambia con el idioma y con «Voz» silenciada).
        val label = shown.maxOf { ((it as LinearLayout).getChildAt(1) as TextView).run { paint.measureText(text.toString()) } } / resources.displayMetrics.density
        val beside = bw >= label + 26 + 8 + 2 * 8
        val below = !beside && bw >= label + 2 * 2 && bh >= NAV_STACKED_H_DP
        navButtons.orientation = if (row) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        shown.forEachIndexed { i, view ->
            view.layoutParams = (if (row) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)).apply {
                if (i > 0) { if (row) marginStart = dp(gap) else topMargin = dp(gap) }
            }
            val button = view as LinearLayout
            button.orientation = if (below) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            val side = if (beside) dp(8) else dp(2)
            button.setPadding(side, 0, side, 0)
            button.getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                if (beside) marginEnd = dp(8) else if (below) bottomMargin = dp(6)
            }
            button.getChildAt(1).apply {
                visibility = if (beside || below) VISIBLE else GONE
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
        }
    }

    // ---- Próxima cita (ADR 0012) ----

    /**
     * Widget «Próxima cita»: la cita más próxima del calendario del teléfono ([CarEvents]) con «Ir» a su dirección.
     * Su forma depende del tamaño: 1×1 (hora y título), bajo (hora, título y lugar en una fila), angosto y alto, o
     * tarjeta (título, horario, lugar y, con alto, las siguientes). Tocarla abre el calendario.
     */
    private fun eventCard() = card().apply {
        setOnClickListener { onMode("calendar") }
    }

    /** Lee el calendario cada [EVENTS_EVERY_MS] y rehace el widget si cambió algo (también la cuenta «en 25 min»). */
    private fun refreshEvent() {
        val now = System.currentTimeMillis()
        if (now - eventsLoadedAt > EVENTS_EVERY_MS) {
            eventsLoadedAt = now
            events = CarEvents.upcoming(context)
        }
        val key = events to CarEvents.allowed(context)
        val minuteChanged = eventView.tag != now / 60_000
        if (key == shownEvents && !minuteChanged) return
        shownEvents = key
        eventView.tag = now / 60_000
        buildEvent(now)
    }

    private fun buildEvent(now: Long) {
        val (w, h) = eventSize
        if (w == 0) return
        val v = eventView
        v.removeAllViews()
        v.gravity = Gravity.NO_GRAVITY
        val e = events.firstOrNull()
        val compact = h < COMPACT_BELOW_DP
        val tight = h < 72 // guiando, con la barra de navegación al pie: hora y «en 25 min» apenas entran
        v.setPadding(dp(18), dp(if (tight) 4 else if (compact) 10 else 16), dp(18), dp(if (tight) 4 else if (compact) 10 else 14))
        if (e == null) {
            v.gravity = Gravity.CENTER_VERTICAL
            v.orientation = LinearLayout.HORIZONTAL
            v.addView(View(context).apply { with(Icons) { setIcon(R.drawable.ic_event, dp(26), theme.muted) } },
                LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(12) })
            v.addView(text(16f, theme.muted).apply {
                text = context.tr(if (CarEvents.allowed(context)) R.string.car_event_none else R.string.car_event_no_access)
                maxLines = 2
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            return
        }
        val title = e.title.ifEmpty { context.tr(R.string.car_event_untitled) }
        val start = clockFormat.format(Date(e.begin))
        val whenText = untilText(e, now)
        val accentText = Color.argb(0xFF, Color.red(theme.accent).coerceAtLeast(0x8A), Color.green(theme.accent).coerceAtLeast(0xB4), 0xF8)
        val go = e.location.isNotEmpty()
        when {
            w < 260 && h < COMPACT_BELOW_DP -> { // 1×1: cuánto falta, hora y título
                v.orientation = LinearLayout.VERTICAL
                v.gravity = Gravity.CENTER_VERTICAL
                v.addView(text(13f, accentText, bold = true).apply { text = whenText; maxLines = 1 })
                v.addView(text(26f, theme.fg, bold = true).apply { text = start; maxLines = 1 })
                v.addView(text(14f, theme.muted).apply { text = title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            }
            compact -> { // bajo: hora | título y lugar | Ir
                v.orientation = LinearLayout.HORIZONTAL
                v.gravity = Gravity.CENTER_VERTICAL
                v.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(text(if (tight) 22f else 26f, theme.fg, bold = true).apply { text = start; maxLines = 1; gravity = Gravity.CENTER_HORIZONTAL })
                    addView(text(14f, accentText, bold = true).apply { text = whenText; maxLines = 1; gravity = Gravity.CENTER_HORIZONTAL })
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(14) })
                v.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(18f, theme.fg, bold = true).apply { text = title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    if (e.location.isNotEmpty()) addView(text(14f, theme.muted).apply { text = e.location; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (go && w >= 300) v.addView(goButton(e, label = false), LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(10) })
            }
            w < 260 -> { // angosto y alto
                v.orientation = LinearLayout.VERTICAL
                v.addView(caption(context.tr(R.string.car_widget_event)))
                v.addView(text(30f, theme.fg, bold = true).apply { text = start; maxLines = 1 }, wrap(top = 6))
                v.addView(text(13f, accentText, bold = true).apply { text = whenText; maxLines = 1 })
                v.addView(text(18f, theme.fg, bold = true).apply { text = title; maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END }, wrap(top = 8))
                if (h > 330 && e.location.isNotEmpty()) v.addView(text(14f, theme.muted).apply { text = e.location; maxLines = 2 }, wrap(top = 6))
                v.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
                if (go) v.addView(goButton(e, label = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
            }
            else -> { // tarjeta
                v.orientation = LinearLayout.VERTICAL
                v.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(caption(context.tr(R.string.car_widget_event)), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(text(13f, accentText, bold = true).apply {
                        text = whenText
                        background = rounded(Color.argb(0x2E, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)), 12f)
                        setPadding(dp(10), dp(3), dp(10), dp(3))
                    })
                })
                v.addView(text(22f, theme.fg, bold = true).apply { text = title; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, wrap(top = 8))
                // Horario y lugar con «Ir» a su derecha (no en una fila aparte abajo: en 2×2 cortaba el lugar).
                v.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(iconLine(R.drawable.ic_schedule, "$start – ${clockFormat.format(Date(e.end))}"))
                        if (e.location.isNotEmpty()) addView(iconLine(R.drawable.ic_location_on, e.location), wrap(top = 4))
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    if (go) addView(goButton(e, label = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(12) })
                }, wrap(top = 8))
                v.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
                eventFooter(v, h, now)
            }
        }
    }

    /**
     * Pie de la tarjeta de citas, tras una raya: las siguientes (una; dos con ≥ 420 dp de alto, una más con ≥ 300) o,
     * si no hay más, «No hay más citas hoy». Así el widget no queda vacío abajo. Si no entra (título en dos líneas en
     * una tarjeta baja), se quita después de medir.
     */
    private fun eventFooter(v: LinearLayout, h: Int, now: Long) {
        val later = events.drop(1).take(if (h >= 420) 2 else 1)
        // [CarEvents.upcoming] trae hasta 3: con 3 puede haber más que no se leyeron.
        val noMore = later.size == events.size - 1 && events.size < CarEvents.DEFAULT_MAX
        if (later.isEmpty() && !noMore) return
        val footer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        footer.addView(View(context).apply {
            setBackgroundColor(Color.argb(0x33, Color.red(theme.muted), Color.green(theme.muted), Color.blue(theme.muted)))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { bottomMargin = dp(6) })
        val today = java.util.Calendar.getInstance().apply { timeInMillis = now }.get(java.util.Calendar.DAY_OF_YEAR)
        later.forEachIndexed { i, x ->
            val time = clockFormat.format(Date(x.begin))
            val otherDay = java.util.Calendar.getInstance().apply { timeInMillis = x.begin }.get(java.util.Calendar.DAY_OF_YEAR) != today
            footer.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(text(15f, theme.fg, bold = true).apply { text = if (otherDay) context.tr(R.string.car_event_tomorrow, time) else time; maxLines = 1 },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
                addView(text(15f, theme.muted).apply { text = x.title.ifEmpty { context.tr(R.string.car_event_untitled) }; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            }, wrap(top = if (i > 0) 4 else 0))
        }
        if (noMore) footer.addView(text(14f, theme.muted).apply { text = context.tr(R.string.car_event_no_more); maxLines = 1 }, wrap(top = if (later.isEmpty()) 0 else 4))
        v.addView(footer, wrap(top = 6))
        footer.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(f: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                f.removeOnLayoutChangeListener(this)
                if (b > v.height - v.paddingBottom) f.post { f.visibility = View.GONE }
            }
        })
    }

    /** «Ahora», «en 25 min», «en 3 h». */
    private fun untilText(e: CarEvents.Event, now: Long): String {
        val min = (e.begin - now) / 60_000
        return when {
            min <= 0 -> context.tr(R.string.car_event_now)
            min < 60 -> context.tr(R.string.car_event_in_min, min.toInt())
            else -> context.tr(R.string.car_event_in_hours, (min / 60).toInt())
        }
    }

    private fun goButton(e: CarEvents.Event, label: Boolean) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = if (theme.gel) GelDrawable(theme.accent, radius = dp(26).toFloat() * theme.cornerScale) else rounded(theme.accent, 26f)
        contentDescription = context.tr(R.string.car_event_go)
        if (label) setPadding(dp(16), 0, dp(20), 0)
        setOnClickListener { onMode("navto:${e.location}\n${e.title}") }
        addView(View(context).apply { with(Icons) { setIcon(R.drawable.ic_assistant_direction, dp(24), theme.onAccent) } }, LinearLayout.LayoutParams(dp(24), dp(24)))
        if (label) addView(text(17f, theme.onAccent, bold = true).apply { text = context.tr(R.string.car_event_go) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
    }

    private fun caption(label: String) = text(12f, theme.muted, bold = true).apply {
        text = label.uppercase(uiLocale)
        letterSpacing = if (theme.font != null) 0f else 0.08f
        maxLines = 1
    }

    private fun iconLine(icon: Int, label: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(View(context).apply { with(Icons) { setIcon(icon, dp(18), theme.muted) } }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) })
        addView(text(15f, theme.muted).apply { text = label; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
    }

    private fun wrap(top: Int = 0) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    // ---- Headapps (ADR 0014) ----

    /**
     * Widget «Headapps»: las activadas, a un toque. Donde entra se ve lo último de cada una, y entonces tocarla además lo
     * sigue ([HeadApp.resume]); si solo se ve el nombre, la abre.
     */
    private fun refreshHeadApps() {
        val (w, h) = headAppsSize
        if (w == 0 || !headAppsView.isShown) return
        val enabled = HeadApps.enabled(context)
        val pad = if (h < COMPACT_BELOW_DP) 8 else 14
        val fit = HeadAppTiles.fit(w - 2 * pad, h - 2 * pad, enabled.size)
        val list = enabled.map { it to if (fit.detail) it.last(context) else null }
        if (list == shownHeadApps) return
        shownHeadApps = list
        val v = headAppsView
        v.removeAllViews()
        v.orientation = if (fit.list) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        v.gravity = Gravity.CENTER
        v.setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        if (list.isEmpty()) v.addView(text(15f, theme.muted).apply {
            text = context.tr(R.string.car_headapps_none)
            gravity = Gravity.CENTER
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        list.forEach { (app, last) ->
            v.addView(headAppTile(app, last, fit), if (fit.list) LinearLayout.LayoutParams(match, 0, 1f) else LinearLayout.LayoutParams(0, match, 1f))
        }
    }

    private fun headAppTile(app: HeadApp, last: String?, fit: HeadAppTiles.Layout) = LinearLayout(context).apply {
        val name = context.tr(app.label)
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        orientation = if (fit.beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = if (fit.beside) Gravity.CENTER_VERTICAL else Gravity.CENTER
        if (fit.beside) setPadding(dp(6), 0, dp(6), 0)
        contentDescription = listOfNotNull(name, last).joinToString(", ")
        setOnClickListener {
            openDockApp(app.component)
            if (last != null) app.resume(context)
        }
        addView(icon(app.pkg, fit.icon))
        if (!fit.name) return@apply
        fun line(size: Float, color: Int, bold: Boolean, value: String) = text(size, color, bold).apply {
            text = value
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (!fit.beside) gravity = Gravity.CENTER
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(line(if (fit.beside) 18f else 15f, theme.fg, true, name))
            // Bajo el ícono, la línea va aunque esté vacía: así los íconos quedan a la misma altura.
            if (last != null || fit.detail && !fit.beside) addView(line(14f, theme.muted, false, last.orEmpty()))
        }, if (fit.beside) LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = dp(12) }
            else LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(4) })
    }

    // ---- Contactos favoritos (ADR 0012) ----

    /**
     * Widget «Contactos favoritos»: los marcados con estrella en el teléfono ([Contacts.favorites]); tocar una cara
     * dos veces llama. Solo trabaja si está en el inicio ([contactsSize]); contactos y fotos se leen fuera del hilo principal.
     */
    private fun refreshContacts() {
        if (contactsSize.first == 0 || !contactsView.isShown) return
        val allowed = Contacts.allowed(context)
        val now = System.currentTimeMillis()
        val justAllowed = allowed && shownFavorites?.second == false
        if (allowed && (justAllowed || now - favoritesLoadedAt > FAVORITES_EVERY_MS)) {
            favoritesLoadedAt = now
            loadFavorites()
        }
        // Sin permiso no hay nada que esperar; con permiso, vacío hasta la primera lectura.
        val list = if (allowed) favorites ?: return else emptyList()
        if (shownFavorites == list to allowed) return
        shownFavorites = list to allowed
        buildContacts(list, allowed)
    }

    private fun loadFavorites() {
        val known = favoritePhotos
        val size = dp(ContactTiles.MAX_FACE_DP)
        Thread({
            val list = Contacts.favorites(context, MAX_FAVORITES)
            val photos = list.mapNotNull { it.photo }.distinct()
                .mapNotNull { uri -> (known[uri] ?: Contacts.photo(context, uri, size))?.let { uri to it } }.toMap()
            handler.post {
                favorites = list
                favoritePhotos = photos
                refreshContacts()
            }
        }, "favoritos").start()
    }

    private fun buildContacts(list: List<Contacts.Favorite>, allowed: Boolean) {
        val (w, h) = contactsSize
        val v = contactsView
        v.removeAllViews()
        if (list.isEmpty()) {
            v.orientation = LinearLayout.HORIZONTAL
            v.gravity = Gravity.CENTER_VERTICAL
            v.setPadding(dp(18), dp(10), dp(18), dp(10))
            v.addView(View(context).apply { with(Icons) { setIcon(R.drawable.ic_star, dp(26), theme.muted) } },
                LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(12) })
            v.addView(text(if (w < 260) 14f else 16f, theme.muted).apply {
                text = context.tr(if (allowed) R.string.car_contacts_none else R.string.car_contacts_no_access)
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            return
        }
        val pad = if (h < COMPACT_BELOW_DP) 8 else 14
        v.orientation = LinearLayout.VERTICAL
        v.gravity = Gravity.NO_GRAVITY
        v.setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        val tiles = ContactTiles.fit(w - 2 * pad, h - 2 * pad, list.size)
        val shown = list.take(tiles.capacity)
        val names = ContactTiles.shortNames(shown.map { it.name })
        shown.zip(names).chunked(tiles.cols).forEach { row ->
            v.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                row.forEach { (contact, name) ->
                    addView(contactTile(contact, name, tiles.face), LinearLayout.LayoutParams(dp((w - 2 * pad) / tiles.cols), LinearLayout.LayoutParams.MATCH_PARENT))
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    /** Primer toque en una cara (o `null` para volver atrás): se ve el teléfono en vez de la cara hasta el segundo. */
    private fun armFavorite(contact: Contacts.Favorite?) {
        handler.removeCallbacks(disarmFavorite)
        armedFavorite = contact?.id
        shownFavorites = null
        refreshContacts()
        if (contact == null) return
        showToast(context.tr(R.string.car_contacts_confirm, contact.name))
        handler.postDelayed(disarmFavorite, CONFIRM_CALL_MS)
    }

    /** Cara redonda (foto o inicial) y nombre; toda la zona se puede tocar. Llama al segundo toque ([armFavorite]). */
    private fun contactTile(contact: Contacts.Favorite, name: String, face: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        contentDescription = context.tr(R.string.car_contacts_call, contact.name)
        val armed = contact.id == armedFavorite
        setOnClickListener {
            if (armed) { armFavorite(null); onMode("call:${contact.number}\n${contact.name}") } else armFavorite(contact)
        }
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (armed) theme.accent else theme.cardDim)
        }
        val photo = contact.photo?.let { favoritePhotos[it] }
        val initial = ContactTiles.initial(contact.name)
        addView(when {
            armed -> View(context).apply {
                background = circle
                with(Icons) { setIcon(R.drawable.ic_call, dp(face / 2), theme.onAccent) }
            }
            photo != null -> ImageView(context).apply {
                colorFilter = monoFilter
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = circle
                clipToOutline = true
                setImageBitmap(photo)
            }
            initial.isEmpty() -> View(context).apply {
                background = circle
                with(Icons) { setIcon(R.drawable.ic_call, dp(face / 2), theme.fg) }
            }
            else -> text(face * 0.42f, theme.fg, bold = true).apply {
                background = circle
                gravity = Gravity.CENTER
                includeFontPadding = false
                text = initial
            }
        }, LinearLayout.LayoutParams(dp(face), dp(face)))
        addView(text(14f, theme.fg).apply {
            text = name
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(4), dp(4), dp(4), 0)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ContactTiles.NAME_DP)))
    }

    /** Ubica una sección del inicio (medidas en dp). */
    private fun place(view: View, gravity: Int, width: Int = LayoutParams.MATCH_PARENT, height: Int, top: Int, left: Int = 0, right: Int = 0) {
        (view.layoutParams as LayoutParams).let {
            it.gravity = gravity
            it.width = if (width == LayoutParams.MATCH_PARENT) width else dp(width)
            it.height = dp(height)
            it.topMargin = dp(top); it.leftMargin = dp(left); it.rightMargin = dp(right)
            it.marginStart = dp(left); it.marginEnd = dp(right)
        }
    }

    /** Ancho de la zona de apps del dock para `slots` apps (y el separador entre fijadas y recientes). */
    // ---- Estado ----

    fun showHome() {
        SessionLog.log("Dashboard: inicio")
        closeHeadApp()
    }

    fun toast(message: String) = showToast(message)

    /** Muestra el panel de voz con `text` (lo que se va entendiendo), o lo oculta con `null`. */
    fun voice(text: String?, hint: String? = null) {
        if (text == null) {
            pulse.cancel()
            voiceMic.scaleX = 1f; voiceMic.scaleY = 1f
            voicePanel.visibility = GONE
            return
        }
        voiceText.text = text
        if (hint != null) voiceHint.text = hint
        if (voicePanel.visibility != VISIBLE) {
            voiceHint.text = hint ?: if (text == VoiceCommand.DEST_PROMPT) DEST_HINT else if (text == context.tr(R.string.car_music_ask)) "" else COMMAND_HINT
            voicePanel.visibility = VISIBLE
            pulse.start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.post(tick)
        // Se recreó al elegir un tema en el panel: se reabre tal cual para seguir probando.
        if (ThemeDrawer.keepOpen) {
            ThemeDrawer.keepOpen = false
            themeDrawer.open(animate = false)
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    private var lastArt: android.graphics.Bitmap? = null

    private fun refresh() {
        if (HomeTheme.current(context) != theme || AppLocale.chosen(context) != language) return onThemeChange()
        if ((headApp?.tag as? HeadApp)?.let { !HeadApps.enabled(context, it) } == true) closeHeadApp()
        val now = Date()
        clock.text = clockFormat.format(now)
        (faceClock as? ClockFace)?.text = clockFormat.format(now)
        dateLabel.text = dateFormat.format(now)
        val level = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        battery.text = if (level >= 0) "$level%" else ""
        refreshRailApps()
        // Se cambió en el teléfono: el dock pasa a su lugar nuevo con animación.
        if (shownDock != null && HomeDock.key(context) != shownDock) relayout(enter = true)
        connection.text = when {
            StreamStats.transport.startsWith("Wi") -> "Wi‑Fi"
            StreamStats.transport == "USB" -> "USB"
            else -> ""
        }
        refreshNotifications()
        refreshDock()
        refreshEvent()
        refreshContacts()
        refreshHeadApps()
        board.tick()

        val media = MediaControl.current(context)
        when {
            media == null && !MediaControl.hasAccess(context) && MusicApps.chosen(context) == null -> {
                mediaTitle.text = context.tr(R.string.car_no_media_access)
                mediaArtist.text = context.tr(R.string.car_media_access_hint)
            }
            media == null -> {
                mediaTitle.text = context.tr(R.string.car_nothing_playing)
                mediaArtist.text = ""
            }
            else -> {
                mediaTitle.text = media.title
                mediaArtist.text = listOfNotNull(media.artist?.takeIf { it.isNotBlank() }, media.app).joinToString(" · ")
            }
        }
        val pkg = media?.packageName
        if (pkg != mediaPackage) {
            mediaPackage = pkg
            lastArt = null
            art.setImageDrawable(null)
        }
        setPlaying(media?.playing == true)
        mediaView.visibility = if (tvWidget.tick(other = media?.playing == true || RadioStations.playing)) INVISIBLE else VISIBLE
        progress.progress = ((media?.progress ?: 0f) * 1000).toInt()
        val bmp = media?.art
        if (bmp !== lastArt || (bmp == null && art.drawable == null && pkg != null)) {
            lastArt = bmp
            // Sin carátula, el ícono de la app que suena (centrado, no recortado).
            if (bmp != null) {
                art.scaleType = ImageView.ScaleType.CENTER_CROP
                art.setPadding(0, 0, 0, 0)
                art.setImageBitmap(bmp)
            } else {
                art.scaleType = ImageView.ScaleType.FIT_CENTER
                art.setPadding(dp(18), dp(18), dp(18), dp(18))
                art.setImageDrawable(pkg?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() })
            }
        }
    }

    private fun showToast(message: String) {
        toast.text = message
        toast.visibility = VISIBLE
        handler.removeCallbacks(hideToast)
        // Avisos largos (p. ej. el del modo básico) duran más: que alcance a leerse.
        handler.postDelayed(hideToast, (TOAST_MIN_MS + message.length * TOAST_MS_PER_CHAR).coerceAtMost(TOAST_MAX_MS))
    }

    private val hideToast = Runnable { toast.visibility = GONE }

    /** «Cerrar apps» del dock de abajo: la misma confirmación que la del «Más» de la barra ([CarBar]). */
    private fun confirmCloseApps() = railView.confirmCloseApps()

    // ---- Utilidades ----


    private fun launchable(pkg: String): String? = HeadApps.launcher(context, pkg)

    private fun icon(pkg: String, sizeDp: Int) = ImageView(context).apply {
        colorFilter = monoFilter
        setImageDrawable(HeadApps.icon(context, pkg))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun card() = theme.cardView(context)

    private fun control(icon: Int, action: () -> Unit) = View(context).apply {
        with(Icons) { setIcon(icon, dp(30), theme.fg) }
        setOnClickListener { action() }
    }

    /** ▶/⏸ en un círculo del color del texto (resalta sobre la tarjeta). */
    private fun setPlaying(playing: Boolean) {
        if (playPause.tag == playing) return
        playPause.tag = playing
        with(Icons) { compactPlay.setIcon(if (playing) R.drawable.ic_pause else R.drawable.ic_play, dp(28), when {
            !theme.glass -> theme.card
            theme.dark -> theme.bgBottom
            else -> theme.onAccent
        }) }
        with(Icons) { playPause.setIcon(if (playing) R.drawable.ic_pause else R.drawable.ic_play, dp(28), when {
            !theme.glass -> theme.card
            theme.dark -> theme.bgBottom
            else -> theme.onAccent
        }) }
    }

    private fun controlParams() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)

    private fun text(sizeSp: Float, color: Int, bold: Boolean = false) = theme.textView(context, sizeSp, color, bold)

    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp * theme.cornerScale * resources.displayMetrics.density
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** Lo que tarda en aparecer una app encima. */
        private const val REST_MS = 700L
        const val DOCK_DP = 88
        const val BIG_MIC_DP = 150
        const val ART_DP = 84
        const val PLAY_DP = 48
        /** Botones redondos de la barra de arriba. */
        const val ROUND_DP = 44
        /** Ancho del riel del inicio: el de la barra de las apps ([CarBar]). */
        const val RAIL_DP = CarBar.BAR_DP
        /** Alto de la barra abajo. */
        const val BAR_ROW_DP = CarBar.ROW_DP
        /** Con la barra abajo, alto (dp) desde el que también entra la barra de navegación. */
        const val STRIP_FROM_DP = 600
        /** Ancho mínimo de cada acceso (Casa, Trabajo, «Ir a…») en el widget en fila. */
        const val PLACE_MIN_DP = 105
        /** Desde esta proporción (ancho/alto) la música usa la forma ancha. */
        const val WIDE_MEDIA_RATIO = 1.8f
        const val MEDIA_H_DP = 200
        const val NOTIF_ROW_DP = 52
        const val SWIPE_FRACTION = 0.35f
        const val SWIPE_FLING_PX_MS = 1.2f // dp por ms
        const val SWIPE_ANIM_MS = 180L
        // voz: quedan en español (ejemplos de órdenes por voz)
        const val COMMAND_HINT = "«Llévame a casa» · «Abre Spotify» · «Pon Soda Stereo» · «Lee mis mensajes» · «Siguiente»"
        const val DEST_HINT = "«El aeropuerto» · «Miraflores» · «Jockey Plaza» · «Casa»"
        const val PLACES_DP = 64
        /** Botones de navegación: alto mínimo en columna, ancho desde el que van más separados y alto para el texto debajo. */
        const val NAV_TOUCH_DP = 48
        const val NAV_NARROW_DP = 80
        const val NAV_STACKED_H_DP = 64
        const val TOP_DP = 56
        const val STAGE_DP = 480 - TOP_DP - DOCK_DP
        const val SIDE_DP = 24
        const val CARD_GAP_DP = 14
        const val GAP_DP = 8
        // Tarjetas del mismo ancho a ambos lados (simetría); la derecha muestra más texto de las notificaciones.
        const val MEDIA_DP = 370
        const val NAV_DP = 370
        /** Ancho de cada tarjeta lateral sobre el ancho útil (370 de 1216 dp en el diseño de referencia). */
        const val SIDE_FRACTION = 370f / (1280 - 2 * 24 - 2 * 8)
        const val MIN_SIDE_DP = 290
        /** Por debajo, los accesos ponen el ícono sobre el texto. */
        const val STACK_BELOW_DP = 345
        /** Del alto sobrante, cuánto se llevan los accesos (el resto, la música). */
        const val SHORTCUTS_GROW = 0.2f
        const val MAX_SHORTCUTS_H_DP = 130
        const val MAX_ART_OF_SIDE = 0.42f
        /** Alto que no es carátula en la música de siempre: márgenes, barra y controles. */
        const val NORMAL_MEDIA_RESERVE_DP = 112
        /** Desde este alto, la tarjeta de música pasa a carátula grande arriba. */
        const val TALL_MEDIA_DP = 300
        /** Alto que no es carátula en la tarjeta alta: relleno, título y artista, barra y controles. */
        const val TALL_MEDIA_RESERVE_DP = 210
        const val TALL_ART_OF_SIDE = 0.6f
        /** Por debajo de esta proporción (ancho/alto) el inicio va en cuadrícula de dos columnas: 4:3, 1304×920, verticales. */
        const val GRID_BELOW_RATIO = 1.55f
        const val GRID_SHORTCUTS_H_DP = 110
        /** Alto de la música en la cuadrícula, como parte del alto útil (el resto, notificaciones). */
        const val GRID_MEDIA_FRACTION = 0.42f
        /** «Toca y habla» y los ejemplos, debajo del micrófono. */
        const val GRID_MIC_TEXT_DP = 120
        const val NOTIF_HEADER_DP = 46
        /** Por debajo de este alto, música, notificaciones y cita usan su forma baja (una fila). */
        const val COMPACT_BELOW_DP = 150
        const val EVENTS_EVERY_MS = 30_000L
        const val FAVORITES_EVERY_MS = 60_000L
        const val MAX_FAVORITES = 10
        const val CONFIRM_CALL_MS = 4_000L
        /** El micrófono crece poco con el alto: grande ya es fácil de tocar, enorme solo tapa. */
        const val MIC_GROW = 0.15f
        const val MAX_MIC_DP = 190
        const val MIN_MIC_DP = 110
        const val MIC_OF_COLUMN = 0.55f
        val YOUTUBE = AppCatalog.YOUTUBE.first()
        const val MAPS = "com.google.android.apps.maps"
        const val WAZE = "com.waze"
        const val CHATGPT = "com.openai.chatgpt"
        const val TOAST_MAX_DP = 900
        const val TOAST_MIN_MS = 1_500L
        const val TOAST_MS_PER_CHAR = 40L
        const val TOAST_MAX_MS = 4_000L

    }
}
