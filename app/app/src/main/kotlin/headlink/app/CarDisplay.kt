package headlink.app

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import headlink.protocol.KeyCode
import headlink.protocol.ScreenEvent
import headlink.protocol.TouchAction
import headlink.protocol.TouchTracker

/**
 * "Pantalla del auto" (ADR 0003): display virtual privado del tamaño del autoradio cuyo contenido va directo a la
 * superficie del [VideoEncoder]. No usa la pantalla física, así que funciona con el teléfono apagado.
 *
 * Debe crearse y usarse en el hilo principal.
 */
class CarDisplay(
    private val context: Context,
    private val encoder: VideoEncoder,
    /** Densidad del panel ([CarScale]). */
    val dpi: Int = DEFAULT_DPI,
    /** Casco animado y música de inicio (no al rehacer el panel por un cambio de tamaño). */
    splash: Boolean = true,
) : AutoCloseable {

    // Único productor del encoder: el dashboard y, dentro de su ventana, las apps (ADR 0017).
    private lateinit var virtualDisplay: VirtualDisplay
    private lateinit var presentation: DashboardPresentation

    private fun createDashboard() {
        HomeDock.noteScreen(context, encoder.width, encoder.height)
        virtualDisplay = context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
            "headlink",
            encoder.width,
            encoder.height,
            dpi,
            encoder.inputSurface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        )
        presentation = DashboardPresentation(context, virtualDisplay.display) { mode -> onMode(mode) }
        presentation.show()
    }

    private fun releaseDashboard() {
        quietly { presentation.dismiss() }
        quietly { virtualDisplay.release() }
    }
    private var downTime = 0L

    /** Llamadas al servicio de Shizuku fuera del hilo principal, en orden (los toques no deben desordenarse). */
    private val binderThread = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Una app a pantalla completa con la bolita ([AppScreen], slot 0 del servicio de apps). */
    private var appMode = false
    /** Lo que falta abrir en cuanto la pantalla de la app tenga superficie ([onAppSurface]). */
    private var appLaunch: ((IAppDisplay) -> Unit)? = null

    /** Espejo de la pantalla del teléfono (⧉ del dock), dentro del dashboard ([MirrorScreen]). */
    private var mirrorMode = false

    /** Pantalla dividida: componente por slot ([SplitScreen.LEFT]/[SplitScreen.RIGHT]) y último panel tocado. */
    private var splitMode = false
    private val splitApps = HashMap<Int, String>()
    /** Tamaño en píxeles del display de cada lado (lo lee el hilo de [autoPlay]). */
    private val splitSizes = java.util.concurrent.ConcurrentHashMap<Int, Pair<Int, Int>>()
    private var lastSplitSlot = SplitScreen.LEFT
    /** Slots cuyo display ya tiene su app (se toca solo desde [binderThread]). */
    private val splitLaunched = HashSet<Int>()

    /**
     * Barra lateral ([RailScreen], si se eligió en vez de la bolita: [AppMenu]): slots a la vista de izquierda a
     * derecha (vacía = no se muestra). Usa los slots y el estado de la pantalla dividida ([splitMode], [splitApps] con
     * solo los slots a la vista).
     */
    private var railSlots: List<Int> = emptyList()
    private val railOn get() = railSlots.isNotEmpty()
    /** Con una app a pantalla completa en la barra: la que la acompañaba (slot, componente), para volver a la pareja. */
    private var railPartner: RailPartner? = null
    /** `left`: iba a la izquierda. */
    private data class RailPartner(val slot: Int, val component: String, val left: Boolean)
    /**
     * Lado activo de la barra: siempre el que está junto a ella, a donde apunta la raya de color. Es el que reemplaza la
     * próxima app. Los slots no tienen lado fijo: la posición la da el orden de [railSlots], y mover una app de lado no
     * la relanza. (`lastSplitSlot` es solo el último lado tocado, para la tecla Atrás.)
     */
    private fun railNear(slots: List<Int> = railSlots): Int = if (railRight) slots.last() else slots.first()
    private val railRight get() = presentation.rail?.onRight ?: HomeDock.mainRight(context)
    /**
     * Lo que había en la barra al volver al inicio con Inicio (slots a la vista, su app, el lado de la barra y la pareja): las
     * apps siguen abiertas y tocar una de ellas en el inicio vuelve todo como estaba ([barTap], maqueta `barra-auto`).
     */
    private data class RailKept(val slots: List<Int>, val apps: Map<Int, String>, val onRight: Boolean, val partner: RailPartner?)
    private var railKept: RailKept? = null
        set(value) {
            field = value
            CarBar.kept = value?.apps?.values?.map { it.substringBefore('/') }?.toSet().orEmpty()
        }
    /** Primera acción al tener superficie un slot de la barra (abrir con enlace, búsqueda…); si no hay, se abre su app. */
    private val railLaunch = java.util.concurrent.ConcurrentHashMap<Int, (IAppDisplay, Int) -> String>()
    /** Display de Shizuku de cada slot (para abrir el `PendingIntent` de una notificación en él). */
    private val slotDisplays = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Con el teléfono en reposo el display de apps queda apagado (sigue al grupo de la pantalla principal). En modo
     * app se mantiene el sistema despierto y se apaga solo el panel físico (ADR 0005). Tiene que ser BRIGHT: con DIM,
     * a los ~25 s sin toques el grupo pasa a "atenuado" y Samsung oscurece también los displays de apps (visto en la
     * pantalla dividida, YAVG 61 → 17).
     */
    @Suppress("DEPRECATION")
    private val awake = context.getSystemService(android.os.PowerManager::class.java).newWakeLock(
        android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "headlink:apps",
    ).apply { setReferenceCounted(false) }

    private val statsTick = object : Runnable {
        override fun run() {
            if (closed) return
            updateStats()
            watchEncoder()
            watchEmpty()
            main.postDelayed(this, STATS_MS)
        }
    }

    private fun updateStats() {
        val text = StreamStats.screenText() // se lee siempre: reinicia la ventana de 1 s
        presentation.setStats(if (StatsOverlay.enabled(context)) text else null)
    }

    init {
        createDashboard()
        // Conexión nueva (no una reconexión, que conserva la pantalla): casco animado y música de inicio.
        if (splash) presentation.showSplash { if (!closed) Leitmotiv.play(context) }
        main.postDelayed(statsTick, STATS_MS)
        CarMessages.startSession { c -> main.post { onNewMessage(c) } }
        CarNavigation.resetLog()
        // Solo lo usa DebugVoiceReceiver (versión debug): una frase como si se hubiera dicho, sin micrófono.
        debugVoice = { text -> main.post { if (!closed) { voice?.stop(); onVoiceResult(text) } } }
        SessionLog.log("Pantalla del auto: display ${virtualDisplay.display.displayId} ${encoder.width}x${encoder.height} @${dpi}dpi")
    }

    /** Toque del auto → evento táctil en nuestra ventana (mismo sistema de coordenadas: píxeles del auto). */
    /** Dedos del auto (un evento por dedo) → gestos de Android con todos los dedos: pellizco y dos dedos. */
    private val touches = TouchTracker()

    fun dispatchTouch(event: ScreenEvent) {
        if (event.action == TouchAction.KEY) return onKey(event.keyValue)
        val gesture = touches.onEvent(event) ?: return
        if (gesture.actionMasked == MotionEvent.ACTION_DOWN) downTime = SystemClock.uptimeMillis()
        if (gesture.actionMasked == MotionEvent.ACTION_POINTER_DOWN && gesture.pointers.size == 2) SessionLog.log("Toque con dos dedos")
        // Un MotionEvent con todos los dedos a nuestra ventana; las apps, la pantalla dividida y el espejo los reenvían.
        val motion = motionOf(gesture, downTime)
        presentation.window?.decorView?.dispatchTouchEvent(motion)
        motion.recycle()
    }

    private fun motionOf(g: TouchTracker.Gesture, down: Long): MotionEvent {
        val props = g.pointers.map { p -> MotionEvent.PointerProperties().apply { id = p.id; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = g.pointers.map { p -> MotionEvent.PointerCoords().apply { x = p.x; y = p.y; pressure = 1f; size = 1f } }
        return MotionEvent.obtain(down, SystemClock.uptimeMillis(), g.action, g.pointers.size, props.toTypedArray(),
            coords.toTypedArray(), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    /** Reenvía un toque (con todos sus dedos) de una vista nuestra (dividida, espejo) a un display de Shizuku. */
    private fun forwardTouch(target: Int, event: MotionEvent) {
        val masked = event.actionMasked
        if (masked !in FORWARDED_ACTIONS) return
        val n = event.pointerCount
        val ids = IntArray(n) { event.getPointerId(it) }
        val xs = FloatArray(n) { event.getX(it) }
        val ys = FloatArray(n) { event.getY(it) }
        val action = event.action
        val t = event.downTime
        appCall { it.touchPointers(target, action, ids, xs, ys, t) }
    }

    private fun onKey(code: Int) {
        SessionLog.log("Tecla del auto: $code")
        when (code) {
            KeyCode.HOME -> showDashboard()
            KeyCode.BACK -> when {
                presentation.uncover() -> {}
                appMode -> appBack()
                mirrorMode -> appCall { it.keyMirror(android.view.KeyEvent.KEYCODE_BACK) }
                splitMode && HeadApps.of(splitApps[lastSplitSlot]) != null ->
                    // En su primera pantalla se cierra, como una app.
                    if (presentation.rail?.headApp(lastSplitSlot)?.back() != true) onEmpty(lastSplitSlot)
                splitMode -> { val slot = lastSplitSlot; appCall { it.keyOn(slot, android.view.KeyEvent.KEYCODE_BACK) }; checkEmpty(slot) }
                else -> presentation.back()
            }
        }
    }

    private fun onMode(mode: String) {
        when (mode) {
            "YouTube" -> launcherOf(HomeView.YOUTUBE)?.let { showApp(it) }
            "nav:${Places.HOME}" -> navigateTo(Places.HOME)
            "nav:${Places.WORK}" -> navigateTo(Places.WORK)
            "voice" -> startVoice()
            "voice:dest" -> startVoice(destination = true)
            "music" -> barTap(HeadApp.MUSIC.component)
            "voice:cancel" -> cancelVoice()
            "messages" -> readMessages()
            "autoread" -> setAutoRead(!CarMessages.autoRead(context))
            "navsay" -> sayTurn()
            "navexit" -> exitNavigation()
            "navvoice" -> toggleNavVoice()
            "chatgpt:voice" -> context.packageManager.getLaunchIntentForPackage(HomeView.CHATGPT)?.component?.flattenToShortString()
                ?.let { showApp(it, uri = CHATGPT_VOICE_URI) } ?: presentation.toast(context.tr(R.string.session_chatgpt_not_installed))
            "calendar" -> openCalendar()
            "closeall" -> closeAllApps()
            "mirror" -> showMirror()
            "split" -> if (appMode) splitWithCurrentApp()
                else if (railSlots.size == 1) { // por voz: la app a la vista con su pareja, o con la última usada
                    if (!railJoin()) pairWith(splitApps[railSlots[0]])?.let { (l, r) -> railPair(l, r) } ?: presentation.toast(context.tr(R.string.session_split_no_apps))
                }
                else savedSplit()?.let { (l, r) -> showSplit(l, r) } ?: presentation.toast(context.tr(R.string.session_split_no_apps))
            else -> when {
                mode.startsWith("voice:${HeadApps.PREFIX}") -> HeadApps.of(mode.removePrefix("voice:"))?.let(::askHeadApp)
                mode.startsWith("navto:") -> mode.removePrefix("navto:").split('\n', limit = 2).let { navigateToAddress(it[0], it.getOrNull(1).orEmpty()) }
                mode.startsWith("call:") -> mode.removePrefix("call:").split('\n', limit = 2).let { callFavorite(it[0], it.getOrNull(1).orEmpty()) }
                mode.startsWith("search:") -> mode.removePrefix("search:").split('\n', limit = 3).let { (pkg, play, query) ->
                    launcherOf(pkg)?.let { searchInApp(it, query, autoplay = play == "1") }
                }
                mode.startsWith("app:") -> showApp(mode.removePrefix("app:"))
                mode.startsWith("bar:") -> barTap(mode.removePrefix("bar:"), fromBar = true)
                mode.startsWith("notif:") -> openNotification(mode.removePrefix("notif:"))
                mode.startsWith("read:") -> CarMessages.find(mode.removePrefix("read:"))?.let { stopDialog(); readConversation(it) }
                mode.startsWith("split:") -> mode.removePrefix("split:").split('|').let { if (it.size == 2) showSplit(it[0], it[1]) }
            }
        }
    }

    /**
     * Hora o fecha del dashboard: abre el calendario del teléfono en el auto. Con varias apps de calendario y ninguna
     * elegida, pregunta en el auto cuál usar y la recuerda (se cambia en la fila «Calendario» del teléfono).
     */
    private fun openCalendar() {
        val apps = CarCalendar.apps(context)
        val pkg = CarCalendar.preferred(context)
        when {
            apps.isEmpty() -> notice(context.tr(R.string.session_no_calendar_app))
            ShizukuBridge.service == null -> appsUnavailable()
            pkg != null -> launcherOf(pkg)?.let { showApp(it) }
            else -> {
                SessionLog.log("Calendario: elegir entre ${apps.joinToString()}")
                presentation.calendarPicker(apps.toSet()) { component ->
                    val chosen = component.substringBefore('/')
                    CarCalendar.setPreferred(context, chosen)
                    SessionLog.log("Calendario por defecto: $chosen")
                    showApp(component)
                }
            }
        }
    }

    /**
     * «Cerrar apps» del dock: cierra (force-stop) las apps abiertas en el auto en esta sesión (YouTube, Spotify,
     * Maps…) y libera los procesos en segundo plano, para cuando el teléfono empieza a ir lento. No toca nuestra app,
     * Shizuku ni el teclado.
     */
    private fun closeAllApps() {
        val svc = ShizukuBridge.service ?: return appsUnavailable()
        val ime = android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        val keep = listOfNotNull(context.packageName, ShizukuBridge.SHIZUKU_PACKAGE, ime)
        presentation.toast(context.tr(R.string.session_closing_apps))
        railKept = null
        binderThread.execute {
            val closed = try {
                svc.closeApps(keep)
            } catch (e: Exception) {
                SessionLog.log("No se pudieron cerrar las apps: $e")
                return@execute
            }
            val pm = context.packageManager
            val names = closed.map { pkg -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg) }
            SessionLog.log("Cerrar apps: ${closed.joinToString().ifEmpty { "ninguna abierta" }}")
            main.post {
                presentation.toast(if (names.isEmpty()) context.tr(R.string.session_no_apps_were_open) else context.tr(R.string.session_closed_apps, names.joinToString()))
            }
        }
    }

    // ---- Voz (🎤 del dashboard o de la bolita de las apps) ----

    private var voice: VoiceInput? = null

    /** Panel de voz y avisos: en el dashboard o, con una app abierta, en su bolita flotante. */
    private fun voiceUi(text: String?, hint: String? = null) {
        when {
            appMode -> presentation.appVoice(text)
            mirrorMode -> presentation.mirrorVoice(text)
            splitMode -> presentation.splitVoice(text)
            else -> presentation.voice(text, hint)
        }
    }

    private fun notice(message: String) {
        when {
            appMode -> presentation.appNotice(message)
            mirrorMode -> presentation.mirrorNotice(message)
            splitMode -> presentation.splitNotice(message)
            else -> presentation.toast(message)
        }
    }

    /** Pantalla en la que se pidió la orden: si cambia mientras arranca la escucha, no se escucha. */
    private fun screenMode() = when {
        appMode -> 1
        splitMode -> 2
        mirrorMode -> 3
        else -> 0
    }

    /** La escucha en curso es la respuesta a «¿A dónde vamos?» (botón «Ir a…»): todo lo dicho es el destino. */
    private var voiceDestination = false

    /** Si no es `null`, la escucha en curso responde una pregunta de la lectura de mensajes: el texto va aquí. */
    private var pendingAnswer: ((String?) -> Unit)? = null

    private fun startVoice(destination: Boolean = false, answer: ((String?) -> Unit)? = null, prompt: String? = null) {
        if (answer == null) stopDialog() // 🎤 con un mensaje leyéndose: manda la orden nueva
        voiceDestination = destination
        val startedIn = screenMode()
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (answer != null) endDialog()
            notice(context.tr(R.string.session_voice_mic_permission))
            return
        }
        val v = voice ?: VoiceInput(context, onPartial = { voiceUi(it) }, onResult = ::onVoiceResult).also { voice = it }
        if (!v.available) {
            if (answer != null) endDialog()
            notice(context.tr(R.string.session_voice_unavailable))
            return
        }
        pendingAnswer = answer
        // voz: DEST_PROMPT es una pregunta hablada y queda en español; «Escuchando…» es solo un estado y se traduce.
        voiceUi(prompt ?: if (destination) VoiceCommand.DEST_PROMPT else context.tr(R.string.session_listening))
        // Con la actividad de voz visible en el display del auto, Android ya no le da silencio al micrófono.
        try {
            VoiceActivity.open(context, android.view.Display.DEFAULT_DISPLAY) {
                when {
                    !closed && screenMode() == startedIn -> v.start()
                    // Cambió la pantalla antes de escuchar: la pregunta de la lectura de mensajes queda sin respuesta.
                    pendingAnswer != null -> { pendingAnswer = null; VoiceActivity.close(); endDialog() }
                }
            }
        } catch (e: Exception) {
            SessionLog.log("Voz: no se pudo abrir la actividad de voz: $e")
            v.start()
        }
    }

    private fun cancelVoice() {
        stopDialog()
        voice?.stop()
        VoiceActivity.close()
        voiceUi(null)
    }

    private fun onVoiceResult(text: String?) {
        VoiceActivity.close()
        if (closed) return
        pendingAnswer?.let { answer ->
            pendingAnswer = null
            if (text != null) SessionLog.log("Voz (mensajes): «$text»")
            answer(text)
            return
        }
        if (text == null) {
            voiceUi(null)
            notice(context.tr(R.string.session_not_understood))
            return
        }
        val command = if (voiceDestination) VoiceCommand.destination(text) else VoiceCommand.parse(text)
        voiceDestination = false
        SessionLog.log("Voz: «$text» → $command")
        voiceUi(text)
        main.postDelayed({
            if (closed) return@postDelayed
            voiceUi(null)
            runVoice(command)
        }, VOICE_ECHO_MS)
    }

    private fun runVoice(command: VoiceCommand) {
        when (command) {
            is VoiceCommand.GoPlace -> navigateTo(command.which)
            is VoiceCommand.Navigate -> {
                val (uri, pkg) = Places.routeTo(context, command.destination, prefer = navAppInSplit())
                    ?: return notice(context.tr(R.string.session_install_nav_app))
                SessionLog.log("Navegar a «${command.destination}» con $pkg")
                startRoute(uri, pkg, destination = command.destination, address = command.destination)
            }
            is VoiceCommand.OpenApp -> findApp(command.name)?.let { if (HeadApps.of(it) != null) { voiceUi(null); barTap(it) } else openForVoice(it) }
                ?: notice(context.tr(R.string.session_app_not_found, command.name))
            is VoiceCommand.Play -> playFromSearch(command.query, command.app, autoplay = true)
            is VoiceCommand.Search -> playFromSearch(command.query, command.app, autoplay = false)
            is VoiceCommand.Media -> when (command.action) {
                VoiceCommand.MediaAction.PLAY -> MediaControl.play(context)
                VoiceCommand.MediaAction.PAUSE -> MediaControl.pause(context)
                VoiceCommand.MediaAction.NEXT -> MediaControl.next(context)
                VoiceCommand.MediaAction.PREVIOUS -> MediaControl.previous(context)
            }
            VoiceCommand.Home -> showDashboard()
            VoiceCommand.Split -> onMode("split")
            VoiceCommand.ReadMessages -> readMessages()
            is VoiceCommand.AutoRead -> setAutoRead(command.on)
            is VoiceCommand.Call -> callContact(command.who)
            is VoiceCommand.Reply -> lastConversation?.let { c ->
                if (command.text != null) confirmReply(c, command.text) else dictateReply(c)
            } ?: notice(context.tr(R.string.session_no_message_to_reply, READ_MESSAGES_COMMAND))
            is VoiceCommand.Unknown -> notice(context.tr(R.string.session_not_understood_text, command.text))
        }
    }

    // ---- Mensajes en voz alta y respuesta por voz (sin Shizuku: notificaciones + RemoteInput) ----

    private var speaker: Speaker? = null
    /** Conversaciones por leer después de la actual (llegaron mientras se leía o se escuchaba). */
    private val messageQueue = ArrayDeque<CarMessages.Conversation>()
    /** Lectura o respuesta en curso; cambia al cancelar, así los pasos pendientes se abandonan. */
    private var dialog = 0
    private var inDialog = false
    /** Última conversación leída: «responde» le contesta a esa. */
    private var lastConversation: CarMessages.Conversation? = null

    private fun speakerOrNew() = speaker ?: Speaker(context).also { speaker = it }

    /** Dice [text] mostrando [shown] en el panel de voz; luego [next], si la lectura sigue vigente. */
    private fun say(text: String, shown: String, next: () -> Unit) {
        val id = dialog
        voiceUi(shown, context.tr(R.string.session_tap_to_stop))
        speakerOrNew().speak(text) { if (!closed && id == dialog) next() }
    }

    /** Barra de navegación (modo básico): lee en voz alta la próxima indicación. */
    private fun sayTurn() {
        val turn = CarNavigation.current ?: return
        if (!turn.hasTurns) {
            // Sin indicaciones que leer: con Shizuku se abre la app en el auto; sin él, se explica.
            val component = context.packageManager.getLaunchIntentForPackage(turn.pkg)?.component?.flattenToShortString()
            if (ShizukuBridge.advanced() && component != null) return showApp(component)
            val app = appLabel(turn.pkg)
            stopDialog()
            inDialog = true
            // voz: queda en español (lo dicho y lo mostrado son el mismo diálogo)
            return say("Navegando con $app. $app no publica las indicaciones.", "$app no publica las indicaciones") { endDialog() }
        }
        stopDialog()
        inDialog = true
        say(turn.spoken, turn.maneuver.ifEmpty { turn.title }) { endDialog() }
    }

    /** «Salir» de la barra de navegación: la acción «Salir de la navegación» de la notificación de Maps/Waze. */
    private fun exitNavigation() {
        val turn = CarNavigation.current ?: return
        CarNavigation.forgetStarted()
        val exit = turn.exit ?: run {
            SessionLog.log("Navegación: ${turn.pkg} no tiene acción para salir")
            return presentation.toast(context.tr(R.string.session_end_nav_in_app, appLabel(turn.pkg)))
        }
        try {
            exit.send()
            SessionLog.log("Navegación: salir (acción de la notificación)")
            presentation.toast(context.tr(if (turn.pkg == Places.WAZE) R.string.session_nav_ended_waze else R.string.session_nav_ended))
        } catch (e: Exception) {
            SessionLog.log("Navegación: no se pudo salir: $e")
            presentation.toast(context.tr(R.string.session_nav_end_failed))
        }
    }

    /**
     * Botón de voz de la tarjeta de navegación: silencia o devuelve la guía de voz de Maps/Waze con el permiso de
     * audio del sistema (app op PLAY_AUDIO, vía Shizuku). No hay forma pública de hacerlo sin Shizuku. Vale para esta
     * sesión: al desconectar el auto (o al volver a conectar) la voz vuelve.
     */
    private fun toggleNavVoice() {
        if (!ShizukuBridge.advanced()) return presentation.toast(context.tr(R.string.session_nav_voice_needs_shizuku))
        CarNavigation.voiceMuted = !CarNavigation.voiceMuted
        applyCarAppOps(carHere = true)
        SessionLog.log("Navegación: guía de voz ${if (CarNavigation.voiceMuted) "silenciada" else "activada"}")
        presentation.toast(context.tr(if (CarNavigation.voiceMuted) R.string.session_nav_voice_muted else R.string.session_nav_voice_on))
    }

    /**
     * El auto se desconectó (apagado, o la cámara de la direccional): la pantalla se conserva por si vuelve, pero los
     * permisos que se cambian para el auto se devuelven ya (voz de Maps, imagen en imagen), para no dejar el teléfono
     * distinto al bajar. Si vuelve, [onCarBack] los aplica otra vez.
     */
    fun onCarGone() {
        touches.reset() // un gesto a medias no sigue en la próxima conexión
        applyCarAppOps(carHere = false)
    }

    fun onCarBack() {
        touches.reset()
        applyCarAppOps(carHere = true)
    }

    /**
     * Permisos del sistema (app ops, vía Shizuku) que cambian solo mientras el auto está conectado:
     * - Voz de Maps/Waze (PLAY_AUDIO), si se silenció con el botón «Voz».
     * - Imagen en imagen (PICTURE_IN_PICTURE) de Maps, Waze y YouTube: Maps guiando se achica a una ventana flotante
     *   cuando otra app lo tapa (p. ej. YouTube abierta desde una notificación) y esa ventana, movida luego a la
     *   pantalla dividida, quedaba en negro (2026-12-05). En el auto la multitarea es la bolita, no la ventana flotante.
     */
    private fun applyCarAppOps(carHere: Boolean) {
        val svc = ShizukuBridge.service ?: return
        if (closed) return
        val voice = !(carHere && CarNavigation.voiceMuted)
        // También la app de navegación elegida en el teléfono y la que está guiando; se recuerdan todas las tocadas
        // para devolverlas aunque luego se elija otra.
        // Nunca Headlink: con la navegación de prueba (DEBUG_NAV) la «app que guía» es ella misma.
        val nav = listOfNotNull(Places.preferredApp(context), CarNavigation.current?.pkg).filter { it != context.packageName }
        val navApps = synchronized(opApps) { opApps += CarNavigation.VOICE_APPS + nav; opApps.toList() }
        val voiceApps = navApps // solo apps de navegación: la música y YouTube no se silencian
        val pipApps = navApps + PIP_APPS
        binderThread.execute {
            quietly {
                voiceApps.forEach { svc.setAppAudio(it, voice) }
                pipApps.forEach { svc.setAppPip(it, !carHere) }
            }
        }
    }

    /** Apps de navegación a las que se les cambió algún permiso en esta sesión (para devolvérselos). */
    private val opApps = HashSet<String>()

    /** Escucha una respuesta (con la misma escucha que el 🎤); `null` si no se entendió o hubo silencio. */
    private fun ask(shown: String, onAnswer: (String?) -> Unit) {
        val id = dialog
        startVoice(answer = { text -> if (!closed && id == dialog) onAnswer(text) }, prompt = shown)
    }

    /** «Buscar» en la vista de música o de radio ([MusicScreen]): lo dicho se busca en esa biblioteca. */
    private fun askHeadApp(app: HeadApp) {
        stopDialog()
        startVoice(answer = { said ->
            voiceUi(null)
            if (said.isNullOrBlank()) notice(context.tr(R.string.session_not_understood))
            else presentation.say(app, when (val c = VoiceCommand.parse(said)) {
                is VoiceCommand.Play -> c.query
                is VoiceCommand.Search -> c.query
                else -> said
            }, play = false)
        }, prompt = context.tr(when (app) {
            HeadApp.MUSIC -> R.string.car_music_ask
            HeadApp.RADIO -> R.string.car_radio_ask
            HeadApp.TV -> R.string.car_tv_ask
            HeadApp.MAP -> return // no pide nada por voz
        }))
    }

    private fun onNewMessage(c: CarMessages.Conversation) {
        if (closed) return
        SessionLog.log("Mensajes: nuevo en ${c.pkg} (${c.messages.size})")
        if (!CarMessages.autoRead(context)) return // queda sin leer para «lee mis mensajes» o 🔊
        if (inDialog || voice?.listening == true) {
            messageQueue.removeAll { it.key == c.key }
            messageQueue.addLast(c)
            return
        }
        readConversation(c)
    }

    /** «Lee mis mensajes» o el botón del dock: las conversaciones sin leer, una tras otra. */
    private fun readMessages() {
        stopDialog()
        val unread = CarMessages.unread()
        if (unread.isEmpty()) {
            inDialog = true
            return say("No tienes mensajes nuevos", "Sin mensajes nuevos") { endDialog() } // voz: queda en español
        }
        messageQueue.addAll(unread.drop(1))
        readConversation(unread.first())
    }

    /** Lee [c] en voz alta (en pantalla solo quién escribe) y ofrece responder. */
    private fun readConversation(c: CarMessages.Conversation) {
        inDialog = true
        lastConversation = c
        CarMessages.markRead(c)
        val app = appLabel(c.pkg)
        val who = if (c.group) c.title else c.messages.last().sender
        // voz: queda en español (lectura de mensajes y sus preguntas: diálogo hablado)
        val shown = "Mensaje de ${if (c.group) "${c.messages.last().sender} en $who" else who} · $app"
        say(MessageSpeech.read(c.messages.map { it.sender to it.text }, c.title, c.group, app), shown) {
            if (c.reply == null) return@say endDialog()
            say("¿Quieres responder?", "¿Responder a $who? · «sí» / «no»") {
                ask("¿Responder a $who? · «sí» / «no»") { answer ->
                    val dictated = answer?.let(VoiceCommand::replyThat)
                    when {
                        dictated != null -> confirmReply(c, dictated)
                        answer != null && VoiceCommand.answer(answer) == VoiceCommand.Answer.YES -> dictateReply(c)
                        else -> endDialog()
                    }
                }
            }
        }
    }

    private fun dictateReply(c: CarMessages.Conversation) {
        inDialog = true
        val who = if (c.group) c.title else c.messages.last().sender
        // voz: queda en español
        say("¿Qué le respondo?", "¿Qué le respondo a $who?") {
            ask("¿Qué le respondo a $who?") { text ->
                if (text.isNullOrBlank()) say("No te escuché. No envié nada", "No envié nada") { endDialog() }
                else confirmReply(c, text)
            }
        }
    }

    /** Repite el texto y pide confirmación antes de enviarlo: un error del reconocedor no sale como mensaje. */
    private fun confirmReply(c: CarMessages.Conversation, text: String) {
        inDialog = true
        val who = if (c.group) c.title else c.messages.last().sender
        // voz: queda en español
        say("Le respondo: $text. ¿Lo envío?", "«$text» → $who · ¿Lo envío?") {
            ask("«$text» → $who · ¿Lo envío?") { answer ->
                if (answer != null && VoiceCommand.answer(answer) == VoiceCommand.Answer.YES) {
                    val sent = CarMessages.reply(context, c, text)
                    SessionLog.log("Mensajes: respuesta a ${c.pkg} ${if (sent) "enviada" else "no enviada"}")
                    if (sent) say("Enviado", "Enviado a $who") { endDialog() }
                    else say("No pude enviarlo", "No se pudo enviar") { endDialog() }
                } else {
                    say("No lo envié", "No se envió") { endDialog() }
                }
            }
        }
    }

    // ---- Llamadas por voz («llama a Ana»): contactos del teléfono + Telecom, sin Shizuku ----

    private fun callContact(who: String) {
        if (!Contacts.allowed(context)) return notice(context.tr(R.string.session_calls_permission))
        stopDialog()
        ContactMatch.number(who)?.let { return confirmCall(who, it) }
        val contacts = Contacts.withPhone(context)
        val names = ContactMatch.best(who, contacts.map { it.name })
        SessionLog.log("Llamada: «$who» → ${names.size} contacto(s)")
        fun numberOf(name: String) = contacts.first { it.name == name }.number
        inDialog = true
        // voz: queda en español (diálogo hablado de la llamada)
        when {
            names.isEmpty() -> say("No encontré a $who en tus contactos", "No encontré a «$who» en tus contactos") { endDialog() }
            names.size == 1 -> confirmCall(names[0], numberOf(names[0]))
            else -> {
                val options = names.take(MAX_CALL_OPTIONS)
                val shown = "¿A cuál? · " + options.mapIndexed { i, n -> "${i + 1}. $n" }.joinToString(" · ")
                say("Tengo varios: ${options.joinToString(", ")}. ¿A cuál llamo?", shown) {
                    ask(shown) { answer ->
                        val pick = answer?.let { ContactMatch.pick(it, options) }
                        if (pick == null) say("No te entendí. No llamé a nadie", "Llamada cancelada") { endDialog() }
                        else placeCall(pick, numberOf(pick)) // ya lo eligió por su nombre: sin otra pregunta
                    }
                }
            }
        }
    }

    /** Repite a quién y pide un «sí»: un error del reconocedor no termina en una llamada a otra persona. */
    private fun confirmCall(name: String, number: String) {
        inDialog = true
        val shown = "¿Llamar a $name? · «sí» / «no»" // voz: queda en español
        say("¿Llamo a $name?", shown) {
            ask(shown) { answer ->
                if (answer != null && VoiceCommand.answer(answer) == VoiceCommand.Answer.YES) placeCall(name, number)
                else say("No llamé", "Llamada cancelada") { endDialog() }
            }
        }
    }

    private fun placeCall(name: String, number: String) {
        endDialog()
        SessionLog.log("Llamada: a un contacto")
        if (!Contacts.call(context, number)) notice(context.tr(R.string.session_call_failed, name))
    }

    private var lastFavoriteCallAt = 0L

    /** Llamada desde el widget «Contactos favoritos», ya confirmada con el segundo toque; no se repite por toques de más. */
    private fun callFavorite(number: String, name: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastFavoriteCallAt < CALL_REPEAT_MS) return
        lastFavoriteCallAt = now
        stopDialog()
        SessionLog.log("Llamada: a un favorito")
        if (Contacts.call(context, number)) notice(context.tr(R.string.car_contacts_calling, name))
        else notice(context.tr(R.string.session_call_failed, name))
    }

    /** Termina la lectura actual y sigue con la siguiente conversación en cola, si hay. */
    private fun endDialog() {
        inDialog = false
        voiceUi(null)
        val next = messageQueue.removeFirstOrNull() ?: return
        main.postDelayed({ if (!closed && !inDialog && voice?.listening != true) readConversation(next) }, MESSAGE_GAP_MS)
    }

    /** Calla la lectura y descarta lo pendiente (tocar el panel de voz, o una orden nueva con 🎤). */
    private fun stopDialog() {
        if (!inDialog && messageQueue.isEmpty()) return
        dialog++
        inDialog = false
        messageQueue.clear()
        speaker?.stop()
        if (pendingAnswer != null) {
            pendingAnswer = null
            voice?.stop()
            VoiceActivity.close()
        }
    }

    /** Interruptor de la lectura automática (tarjeta de notificaciones, voz o la app del teléfono). */
    private fun setAutoRead(on: Boolean) {
        CarMessages.setAutoRead(context, on)
        if (!on) stopDialog()
        notice(if (on) context.tr(R.string.session_autoread_on) else context.tr(R.string.session_autoread_off, READ_MESSAGES_COMMAND))
    }

    private fun appLabel(pkg: String): String = try {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    /**
     * «Busca X [en app]» abre los resultados de la búsqueda en la app dicha, la que esté sonando o la primera app de
     * música instalada. «Pon X» además toca por el usuario el resultado más relevante ([autoPlay]).
     *
     * Ninguna app reproduce sola con los intents públicos: Spotify con `MEDIA_PLAY_FROM_SEARCH` solo muestra
     * resultados e ignora `playFromSearch` de apps que no son el Asistente; YouTube Music ignora ese intent.
     */
    private fun playFromSearch(query: String, appName: String?, autoplay: Boolean) {
        // Con el panel «Música» a la vista y sin app dicha: ahí mismo (sin abrir la app ni tocar por el usuario).
        // Con «Radio» o «TV» a la vista, solo si es una de sus emisoras o canales; «radio …» y «canal …», siempre.
        val app = if (appName == null) presentation.headAppsInView().firstOrNull { presentation.say(it, query, play = autoplay) } else null
        if (app != null) {
            voiceUi(null)
            SessionLog.log("${if (autoplay) "Reproducir" else "Buscar"} «$query» en ${app.pkg}")
            return
        }
        if (appName == null && autoplay && HeadApps.enabled(context, HeadApp.TV) && VoiceCommand.normalize(query).removePrefix("el ").startsWith("canal ")) {
            return TvChannels.load(context) {
                if (closed) return@load
                voiceUi(null)
                if (!StationPanel.playSpoken(context, TvChannels, TvService::class.java, query)) notice(context.tr(R.string.car_tv_not_found, query))
                else {
                    SessionLog.log("Reproducir «$query» en la TV")
                    if (HeadApp.TV !in presentation.headAppsInView()) barTap(HeadApp.TV.component)
                }
            }
        }
        if (appName == null && autoplay && HeadApps.enabled(context, HeadApp.RADIO) && VoiceCommand.normalize(query).removePrefix("la ").startsWith("radio")) {
            return RadioStations.load(context) { // la primera vez hay que leer la lista
                if (closed) return@load
                voiceUi(null)
                if (!StationPanel.playSpoken(context, RadioStations, RadioService::class.java, query)) notice(context.tr(R.string.car_radio_not_found, query))
                else SessionLog.log("Reproducir «$query» en la radio")
            }
        }
        val component = appName?.let { findApp(it) }
            // Con la pantalla dividida, sin app dicha: la de música o video que esté en un lado.
            ?: splitApps.values.firstOrNull { appName == null && it.substringBefore('/') in MUSIC_APPS + YOUTUBE_APPS }?.takeIf { splitMode }
            ?: MediaControl.currentPackage(context)?.takeIf { appName == null && it != context.packageName }?.let(::launcherOf)
            ?: MUSIC_APPS.firstNotNullOfOrNull(::launcherOf)
            ?: return notice(if (appName != null) context.tr(R.string.session_app_not_found, appName) else context.tr(R.string.session_no_music_app, query))
        searchInApp(component, query, autoplay)
    }

    private fun searchInApp(component: String, query: String, autoplay: Boolean) {
        val pkg = component.substringBefore('/')
        SessionLog.log("${if (autoplay) "Reproducir" else "Buscar"} «$query» en $pkg")
        val q = android.net.Uri.encode(query)
        val after: ((IAppDisplay, Int) -> Unit)? = if (autoplay) { svc, slot -> autoPlay(svc, pkg, slot) } else null
        when {
            // Al reproducir, solo videos (sin canales ni listas) para que el primer resultado sea un video.
            pkg in YOUTUBE_APPS -> openForVoice(component, "https://www.youtube.com/results?search_query=$q" + if (autoplay) "&sp=EgIQAQ%253D%253D" else "", after = after)
            pkg in YT_MUSIC_APPS -> openForVoice(component, "https://music.youtube.com/search?q=$q", after = after)
            else -> openForVoice(component, start = { svc, slot -> svc.playFromSearchOn(slot, query, pkg) }, after = after)
        }
    }

    /**
     * Abre la app de una orden de voz. Con la pantalla dividida, si la app ya está en un lado, la orden se cumple en
     * ese lado (p. ej. «llévame a casa» con Waze a la izquierda); si no, la app se abre a pantalla completa.
     * `start`/`after` reciben el servicio y el slot (0 = pantalla completa).
     */
    private fun openForVoice(
        component: String,
        uri: String? = null,
        start: ((IAppDisplay, Int) -> String)? = null,
        after: ((IAppDisplay, Int) -> Unit)? = null,
    ) {
        val pkg = component.substringBefore('/')
        if (videoBlocked(component)) return
        val slot = splitSlotOf(pkg)
        if (slot == null && AppMenu.rail(context)) return railFull(component, uri?.let { u -> { svc, sl -> svc.viewOn(sl, u, pkg) } } ?: start, after)
        if (slot == null) {
            exitSplit()
            showApp(component, uri, start?.let { s -> { svc -> s(svc, 0) } }, after?.let { a -> { svc -> a(svc, 0) } })
            return
        }
        val svc = ShizukuBridge.service ?: return appsUnavailable()
        binderThread.execute {
            try {
                val out = when {
                    start != null -> start(svc, slot)
                    uri != null -> svc.viewOn(slot, uri, pkg)
                    else -> launchIn(svc, slot, component)
                }
                SessionLog.log("Dividida slot $slot: ${out.lineSequence().lastOrNull().orEmpty()}")
                after?.let { task -> Thread({ quietly { task(svc, slot) } }, "autoplay").start() }
            } catch (e: Exception) {
                SessionLog.log("No se pudo abrir en el panel: $e")
            }
        }
    }

    /**
     * Abre `component` en el display del slot. YouTube viene de la pantalla del teléfono (vertical) tras cada viaje y
     * no rearma su inicio: se veía un solo video gigante en vez de la cuadrícula. Se reabre desde cero solo si su tarea
     * está en otro display ([IAppDisplay.launchFreshOn]).
     */
    /**
     * Abre la app en el display del slot. Si ya estaba en otro display del auto (pantalla completa ↔ dividida) se mueve
     * su tarea y sigue igual (p. ej. el video de YouTube no se interrumpe); viniendo de la pantalla del teléfono, las
     * apps de [RELAYOUT_APPS] se reabren desde cero.
     */
    private fun launchIn(svc: IAppDisplay, slot: Int, component: String): String =
        svc.moveOrLaunchOn(slot, component, component.substringBefore('/') in RELAYOUT_APPS)

    /** Lado de la pantalla dividida donde está `pkg`, o `null`. */
    private fun splitSlotOf(pkg: String): Int? =
        if (!splitMode) null else splitApps.entries.firstOrNull { it.value.substringBefore('/') == pkg }?.key

    /** App de navegación que está en un lado de la pantalla dividida (para navegar ahí y no en otra). */
    private fun navAppInSplit(): String? =
        if (!splitMode) null else splitApps.values.map { it.substringBefore('/') }.firstOrNull { it == Places.MAPS || it == Places.WAZE || it == Places.preferredApp(context) }

    /**
     * Toca el resultado más relevante como lo haría el usuario en la pantalla del auto: lee la interfaz con
     * `uiautomator` ([UiDump]) y toca un botón «Reproducir…» visible o el primer resultado. En Spotify el primer
     * resultado puede ser una playlist o un artista: se abre su página y se toca su «Reproducir».
     * Corre en su propio hilo; se abandona si el usuario sale de la app.
     */
    private fun autoPlay(svc: IAppDisplay, pkg: String, slot: Int) {
        val session = appSession
        fun stillHere() = !closed && if (slot == 0) appMode && appSession == session
            else splitMode && splitApps[slot]?.substringBefore('/') == pkg
        fun find(pick: (List<UiNode>) -> UiNode?): UiNode? {
            var failedDumps = 0
            repeat(AUTOPLAY_TRIES) {
                Thread.sleep(AUTOPLAY_WAIT_MS)
                if (!stillHere()) return null
                val xml = svc.dumpUi(slot)
                if (xml.isEmpty()) failedDumps++
                pick(UiDump.nodes(xml))?.let { return it }
                // YouTube reproduce la miniatura del primer video como vista previa y `uiautomator` no logra leer la
                // pantalla (espera a que quede quieta). Con el filtro «solo videos», el primero está justo debajo de
                // la barra de búsqueda.
                if (pkg in YOUTUBE_APPS && failedDumps >= 2) {
                    val (w, h) = if (slot == 0) encoder.width to encoder.height else splitSizes[slot] ?: return null
                    return UiNode("", "primer video", "", "ViewGroup", true, 0, YT_FIRST_TOP, w, h)
                }
            }
            return null
        }
        fun tap(n: UiNode, what: String) {
            val x = n.centerX
            val y = minOf(n.centerY, n.top + 150f) // en tarjetas grandes, sobre la miniatura
            val down = SystemClock.uptimeMillis()
            svc.touchOn(slot, MotionEvent.ACTION_DOWN, x, y, down)
            svc.touchOn(slot, MotionEvent.ACTION_UP, x, y, down)
            SessionLog.log("Reproducir: toque en $what «${n.desc.ifBlank { n.text }.take(60)}»")
        }
        val first = find { nodes ->
            if (pkg in YOUTUBE_APPS || pkg == UiDump.SPOTIFY) UiDump.firstResult(nodes, pkg)
            else UiDump.playButton(nodes) ?: UiDump.firstResult(nodes, pkg)
        } ?: return SessionLog.log("Reproducir: no encontré resultados en $pkg")
        tap(first, "resultado")
        if (pkg != UiDump.SPOTIFY) return
        // Si era una canción ya suena y no aparece botón; si era playlist/artista/álbum, se abre su página.
        find { UiDump.playButton(it) }?.let { tap(it, "botón") }
    }

    private fun launcherOf(pkg: String): String? =
        context.packageManager.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()

    /** App con ícono cuyo nombre coincide con lo dicho ("YouTube", "mapas", "música de YouTube"). */
    private fun findApp(spoken: String): String? {
        val name = VoiceCommand.normalize(spoken).let { APP_ALIASES[it] ?: it }
        if (name.removePrefix("la ") in TV_NAMES && HeadApps.enabled(context, HeadApp.TV)) return HeadApp.TV.component
        // Apps conocidas por paquete: el nombre visible no siempre coincide con lo que se dice.
        KNOWN_APPS[name]?.firstNotNullOfOrNull(::launcherOf)?.let { return it }
        HeadApps.enabled(context).firstOrNull { VoiceCommand.normalize(context.tr(it.label)) == name.removePrefix("la ") }?.let { return it.component }
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(
            android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0,
        ).map { VoiceCommand.normalize(it.loadLabel(pm).toString()) to "${it.activityInfo.packageName}/${it.activityInfo.name}" }
        return apps.firstOrNull { it.first == name }?.second
            // Entre varias coincidencias, la de nombre más largo («youtube music» antes que «youtube»).
            ?: apps.filter { it.first.startsWith(name) || name.startsWith(it.first) }.maxByOrNull { it.first.length }?.second
            ?: apps.firstOrNull { name.length >= 4 && name in it.first }?.second
    }

    /** Ruta a la dirección de una cita (widget «Próxima cita», ADR 0012) o a un lugar del mapa (ADR 0022); `label`, su nombre. */
    private fun navigateToAddress(address: String, label: String) {
        if (address.isBlank()) return
        val (uri, pkg) = Places.routeTo(context, address, prefer = navAppInSplit())
            ?: return notice(context.tr(R.string.session_install_nav_app))
        SessionLog.log("Navegar a una dirección con $pkg")
        startRoute(uri, pkg, destination = label.ifBlank { address }, address = address)
    }

    /** Ruta a Casa/Trabajo (tarjeta *Navegar*): abre la app de navegación ya navegando. */
    private fun navigateTo(which: String) {
        if (Places.appFor(context) == null) return notice(context.tr(R.string.session_install_nav_app))
        val (uri, pkg) = Places.route(context, which, prefer = navAppInSplit()) ?: run {
            notice(context.tr(R.string.session_place_needs_address, Places.label(context, which)))
            return
        }
        SessionLog.log("Navegar a $which con $pkg")
        startRoute(uri, pkg, destination = Places.label(context, which), address = Places.get(context, which))
    }

    /**
     * Abre la ruta: en el auto (Shizuku) o en el teléfono (modo básico). Se recuerda app y destino para la barra de
     * navegación ([CarNavigation.start]): con Waze u otras apps que no publican los giros, «Navegando con … a Trabajo».
     * A Waze hay que darle coordenadas para que arranque solo ([Places.wazeUri]); convertir la dirección puede tardar
     * (Geocoder), así que va en otro hilo.
     */
    private fun startRoute(uri: String, pkg: String, destination: String, address: String) {
        CarNavigation.start(pkg, destination)
        fun open(link: String) {
            if (closed) return
            if (!ShizukuBridge.advanced()) navigateOnPhone(link, pkg) else openForVoice("$pkg/", link)
        }
        if (!Places.needsCoordinates(uri) || address.isEmpty()) return open(uri)
        Thread({
            val link = Places.wazeUri(context, address)
            SessionLog.log(if (Places.needsCoordinates(link)) "Waze: dirección no encontrada en el mapa, se abre la búsqueda"
                else "Waze: ruta con coordenadas")
            main.post { open(link) }
        }, "geocode").start()
    }

    /**
     * Sin Shizuku (modo básico) la app de navegación no puede abrirse en el auto: se abre en el teléfono ya navegando.
     * Se oye por el Bluetooth del auto y la tarjeta de giro a giro ([CarNavigation]) muestra las indicaciones.
     * Abrirla desde segundo plano requiere el permiso «Mostrar sobre otras apps».
     */
    private fun navigateOnPhone(uri: String, pkg: String) {
        try {
            context.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri))
                    .setPackage(pkg).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            SessionLog.log("Navegación abierta en el teléfono (modo básico)")
            notice(context.tr(R.string.session_nav_on_phone))
        } catch (e: Exception) {
            SessionLog.log("No se pudo abrir la navegación en el teléfono: $e")
            notice(context.tr(R.string.session_nav_open_failed))
        }
    }

    /** Lo que solo existe en modo avanzado (apps, dividida, espejo) cuando no hay Shizuku o el modo básico está forzado. */
    private fun appsUnavailable() {
        if (ShizukuBridge.forcedBasic) {
            notice(context.tr(R.string.session_basic_mode_notice))
        } else {
            notice(context.tr(R.string.session_apps_unavailable))
            ShizukuBridge.notifyNotRunning(context)
        }
    }

    /** Con [SafeDriving]: ¿se puede ver video ahora? Se mide toda la sesión, para responder sin esperar al abrir algo. */
    private var videoOk = false
    private val parked = Parked(context, onMoving = { if (!closed) leaveVideo() }) { ok -> videoOk = ok }

    /** [SafeDriving]: en marcha las apps de video no se abren; avisa y responde `true`. */
    private fun videoBlocked(vararg components: String): Boolean {
        if (videoOk || !SafeDriving.isOn(context)) return false
        val pkg = components.map(::pkgOf).firstOrNull { SafeDriving.isVideo(context, it) } ?: return false
        SessionLog.log("Conducción segura: no se abre $pkg")
        notice(context.tr(if (parked.calm) R.string.car_safe_checking else R.string.car_safe_video))
        return true
    }

    /** El auto arrancó con una app de video o el espejo abiertos: se pausa y se quita; la otra app sigue. */
    private fun leaveVideo() {
        fun video(component: String?) = component != null && SafeDriving.isVideo(context, pkgOf(component))
        val kept = railKept
        val gone = LinkedHashSet<String>()
        kept?.let { (it.apps.values + listOfNotNull(it.partner?.component)).filterTo(gone, ::video) }
        railPartner?.component?.takeIf(::video)?.let(gone::add)
        if (gone.isNotEmpty()) { railKept = null; railPartner = null }
        var mirror = false
        when {
            mirrorMode -> { mirror = true; showDashboard() }
            appMode && video(currentApp) -> { gone += currentApp!!; showDashboard() }
            splitMode -> {
                val slots = if (railOn) railSlots else listOf(SplitScreen.LEFT, SplitScreen.RIGHT)
                val (bad, good) = slots.partition { video(splitApps[it]) }
                bad.mapNotNullTo(gone) { splitApps[it] }
                when {
                    bad.isEmpty() -> {}
                    good.isEmpty() -> { showDashboard(); railKept = null }
                    railOn -> { bad.forEach(splitApps::remove); railPartner = null; railShow(good) }
                    else -> splitToFullscreen(good.first())
                }
            }
        }
        if (gone.isEmpty() && !mirror) return
        appSession++ // una reproducción por voz a medias ya no sigue
        SessionLog.log("Conducción segura: en marcha, se quita ${gone.map(::pkgOf).ifEmpty { listOf("el espejo") }.joinToString()}")
        for (pkg in gone.map(::pkgOf)) if (!MediaControl.pause(context, pkg)) appCall { it.stopApp(pkg) }
        notice(context.tr(R.string.car_safe_video))
    }

    /**
     * Abre otra app en la pantalla del auto (ADR 0005), en un display del servicio `shell`.
     * Con `uri`, la abre con ese enlace (`component` = "paquete/"); con `start`, la abre con esa llamada al servicio.
     */
    /** Cambia cada vez que se abre una app: las tareas en curso (p. ej. [autoPlay]) saben si siguen vigentes. */
    @Volatile private var appSession = 0

    /**
     * Abre en el auto lo que abriría la notificación en el teléfono (su `contentIntent`: el chat de WhatsApp, el
     * correo…), lanzándolo directamente en el display de apps
     * (es público). Si falla, abre la app.
     */
    private fun openNotification(key: String) {
        // Sin Shizuku no se puede abrir la app en el auto: si es un mensaje, se lee en voz alta.
        if (!ShizukuBridge.advanced()) {
            CarMessages.find(key)?.let { stopDialog(); readConversation(it) } ?: appsUnavailable()
            return
        }
        val n = CarNotifications.find(key) ?: return
        if (videoBlocked(n.pkg)) return
        val component = context.packageManager.getLaunchIntentForPackage(n.pkg)?.component?.flattenToShortString()
            ?: return presentation.toast(context.tr(R.string.session_cannot_open_app))
        val intent = n.intent ?: return showApp(component)
        fun send(svc: IAppDisplay, displayId: Int, slot: Int): String {
            Thread.sleep(NOTIF_SEND_DELAY_MS)
            val sent = try {
                val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    options.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                }
                intent.send(context, 0, null, null, null, null, options.toBundle())
                true
            } catch (e: Exception) {
                SessionLog.log("No se pudo abrir la notificación de ${n.pkg}: $e")
                false
            }
            // Si Android lo bloqueó no avisa: si al rato el display sigue vacío, se abre la app sin más.
            if (sent) Thread.sleep(NOTIF_CHECK_MS)
            return if (sent && svc.hasVisibleTask(slot)) "notificación de ${n.pkg} abierta"
            else "(sin la notificación) " + launchIn(svc, slot, component)
        }
        if (AppMenu.rail(context)) return railFull(component, launch = { svc, slot -> send(svc, slotDisplays[slot] ?: -1, slot) })
        showApp(component, start = { svc -> send(svc, slotDisplays[0] ?: -1, 0) })
    }

    private fun showApp(
        component: String,
        uri: String? = null,
        start: ((IAppDisplay) -> String)? = null,
        after: ((IAppDisplay) -> Unit)? = null,
    ) {
        if (HeadApps.of(component) != null && !AppMenu.rail(context)) return presentation.openHeadApp(component)
        if (videoBlocked(component)) return
        if (AppMenu.rail(context) && start == null) {
            return railFull(
                component,
                uri?.let { u -> { svc, slot -> svc.viewOn(slot, u, component.substringBefore('/')) } },
                after?.let { a -> { svc, _ -> a(svc) } },
            )
        }
        SessionLog.log("Abriendo app en el auto: ${component.substringBefore('/')}")
        DockApps.noteOpened(context, component.substringBefore('/'))
        ShizukuBridge.withService { svc ->
            if (svc == null) return@withService appsUnavailable()
            ensureAwake() // en el mismo hilo de binder: la app se abre ya con el sistema despierto
            leaveMirror() // p. ej. «abre Waze» por voz desde el espejo o la pantalla dividida
            exitSplit()
            appMode = true
            appSession++
            lastLaunchAt = SystemClock.uptimeMillis()
            currentApp = component
            val open = { s: IAppDisplay ->
                s.setSlotDpi(0, dpiFor(component))
                val out = when {
                    start != null -> start(s)
                    uri != null -> s.viewOn(0, uri, component.substringBefore('/'))
                    else -> launchIn(s, 0, component)
                }
                val fresh = if (out.startsWith("(desde cero)")) " (desde cero)" else ""
                SessionLog.log("Display de apps ${slotDisplays[0]}$fresh: ${out.removePrefix("(desde cero) ").lineSequence().lastOrNull().orEmpty()}")
                // En su propio hilo: espera varios segundos y no debe demorar los toques del auto.
                after?.let { task -> Thread({ quietly { task(s) } }, "autoplay").start() }
                Unit
            }
            if (presentation.app?.ready == true) return@withService binderThread.execute { openApp(svc, open) }
            appLaunch = open
            if (presentation.app == null) presentation.showApp(AppScreen(
                presentation.context, ::onAppSurface,
                onAppTouch = { event ->
                    forwardTouch(0, event)
                    if (event.actionMasked == MotionEvent.ACTION_UP) checkEmpty(0) // p. ej. la flecha ← propia de la app en su primera pantalla
                },
                onHome = { showDashboard() },
                onBack = { appBack() },
                onVoice = { startVoice() },
                onVoiceCancel = { cancelVoice() },
                onSplit = { splitWithCurrentApp() },
            ))
        }
    }

    private fun onAppSurface(surface: android.view.Surface?, width: Int, height: Int) {
        val svc = ShizukuBridge.service ?: return
        if (closed) return
        if (surface == null) {
            // Antes de que la vista suelte su superficie, el display deja de dibujar en ella (la app sigue viva).
            quietly { binderThread.submit { quietly { svc.setSlotSurface(0, null) } }.get() }
            return
        }
        val component = currentApp ?: return
        val open = appLaunch
        appLaunch = null
        binderThread.execute {
            openApp(svc) {
                slotDisplays[0] = svc.createSlot(0, surface, width, height, dpiFor(component))
                // Abrir algo en el teléfono desde aquí (la voz, una notificación) requiere «Mostrar sobre otras apps».
                svc.grantOverlay(context.packageName)
                open?.invoke(svc)
            }
        }
    }

    private fun openApp(svc: IAppDisplay, open: (IAppDisplay) -> Unit) {
        try {
            open(svc)
        } catch (e: Exception) {
            SessionLog.log("No se pudo abrir la app: $e")
            main.post { if (!closed && appMode) showDashboard() }
        }
    }

    /**
     * Vigila que el encoder reciba imagen. Nuestra ventana se redibuja sola ~10 veces por segundo (el encoder no repite
     * frames de forma confiable con la pantalla quieta), así que [STALL_MS] sin ningún frame = la superficie del encoder
     * se desconectó → se le vuelve a dar y, si no basta, se crea la pantalla de nuevo.
     */
    private fun watchEncoder() {
        val now = android.os.SystemClock.elapsedRealtime()
        val frames = encoder.encodedFrames
        if (frames != lastFrames) {
            lastFrames = frames
            lastFrameAt = now
            stallRepairs = 0
            return
        }
        if (now - lastFrameAt < STALL_MS || now - lastRepairAt < STALL_MS) return
        lastRepairAt = now
        stallRepairs++
        if (stallRepairs % 2 == 1) {
            // Primero sin perder lo que muestra (pantalla dividida, espejo…): solo se le vuelve a dar la superficie.
            SessionLog.log("Sin imagen del dashboard: se le vuelve a dar la superficie (intento $stallRepairs)")
            quietly { virtualDisplay.surface = null }
            main.postDelayed({ if (!closed) quietly { virtualDisplay.surface = encoder.inputSurface } }, SURFACE_RETRY_MS)
        } else {
            SessionLog.log("Sin imagen del dashboard: se crea de nuevo (intento $stallRepairs)")
            leaveAppMode()
            exitSplit()
            leaveMirror()
            releaseDashboard()
            main.postDelayed({
                if (closed) return@postDelayed
                createDashboard()
                presentation.showHome()
            }, SURFACE_RETRY_MS)
        }
    }
    private var lastFrames = -1L
    private var lastFrameAt = 0L
    private var lastRepairAt = 0L
    private var stallRepairs = 0

    /**
     * Dos apps lado a lado (PoC): cada panel de [SplitScreen] alimenta un display de Shizuku propio. El dashboard
     * sigue siendo el único productor del encoder; Android compone los paneles dentro de nuestra ventana.
     */
    private fun showSplit(left: String, right: String) {
        if (videoBlocked(left, right)) return
        if (AppMenu.rail(context)) return railPair(left, right)
        SessionLog.log("Pantalla dividida: ${left.substringBefore('/')} | ${right.substringBefore('/')}")
        ShizukuBridge.withService { svc ->
            if (svc == null) return@withService appsUnavailable()
            ensureAwake()
            leaveMirror()
            leaveAppMode()
            splitMode = true
            lastLaunchAt = SystemClock.uptimeMillis()
            splitApps[SplitScreen.LEFT] = left
            splitApps[SplitScreen.RIGHT] = right
            presentation.showSplit(SplitScreen(
                presentation.context, ::onSplitSurface, ::onSplitTouch, ::chooseSplit, ::swapSplit, ::backSplit, ::onSplitPickerClosed,
                ratio = splitPrefs.getFloat("ratio", 0.5f).takeIf { it in SplitScreen.SNAPS } ?: 0.5f,
                onRatio = { splitPrefs.edit().putFloat("ratio", it).apply(); SessionLog.log("Dividida: divisor en $it") },
                onFullscreen = { slot -> splitToFullscreen(slot) },
                onVoice = { startVoice() },
                onVoiceCancel = { cancelVoice() },
            ) { showDashboard() })
        }
    }

    /**
     * Densidad del display de cada app. Por defecto [dpi] (botones grandes), pero algunas apps con 480 dp de alto se
     * creen un teléfono en horizontal. Con ≥ 600 dp (tableta) usan su diseño horizontal:
     * - YouTube: fuerza pantalla completa y su ↘↖ no hace nada; en tableta muestra video + lista.
     * - Spotify: "reproduciendo" (con la letra) es una pantalla fija en vertical que Android muestra en una columna;
     *   en tableta es un panel lateral que se expande a pantalla completa en horizontal.
     */
    private fun dpiFor(component: String): Int =
        if (component.substringBefore('/') in TABLET_APPS) minOf(dpi, encoder.height * 160 / TABLET_DP) else dpi

    private val splitPrefs by lazy { context.getSharedPreferences("split", Context.MODE_PRIVATE) }

    /** Última pareja usada (o Maps/Waze a la izquierda y YouTube/música a la derecha), solo si siguen instaladas. */
    private fun savedSplit(): Pair<String, String>? {
        if (!ShizukuBridge.advanced()) { // solo Headapps
            val own = HeadApps.enabled(context).sortedByDescending { it == HeadApp.MAP }.map { it.component }
            val left = splitPrefs.getString("left", null)?.takeIf { it in own } ?: own.firstOrNull() ?: return null
            val right = splitPrefs.getString("right", null)?.takeIf { it in own && it != left } ?: own.firstOrNull { it != left } ?: return null
            return left to right
        }
        val pm = context.packageManager
        fun installed(component: String?) = component?.takeIf {
            if (HeadApps.of(it) != null) return@takeIf AppMenu.rail(context) && HeadApps.launcher(context, it.substringBefore('/')) != null // la bolita solo parte apps de verdad
            runCatching { pm.getActivityInfo(android.content.ComponentName.unflattenFromString(it)!!, 0) }.isSuccess
        }
        fun first(pkgs: List<String>) = pkgs.firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it)?.component?.flattenToShortString() }
        val left = installed(splitPrefs.getString("left", null)) ?: first(SPLIT_LEFT_DEFAULTS) ?: return null
        val right = installed(splitPrefs.getString("right", null)) ?: first(SPLIT_RIGHT_DEFAULTS) ?: return null
        return left to right
    }

    /** Divisor contra un borde: la app de `slot` sigue a pantalla completa (su tarea se mueve, no se relanza). */
    private fun splitToFullscreen(slot: Int) {
        val component = splitApps[slot] ?: return
        SessionLog.log("Dividida: slot $slot (${component.substringBefore('/')}) a pantalla completa")
        exitSplit()
        showApp(component)
    }

    /** App abierta a pantalla completa (para pasarla a la pantalla dividida desde la bolita). */
    private var currentApp: String? = null

    /**
     * ◫ de la bolita: la app a pantalla completa pasa a la pantalla dividida junto a la última pareja usada. Si ya era
     * parte de la pareja, se abre la pareja tal cual; si no, reemplaza al lado de su tipo (navegación a la izquierda,
     * el resto a la derecha).
     */
    private fun splitWithCurrentApp() {
        val current = currentApp
        val pair = pairWith(current) ?: return presentation.toast(context.tr(R.string.session_split_no_apps))
        if (videoBlocked(pair.first, pair.second)) return
        SessionLog.log("Bolita: ${current?.substringBefore('/')} a pantalla dividida")
        showDashboard()
        showSplit(pair.first, pair.second)
    }

    /** Pareja para partir la pantalla con `current` (ver [splitWithCurrentApp]); `null` si no hay apps para el otro lado. */
    private fun pairWith(current: String?): Pair<String, String>? {
        val saved = savedSplit()
        return when {
            current == null -> saved
            saved == null -> null
            current.substringBefore('/') == saved.first.substringBefore('/') -> current to saved.second
            current.substringBefore('/') == saved.second.substringBefore('/') -> saved.first to current
            current.substringBefore('/') in SPLIT_LEFT_DEFAULTS -> current to saved.second
            else -> saved.first to current
        }
    }

    private fun saveSplit() {
        splitPrefs.edit().putString("left", splitApps[railSlots.firstOrNull() ?: SplitScreen.LEFT])
            .putString("right", splitApps[railSlots.lastOrNull() ?: SplitScreen.RIGHT]).apply()
    }

    /** Cambia la app de un panel. Si ya estaba en el otro lado, se intercambian (una app no puede estar en los dos). */
    private fun chooseSplit(slot: Int, component: String) {
        val other = if (slot == SplitScreen.LEFT) SplitScreen.RIGHT else SplitScreen.LEFT
        if (splitApps[other] == component) return swapSplit()
        if (videoBlocked(component)) return onSplitPickerClosed(slot)
        // Misma app: se relanza igual (el panel pudo quedar vacío tras "atrás").
        SessionLog.log("Dividida slot $slot → ${component.substringBefore('/')}")
        splitApps[slot] = component
        saveSplit()
        launchSplit(slot)
    }

    /**
     * Intercambia los lados. `am start --display` con una app ya abierta en otro display mueve su tarea al nuevo, así
     * que basta con relanzar cada una en el otro panel (las apps no se reinician).
     */
    private fun swapSplit() {
        val left = splitApps[SplitScreen.LEFT] ?: return
        val right = splitApps[SplitScreen.RIGHT] ?: return
        SessionLog.log("Dividida: intercambio de lados")
        if (railOn) return railShow(railSlots.reversed()) // solo cambian de lugar
        splitApps[SplitScreen.LEFT] = right
        splitApps[SplitScreen.RIGHT] = left
        saveSplit()
        launchOver(SplitScreen.RIGHT, old = right)
        launchOver(SplitScreen.LEFT, old = left)
    }

    /**
     * La app de `slot` cambió (antes, `old`) con su lado a la vista. Una Headapp la dibuja [RailScreen]; tras
     * ella, el lado estrena superficie y la app se abre al tenerla ([onSplitSurface]).
     */
    private fun launchOver(slot: Int, old: String?) =
        if (HeadApps.of(splitApps[slot]) != null || HeadApps.of(old) != null) railPrepare(slot, null) else launchSplit(slot)

    /** ◀ de la bolita en un lado. */
    private fun backSplit(slot: Int) {
        lastSplitSlot = slot
        appCall { it.keyOn(slot, android.view.KeyEvent.KEYCODE_BACK) }
        checkEmpty(slot)
    }

    /** Selector cerrado sin elegir: si ese lado había quedado vacío (negro), vuelve su app. */
    private fun onSplitPickerClosed(slot: Int) {
        if (slot in splitEmpty) {
            SessionLog.log("Dividida slot $slot: selector cerrado, vuelve ${splitApps[slot]?.substringBefore('/')}")
            launchSplit(slot)
        }
    }

    /** Lados cuya app se cerró con "atrás" (su display está vacío). */
    private val splitEmpty = HashSet<Int>()

    private fun launchSplit(slot: Int) {
        val component = splitApps[slot] ?: return
        splitEmpty -= slot
        lastLaunchAt = SystemClock.uptimeMillis()
        appCall { svc ->
            svc.setSlotDpi(slot, dpiFor(component))
            val out = launchIn(svc, slot, component)
            SessionLog.log("Dividida slot $slot: ${out.lineSequence().lastOrNull().orEmpty()}")
        }
    }

    private fun onSplitSurface(slot: Int, surface: android.view.Surface?, width: Int, height: Int) {
        val svc = ShizukuBridge.service ?: return
        if (closed) return
        if (surface == null) {
            // Antes de que el panel suelte su superficie, el display deja de dibujar en ella (la app sigue viva).
            quietly { binderThread.submit { quietly { svc.setSlotSurface(slot, null) } }.get() }
            return
        }
        val component = splitApps[slot] ?: return
        splitSizes[slot] = width to height
        binderThread.execute {
            try {
                val id = svc.createSlot(slot, surface, width, height, dpiFor(component))
                slotDisplays[slot] = id
                val first = railLaunch.remove(slot)
                // Al mover el divisor solo cambia el tamaño del display: la app ya está ahí y no se relanza.
                if (!splitLaunched.add(slot) && first == null) {
                    SessionLog.log("Dividida slot $slot: ${width}x$height")
                    return@execute
                }
                val out = first?.invoke(svc, slot) ?: launchIn(svc, slot, component)
                SessionLog.log("Dividida slot $slot (display $id, ${width}x$height): ${out.lineSequence().lastOrNull().orEmpty()}")
            } catch (e: Exception) {
                SessionLog.log("Dividida slot $slot: no se pudo abrir: $e")
            }
        }
    }

    private fun onSplitTouch(slot: Int, event: MotionEvent) {
        if (event.actionMasked !in FORWARDED_ACTIONS) return
        lastSplitSlot = slot
        forwardTouch(slot, event)
        if (event.actionMasked == MotionEvent.ACTION_UP) checkEmpty(slot)
    }

    private fun exitSplit() {
        if (!splitMode) return
        splitMode = false
        railSlots = emptyList()
        railPartner = null
        railLaunch.clear()
        binderThread.execute { splitLaunched.clear() }
        splitEmpty.clear()
        presentation.hideSplit()
    }

    /**
     * Espejo (⧉): la pantalla del teléfono dentro del dashboard ([MirrorScreen]), con botones grandes a los costados.
     * Lo hace el servicio `shell` como scrcpy (display que refleja el display 0, con el teléfono en horizontal), sin
     * MediaProjection: no hay que aceptar nada en el teléfono. El panel sigue apagado; si el teléfono está bloqueado
     * se ve (y se usa) la pantalla de bloqueo.
     */
    private fun showMirror() {
        if (mirrorMode) return
        if (!videoOk && SafeDriving.isOn(context)) {
            SessionLog.log("Conducción segura: no se abre el espejo")
            return notice(context.tr(if (parked.calm) R.string.car_safe_checking else R.string.car_safe_video))
        }
        SessionLog.log("Espejo: abriendo")
        ShizukuBridge.withService { svc ->
            if (svc == null) return@withService appsUnavailable()
            ensureAwake()
            leaveAppMode()
            exitSplit()
            mirrorMode = true
            val phoneKey = { code: Int -> appCall { it.keyMirror(code) } }
            presentation.showMirror(MirrorScreen(
                presentation.context, ::onMirrorSurface, ::onMirrorTouch,
                onHome = { showDashboard() },
                onVoice = { startVoice() },
                onVoiceCancel = { cancelVoice() },
                onBack = { phoneKey(android.view.KeyEvent.KEYCODE_BACK) },
                onPhoneHome = { phoneKey(android.view.KeyEvent.KEYCODE_HOME) },
                onRecents = { phoneKey(android.view.KeyEvent.KEYCODE_APP_SWITCH) },
            ))
        }
    }

    private fun onMirrorSurface(surface: android.view.Surface?, width: Int, height: Int) {
        val svc = ShizukuBridge.service ?: return
        if (closed) return
        if (surface == null) {
            // Antes de que la imagen suelte su superficie, el espejo se libera (y el teléfono vuelve a su rotación).
            quietly { binderThread.submit { quietly { svc.releaseMirror() } }.get() }
            SessionLog.log("Espejo: cerrado")
            return
        }
        // Al agregarse, la imagen mide 1×1 hasta que MirrorScreen la ajusta al teléfono: crear el espejo con ese tamaño
        // y luego agrandarlo lo deja en negro mientras la pantalla del teléfono no cambie.
        if (width < MIN_MIRROR_PX || height < MIN_MIRROR_PX) return
        binderThread.execute {
            try {
                svc.createMirror(surface, width, height)
                SessionLog.log("Espejo: ${width}x$height")
            } catch (e: Exception) {
                SessionLog.log("No se pudo abrir el espejo: $e")
                main.post { if (mirrorMode) { presentation.toast(context.tr(R.string.session_mirror_failed)); showDashboard() } }
            }
        }
    }

    private fun onMirrorTouch(event: MotionEvent) = forwardTouch(MIRROR_TARGET, event)

    /** Quita el espejo (al quitar su vista se suelta el display y se restaura la rotación). */
    private fun leaveMirror() {
        if (!mirrorMode) return
        mirrorMode = false
        presentation.hideMirror()
    }

    /** Vuelve al dashboard; la app sigue viva en su display (p. ej. el audio continúa). */
    private fun showDashboard() {
        leaveMirror()
        leaveAppMode()
        // Con la barra: las apps quedan abiertas y se recuerda cómo estaban (raya tenue en el riel del inicio).
        if (railOn) railKept = RailKept(railSlots.toList(), railSlots.associateWith { splitApps.getValue(it) }, railRight, railPartner)
        exitSplit()
        presentation.showHome()
    }

    /** Quita la app a pantalla completa (bolita); sigue viva en su display. */
    private fun leaveAppMode() {
        if (!appMode) return
        appMode = false
        appLaunch = null
        presentation.hideApp()
    }

    // ---- Barra lateral (AppMenu) ----

    private fun pkgOf(component: String) = component.substringBefore('/')

    /**
     * Una app a pantalla completa junto a la barra. Si ya está a la vista se queda en su lado (y el otro se guarda
     * como pareja para volver); si no, ocupa el lado activo ([railNear]). `launch` la abre de otra forma (con
     * un enlace, una búsqueda…); `after` corre después en otro hilo (p. ej. [autoPlay]).
     */
    private fun railFull(
        component: String,
        launch: ((IAppDisplay, Int) -> String)? = null,
        after: ((IAppDisplay, Int) -> Unit)? = null,
    ) {
        if (videoBlocked(component)) return
        ShizukuBridge.withService { svc ->
            if (svc == null && HeadApps.of(component) == null) return@withService appsUnavailable()
            val pkg = pkgOf(component)
            DockApps.noteOpened(context, pkg)
            railKept = null
            ensureAwake()
            leaveMirror()
            leaveAppMode() // si se cambió de bolita a barra con una app abierta
            presentation.showHome() // debajo de la barra queda el dashboard (al volver, se ve sin saltos)
            val target = railSlots.firstOrNull { splitApps[it]?.let(::pkgOf) == pkg }
                ?: railPartner?.takeIf { pkgOf(it.component) == pkg }?.slot
                ?: if (railOn) railNear() else SplitScreen.LEFT
            val other = railSlots.firstOrNull { it != target }
            railPartner = when {
                other != null -> splitApps[other]?.let { RailPartner(other, it, left = if (target in railSlots) railSlots.first() == other else railPartner?.left == false) }
                railOn -> railPartner
                else -> null
            }
            other?.let { splitApps.remove(it) }
            val old = splitApps[target]
            val replacing = old?.let(::pkgOf) != pkg
            splitApps[target] = component
            lastLaunchAt = SystemClock.uptimeMillis()
            SessionLog.log("Barra lateral: $pkg a pantalla completa (slot $target)")
            val task = { s: IAppDisplay, slot: Int ->
                if (replacing) s.setSlotDpi(slot, dpiFor(component))
                val out = launch?.invoke(s, slot) ?: launchIn(s, slot, component)
                after?.let { a -> Thread({ quietly { a(s, slot) } }, "autoplay").start() }
                out
            }
            if (HeadApps.of(component) != null) {
                if (replacing) railPrepare(target, null)
            } else if (target in railSlots && HeadApps.of(old) == null) {
                if (replacing || launch != null) appCall { s -> SessionLog.log("Barra lateral slot $target: ${task(s, target).lineSequence().lastOrNull().orEmpty()}") }
                if (replacing) presentation.rail?.flash(target)
            } else {
                railPrepare(target, task)
            }
            railShow(listOf(target))
        }
    }

    /** Dos apps junto a la barra (la pareja guardada, «Dividir» del dock…). */
    private fun railPair(left: String, right: String) {
        ShizukuBridge.withService { svc ->
            if (svc == null && listOf(left, right).any { HeadApps.of(it) == null }) return@withService appsUnavailable()
            ensureAwake()
            leaveMirror()
            leaveAppMode()
            presentation.showHome()
            railKept = null
            SessionLog.log("Barra lateral: ${pkgOf(left)} | ${pkgOf(right)}")
            // La que ya está a la vista se queda en su slot: solo cambia de lugar.
            val crossed = railSlots.any { splitApps[it] == if (it == SplitScreen.LEFT) right else left }
            val slots = listOf(SplitScreen.LEFT, SplitScreen.RIGHT).let { if (crossed) it.reversed() else it }
            lastLaunchAt = SystemClock.uptimeMillis()
            for ((slot, component) in slots.zip(listOf(left, right))) {
                val old = splitApps[slot]
                val same = slot in railSlots && old == component
                splitApps[slot] = component
                if (!same) {
                    if (slot in railSlots) launchOver(slot, old) else railPrepare(slot, null)
                }
            }
            railPartner = null
            railShow(slots)
        }
    }

    /**
     * Toque en una app del riel o del dock del inicio. Si quedó abierta al volver al inicio, vuelve todo como estaba; si
     * quedaron dos y se toca otra en la barra (`fromBar`), vuelven con ella en lugar de la del lado activo ([railNear]),
     * igual que en la barra de las apps. Si no, se abre a pantalla completa (ChatGPT en su chat de voz y YouTube por su
     * modo propio).
     */
    private fun barTap(component: String, fromBar: Boolean = false) {
        val pkg = pkgOf(component)
        val kept = railKept?.takeIf { AppMenu.rail(context) && it.apps.values.all(::available) }
            ?.takeIf { k -> k.apps.values.any { pkgOf(it) == pkg } || (fromBar && k.slots.size > 1) }
        when {
            kept != null -> railRestore(kept, component)
            pkg == HomeView.CHATGPT -> onMode("chatgpt:voice")
            pkg == HomeView.YOUTUBE -> onMode("YouTube")
            else -> showApp(component)
        }
    }

    /** Se puede abrir: una app del teléfono pide Shizuku; una Headapp, que no la hayan desactivado en el teléfono. */
    private fun available(component: String) =
        if (HeadApps.of(component) == null) ShizukuBridge.advanced() else HeadApps.launcher(context, pkgOf(component)) != null

    /** Vuelve la barra como estaba al tocar Inicio ([railKept]); `component`, si no estaba, reemplaza a la del lado activo. */
    private fun railRestore(kept: RailKept, component: String) {
        ShizukuBridge.withService { svc ->
            if (svc == null && (kept.apps.values + component).any { HeadApps.of(it) == null }) return@withService appsUnavailable()
            ensureAwake()
            leaveMirror()
            leaveAppMode()
            presentation.showHome()
            // La barra cambió de lado mientras tanto (en el inicio o desde el teléfono): la app activa va con ella.
            val flipped = kept.onRight != railRight
            val slots = if (flipped) kept.slots.reversed() else kept.slots
            if (flipped) mirrorRatio()
            val apps = HashMap(kept.apps)
            val pkg = pkgOf(component)
            if (apps.values.none { pkgOf(it) == pkg }) apps[railNear(slots)] = component
            SessionLog.log("Barra lateral: vuelve ${slots.joinToString(" | ") { pkgOf(apps.getValue(it)) }}")
            DockApps.noteOpened(context, pkg)
            lastLaunchAt = SystemClock.uptimeMillis()
            for ((slot, app) in apps) {
                splitApps[slot] = app
                railPrepare(slot, null)
            }
            railPartner = kept.partner?.let { if (flipped) it.copy(left = !it.left) else it }
            lastSplitSlot = apps.entries.first { pkgOf(it.value) == pkg }.key
            railKept = null
            railShow(slots)
        }
    }

    /** Una opción del «Más» de la barra de las apps. */
    private fun railAction(action: CarBar.Action) {
        when (action) {
            CarBar.Action.ALL_APPS -> { showDashboard(); presentation.showApps() }
            CarBar.Action.SPLIT -> onMode("split")
            CarBar.Action.MIRROR -> showMirror()
            CarBar.Action.CLOSE_APPS -> { showDashboard(); railKept = null; closeAllApps() }
        }
    }

    /** El panel de `slot` va a aparecer: al tener superficie se abre su app (o `task`). */
    private fun railPrepare(slot: Int, task: ((IAppDisplay, Int) -> String)?) {
        if (task != null) railLaunch[slot] = task else railLaunch.remove(slot)
        binderThread.execute { splitLaunched.remove(slot) }
    }

    /**
     * Toque en una app de la barra. El lado activo es siempre el que está junto a la barra ([railNear], raya de color):
     * - con una app a la vista, otra distinta parte la pantalla a la mitad y entra junto a la barra;
     * - con dos, otra distinta reemplaza a la que está junto a la barra;
     * - la que está junto a la barra alterna entre pantalla completa y la pareja, cada una en su lugar ([railPartner]);
     * - la del otro lado se invierte con ella: pasa a estar junto a la barra.
     */
    private fun railTap(component: String) {
        if (HeadApps.of(component) == null && !ShizukuBridge.advanced()) return appsUnavailable()
        if (videoBlocked(component)) return
        val pkg = pkgOf(component)
        val onScreen = railSlots.firstOrNull { splitApps[it]?.let(::pkgOf) == pkg }
        when {
            onScreen != null && railSlots.size == 1 -> railJoin()
            onScreen == railNear() -> railFull(splitApps.getValue(onScreen))
            onScreen != null -> {
                DockApps.noteOpened(context, pkg)
                lastSplitSlot = onScreen
                swapSplit()
            }
            railSlots.size == 1 && railPartner?.let { pkgOf(it.component) } == pkg -> railJoin()
            railSlots.size == 1 -> {
                val current = railSlots[0]
                val other = if (current == SplitScreen.LEFT) SplitScreen.RIGHT else SplitScreen.LEFT
                SessionLog.log("Barra lateral: $pkg a pantalla partida (a la mitad)")
                DockApps.noteOpened(context, pkg)
                splitApps[other] = component
                railPartner = null
                lastLaunchAt = SystemClock.uptimeMillis()
                lastSplitSlot = other
                splitPrefs.edit().putFloat("ratio", 0.5f).apply()
                railPrepare(other, null)
                railShow(if (railRight) listOf(current, other) else listOf(other, current))
            }
            else -> {
                val slot = railNear()
                SessionLog.log("Barra lateral: $pkg reemplaza al lado activo (slot $slot)")
                DockApps.noteOpened(context, pkg)
                val old = splitApps[slot]
                splitApps[slot] = component
                lastSplitSlot = slot
                launchOver(slot, old)
                if (HeadApps.of(old) == null && HeadApps.of(component) == null) presentation.rail?.flash(slot)
                railShow(railSlots)
            }
        }
    }

    /** De una app a pantalla completa a la pareja que tenía, cada una en su lado; `false` si no hay pareja. */
    private fun railJoin(): Boolean {
        val current = railSlots.singleOrNull() ?: return false
        val partner = railPartner?.takeIf { it.slot != current && available(it.component) } ?: return false
        SessionLog.log("Barra lateral: vuelve ${pkgOf(partner.component)} al lado")
        railPartner = null
        splitApps[partner.slot] = partner.component
        lastLaunchAt = SystemClock.uptimeMillis()
        railPrepare(partner.slot, null)
        railShow(if (partner.left) listOf(partner.slot, current) else listOf(current, partner.slot))
        return true
    }

    private fun railShow(visible: List<Int>) {
        presentation.uncover()
        val ratio = splitPrefs.getFloat("ratio", 0.5f).takeIf { it in SplitScreen.SNAPS } ?: 0.5f
        val view = presentation.rail ?: RailScreen(
            presentation.context, HomeDock.position(context), HomeDock.mainRight(context), ::onSplitSurface, ::onSplitTouch,
            headAppHost = HeadAppView.Host(
                framed = true,
                listen = { onMode("voice:${it.pkg}") },
                openApp = { pkg -> launcherOf(pkg)?.let(::railTap) },
                navigate = { onMode(it) },
                searchInApp = { pkg, query, play -> launcherOf(pkg)?.let { searchInApp(it, query, play) } },
                close = null,
                cover = presentation::cover,
                shared = { railSlots.size > 1 },
            ),
            onHeadAppOff = ::onEmpty,
            onHeadAppTouch = { slot -> lastSplitSlot = slot },
            onApp = ::railTap,
            onAction = ::railAction,
            onRatio = { splitPrefs.edit().putFloat("ratio", it).apply(); SessionLog.log("Barra lateral: lados en $it") },
            onFullscreen = { slot -> splitApps[slot]?.let { railFull(it) } },
            onMoved = { position, swap, byFinger ->
                if (byFinger) HomeDock.setPosition(context, position)
                SessionLog.log("Barra lateral: pasa a ${position.key}")
                if (swap) {
                    // La app principal se va con la barra, con su mismo tamaño.
                    railPartner = railPartner?.let { it.copy(left = !it.left) }
                    mirrorRatio()
                    if (railOn) railShow(railSlots.reversed())
                }
            },
            onSayTurn = { sayTurn() },
            onVoice = { startVoice() },
            onVoiceCancel = { cancelVoice() },
            onHome = { showDashboard() },
        ).also { presentation.showRail(it) }
        railSlots = visible
        splitMode = true
        if (lastSplitSlot !in visible) lastSplitSlot = visible.first()
        if (visible.size > 1) saveSplit()
        view.show(visible, visible.associateWith { pkgOf(splitApps.getValue(it)) }, ratio, railNear())
    }

    /** Los lados se dan vuelta (la barra cambió de borde): cada app conserva su tamaño. */
    private fun mirrorRatio() {
        val now = splitPrefs.getFloat("ratio", 0.5f)
        splitPrefs.edit().putFloat("ratio", SplitScreen.SNAPS.minBy { kotlin.math.abs(it - (1f - now)) }).apply()
    }

    /**
     * Suelta el wake lock; el panel sigue apagado y el teléfono vuelve a dormir con su tiempo de espera normal
     * (al despertar, el sistema restablece el panel por sí mismo).
     */
    /**
     * Con el teléfono en reposo los displays virtuales quedan en `OFF` y Android deja de dibujar en ellos (ni el
     * dashboard ni las apps). Mientras el auto está conectado: sistema despierto + panel físico apagado (ADR 0005).
     * Sin Shizuku el panel queda encendido (atenuado por el sistema).
     */
    private fun keepAwakeWithPanelOff() {
        acquireAwake()
        ShizukuBridge.withService { svc ->
            if (svc == null || closed) return@withService
            panelOff(svc)
        }
    }

    /** Apaga el panel físico (el sistema sigue despierto para que los displays del auto se dibujen). */
    private fun panelOff(svc: IAppDisplay) {
        panelOffPending = false
        binderThread.execute {
            Thread.sleep(PANEL_OFF_DELAY_MS) // que el sistema termine de despertar antes de apagar el panel
            quietly { svc.setPanelOn(false) }
            panelIsOff = true
        }
    }

    /**
     * Si el sistema se durmió (p. ej. el auto se desconectó un rato y el teléfono se bloqueó solo), lo despierta con
     * el panel apagado. Dormido, el dashboard aún se ve, pero Android detiene al instante las apps que se abren en el
     * auto (YouTube: RESUMED → STOPPED en el mismo segundo) y su display deja de dibujarse: el auto queda congelado.
     * Se llama al reconectarse el auto y antes de abrir una app. Si el teléfono está en uso no hace nada.
     */
    fun ensureAwake() {
        if (closed) return
        if (context.getSystemService(android.os.PowerManager::class.java).isInteractive) return
        SessionLog.log("El teléfono estaba dormido: se despierta con el panel apagado")
        awake.release()
        acquireAwake()
        ShizukuBridge.withService { svc ->
            if (svc == null || closed) return@withService
            binderThread.execute { quietly { svc.wake() } }
            panelOff(svc)
        }
    }

    /** El panel físico lo apagamos nosotros (y nadie lo volvió a encender con el botón). */
    @Volatile private var panelIsOff = false

    /** true si el panel aún no se apagó porque Shizuku no estaba (se aplica cuando vuelva). */
    private var panelOffPending = true
    private var shizukuLost = false

    /**
     * Shizuku murió o volvió (ver [ShizukuBridge]). Si muere con una app abierta, su display desaparece con el
     * servicio: volvemos al dashboard en vez de dejar la imagen congelada. Al volver, se reaplica lo pendiente.
     */
    private val onShizuku: (IAppDisplay?) -> Unit = { svc ->
        if (!closed) {
            if (svc == null) {
                shizukuLost = true
                panelOffPending = true
                keepHeadApps()
                if (mirrorMode) {
                    mirrorMode = false
                    presentation.hideMirror()
                }
                if (appMode) {
                    leaveAppMode()
                    presentation.showHome()
                }
                notice(context.tr(if (ShizukuBridge.forcedBasic) R.string.session_basic_mode_apps_off else R.string.session_shizuku_stopped))
            } else {
                // Con la bolita, la barra junto a las Headapps era solo por el modo básico.
                if (railOn && !AppMenu.rail(context)) { showDashboard(); railKept = null }
                if (shizukuLost) notice(context.tr(R.string.session_advanced_mode))
                shizukuLost = false
                ShizukuBridge.clearNotRunning(context)
                applyCarAppOps(carHere = true)
                if (panelOffPending && awake.isHeld) panelOff(svc)
            }
        }
    }

    /** Sin Shizuku se van las apps del teléfono; las Headapps que estaban a la vista siguen. */
    private fun keepHeadApps() {
        fun own(component: String?) = HeadApps.of(component) != null
        railKept = railKept?.takeIf { k -> k.apps.values.all(::own) && k.partner?.component.let { it == null || own(it) } }
        railPartner = railPartner?.takeIf { own(it.component) }
        val (stay, gone) = railSlots.partition { own(splitApps[it]) }
        if (stay.isEmpty()) return exitSplit()
        if (gone.isEmpty()) return
        gone.forEach(splitApps::remove)
        railShow(stay)
    }

    private fun releaseAwake() {
        if (awake.isHeld) awake.release()
    }

    /**
     * El botón de encendido duerme el sistema aunque haya wake lock, y con él todos los displays: el auto quedaba en
     * negro (YouTube seguía sonando). Como el sistema sigue despierto con el panel apagado, para Android la pantalla
     * está «encendida» y el botón siempre la «apaga». Se interpreta qué quería el usuario:
     * - panel apagado por nosotros → quería **encender** la pantalla del teléfono: se despierta y se deja el panel.
     * - panel encendido (usaba el teléfono) → quería **apagarla**: se despierta y se apaga solo el panel.
     * Sin auto conectado solo se atiende lo primero (si no, harían falta dos pulsaciones para encender).
     */
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, intent: android.content.Intent) {
            if (closed) return
            val svc = ShizukuBridge.connectedService
            val sinceWake = android.os.SystemClock.elapsedRealtime() - lastOwnWake
            binderThread.execute {
                val reason = svc?.let { runCatching { it.lastSleepReason() }.getOrNull() }?.takeIf { it >= 0 }
                main.post { onScreenOff(reason, sinceWake) }
            }
        }
    }

    /**
     * La pantalla se apagó. Si fue el **sistema** (tiempo de espera) y no el usuario (botón de encendido o doble toque),
     * el teléfono ignora nuestro wake lock (visto en Xiaomi/HyperOS, issue #10): despertarlo otra vez solo lo hace
     * parpadear, así que esos apagados se dejan. Los del usuario se atienden siempre (ver [SleepJudge]). El motivo se
     * lee con Shizuku (`getLastSleepReason`).
     */
    private fun onScreenOff(reason: Int?, sinceWake: Long) {
        if (closed) return
        val known = sleepJudge.systemSleeps
        if (!sleepJudge.shouldWake(reason, sinceWake)) {
            if (!known) SessionLog.log(
                "Pantalla del teléfono apagada por el sistema (motivo ${reason ?: "desconocido, sin Shizuku"}) aunque " +
                    "Headlink pidió mantenerla encendida: este teléfono no respeta el wake lock; no se vuelve a encender " +
                    "para que no parpadee",
            )
            return
        }
        val turnOn = panelIsOff
        // Encender siempre funciona; apagar solo el panel tiene sentido con el auto conectado.
        if (!turnOn && MirrorService.instance?.isCarConnected != true) return
        SessionLog.log(
            "${if (reason == SleepJudge.DOUBLE_TAP) "Doble toque" else "Botón de encendido"} (motivo ${reason ?: "desconocido"}): " +
                if (turnOn) "se enciende la pantalla del teléfono (el auto sigue)"
                else "se apaga solo el panel del teléfono (el auto sigue)",
        )
        awake.release()
        acquireAwake() // ACQUIRE_CAUSES_WAKEUP; puede no bastar en Android 14+, por eso también vía Shizuku
        ShizukuBridge.withService { svc ->
            if (svc == null || closed) return@withService
            binderThread.execute { quietly { svc.wake() } }
            if (turnOn) {
                panelIsOff = false
                binderThread.execute { quietly { svc.setPanelOn(true) } } // ya encendido; deja de vigilar el lector
            } else {
                panelOff(svc)
            }
        }
    }

    /** Toma el wake lock (que despierta la pantalla) y anota cuándo, para reconocer los apagados del sistema. */
    private fun acquireAwake() {
        lastOwnWake = android.os.SystemClock.elapsedRealtime()
        awake.acquire()
    }

    @Volatile private var lastOwnWake = 0L
    private val sleepJudge = SleepJudge()

    private fun appBack() {
        appCall { it.key(android.view.KeyEvent.KEYCODE_BACK) }
        checkEmpty(0)
    }

    /**
     * Tras "atrás" en la primera pantalla de una app, su display queda vacío (sin escritorio: se ve negro). Se consulta
     * cada [EMPTY_POLL_MS] durante [EMPTY_WATCH_MS] para reaccionar apenas se cierra: a pantalla completa se vuelve al
     * dashboard; en la dividida se abre el selector de ese lado. Mientras la app siga abierta no pasa nada.
     */
    private fun checkEmpty(slot: Int) {
        emptyChecks.remove(slot)?.let { main.removeCallbacks(it) }
        val until = SystemClock.uptimeMillis() + EMPTY_WATCH_MS
        val check = object : Runnable {
            override fun run() {
                appCall { svc ->
                    val empty = !svc.hasVisibleTask(slot)
                    main.post {
                        if (emptyChecks[slot] !== this) return@post // reemplazado por un "atrás" más nuevo
                        if (slot != 0 && HeadApps.of(splitApps[slot]) != null) { emptyChecks.remove(slot); return@post }
                        when {
                            empty -> {
                                emptyChecks.remove(slot)
                                onEmpty(slot)
                            }
                            SystemClock.uptimeMillis() < until -> main.postDelayed(this, EMPTY_POLL_MS)
                            else -> emptyChecks.remove(slot)
                        }
                    }
                }
            }
        }
        emptyChecks[slot] = check
        main.postDelayed(check, EMPTY_POLL_MS)
    }

    private fun onEmpty(slot: Int) {
        if (slot == 0 && appMode) {
            SessionLog.log("La app se cerró: vuelta al dashboard")
            showDashboard()
        } else if (slot != 0 && railOn) {
            val other = railSlots.firstOrNull { it != slot }
            SessionLog.log("Barra lateral: la app del slot $slot se cerró")
            if (other == null) return showDashboard()
            splitApps.remove(slot)
            railPartner = null
            railShow(listOf(other))
        } else if (slot != 0 && splitMode) {
            SessionLog.log("Dividida slot $slot: la app se cerró, se abre el selector")
            splitEmpty += slot
            presentation.splitPicker(slot)
        }
    }

    private val emptyChecks = HashMap<Int, Runnable>()

    /** Última vez que se abrió una app (pantalla completa o un lado): hasta [EMPTY_GRACE_MS] después no se vigila. */
    private var lastLaunchAt = 0L
    /** Seguidos sin tarea visible, por slot ([watchEmpty]). */
    private val emptyTicks = HashMap<Int, Int>()

    /**
     * Vigilancia continua (cada [STATS_MS]) de que el display de apps no quede vacío. [checkEmpty] solo mira
     * [EMPTY_WATCH_MS] después de un «atrás», pero la app también puede irse por su cuenta o tarde: abierta desde una
     * notificación, WhatsApp abre el chat en una tarea propia y al salir de él se va (o abre su inicio en la pantalla
     * del teléfono) después de ese margen; el auto quedaba en negro (2026-12-07). Con [EMPTY_TICKS] consultas seguidas
     * sin tarea visible se hace lo mismo que tras «atrás»: dashboard a pantalla completa, selector en la dividida.
     */
    private fun watchEmpty() {
        val slots = when {
            appMode -> listOf(0)
            splitMode -> splitApps.keys.filter { it !in splitEmpty && HeadApps.of(splitApps[it]) == null }
            else -> emptyList()
        }.filter { it !in emptyChecks }
        if (slots.isEmpty() || SystemClock.uptimeMillis() - lastLaunchAt < EMPTY_GRACE_MS) {
            emptyTicks.clear()
            return
        }
        val launchedAt = lastLaunchAt
        appCall { svc ->
            val empty = slots.filter { !svc.hasVisibleTask(it) }
            main.post {
                if (launchedAt != lastLaunchAt) return@post // se abrió otra cosa mientras tanto
                for (slot in slots) {
                    val n = if (slot in empty) (emptyTicks[slot] ?: 0) + 1 else 0
                    emptyTicks[slot] = n
                    val stillShown = if (slot == 0) appMode else splitMode && slot !in splitEmpty
                    if (n >= EMPTY_TICKS && stillShown && slot !in emptyChecks) {
                        emptyTicks.remove(slot)
                        SessionLog.log("Display de apps vacío sin «atrás» (slot $slot)")
                        onEmpty(slot)
                    }
                }
            }
        }
    }

    private fun appCall(block: (IAppDisplay) -> Unit) {
        val svc = ShizukuBridge.service ?: return
        if (closed) return
        binderThread.execute { quietly { block(svc) } }
    }

    private var closed = false

    init {
        ShizukuBridge.addListener(onShizuku)
        parked.start()
        keepAwakeWithPanelOff() // después de declarar wake lock, hilo de binder y `closed`
        context.registerReceiver(screenOff, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF))
        // La voz empieza activa (si una sesión anterior terminó de golpe sin devolverla, vuelve aquí).
        CarNavigation.voiceMuted = false
        applyCarAppOps(carHere = true)
    }

    /**
     * Se llama al terminar [close], cuando el servicio de apps ya restauró los permisos de audio e imagen en imagen y
     * soltó los displays (en otro hilo). Lo usa «Cerrar» de la notificación para cerrar las apps y desconectar Shizuku
     * después, sin cortar esa limpieza.
     */
    @Volatile var onReleased: (() -> Unit)? = null

    override fun close() {
        if (closed) return
        closed = true
        parked.stop()
        Leitmotiv.stop()
        debugVoice = null
        main.removeCallbacks(statsTick)
        quietly { context.unregisterReceiver(screenOff) }
        voice?.stop()
        VoiceActivity.close()
        CarMessages.endSession()
        speaker?.shutdown()
        speaker = null
        ShizukuBridge.removeListener(onShizuku)
        appMode = false
        mirrorMode = false
        splitMode = false
        CarNavigation.voiceMuted = false
        ShizukuBridge.service?.let { svc ->
            binderThread.execute {
                quietly {
                    val navApps = synchronized(opApps) { opApps + CarNavigation.VOICE_APPS }
                    navApps.forEach { svc.setAppAudio(it, true) }
                    (navApps + PIP_APPS).forEach { svc.setAppPip(it, true) }
                    svc.release()
                }
                onReleased?.invoke()
            }
        } ?: onReleased?.invoke()
        releaseAwake()
        binderThread.shutdown()
        releaseDashboard()
    }

    companion object {
        /** Pruebas de la versión debug: recibe una frase como si viniera del micrófono (ver DebugVoiceReceiver). */
        @Volatile var debugVoice: ((String) -> Unit)? = null
        /** 1920×720 a 240 dpi = 1280×480 dp: botones grandes para una pantalla de auto. Para otras, [CarScale]. */
        const val DEFAULT_DPI = 240
        /** Acciones de toque que se reenvían a las apps (con varios dedos: POINTER_DOWN/UP). */
        private val FORWARDED_ACTIONS = setOf(
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP,
        )
        /** `touchPointers` al espejo del teléfono (en vez de un slot de display). */
        private const val MIRROR_TARGET = -1
        /** Sin ningún frame del encoder durante este tiempo = sin productor (ver watchEncoder). */
        private const val STALL_MS = 2_000L
        private const val SURFACE_RETRY_MS = 200L
        private const val STATS_MS = 1_000L
        /** Enlace de la app de ChatGPT que abre directo el chat de voz (su `ChatGptDeeplinkActivity` acepta `/voice`). */
        private const val CHATGPT_VOICE_URI = "https://chatgpt.com/voice"
        private const val NOTIF_SEND_DELAY_MS = 300L
        private const val NOTIF_CHECK_MS = 1_500L

        const val PANEL_OFF_DELAY_MS = 800L
        const val MIN_MIRROR_PX = 64

        /** Cuánto se ve lo entendido antes de ejecutarlo. */
        const val VOICE_ECHO_MS = 700L
        /** Pausa entre la lectura de una conversación y la siguiente. */
        const val MESSAGE_GAP_MS = 800L
        /** Entre dos llamadas desde el widget de favoritos: toques de más no llaman dos veces. */
        const val CALL_REPEAT_MS = 3_000L
        /** Contactos que se ofrecen como máximo cuando el nombre encaja con varios. */
        const val MAX_CALL_OPTIONS = 3
        /** Orden hablada que se sugiere en los avisos. // voz: queda en español */
        const val READ_MESSAGES_COMMAND = "lee mis mensajes"

        /** «Pon X»: cada cuánto se lee la interfaz buscando el resultado, y cuántas veces. */
        const val AUTOPLAY_WAIT_MS = 1_200L
        const val AUTOPLAY_TRIES = 8
        /** Borde superior del primer resultado de YouTube (debajo de la barra de búsqueda, a 192 dpi). */
        const val YT_FIRST_TOP = 72

        val YOUTUBE_APPS = UiDump.YOUTUBE

        /** Apps que no rearman su diseño al pasar de la pantalla del teléfono a la del auto ([launchIn]). */
        val RELAYOUT_APPS = YOUTUBE_APPS
        val YT_MUSIC_APPS = AppCatalog.YT_MUSIC.toSet()
        val MUSIC_APPS = listOf("com.spotify.music") + AppCatalog.YT_MUSIC

        /** Nombre dicho (normalizado) → paquetes, en orden de preferencia. */
        val KNOWN_APPS = mapOf(
            "youtube" to AppCatalog.YOUTUBE,
            "youtube music" to AppCatalog.YT_MUSIC,
            "yt music" to AppCatalog.YT_MUSIC,
            "spotify" to listOf("com.spotify.music"),
            "maps" to listOf("com.google.android.apps.maps"),
            "waze" to listOf("com.waze"),
        )

        /** Cómo se suele decir el nombre → nombre de la app (normalizados). */
        /** «abre la tele»: el nombre visible cambia con el idioma y la voz es en español. */
        val TV_NAMES = setOf("tv", "tele", "television", "televisor")
        val APP_ALIASES = mapOf(
            "mapas" to "maps", "google maps" to "maps", "mapa" to "maps",
            "musica de youtube" to "youtube music", "youtube musica" to "youtube music",
            "el youtube" to "youtube", "el spotify" to "spotify",
        )

        /** Tras "atrás"/toque: cada cuánto y durante cuánto se mira si la app se cerró. */
        const val EMPTY_POLL_MS = 100L
        const val EMPTY_WATCH_MS = 1_500L
        /** Margen tras abrir una app antes de vigilar si su display quedó vacío ([watchEmpty]). */
        const val EMPTY_GRACE_MS = 6_000L
        const val EMPTY_TICKS = 2

        /** Apps a las que se les quita la imagen en imagen mientras el auto está conectado ([applyCarAppOps]). */
        private val PIP_APPS = listOf(Places.MAPS, Places.WAZE) + AppCatalog.YOUTUBE

        /** Ancho mínimo (dp) con el que las apps usan su diseño de tableta. */
        const val TABLET_DP = 600

        /** Apps que se ven mejor con diseño de tableta en la pantalla del auto. */
        val TABLET_APPS = (AppCatalog.YOUTUBE + "com.spotify.music" + AppCatalog.YT_MUSIC).toSet()

        /** Pareja inicial de la pantalla dividida: navegación a la izquierda, video o música a la derecha. */
        val SPLIT_LEFT_DEFAULTS = listOf("com.google.android.apps.maps", "com.waze")
        val SPLIT_RIGHT_DEFAULTS = AppCatalog.YOUTUBE + "com.spotify.music" + AppCatalog.YT_MUSIC
    }
}

