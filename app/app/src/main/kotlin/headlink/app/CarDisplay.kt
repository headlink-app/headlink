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

    // Al abrir una app el display del dashboard se libera (el encoder admite un solo productor) y al volver se
    // crea de nuevo: reasignarle la superficie lo deja sin capa ("Invalid layer stack") y el auto se congela.
    private lateinit var virtualDisplay: VirtualDisplay
    private lateinit var presentation: DashboardPresentation

    private fun createDashboard() {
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

    /** Display del servicio `shell` donde se abren otras apps (YouTube, Maps…); -1 = aún no creado. */
    private var appDisplayId = -1
    private var appMode = false
    private var nav: FloatingNav? = null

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
    private var railPartner: Pair<Int, String>? = null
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

    /** Recuadro de [StreamStats] sobre el display de apps (en el dashboard va dentro de la Presentation). */
    private var statsWindow: StatsOverlay.Window? = null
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
        val on = StatsOverlay.enabled(context)
        val onApps = on && appMode && appDisplayId >= 0
        if (!onApps || statsWindow?.displayId != appDisplayId) {
            statsWindow?.close()
            statsWindow = null
        }
        if (onApps) {
            try {
                (statsWindow ?: StatsOverlay.Window(context, appDisplayId).also { statsWindow = it }).show(text)
            } catch (e: Exception) {
                statsWindow = null
            }
        }
        if (!appMode) presentation.setStats(if (on) text else null)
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
        if (appMode) return dispatchToApp(gesture)
        // En el dashboard: un MotionEvent con todos los dedos; la pantalla dividida y el espejo los reenvían.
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
                appMode -> appBack()
                mirrorMode -> appCall { it.keyMirror(android.view.KeyEvent.KEYCODE_BACK) }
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
                else savedSplit()?.let { (l, r) -> showSplit(l, r) } ?: presentation.toast(context.tr(R.string.session_split_no_apps))
            else -> when {
                mode.startsWith("app:") -> showApp(mode.removePrefix("app:"))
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
            appMode -> nav?.voice(text)
            mirrorMode -> presentation.mirrorVoice(text)
            splitMode -> presentation.splitVoice(text)
            else -> presentation.voice(text, hint)
        }
    }

    private fun notice(message: String) {
        when {
            appMode -> nav?.notice(message)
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
            is VoiceCommand.OpenApp -> findApp(command.name)?.let { openForVoice(it) }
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
        val component = appName?.let { findApp(it) }
            // Con la pantalla dividida, sin app dicha: la de música o video que esté en un lado.
            ?: splitApps.values.firstOrNull { appName == null && it.substringBefore('/') in MUSIC_APPS + YOUTUBE_APPS }?.takeIf { splitMode }
            ?: MediaControl.currentPackage(context)?.takeIf { appName == null }?.let(::launcherOf)
            ?: MUSIC_APPS.firstNotNullOfOrNull(::launcherOf)
            ?: return notice(if (appName != null) context.tr(R.string.session_app_not_found, appName) else context.tr(R.string.session_no_music_app, query))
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
        // Apps conocidas por paquete: el nombre visible no siempre coincide con lo que se dice.
        KNOWN_APPS[name]?.firstNotNullOfOrNull(::launcherOf)?.let { return it }
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(
            android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0,
        ).map { VoiceCommand.normalize(it.loadLabel(pm).toString()) to "${it.activityInfo.packageName}/${it.activityInfo.name}" }
        return apps.firstOrNull { it.first == name }?.second
            // Entre varias coincidencias, la de nombre más largo («youtube music» antes que «youtube»).
            ?: apps.filter { it.first.startsWith(name) || name.startsWith(it.first) }.maxByOrNull { it.first.length }?.second
            ?: apps.firstOrNull { name.length >= 4 && name in it.first }?.second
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

    /**
     * Abre otra app en la pantalla del auto (ADR 0005): el encoder pasa a recibir el display del servicio `shell`.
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
        // Con la barra lateral nuestra ventana (la barra) ya está a la vista en el auto.
        if (AppMenu.rail(context)) return railFull(component, launch = { svc, slot -> send(svc, slotDisplays[slot] ?: -1, slot) })
        showApp(component, start = { svc ->
            // Android solo deja abrir el PendingIntent si quien lo envía tiene una ventana visible: esperamos a que la
            // bolita flotante esté en el display de apps (showNav ya está en cola en el hilo principal).
            val navShown = java.util.concurrent.CountDownLatch(1)
            main.post { navShown.countDown() }
            navShown.await(2, java.util.concurrent.TimeUnit.SECONDS)
            send(svc, appDisplayId, 0)
        })
    }

    private fun showApp(
        component: String,
        uri: String? = null,
        start: ((IAppDisplay) -> String)? = null,
        after: ((IAppDisplay) -> Unit)? = null,
    ) {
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
            leaveMirror() // p. ej. «abre Waze» por voz desde el espejo
            releaseDashboard() // el encoder solo admite un productor a la vez
            appMode = true
            appSession++
            lastLaunchAt = SystemClock.uptimeMillis()
            currentApp = component
            binderThread.execute {
                try {
                    appDisplayId = svc.create(encoder.inputSurface, encoder.width, encoder.height, dpiFor(component))
                    svc.grantOverlay(context.packageName)
                    main.post { showNav() }
                    val out = when {
                        start != null -> start(svc)
                        uri != null -> svc.viewOn(0, uri, component.substringBefore('/'))
                        else -> launchIn(svc, 0, component)
                    }
                    val fresh = if (out.startsWith("(desde cero)")) " (desde cero)" else ""
                    SessionLog.log("Display de apps $appDisplayId$fresh: ${out.removePrefix("(desde cero) ").lineSequence().lastOrNull().orEmpty()}")
                    // En su propio hilo: espera varios segundos y no debe demorar los toques del auto.
                    after?.let { task -> Thread({ quietly { task(svc) } }, "autoplay").start() }
                } catch (e: Exception) {
                    SessionLog.log("No se pudo abrir la app: $e")
                    android.os.Handler(android.os.Looper.getMainLooper()).post { showDashboard() }
                }
            }
        }
    }

    /**
     * Vigila que el encoder tenga productor. Al cambiar de display (dashboard ↔ apps) la superficie del encoder pasa de
     * uno a otro, pero soltar el viejo es asíncrono (lo hace SurfaceFlinger): si el nuevo llega antes, su conexión falla
     * («already connected»), luego el viejo se desconecta y el encoder queda sin productor; el auto se congela aunque la
     * app se abra (2026-12-05, Waze y Maps desde Trabajo). Con un productor siempre sale al menos un frame cada 100 ms
     * (`REPEAT_PREVIOUS_FRAME_AFTER`), así que [STALL_MS] sin ninguno = desconectado → se reconecta el display actual.
     * (Tras desconectarse el codec todavía saca frames ~1 s; por eso no sirve mirar justo después del cambio.)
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
        val svc = ShizukuBridge.service
        if (appMode && svc != null && appDisplayId >= 0) {
            SessionLog.log("Sin imagen del display de apps: se reconecta al encoder (intento $stallRepairs)")
            val component = currentApp.orEmpty()
            binderThread.execute {
                quietly { svc.setSurface(null) }
                Thread.sleep(SURFACE_RETRY_MS)
                if (appMode) quietly { svc.create(encoder.inputSurface, encoder.width, encoder.height, dpiFor(component)) }
            }
        } else if (!appMode && stallRepairs % 2 == 1) {
            // Primero sin perder lo que muestra (pantalla dividida, espejo…): solo se le vuelve a dar la superficie.
            SessionLog.log("Sin imagen del dashboard: se le vuelve a dar la superficie (intento $stallRepairs)")
            quietly { virtualDisplay.surface = null }
            main.postDelayed({ if (!closed && !appMode) quietly { virtualDisplay.surface = encoder.inputSurface } }, SURFACE_RETRY_MS)
        } else if (!appMode) {
            SessionLog.log("Sin imagen del dashboard: se crea de nuevo (intento $stallRepairs)")
            exitSplit()
            leaveMirror()
            releaseDashboard()
            main.postDelayed({
                if (closed || appMode) return@postDelayed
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
        if (AppMenu.rail(context)) return railPair(left, right)
        SessionLog.log("Pantalla dividida: ${left.substringBefore('/')} | ${right.substringBefore('/')}")
        ShizukuBridge.withService { svc ->
            if (svc == null) return@withService appsUnavailable()
            ensureAwake()
            leaveMirror()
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
        val pm = context.packageManager
        fun installed(component: String?) = component?.takeIf {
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
        splitPrefs.edit().putString("left", splitApps[SplitScreen.LEFT]).putString("right", splitApps[SplitScreen.RIGHT]).apply()
    }

    /** Cambia la app de un panel. Si ya estaba en el otro lado, se intercambian (una app no puede estar en los dos). */
    private fun chooseSplit(slot: Int, component: String) {
        val other = if (slot == SplitScreen.LEFT) SplitScreen.RIGHT else SplitScreen.LEFT
        if (splitApps[other] == component) return swapSplit()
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
        splitApps[SplitScreen.LEFT] = right
        splitApps[SplitScreen.RIGHT] = left
        saveSplit()
        launchSplit(SplitScreen.RIGHT)
        launchSplit(SplitScreen.LEFT)
        if (railOn) railShow(railSlots)
    }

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
        SessionLog.log("Espejo: abriendo")
        ShizukuBridge.withService { svc ->
            if (svc == null) return@withService appsUnavailable()
            ensureAwake()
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

    /** Botón flotante ⌂/◀ sobre las apps (el auto puede no tener teclas HOME/BACK a mano). */
    private fun showNav() {
        if (closed || !appMode) return
        val n = nav ?: try {
            FloatingNav(
                context, appDisplayId,
                onHome = { showDashboard() },
                onBack = { appBack() },
                onVoice = { startVoice() },
                onVoiceCancel = { cancelVoice() },
                onSplit = { splitWithCurrentApp() },
            ).also { nav = it }
        } catch (e: Exception) {
            SessionLog.log("No se pudo mostrar el botón flotante: $e")
            return
        }
        n.setVisible(true)
        n.poke()
    }

    /** Vuelve al dashboard; la app sigue viva en su display (p. ej. el audio continúa). */
    private fun showDashboard() {
        leaveMirror()
        leaveAppMode()
        exitSplit()
        presentation.showHome()
    }

    /** De una app a pantalla completa (bolita) al dashboard: el encoder vuelve a recibir nuestra pantalla. */
    private fun leaveAppMode() {
        if (!appMode) return
        appMode = false
        val svc = ShizukuBridge.service
        if (svc != null) binderThread.submit { quietly { svc.setSurface(null) } }.get()
        createDashboard()
    }

    // ---- Barra lateral (AppMenu) ----

    private fun pkgOf(component: String) = component.substringBefore('/')

    /**
     * Una app a pantalla completa junto a la barra. Si ya está a la vista se queda en su lado (y el otro se guarda
     * como pareja para volver); si no, ocupa el lado a la vista (o el izquierdo). `launch` la abre de otra forma (con
     * un enlace, una búsqueda…); `after` corre después en otro hilo (p. ej. [autoPlay]).
     */
    private fun railFull(
        component: String,
        launch: ((IAppDisplay, Int) -> String)? = null,
        after: ((IAppDisplay, Int) -> Unit)? = null,
    ) {
        ShizukuBridge.withService { svc ->
            if (svc == null) return@withService appsUnavailable()
            val pkg = pkgOf(component)
            DockApps.noteOpened(context, pkg)
            ensureAwake()
            leaveMirror()
            leaveAppMode() // si se cambió de bolita a barra con una app abierta
            presentation.showHome() // debajo de la barra queda el dashboard (al volver, se ve sin saltos)
            val target = railSlots.firstOrNull { splitApps[it]?.let(::pkgOf) == pkg }
                ?: railSlots.firstOrNull { it == lastSplitSlot } ?: railSlots.firstOrNull()
                ?: railPartner?.takeIf { pkgOf(it.second) == pkg }?.first ?: SplitScreen.LEFT
            val other = railSlots.firstOrNull { it != target }
            railPartner = when {
                other != null -> splitApps[other]?.let { other to it }
                railOn -> railPartner
                else -> null
            }
            other?.let { splitApps.remove(it) }
            val replacing = splitApps[target]?.let(::pkgOf) != pkg
            splitApps[target] = component
            lastLaunchAt = SystemClock.uptimeMillis()
            SessionLog.log("Barra lateral: $pkg a pantalla completa (slot $target)")
            val task = { s: IAppDisplay, slot: Int ->
                if (replacing) s.setSlotDpi(slot, dpiFor(component))
                val out = launch?.invoke(s, slot) ?: launchIn(s, slot, component)
                after?.let { a -> Thread({ quietly { a(s, slot) } }, "autoplay").start() }
                out
            }
            if (target in railSlots) {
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
            if (svc == null) return@withService appsUnavailable()
            ensureAwake()
            leaveMirror()
            leaveAppMode()
            presentation.showHome()
            SessionLog.log("Barra lateral: ${pkgOf(left)} | ${pkgOf(right)}")
            lastLaunchAt = SystemClock.uptimeMillis()
            for ((slot, component) in listOf(SplitScreen.LEFT to left, SplitScreen.RIGHT to right)) {
                val same = slot in railSlots && splitApps[slot] == component
                splitApps[slot] = component
                if (!same) {
                    if (slot in railSlots) launchSplit(slot) else railPrepare(slot, null)
                }
            }
            railPartner = null
            railShow(listOf(SplitScreen.LEFT, SplitScreen.RIGHT))
        }
    }

    /** El panel de `slot` va a aparecer: al tener superficie se abre su app (o `task`). */
    private fun railPrepare(slot: Int, task: ((IAppDisplay, Int) -> String)?) {
        if (task != null) railLaunch[slot] = task else railLaunch.remove(slot)
        binderThread.execute { splitLaunched.remove(slot) }
    }

    /**
     * Toque en una app de la barra, como en Android Auto: con una app a pantalla completa, otra app la parte en dos y
     * la misma vuelve a la pareja de antes; con dos, una de ellas pasa a pantalla completa y otra distinta reemplaza a
     * la que no se usó por última vez.
     */
    private fun railTap(component: String) {
        val pkg = pkgOf(component)
        val onScreen = railSlots.firstOrNull { splitApps[it]?.let(::pkgOf) == pkg }
        when {
            railSlots.size == 1 && onScreen != null -> railRestorePair()
            railSlots.size == 1 -> {
                val other = if (railSlots[0] == SplitScreen.LEFT) SplitScreen.RIGHT else SplitScreen.LEFT
                SessionLog.log("Barra lateral: $pkg a pantalla partida")
                DockApps.noteOpened(context, pkg)
                splitApps[other] = component
                railPartner = null
                lastLaunchAt = SystemClock.uptimeMillis()
                railPrepare(other, null)
                railShow(listOf(SplitScreen.LEFT, SplitScreen.RIGHT))
            }
            onScreen != null -> railFull(component)
            else -> {
                val slot = railSlots.firstOrNull { it != lastSplitSlot } ?: SplitScreen.RIGHT
                SessionLog.log("Barra lateral: $pkg reemplaza al slot $slot")
                DockApps.noteOpened(context, pkg)
                splitApps[slot] = component
                launchSplit(slot)
                presentation.rail?.flash(slot)
                railShow(railSlots)
            }
        }
    }

    /** Con una app a pantalla completa en la barra, vuelve la que la acompañaba; `false` si no había pareja. */
    private fun railRestorePair(): Boolean {
        val (slot, partner) = railPartner ?: return false
        if (slot in railSlots) return false
        SessionLog.log("Barra lateral: vuelve la pareja con ${pkgOf(partner)}")
        splitApps[slot] = partner
        railPartner = null
        railPrepare(slot, null)
        railShow(listOf(SplitScreen.LEFT, SplitScreen.RIGHT))
        return true
    }

    /**
     * Botón Dividir / Pantalla completa de la barra: con dos apps, la última que se tocó pasa a pantalla completa; con
     * una, vuelve su pareja o, si no había, se parte con la última pareja usada (como el ◫ de la bolita).
     */
    private fun railSplitButton() {
        if (railSlots.size > 1) {
            val slot = lastSplitSlot.takeIf { it in railSlots } ?: railSlots.first()
            splitApps[slot]?.let { railFull(it) }
            return
        }
        if (railRestorePair()) return
        val current = railSlots.firstOrNull()?.let { splitApps[it] } ?: return
        val pair = pairWith(current)?.takeIf { pkgOf(it.first) != pkgOf(it.second) }
            ?: return presentation.splitNotice(context.tr(R.string.session_split_no_apps)).let {}
        SessionLog.log("Barra lateral: ${pkgOf(current)} a pantalla partida")
        railPair(pair.first, pair.second)
    }

    private fun railShow(visible: List<Int>) {
        val ratio = splitPrefs.getFloat("ratio", 0.5f).takeIf { it in SplitScreen.SNAPS } ?: 0.5f
        val view = presentation.rail ?: RailScreen(
            presentation.context, AppMenu.railOnRight(context), ::onSplitSurface, ::onSplitTouch,
            onApp = ::railTap,
            onSwap = { swapSplit() },
            onRatio = { splitPrefs.edit().putFloat("ratio", it).apply(); SessionLog.log("Barra lateral: lados en $it") },
            onFullscreen = { slot -> splitApps[slot]?.let { railFull(it) } },
            onSplit = { railSplitButton() },
            onSide = { right ->
                AppMenu.set(context, if (right) AppMenu.Style.RAIL_RIGHT else AppMenu.Style.RAIL_LEFT)
                SessionLog.log("Barra lateral: pasa a la ${if (right) "derecha" else "izquierda"}")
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
        view.show(visible, visible.associateWith { pkgOf(splitApps.getValue(it)) }, ratio)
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
                exitSplit()
                if (mirrorMode) {
                    mirrorMode = false
                    presentation.hideMirror()
                }
                if (appMode) {
                    appMode = false
                    nav?.close()
                    nav = null
                    appDisplayId = -1
                    createDashboard()
                    presentation.showHome()
                }
                presentation.toast(context.tr(if (ShizukuBridge.forcedBasic) R.string.session_basic_mode_apps_off else R.string.session_shizuku_stopped))
            } else {
                if (shizukuLost) presentation.toast(context.tr(R.string.session_advanced_mode))
                shizukuLost = false
                ShizukuBridge.clearNotRunning(context)
                applyCarAppOps(carHere = true)
                if (panelOffPending && awake.isHeld) panelOff(svc)
            }
        }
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
            if (closed || systemSleeps) return
            val svc = ShizukuBridge.connectedService
            val sinceWake = android.os.SystemClock.elapsedRealtime() - lastOwnWake
            binderThread.execute {
                val reason = svc?.let { runCatching { it.lastSleepReason() }.getOrNull() }?.takeIf { it >= 0 }
                main.post { onScreenOff(reason, sinceWake) }
            }
        }
    }

    /**
     * La pantalla se apagó. Si fue el **sistema** (tiempo de espera) y no el botón de encendido, el teléfono ignora
     * nuestro wake lock (visto en Xiaomi/HyperOS, issue #10): despertarlo otra vez solo lo hace parpadear (se enciende,
     * se atenúa, se apaga y vuelve a encenderse cada ~10 s), así que se deja de pelear por el resto de la sesión. El motivo
     * se lee con Shizuku (`getLastSleepReason`); sin Shizuku, si se apaga solo dos veces seguidas poco después de que lo
     * despertamos nosotros.
     */
    private fun onScreenOff(reason: Int?, sinceWake: Long) {
        if (closed || systemSleeps) return
        val bySystem = if (reason != null) {
            reason != SLEEP_REASON_POWER_BUTTON && reason != SLEEP_REASON_SLEEP_BUTTON
        } else {
            selfOffs = if (sinceWake < SELF_OFF_WINDOW_MS) selfOffs + 1 else 0
            selfOffs >= SELF_OFFS_TO_STOP
        }
        if (bySystem) {
            systemSleeps = true
            SessionLog.log(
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
            if (turnOn) "Botón de encendido: se enciende la pantalla del teléfono (el auto sigue)"
            else "Botón de encendido: se apaga solo el panel del teléfono (el auto sigue)",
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
    /** Apagados seguidos poco después de despertarlo nosotros (sin Shizuku, para reconocer al sistema). */
    private var selfOffs = 0
    /** El sistema apaga la pantalla aunque haya wake lock: ya no se pelea con él en esta sesión. */
    @Volatile private var systemSleeps = false

    private fun dispatchToApp(gesture: TouchTracker.Gesture) {
        nav?.poke()
        val t = downTime
        val ids = IntArray(gesture.pointers.size) { gesture.pointers[it].id }
        val xs = FloatArray(gesture.pointers.size) { gesture.pointers[it].x }
        val ys = FloatArray(gesture.pointers.size) { gesture.pointers[it].y }
        appCall { it.touchPointers(0, gesture.action, ids, xs, ys, t) }
        if (gesture.action == MotionEvent.ACTION_UP) checkEmpty(0) // p. ej. la flecha ← propia de la app en su primera pantalla
    }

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
            appMode && appDisplayId >= 0 -> listOf(0)
            splitMode -> splitApps.keys.filter { it !in splitEmpty }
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
        Leitmotiv.stop()
        debugVoice = null
        main.removeCallbacks(statsTick)
        quietly { context.unregisterReceiver(screenOff) }
        statsWindow?.close()
        statsWindow = null
        voice?.stop()
        VoiceActivity.close()
        CarMessages.endSession()
        speaker?.shutdown()
        speaker = null
        ShizukuBridge.removeListener(onShizuku)
        appMode = false
        nav?.close()
        nav = null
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
        /** `PowerManager.GO_TO_SLEEP_REASON_*` del botón de encendido y del botón de dormir; el resto es el sistema. */
        const val SLEEP_REASON_POWER_BUTTON = 4
        const val SLEEP_REASON_SLEEP_BUTTON = 6
        const val SELF_OFF_WINDOW_MS = 60_000L
        const val SELF_OFFS_TO_STOP = 2
        const val MIN_MIRROR_PX = 64

        /** Cuánto se ve lo entendido antes de ejecutarlo. */
        const val VOICE_ECHO_MS = 700L
        /** Pausa entre la lectura de una conversación y la siguiente. */
        const val MESSAGE_GAP_MS = 800L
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
    }

    /** Cambio de tema: se recrea la pantalla de inicio con los nuevos colores. */
    private fun rebuildHome() {
        root.post {
            val old = dashboard
            val visible = old.visibility
            dashboard = buildHome().apply { visibility = visible }
            root.addView(dashboard, root.indexOfChild(old))
            root.removeView(old)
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

    fun showHome() {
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
        hideSplit()
        split = view
        root.addView(view)
    }

    private var mirror: MirrorScreen? = null

    /** Espejo encima de todo; al quitarlo, su imagen suelta la superficie (y el display espejo). */
    fun showMirror(view: MirrorScreen) {
        hideMirror()
        mirror = view
        root.addView(view)
    }

    fun mirrorVoice(text: String?) = mirror?.voice(text)
    fun mirrorNotice(message: String) = mirror?.notice(message)

    fun hideMirror() {
        mirror?.let { root.removeView(it) }
        mirror = null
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
    }

    /** Apps con la barra lateral ([RailScreen]) encima de todo; al quitarla, sus paneles sueltan sus superficies. */
    var rail: RailScreen? = null
        private set

    fun showRail(view: RailScreen) {
        hideSplit()
        rail = view
        root.addView(view)
    }

    fun back() = showHome()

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

    private fun showApps() {
        SessionLog.log("Lanzador de apps")
        val a = apps ?: AppsScreen(getContext(), onHome = { showHome() }, onLaunch = { onMode("app:$it") }).also {
            apps = it
            root.addView(it)
        }
        a.refreshPinned()
        a.visibility = android.view.View.VISIBLE
        dashboard.visibility = android.view.View.GONE
    }
}
