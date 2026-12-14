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
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    /** Con Shizuku, guiando: el conductor cambió la barra de navegación por el dock de apps (botón «Apps»). */
    private var navDock = false
    private lateinit var stripButtons: View
    private lateinit var backToRoute: View

    // Declaradas antes del init que arma el dock.
    /** Apps de la barra ([DockApps]): fijadas y, en los lugares libres, las recientes (más tenues). */
    private val dockApps = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private var shownDockApps: List<DockApps.Item>? = null
    // Secciones que cambian de tamaño con el lienzo (applySize, ADR 0011).
    private lateinit var stage: View
    private lateinit var mediaView: View
    private lateinit var shortcutsView: View
    private lateinit var sideView: View
    private lateinit var micButton: View
    private lateinit var micRing: View
    /** Apps que caben en el dock con el ancho actual. */
    private var dockSlots = DockApps.SLOTS
    private var laidOut: Pair<Int, Int>? = null

    private val shortcutsRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        listOf(
            Triple(R.drawable.ic_home, context.tr(R.string.car_place_home)) { onMode("nav:${Places.HOME}") },
            Triple(R.drawable.ic_work, context.tr(R.string.car_place_work)) { onMode("nav:${Places.WORK}") },
            Triple(R.drawable.ic_go, context.tr(R.string.car_go_to)) { onMode("voice:dest") },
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

        // Centro: micrófono grande para dar órdenes por voz (antes, un auto 3D decorativo).
        stage = micStage()
        addView(stage, LayoutParams(LayoutParams.MATCH_PARENT, dp(STAGE_DP), Gravity.TOP).apply {
            topMargin = dp(TOP_DP); leftMargin = dp(SIDE_DP + MEDIA_DP + GAP_DP); rightMargin = dp(SIDE_DP + NAV_DP + GAP_DP)
        })

        addView(topBar(), LayoutParams(LayoutParams.MATCH_PARENT, dp(TOP_DP), Gravity.TOP))
        // Columna izquierda: música (compacta) y debajo los accesos de navegación.
        mediaView = mediaCard()
        addView(mediaView, LayoutParams(dp(MEDIA_DP), dp(MEDIA_H_DP), Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(SIDE_DP); topMargin = dp(TOP_DP + CARD_GAP_DP)
        })
        shortcutsView = shortcutsCard()
        addView(shortcutsView, LayoutParams(dp(MEDIA_DP), dp(STAGE_DP - 3 * CARD_GAP_DP - MEDIA_H_DP), Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(SIDE_DP); topMargin = dp(TOP_DP + 2 * CARD_GAP_DP + MEDIA_H_DP)
        })
        sideView = sideCard()
        addView(sideView, LayoutParams(dp(NAV_DP), dp(STAGE_DP - 2 * CARD_GAP_DP), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(SIDE_DP); topMargin = dp(TOP_DP + CARD_GAP_DP)
        })
        addView(dock(), LayoutParams(LayoutParams.MATCH_PARENT, dp(DOCK_DP), Gravity.BOTTOM))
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
        setPadding(dp(28), 0, dp(28), 0)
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
            addView(View(context).apply {
                with(Icons) { setIcon(R.drawable.ic_palette, dp(26), theme.muted) }
                contentDescription = context.tr(R.string.car_choose_theme)
                setOnClickListener { themeDrawer.open(animate = true) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
    }

    /**
     * Música, compacta: carátula (tocarla, o el título, abre en el auto la app que está sonando), título y
     * artista · app; barra fina y controles.
     */
    private fun mediaCard() = card().apply {
        val openApp = View.OnClickListener { openPlayingApp() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(art.apply { setOnClickListener(openApp) }, LinearLayout.LayoutParams(dp(ART_DP), dp(ART_DP)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, 0, 0)
                setOnClickListener(openApp)
                addView(mediaTitle)
                addView(mediaArtist, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ART_DP)))
        addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)))
        addView(LinearLayout(context).apply {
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
            addView(pill(R.drawable.ic_go, context.tr(R.string.car_go_to), accent = true) { onMode("voice:dest") },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(10) })
            navExit = pill(R.drawable.ic_close, context.tr(R.string.car_exit), accent = false) { onMode("navexit") }
            addView(navExit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(10) })
        }

    /** Botón de la guía de voz de la navegación; [refreshVoice] cambia ícono y texto según esté silenciada. */
    private fun voiceButton(label: Boolean): View {
        val icon = View(context)
        val text = text(17f, theme.fg, bold = true)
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
    }

    /** Cambia entre los accesos y las opciones de navegación, y llena la barra (cada segundo, con el resto del dashboard). */
    private fun refreshTurn() {
        val turn = CarNavigation.current
        refreshVoice()
        if (turn == shownTurn) return
        shownTurn = turn
        if (turn == null) navDock = false // la próxima ruta vuelve a mostrar la barra de navegación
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
        navExit.visibility = if (turn.exit != null) VISIBLE else GONE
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
        navExit.visibility = if (turn.exit != null) VISIBLE else GONE
    }

    /** Con Shizuku, guiando: alterna entre la barra de navegación y el dock de apps. */
    private fun showNavDock(dock: Boolean) {
        navDock = dock
        refreshDock()
    }

    /** Abre en el auto la app que está sonando (YouTube va por su modo propio, como en el dock). */
    private fun openPlayingApp() {
        val pkg = mediaPackage ?: return
        val component = launchable(pkg) ?: return showToast(context.tr(R.string.car_cannot_open_app))
        onMode(if (pkg == YOUTUBE) "YouTube" else "app:$component")
    }

    /**
     * Tarjeta derecha: notificaciones recientes del teléfono, una por app. Tocar una abre en el auto lo mismo que
     * en el teléfono (el chat de WhatsApp, el correo…); deslizarla a la izquierda o derecha la descarta.
     */
    private fun sideCard() = card().apply {
        addView(LinearLayout(context).apply {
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
                addView(icon(n.pkg, 32), LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10) })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(16f, theme.fg, bold = true).apply { text = n.title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    if (n.text.isNotEmpty()) addView(text(14f, theme.muted).apply { text = n.text; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(text(12f, theme.muted).apply { text = ago(n.time); setPadding(dp(6), 0, 0, 0) })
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
     * Dock centrado (mismo margen a cada lado): primero las acciones (Apps, Dividir, Espejo, Cerrar apps), un separador y luego las
     * apps de [DockApps] (fijadas y recientes); mantener presionada una la fija o desfija ([DockMenu]).
     */
    private fun dock() = FrameLayout(context).apply {
        setBackgroundColor(theme.dock)
        dockItems = dockItems()
        addView(dockItems, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // Color de los íconos del dock: con theme.fg (oscuro en temas claros) no se veía sobre el dock oscuro.
        basicDock = text(17f, theme.dockIcon).apply {
            gravity = Gravity.CENTER
            visibility = GONE
            setPadding(dp(24), 0, dp(24), 0)
        }
        addView(basicDock, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        navStrip = navStrip()
        addView(navStrip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // Guiando con el dock a la vista: al final, volver a la barra de navegación.
        backToRoute = pill(R.drawable.ic_directions, context.tr(R.string.car_route), accent = true) { showNavDock(false) }.apply {
            visibility = GONE
            setPadding(dp(16), 0, dp(18), 0)
        }
        addView(backToRoute, LayoutParams(LayoutParams.WRAP_CONTENT, dp(60), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(20) })
    }


    /**
     * Guiando (los dos modos): la barra de abajo muestra la indicación completa en grande y el avance en la ruta;
     * tocarla la lee en voz alta. Las opciones (voz, «Ir a…», «Salir») van en la tarjeta de accesos ([navButtons]).
     * Con Shizuku, al final: «Mapa» (abre la app de navegación en el auto) y «Apps» (cambia al dock; «Ruta» vuelve).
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
                addView(pill(R.drawable.ic_apps, context.tr(R.string.car_apps), accent = false) { showNavDock(true) }.apply { setPadding(dp(16), 0, dp(18), 0) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(60)).apply { marginStart = dp(10) })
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

    private lateinit var dockItems: View
    private lateinit var basicDock: TextView
    private var basicShown: String? = null

    /**
     * Modo básico (sin Shizuku o forzado en el teléfono, ADR 0009): las acciones y apps del dock solo funcionan en modo
     * avanzado, así que en su lugar se explica qué hay.
     */
    private fun refreshDock() {
        val basic = basicText()
        val nav = shownTurn != null
        // Guiando se ve la barra de navegación; con Shizuku el conductor puede cambiarla por el dock.
        val strip = nav && (basic.isNotEmpty() || !navDock)
        val key = "$basic|$nav|$strip"
        if (key == basicShown) return
        basicShown = key
        basicDock.text = basic
        basicDock.visibility = if (basic.isNotEmpty() && !strip) VISIBLE else GONE
        navStrip.visibility = if (strip) VISIBLE else GONE
        stripButtons.visibility = if (basic.isEmpty()) VISIBLE else GONE
        dockItems.visibility = if (basic.isEmpty() && !strip) VISIBLE else GONE
        backToRoute.visibility = if (basic.isEmpty() && nav && !strip) VISIBLE else GONE
    }

    private fun basicText() = when {
        ShizukuBridge.forcedBasic -> context.tr(R.string.car_basic_mode_notice)
        !ShizukuBridge.granted() -> context.tr(R.string.car_shizuku_inactive_notice)
        else -> ""
    }

    private fun dockItems() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(dockButton(R.drawable.ic_apps, context.tr(R.string.car_apps)) { onMode("Apps") }, dockParams())
        // Pantalla dividida: abre la última pareja usada; cada lado se cambia desde ◧/◨.
        addView(dockButton(R.drawable.ic_split, context.tr(R.string.car_split)) { onMode("split") }, dockParams())
        addView(dockButton(R.drawable.ic_mirror, context.tr(R.string.car_mirror)) { onMode("mirror") }, dockParams())
        // Cierra YouTube, Spotify, Maps… abiertas en el auto, para cuando el teléfono empieza a ir lento.
        addView(dockButton(R.drawable.ic_close_all, context.tr(R.string.car_close_apps)) { confirmCloseApps() }, dockParams())
        addView(dockSeparator(), dockSeparatorParams())
        // Ancho fijo para todas las apps posibles (y el separador entre fijadas y recientes): fijar, desfijar o una reciente nueva no corren los botones de la
        // izquierda (Apps, Dividir…), que se tocan de memoria.
        addView(dockApps, LinearLayout.LayoutParams(dockAppsWidth(DockApps.SLOTS), LinearLayout.LayoutParams.MATCH_PARENT))
        refreshDockApps()
    }

    /** Rehace las apps de la barra si cambiaron (se mira cada segundo: fijar en «Apps» o en el teléfono). */
    private fun refreshDockApps() {
        val items = DockApps.items(context).take(dockSlots)
        if (items == shownDockApps) return
        shownDockApps = items
        dockApps.removeAllViews()
        val views = items.mapNotNull { item -> dockApp(item)?.let { item to it } }
        views.forEachIndexed { i, (item, view) ->
            // Separador entre las fijadas y las recientes; sin fijadas (o sin recientes) no hace falta.
            if (i > 0 && !item.pinned && views[i - 1].first.pinned) dockApps.addView(dockSeparator(), dockSeparatorParams())
            dockApps.addView(view, dockParams())
        }
    }

    /** Raya vertical del dock: entre los botones de acción y las apps, y entre las fijadas y las recientes. */
    private fun dockSeparator() = View(context).apply {
        val lightDock = Color.luminance(theme.dock) > 0.5f
        setBackgroundColor(if (lightDock) Color.argb(0x30, 0, 0, 0) else Color.argb(0x40, 0xFF, 0xFF, 0xFF))
    }

    private fun dockSeparatorParams() = LinearLayout.LayoutParams(dp(2), dp(44)).apply { marginStart = dp(18); marginEnd = dp(18) }

    private fun dockApp(item: DockApps.Item): View? {
        val pkg = item.pkg
        val component = launchable(pkg) ?: return null
        val chatgpt = pkg == CHATGPT
        val view = if (chatgpt) {
            // ChatGPT abre directo en el chat de voz: el ícono lleva un micrófono chico para que se entienda.
            FrameLayout(context).apply {
                contentDescription = context.tr(R.string.car_chatgpt_voice)
                addView(icon(pkg, 52), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                addView(View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(theme.accent)
                        setStroke(dp(2), theme.dock or 0xFF000000.toInt())
                    }
                    with(Icons) { setIcon(R.drawable.ic_mic, dp(14), theme.onAccent) }
                }, LayoutParams(dp(24), dp(24), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, -dp(4), -dp(4)) })
                clipChildren = false
            }
        } else {
            icon(pkg, 52)
        }
        return view.apply {
            // Recientes: más tenues, para que se note que su lugar puede cambiar.
            alpha = if (item.pinned) 1f else RECENT_ALPHA
            setOnClickListener {
                onMode(when {
                    chatgpt -> "chatgpt:voice"
                    pkg == YOUTUBE -> "YouTube"
                    else -> "app:$component"
                })
            }
            setOnLongClickListener {
                DockMenu.show(this@HomeView, pkg) { refreshDockApps() }
                true
            }
        }
    }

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
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            plate?.let { background = rounded(it, 14f); setPadding(dp(14), 0, dp(14), dp(8)) }
            addView(text(22f, theme.fg, bold = true).apply {
                text = context.tr(R.string.car_tap_and_speak)
                gravity = Gravity.CENTER
                setPadding(0, if (plate != null) dp(6) else dp(14), 0, 0)
            })
            addView(text(15f, theme.muted).apply {
                text = "«Llévame a casa» · «Pon Soda Stereo» · «Abre Waze»" // voz: queda en español (ejemplos de órdenes)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), 0)
            })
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
     * Reparte el lienzo (`w`×`h` dp) entre las tres columnas, como en 1280×480 dp (el diseño de referencia, que queda
     * idéntico): las tarjetas de los lados se angostan hasta [MIN_SIDE_DP] y todo crece hacia abajo cuando hay más
     * alto (pantallas 16:9 y 4:3), en vez de dejar una franja vacía sobre el dock. Con tarjetas angostas los accesos
     * ponen el ícono sobre el texto, y el dock muestra las apps que caben.
     */
    private fun applySize(w: Int, h: Int) {
        val stageH = (h - TOP_DP - DOCK_DP).coerceAtLeast(STAGE_DP)
        val extra = stageH - STAGE_DP
        // Pantallas casi cuadradas (4:3, 1304×920) y verticales: cuadrícula de dos columnas (voz y accesos | música y
        // notificaciones) en vez de tres columnas estiradas hacia abajo.
        val grid = w.toFloat() / h < GRID_BELOW_RATIO
        val cardW: Int
        val mediaH: Int
        val shortcutsH: Int
        val sideH: Int
        val mic: Int
        if (grid) {
            cardW = (w - 2 * SIDE_DP - CARD_GAP_DP) / 2
            shortcutsH = GRID_SHORTCUTS_H_DP
            mediaH = (stageH * GRID_MEDIA_FRACTION).roundToInt().coerceAtLeast(MEDIA_H_DP)
            sideH = stageH - 3 * CARD_GAP_DP - mediaH
            val micArea = stageH - 3 * CARD_GAP_DP - shortcutsH
            mic = minOf(MAX_MIC_DP, (cardW * MIC_OF_COLUMN).roundToInt(), micArea - GRID_MIC_TEXT_DP).coerceAtLeast(MIN_MIC_DP)
            place(stage, Gravity.TOP, height = micArea, top = TOP_DP + CARD_GAP_DP, left = SIDE_DP, right = SIDE_DP + cardW + CARD_GAP_DP)
            place(shortcutsView, Gravity.TOP or Gravity.START, cardW, shortcutsH, top = TOP_DP + stageH - CARD_GAP_DP - shortcutsH, left = SIDE_DP)
            place(mediaView, Gravity.TOP or Gravity.END, cardW, mediaH, top = TOP_DP + CARD_GAP_DP, right = SIDE_DP)
            place(sideView, Gravity.TOP or Gravity.END, cardW, sideH, top = TOP_DP + 2 * CARD_GAP_DP + mediaH, right = SIDE_DP)
        } else {
            cardW = ((w - 2 * SIDE_DP - 2 * GAP_DP) * SIDE_FRACTION).roundToInt().coerceIn(MIN_SIDE_DP, MEDIA_DP)
            // Del alto sobrante, los accesos crecen poco (botones de 2 m de alto no ayudan) y el resto va a la música.
            shortcutsH = (STAGE_DP - 3 * CARD_GAP_DP - MEDIA_H_DP + extra * SHORTCUTS_GROW).roundToInt().coerceAtMost(MAX_SHORTCUTS_H_DP)
            mediaH = stageH - 3 * CARD_GAP_DP - shortcutsH
            sideH = stageH - 2 * CARD_GAP_DP
            val micCol = w - 2 * SIDE_DP - 2 * cardW - 2 * GAP_DP
            mic = minOf((BIG_MIC_DP + extra * MIC_GROW).roundToInt(), MAX_MIC_DP, (micCol * MIC_OF_COLUMN).roundToInt())
                .coerceAtLeast(MIN_MIC_DP)
            place(stage, Gravity.TOP, height = stageH, top = TOP_DP, left = SIDE_DP + cardW + GAP_DP, right = SIDE_DP + cardW + GAP_DP)
            place(mediaView, Gravity.TOP or Gravity.START, cardW, mediaH, top = TOP_DP + CARD_GAP_DP, left = SIDE_DP)
            place(shortcutsView, Gravity.TOP or Gravity.START, cardW, shortcutsH, top = TOP_DP + 2 * CARD_GAP_DP + mediaH, left = SIDE_DP)
            place(sideView, Gravity.TOP or Gravity.END, cardW, sideH, top = TOP_DP + CARD_GAP_DP, right = SIDE_DP)
        }
        val side = cardW
        // Tarjeta de música alta: carátula grande arriba y título centrado debajo, como «reproduciendo ahora»; si no,
        // carátula a la izquierda del título.
        val tall = mediaH >= TALL_MEDIA_DP
        val art = if (tall) minOf(mediaH - TALL_MEDIA_RESERVE_DP, (side * TALL_ART_OF_SIDE).roundToInt())
            else (ART_DP + (mediaH - MEDIA_H_DP) * ART_GROW).roundToInt().coerceAtMost((side * MAX_ART_OF_SIDE).roundToInt())

        (micButton.layoutParams as LayoutParams).apply { width = dp(mic); height = dp(mic) }
        with(Icons) { micButton.setIcon(R.drawable.ic_mic, dp(mic * 76 / BIG_MIC_DP), theme.onAccent) }
        (micRing.layoutParams as LinearLayout.LayoutParams).apply { width = dp(mic + 36); height = dp(mic + 36) }
        (this.art.layoutParams as LinearLayout.LayoutParams).apply { width = dp(art); height = dp(art) }
        val header = this.art.parent as LinearLayout
        header.orientation = if (tall) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        header.gravity = if (tall) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        (header.layoutParams as LinearLayout.LayoutParams).height = if (tall) LayoutParams.WRAP_CONTENT else dp(art)
        val texts = header.getChildAt(1) as LinearLayout
        texts.layoutParams = if (tall) LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
            else LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        texts.setPadding(if (tall) 0 else dp(14), 0, 0, 0)
        mediaTitle.gravity = if (tall) Gravity.CENTER_HORIZONTAL else Gravity.START
        mediaArtist.gravity = mediaTitle.gravity
        // Angosta: el título puede ir en dos líneas en vez de cortarse en «Nada en re…».
        mediaTitle.maxLines = if (tall || side < STACK_BELOW_DP) 2 else 1

        // Notificaciones: tantas como entren en la tarjeta (cabecera de ~46 dp y el relleno de la tarjeta).
        val rows = ((sideH - 32 - NOTIF_HEADER_DP) / NOTIF_ROW_DP).coerceIn(1, CarNotifications.MAX)
        if (rows != notifRows) { notifRows = rows; shownNotifs = null; notifList.removeAllViews() }
        // Tarjeta angosta: «NOTIFICACIONES» y «Leer al llegar» más chicos para que entren los dos.
        val narrow = side < STACK_BELOW_DP
        notifTitle.textSize = if (narrow) 12f else if (theme.font != null) 13f else 14f
        notifTitle.letterSpacing = if (narrow || theme.font != null) 0f else 0.08f
        autoReadLabel.textSize = if (narrow) 12f else 14f

        // Accesos: en tarjetas angostas, ícono arriba y texto abajo (si no, «Trabajo» no entra).
        val stacked = side < STACK_BELOW_DP
        for (i in 0 until shortcutsRow.childCount) {
            val pill = shortcutsRow.getChildAt(i) as LinearLayout
            pill.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            (pill.getChildAt(0).layoutParams as LinearLayout.LayoutParams).apply {
                marginEnd = if (stacked) 0 else dp(8); bottomMargin = if (stacked) dp(6) else 0
            }
        }

        // Dock: acciones fijas a la izquierda y las apps que entran en el resto.
        val free = w - DOCK_ACTIONS_DP - 2 * DOCK_EDGE_DP
        val slots = ((free - (2 + 2 * 18)) / (60 + 2 * 14)).coerceIn(1, DockApps.SLOTS)
        if (slots != dockSlots) {
            dockSlots = slots
            (dockApps.layoutParams as? LinearLayout.LayoutParams)?.width = dockAppsWidth(slots)
            shownDockApps = null
            refreshDockApps()
        }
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
    private fun dockAppsWidth(slots: Int) = slots * dp(60 + 2 * 14) + dp(2 + 2 * 18)

    // ---- Estado ----

    fun showHome() {
        SessionLog.log("Dashboard: inicio")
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
            voiceHint.text = hint ?: if (text == VoiceCommand.DEST_PROMPT) DEST_HINT else COMMAND_HINT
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
        val now = Date()
        clock.text = clockFormat.format(now)
        (faceClock as? ClockFace)?.text = clockFormat.format(now)
        dateLabel.text = dateFormat.format(now)
        refreshDockApps()
        val level = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        battery.text = if (level >= 0) "$level%" else ""
        connection.text = when {
            StreamStats.transport.startsWith("Wi") -> "Wi‑Fi"
            StreamStats.transport == "USB" -> "USB"
            else -> ""
        }
        refreshNotifications()
        refreshDock()

        val media = MediaControl.current(context)
        when {
            media == null && !MediaControl.hasAccess(context) -> {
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

    private var confirmView: View? = null
    private val dismissConfirm = Runnable { closeConfirm() }

    /**
     * «Cerrar apps» pide confirmación (para no tocarlo por error): ventana con dos botones grandes, del estilo de la
     * bolita. Tocar fuera, «Cancelar» o esperar [CONFIRM_TIMEOUT_MS] la cierra sin hacer nada.
     */
    private fun confirmCloseApps() {
        closeConfirm()
        val style = BallStyle(context, resources.displayMetrics.density)
        val panel = style.menu(listOf(listOf(
            BallStyle.Item(R.drawable.ic_close, context.tr(R.string.car_cancel)) {},
            null, // hueco entre los dos botones: que un toque desviado no confirme
            BallStyle.Item(R.drawable.ic_close_all, context.tr(R.string.car_close), accent = true) { onMode("closeall") },
        ))) { item ->
            closeConfirm()
            item.action()
        }
        panel.addView(text(20f, theme.dockIcon, bold = true).apply {
            text = context.tr(R.string.car_close_all_apps_question)
            gravity = Gravity.CENTER
        }, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(4)
        })
        panel.addView(text(14f, theme.dockIcon).apply {
            text = context.tr(R.string.car_close_all_apps_detail)
            alpha = 0.75f
            gravity = Gravity.CENTER
        }, 1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        })
        panel.setPadding(dp(28), dp(22), dp(28), dp(22))
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(0x88, 0, 0, 0))
            isClickable = true
            setOnClickListener { closeConfirm() }
            addView(panel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            alpha = 0f
        }
        panel.isClickable = true // tocar la ventana (fuera de los botones) no la cierra
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scrim.animate().alpha(1f).setDuration(BallStyle.ANIM_MS).start()
        panel.scaleX = 0.85f
        panel.scaleY = 0.85f
        panel.animate().scaleX(1f).scaleY(1f).setDuration(BallStyle.ANIM_MS)
            .setInterpolator(android.view.animation.OvershootInterpolator(0.9f)).start()
        confirmView = scrim
        handler.postDelayed(dismissConfirm, CONFIRM_TIMEOUT_MS)
    }

    private fun closeConfirm() {
        handler.removeCallbacks(dismissConfirm)
        confirmView?.let { removeView(it) }
        confirmView = null
    }

    // ---- Utilidades ----


    private fun launchable(pkg: String): String? = pm.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()

    private fun icon(pkg: String, sizeDp: Int) = ImageView(context).apply {
        colorFilter = monoFilter
        setImageDrawable(try { pm.getApplicationIcon(pkg) } catch (_: Exception) { null })
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun dockButton(icon: Int, label: String, action: () -> Unit) = text(22f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        // Gel con botones opacos (tema Gel): también de gel; con botones translúcidos (Aero), planos.
        background = if (theme.gel && Color.alpha(theme.dockButton) == 0xFF) GelDrawable(theme.dockButton, radius = dp(14).toFloat() * theme.cornerScale)
            else rounded(theme.dockButton, 14f)
        with(Icons) { setIcon(icon, dp(30), theme.dockIcon) }
        contentDescription = label
        setOnClickListener { action() }
    }

    private fun dockParams() = LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginStart = dp(14); marginEnd = dp(14) }

    private fun card() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val base = rounded(theme.card, 18f).apply {
            // Vidrio: borde fino claro y sin sombra (la sombra se vería a través de la tarjeta).
            if (theme.glass) setStroke(dp(1), theme.cardStroke ?: Color.argb(if (theme.gloss) 0x30 else 0x50, 0xFF, 0xFF, 0xFF))
        }
        // Negro piano: un reflejo que se apaga hacia la mitad de la tarjeta.
        background = if (!theme.gloss) base else android.graphics.drawable.LayerDrawable(arrayOf(base,
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(
                Color.argb(0x2A, 0xFF, 0xFF, 0xFF), Color.argb(0x0A, 0xFF, 0xFF, 0xFF), Color.TRANSPARENT, Color.TRANSPARENT,
            )).apply { cornerRadius = 18f * theme.cornerScale * resources.displayMetrics.density }))
        elevation = if (theme.glass) 0f else dp(6).toFloat()
        setPadding(dp(18), dp(18), dp(18), dp(14))
    }

    private fun control(icon: Int, action: () -> Unit) = View(context).apply {
        with(Icons) { setIcon(icon, dp(30), theme.fg) }
        setOnClickListener { action() }
    }

    /** ▶/⏸ en un círculo del color del texto (resalta sobre la tarjeta). */
    private fun setPlaying(playing: Boolean) {
        if (playPause.tag == playing) return
        playPause.tag = playing
        with(Icons) { playPause.setIcon(if (playing) R.drawable.ic_pause else R.drawable.ic_play, dp(28), when {
            !theme.glass -> theme.card
            theme.dark -> theme.bgBottom
            else -> theme.onAccent
        }) }
    }

    private fun controlParams() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)

    private fun text(sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = sizeSp
        setTextColor(color)
        val font = theme.typeface(context)
        if (font != null) typeface = font // Audiowide (Headlink): una sola variante, sin negrita
        else if (theme.mono) typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
        else if (bold) typeface = if (theme.thinFont) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT_BOLD
    }

    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp * theme.cornerScale * resources.displayMetrics.density
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** La confirmación de «Cerrar apps» se cierra sola si no se responde. */
        const val CONFIRM_TIMEOUT_MS = 8_000L
        const val DOCK_DP = 88
        const val BIG_MIC_DP = 150
        const val ART_DP = 84
        const val PLAY_DP = 48
        const val MEDIA_H_DP = 200
        const val NOTIF_ROW_DP = 52
        const val SWIPE_FRACTION = 0.35f
        const val SWIPE_FLING_PX_MS = 1.2f // dp por ms
        const val SWIPE_ANIM_MS = 180L
        // voz: quedan en español (ejemplos de órdenes por voz)
        const val COMMAND_HINT = "«Llévame a casa» · «Abre Spotify» · «Pon Soda Stereo» · «Lee mis mensajes» · «Siguiente»"
        const val DEST_HINT = "«El aeropuerto» · «Miraflores» · «Jockey Plaza» · «Casa»"
        const val PLACES_DP = 64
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
        const val ART_GROW = 0.6f
        const val MAX_ART_OF_SIDE = 0.33f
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
        /** El micrófono crece poco con el alto: grande ya es fácil de tocar, enorme solo tapa. */
        const val MIC_GROW = 0.15f
        const val MAX_MIC_DP = 190
        const val MIN_MIC_DP = 110
        const val MIC_OF_COLUMN = 0.55f
        /** Acciones del dock (Apps, Dividir, Espejo, Cerrar) y el separador, y margen mínimo a cada lado. */
        const val DOCK_ACTIONS_DP = 4 * (60 + 2 * 14) + (2 + 2 * 18)
        const val DOCK_EDGE_DP = 12
        val YOUTUBE = AppCatalog.YOUTUBE.first()
        const val MAPS = "com.google.android.apps.maps"
        const val WAZE = "com.waze"
        const val CHATGPT = "com.openai.chatgpt"
        const val RECENT_ALPHA = 0.55f
        const val TOAST_MAX_DP = 900
        const val TOAST_MIN_MS = 1_500L
        const val TOAST_MS_PER_CHAR = 40L
        const val TOAST_MAX_MS = 4_000L

    }
}