/** Ventana de la app que vive en el display del auto; alterna entre dashboard y lanzador de apps (ADR 0003/0005). */
class DashboardPresentation(
    context: Context,
    display: android.view.Display,
    private val onMode: (String) -> Unit,
) : Presentation(context, display) {
    private lateinit var root: android.widget.FrameLayout
    private lateinit var dashboard: HomeView
    private var apps: AppsScreen? = null
    private var split: SplitScreen? = null

    /**
     * El encoder del S25 (c2) no repite el último frame aunque se pida `KEY_REPEAT_PREVIOUS_FRAME_AFTER`: con la
     * pantalla quieta deja de salir video y el auto se congela. Se redibuja la ventana ~10 veces por segundo.
     */
    private val ticker = object : Runnable {
        override fun run() {
            window?.decorView?.invalidate()
            window?.decorView?.postDelayed(this, TICK_MS)
        }
    }

    override fun onStart() {
        super.onStart()
        window?.decorView?.post(ticker)
    }

    override fun onStop() {
        window?.decorView?.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = android.widget.FrameLayout(getContext())
        dashboard = buildHome()
        root.addView(dashboard)
        setContentView(root)
    }

    private fun buildHome(): HomeView = HomeView(getContext(), onThemeChange = { rebuildHome() }) { mode ->
        if (mode == "Apps") showApps() else onMode(mode)
    }.also { it.cover = ::cover }

    /** Cambio de tema: se recrea la pantalla de inicio con los nuevos colores. */
    private fun rebuildHome() {
        root.post {
            val old = dashboard
            val visible = old.visibility
            dashboard = buildHome().apply { visibility = visible }
            root.addView(dashboard, root.indexOfChild(old))
            root.removeView(old)
            restHome()
            // El lanzador de apps también lleva el tema: se rehace la próxima vez que se abra.
            apps?.let { root.removeView(it) }
            apps = null
        }
    }

    /** Pantalla de arranque encima de todo ([CarSplash]); se quita sola al terminar. */
    fun showSplash(onBegin: () -> Unit) {
        val splash = CarSplash(getContext(), onBegin) {}
        root.addView(splash, android.widget.FrameLayout.LayoutParams(-1, -1))
        splash.elevation = 100f
        splash.start()
    }

    private var covered: android.view.View? = null
    private var leaveCover: (() -> Unit)? = null

    /** Una vista de una Headapp sobre todo lo demás, en negro ([HeadAppView.Host.cover]). */
    fun cover(view: android.view.View?, leave: (() -> Unit)?) {
        covered?.let(root::removeView)
        leaveCover = leave
        covered = view?.let { v ->
            android.widget.FrameLayout(getContext()).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
                isClickable = true
                addView(v, android.widget.FrameLayout.LayoutParams(-1, -1))
                root.addView(this, android.widget.FrameLayout.LayoutParams(-1, -1))
            }
        }
        stats?.bringToFront()
    }

    /** Vuelve a verse la pantalla; `false` si no había nada encima. */
    fun uncover(): Boolean {
        if (covered == null) return false
        leaveCover?.invoke() ?: cover(null, null)
        return true
    }

    fun showHome() {
        uncover()
        hideCalendarPicker()
        apps?.visibility = android.view.View.GONE
        dashboard.visibility = android.view.View.VISIBLE
        dashboard.showHome()
    }

    fun toast(message: String) = dashboard.toast(message)

    fun voice(text: String?, hint: String? = null) {
        if (text != null && dashboard.visibility != android.view.View.VISIBLE) showHome()
        dashboard.voice(text, hint)
    }

    /** Muestra la pantalla dividida encima de todo; al quitarla, sus paneles sueltan sus superficies. */
    fun showSplit(view: SplitScreen) {
        uncover()
        hideSplit()
        split = view
        root.addView(view)
        restHome()
    }

    private var mirror: MirrorScreen? = null

    /** Espejo encima de todo; al quitarlo, su imagen suelta la superficie (y el display espejo). */
    fun showMirror(view: MirrorScreen) {
        uncover()
        hideMirror()
        mirror = view
        root.addView(view)
        restHome()
    }

    /** Una app a pantalla completa ([AppScreen]) encima de todo; al quitarla suelta la superficie de su display. */
    var app: AppScreen? = null
        private set

    fun showApp(view: AppScreen) {
        uncover()
        hideApp()
        app = view
        root.addView(view)
        restHome()
    }

    fun appVoice(text: String?) = app?.voice(text)
    fun appNotice(message: String) = app?.notice(message)

    fun hideApp() {
        app?.let { root.removeView(it) }
        app = null
        restHome()
    }

    fun mirrorVoice(text: String?) = mirror?.voice(text)
    fun mirrorNotice(message: String) = mirror?.notice(message)

    fun hideMirror() {
        mirror?.let { root.removeView(it) }
        mirror = null
        restHome()
    }

    private var calendarPicker: AppsScreen? = null

    /** «Calendario por defecto»: las apps de calendario en tarjetas grandes; tocar una la elige ([onPick]). */
    fun calendarPicker(packages: Set<String>, onPick: (component: String) -> Unit) {
        hideCalendarPicker()
        val picker = AppsScreen(getContext(), onHome = { hideCalendarPicker() }, title = getContext().tr(R.string.session_default_calendar),
            closeIsHome = false, only = packages) { component -> hideCalendarPicker(); onPick(component) }
        calendarPicker = picker
        root.addView(picker)
    }

    private fun hideCalendarPicker() {
        calendarPicker?.let { root.removeView(it) }
        calendarPicker = null
    }

    fun splitPicker(slot: Int) = split?.openPicker(slot)
    fun splitVoice(text: String?) = split?.voice(text) ?: rail?.voice(text)
    fun splitNotice(message: String) = split?.notice(message) ?: rail?.notice(message)

    fun hideSplit() {
        split?.let { root.removeView(it) }
        split = null
        rail?.let { root.removeView(it) }
        rail = null
        restHome()
    }

    /** Apps con la barra lateral ([RailScreen]) encima de todo; al quitarla, sus paneles sueltan sus superficies. */
    var rail: RailScreen? = null
        private set

    fun showRail(view: RailScreen) {
        hideSplit()
        rail = view
        root.addView(view)
        restHome()
    }

    /** Tapado, el inicio descansa. */
    private fun restHome() = dashboard.setCovered(split != null || rail != null || app != null || mirror != null)

    /** Las Headapps a la vista, en un lado o en el inicio; «Radio» y «TV» antes, que solo toman lo que es suyo. */
    fun headAppsInView(): List<HeadApp> = listOf(HeadApp.RADIO, HeadApp.TV, HeadApp.MUSIC).filter { app ->
        if (rail != null) rail?.headApp(app) != null else dashboard.visibility == android.view.View.VISIBLE && dashboard.openedHeadApp == app
    }

    /** Lo dicho, para esa Headapp; `false` si no está a la vista o no es para ella. */
    fun say(app: HeadApp, query: String, play: Boolean): Boolean =
        if (rail != null) rail?.headApp(app)?.say(query, play) == true else app in headAppsInView() && dashboard.say(query, play)

    /** Con la bolita no hay lados para las Headapps: va en el lugar de los widgets. */
    fun openHeadApp(component: String) {
        showHome()
        HeadApps.of(component)?.let(dashboard::openHeadApp)
    }

    fun back() { if (dashboard.visibility != android.view.View.VISIBLE || !dashboard.back()) showHome() }

    private var stats: android.widget.TextView? = null

    /** Estadísticas de transmisión arriba a la izquierda; `null` las oculta. Siempre por encima del resto. */
    fun setStats(text: String?) {
        if (!::root.isInitialized) return
        if (text == null) {
            stats?.let { root.removeView(it) }
            stats = null
            return
        }
        val v = stats ?: StatsOverlay.view(getContext()).also {
            val margin = (8 * CarScale.current / 160f).toInt()
            root.addView(it, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP or android.view.Gravity.START,
            ).apply { setMargins(margin, margin, 0, 0) })
            stats = it
        }
        v.text = text
        v.bringToFront()
    }

    private companion object {
        const val TICK_MS = 100L
    }

    fun showApps() {
        SessionLog.log("Lanzador de apps")
        val a = apps ?: AppsScreen(getContext(), onHome = { showHome() }, headApps = true, onLaunch = { onMode("app:$it") }).also {
            apps = it
            root.addView(it)
        }
        a.refreshPinned()
        a.visibility = android.view.View.VISIBLE
        dashboard.visibility = android.view.View.GONE
    }
}
