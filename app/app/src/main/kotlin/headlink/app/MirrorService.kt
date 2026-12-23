package headlink.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import headlink.protocol.ConfigCaptureReply
import headlink.protocol.ConfigCaptureRequest
import headlink.protocol.MirrorListener
import headlink.protocol.EcpCommand
import headlink.protocol.EcpPacket
import headlink.protocol.MirrorServer
import headlink.protocol.PxcAppStatus
import headlink.protocol.PxcListener
import headlink.protocol.PxcPhoneInfo
import headlink.protocol.PxcServer
import headlink.protocol.Packet
import headlink.protocol.ScreenEvent
import headlink.protocol.TouchAction
import headlink.protocol.VideoCodec
import headlink.transport.adb.AdbDaemon
import headlink.transport.adb.TcpServiceOpener
import headlink.transport.wifi.CarDiscovery
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Servicio en primer plano que atiende al autoradio:
 * - USB: accesorio AOA → [AdbDaemon] → `127.0.0.1:10922/10921/10920`.
 * - Wi‑Fi: [WifiCarLinker] saluda al auto en `:10930` y el auto se conecta a `<ip-hotspot>:10922/10921/10920`.
 * Servidores: [PxcServer] (estado, 10922) y [MirrorServer] (control 10921 + video 10920, patrón de prueba H.264).
 */
class MirrorService : Service() {

    private var mirror: MirrorServer? = null
    private var pxc: PxcServer? = null
    private var wifi: WifiCarLinker? = null
    private var carNetwork: CarWifiNetwork? = null
    private var carAp: CarApLink? = null
    @Volatile private var carConnected = false
    private val carMic by lazy { CarMic(this) { CarCalls.onRoute(this, it) } }
    private val onShizuku: (IAppDisplay?) -> Unit = { if (it != null) CarCalls.sync(this) }

    /** Para la pantalla del teléfono: si hay un autoradio conectado (USB o Wi‑Fi). */
    val isCarConnected get() = carConnected
    private var accessoryFd: ParcelFileDescriptor? = null
    private var daemon: AdbDaemon? = null
    @Volatile private var encoder: VideoEncoder? = null
    @Volatile private var carDisplay: CarDisplay? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Al perder el Bluetooth del auto (ADR 0008), pasado [BT_GRACE_MS] se suelta la pantalla del auto; la red Wi‑Fi
     * sigue arriba hasta [idleClose]. El radio solo se une rápido si la red ya existe cuando arranca (después espacia
     * sus búsquedas, ver nota 2026-12-06-demora-wifi-auto): con la red arriba, una parada corta reconecta sola.
     */
    private val stopForBluetooth = Runnable {
        SessionLog.log("Bluetooth del auto sigue desconectado: se suelta la pantalla del auto; " +
            "la red sigue hasta ${networkMinutes(this)} min sin auto")
        onMain {
            carDisplay?.close()
            carDisplay = null
        }
        encoder?.close()
        encoder = null
    }

    /**
     * Tiempo máximo con la red abierta sin auto ([networkMinutes], ajustable en el teléfono): se cuenta desde que el
     * servicio espera al auto o el auto se va (control cerrado, Bluetooth desconectado). Al cumplirse se cierra todo,
     * igual que «Cerrar» de la notificación. Por USB no corre.
     */
    private val idleClose = Runnable {
        if (carConnected || accessoryFd != null) return@Runnable
        SessionLog.log("${networkMinutes(this)} min sin auto: se cierra todo")
        closeAll()
    }

    private fun armIdleClose() = mainHandler.post {
        mainHandler.removeCallbacks(idleClose)
        mainHandler.postDelayed(idleClose, networkMinutes(this) * 60_000L)
    }

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            SessionLog.log("Accesorio desconectado")
            usbEnded()
        }
    }

    private val listener = object : MirrorListener {
        override fun onConfigCapture(request: ConfigCaptureRequest): ConfigCaptureReply {
            val width = request.width.takeIf { it > 0 } ?: DEFAULT_WIDTH
            val height = request.height.takeIf { it > 0 } ?: DEFAULT_HEIGHT
            val bitRate = request.bitRate.takeIf { it > 0 } ?: DEFAULT_BITRATE
            SessionLog.log("Codecs soportados por el auto: ${request.supportedCodecs}; pide encoder=${request.wantEncoder}")
            carConnected = true
            CarCalls.sync(this@MirrorService)
            updateNotification()
            // El display virtual y su ventana se crean en el hilo principal; esperamos antes de responder.
            onMain {
                val enc0 = encoder
                val dpi = CarScale.dpi(this@MirrorService, width, height)
                if (enc0 != null && carDisplay?.dpi == dpi && enc0.width == width && enc0.height == height) {
                    // Reconexión (p. ej. el auto mostró la cámara al poner la direccional): se conserva la pantalla
                    // como estaba (pantalla dividida, apps, video) en vez de volver al dashboard y relanzar todo.
                    SessionLog.log("Auto reconectado: se conserva la pantalla")
                    enc0.restartStream()
                    carDisplay?.ensureAwake() // el teléfono pudo dormirse mientras el auto no estaba
                    carDisplay?.onCarBack()
                    return@onMain
                }
                carDisplay?.close()
                encoder?.close()
                val enc = VideoEncoder(width, height, fps = VideoEncoder.FPS, bitRate = bitRate)
                encoder = enc
                carDisplay = try {
                    CarDisplay(this@MirrorService, enc, dpi)
                } catch (e: Exception) {
                    SessionLog.log("ERROR creando la pantalla del auto: $e")
                    null
                }
            }
            return ConfigCaptureReply(encoder = VideoCodec.H264.bit, width = width, height = height)
        }

        override fun onDataStart() = SessionLog.log("Auto inició canal de datos (0x70)")
        override fun onScreenEvent(event: ScreenEvent) {
            // Los MOVE se cuentan en las estadísticas: escribir cada uno en el registro solo agrega demora.
            StreamStats.onTouch(event.action == TouchAction.MOVE)
            if (event.action != TouchAction.MOVE) SessionLog.log("Toque: $event")
            mainHandler.post { carDisplay?.dispatchTouch(event) }
        }
        override fun onUnhandled(packet: Packet) =
            SessionLog.log("Sin manejar: $packet body=${packet.body.take(32).joinToString(" ") { "%02x".format(it) }}")
        override fun onLog(message: String) = SessionLog.log(message)
        override fun onDataConnected(remote: java.net.InetAddress) {
            StreamStats.onDataConnected(remote)
            encoder?.restartStream()
        }
        override fun onDataDisconnected() {
            encoder?.pauseStream()
        }
        override fun onFrameServed(cycleNanos: Long, sourceNanos: Long, writeNanos: Long, bytes: Int) =
            StreamStats.onFrameServed(cycleNanos, writeNanos, bytes)
        override fun onControlDisconnected() {
            carConnected = false
            updateNotification()
            SessionLog.log("Canal de control cerrado")
            armIdleClose()
            onMain { carDisplay?.onCarGone() }
        }
    }

    private val pxcListener = object : PxcListener {
        override fun phoneInfo(): PxcPhoneInfo = PxcPhoneInfo(
            phoneUuid = phoneUuid(),
            brand = Build.BRAND,
            model = Build.MODEL,
            osVersion = Build.VERSION.SDK_INT,
            packageName = packageName,
            versionCode = 1,
        )

        override fun onCarMessage(packet: EcpPacket) {
            // CLIENT_INFO trae identificadores del auto: solo se registra el tamaño (lo hace PxcServer).
            if (packet.cmd != EcpCommand.C2P_CLIENT_INFO && packet.cmd != EcpCommand.HEARTBEAT) {
                SessionLog.log("[pxc] ← $packet")
            }
            // Opcional (apagado por defecto): lo que el radio dice de sí mismo, limpio, para soportar otros modelos.
            if (packet.cmd != EcpCommand.HEARTBEAT && packet.body.isNotEmpty()) {
                CompatReport.onCarMessage(this@MirrorService, EcpCommand.name(packet.cmd), packet.body)
            }
        }

        override fun onLog(message: String) = SessionLog.log("[pxc] $message")
        override fun onDisconnected(kind: String) = SessionLog.log("[pxc] $kind cerrado")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        SessionLog.init(this)
        instance = this
        StreamStats.start(this)
        carMic.start()
        ShizukuBridge.install(this)
        ShizukuBridge.addListener(onShizuku)
        CarCalls.sync(this)
        ShizukuBridge.connect() // tras un «Cerrar» el servicio de apps quedó desenlazado
        startAsForeground()
        val filter = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(detachReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(detachReceiver, filter)
        // Todas las interfaces: por USB el auto llega a 127.0.0.1 (túnel ADB) y por Wi‑Fi a la IP del hotspot.
        mirror = try {
            MirrorServer(listener, { encoder?.nextFrame() }, bindAddress = null, acceptFrom = CarDiscovery::isTrustedPeer).also { it.start() }
        } catch (e: java.io.IOException) {
            SessionLog.log("ERROR: no se pudo abrir 10920/10921 (${e.message}). ¿CarbitLink está activo? Ciérralo o desactívalo.")
            null
        }
        pxc = try {
            val metrics = resources.displayMetrics
            PxcServer(pxcListener, bindAddress = null, acceptFrom = CarDiscovery::isTrustedPeer).also {
                it.status = PxcAppStatus(foreground = true, width = metrics.widthPixels, height = metrics.heightPixels)
                it.start()
            }
        } catch (e: java.io.IOException) {
            SessionLog.log("ERROR: no se pudo abrir 10922 (${e.message}). ¿CarbitLink está activo?")
            null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Cada startForegroundService() exige su startForeground(), aunque el servicio ya estuviera en marcha.
        startAsForeground()
        if (intent?.action == ACTION_CLOSE) {
            // Botón «Cerrar» de la notificación: deja de esperar al auto (red Wi‑Fi propia, búsqueda) para ahorrar
            // batería, cierra las apps abiertas en el auto y quita nuestro servicio de Shizuku (Shizuku sigue activo).
            // Quedan el arranque con el Bluetooth del auto (CarPresenceService) y el lector de notificaciones.
            SessionLog.log("Cerrado desde la notificación")
            closeAll()
            return START_NOT_STICKY
        }
        mainHandler.removeCallbacks(stopForBluetooth)
        val accessory = intent?.accessoryExtra()
        if (accessory != null && accessoryFd == null) openAccessory(accessory)
        if (accessory == null) startWifiMode()
        if (!carConnected) armIdleClose()
        return START_NOT_STICKY
    }

    /** «Cerrar» de la notificación: además de detener el servicio, [closeAppsAndShizuku] al terminar. */
    private var closeEverything = false

    /** Lo mismo que «Cerrar» de la notificación: apps del auto, servicio de Shizuku, red y pantalla del teléfono. */
    private fun closeAll() {
        closeEverything = true
        sendBroadcast(Intent(ACTION_CLOSED).setPackage(packageName))
        stopSelf()
    }

    /**
     * Cierra (force-stop) las apps que se abrieron en el auto, igual que «Cerrar apps» del dock, y desenlaza el
     * servicio de apps de Shizuku. En otro hilo: las llamadas al servicio no deben bloquear el hilo principal.
     */
    private fun closeAppsAndShizuku() {
        val app = applicationContext
        Thread({
            ShizukuBridge.service?.let { svc ->
                val ime = android.provider.Settings.Secure.getString(app.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
                    ?.substringBefore('/')
                val keep = listOfNotNull(app.packageName, ShizukuBridge.SHIZUKU_PACKAGE, ime)
                try {
                    val closed = svc.closeApps(keep)
                    SessionLog.log("Cerrar: apps cerradas: ${closed.joinToString().ifEmpty { "ninguna" }}")
                } catch (e: Exception) {
                    SessionLog.log("Cerrar: no se pudieron cerrar las apps: $e")
                }
            }
            mainHandler.post { ShizukuBridge.disconnect() }
        }, "close-all").start()
    }

    /**
     * Tamaño de la interfaz cambiado en el teléfono con el auto conectado: el panel se rehace con la densidad nueva
     * (sin la animación de inicio). Las apps abiertas siguen vivas en el teléfono; el auto vuelve al inicio.
     */
    fun applyCarScale() = mainHandler.post {
        val enc = encoder ?: return@post
        val old = carDisplay ?: return@post
        val dpi = CarScale.dpi(this, enc.width, enc.height)
        if (dpi == old.dpi) return@post
        SessionLog.log("Tamaño de la interfaz: ${CarScale.percent(this)} % → ${dpi} dpi")
        old.close()
        carDisplay = try {
            CarDisplay(this, enc, dpi, splash = false)
        } catch (e: Exception) {
            SessionLog.log("ERROR creando la pantalla del auto: $e")
            null
        }
    }

    /**
     * Vuelve a armar la red con lo elegido en el teléfono: el modo ([WifiMode]), nombre, clave o banda. Solo si el
     * modo Wi‑Fi ya está en marcha. Al cambiar de o hacia el modo hotspot también se rehace la búsqueda.
     */
    fun restartCarNetwork() = mainHandler.post {
        val linker = wifi ?: return@post
        carNetwork?.close()
        carNetwork = null
        carAp?.close()
        carAp = null
        val hotspot = WifiMode.get(this) == WifiMode.HOTSPOT
        if (!hotspot || !PhoneHotspot.enabled(this)) PhoneHotspot.turnOffIfOurs()
        if (hotspot != wifiHotspotMode) {
            linker.close()
            wifi = startLinker()
        }
        startCarNetwork()
    }

    /** ¿El [wifi] en marcha busca solo en el hotspot del teléfono ([WifiMode.HOTSPOT])? */
    private var wifiHotspotMode = false

    private fun startLinker(): WifiCarLinker {
        wifiHotspotMode = WifiMode.get(this) == WifiMode.HOTSPOT
        return WifiCarLinker(this, wifiHotspotMode) { carConnected }.also { it.start() }
    }

    private fun startWifiMode() {
        if (wifi != null || mirror == null) return
        SessionLog.log("Modo Wi‑Fi: red propia para el radio (Wi‑Fi Direct), red del radio o hotspot del teléfono")
        startCarNetwork()
        wifi = startLinker()
    }

    /**
     * La red con el radio: la crea el teléfono ([CarWifiNetwork], el radio se une) o el radio ([CarApLink], el
     * teléfono se une). En [WifiMode.HOTSPOT] no se crea nada: la pone el usuario y [WifiCarLinker] busca dentro.
     * En los otros dos modos el hotspot del teléfono sigue sirviendo como antes ([WifiCarLinker]).
     */
    private fun startCarNetwork() {
        when (WifiMode.get(this)) {
            WifiMode.CAR -> carAp = CarApLink(this) { carConnected }.also { it.start() }
            WifiMode.PHONE -> carNetwork = CarWifiNetwork(this).also { it.start() }
            WifiMode.HOTSPOT -> {
                SessionLog.log("[hotspot] Modo hotspot del teléfono: no se crea red propia; el radio se une al hotspot")
                PhoneHotspot.turnOnIfWanted(this)
            }
        }
    }

    /** Tras desenchufar el USB se sigue esperando al auto por Wi‑Fi un rato; si no llega, se detiene. */
    private val stopIfNoWifiCar = Runnable {
        if (!carConnected && accessoryFd == null) {
            SessionLog.log("El auto no se conectó por Wi‑Fi tras desenchufar el USB: deteniendo")
            stopSelf()
        }
    }

    /**
     * Fin de la sesión USB (cable desenchufado o túnel cerrado). Antes se detenía todo el servicio, con el modo Wi‑Fi
     * incluido: ahora se pasa al Wi‑Fi y se espera [WIFI_AFTER_USB_MS] a que el auto se conecte así.
     */
    private fun usbEnded() = mainHandler.post {
        val fd = accessoryFd ?: return@post
        accessoryFd = null
        daemon?.close()
        daemon = null
        quietly { fd.close() }
        SessionLog.log("USB terminado: esperando al auto por Wi‑Fi ${WIFI_AFTER_USB_MS / 60_000} min")
        startWifiMode()
        mainHandler.removeCallbacks(stopIfNoWifiCar)
        mainHandler.postDelayed(stopIfNoWifiCar, WIFI_AFTER_USB_MS)
    }

    private fun openAccessory(accessory: UsbAccessory) {
        SessionLog.log("Accesorio: ${accessory.manufacturer} / ${accessory.model} v${accessory.version}")
        val usb = getSystemService(UsbManager::class.java)
        val fd = usb.openAccessory(accessory)
        if (fd == null) {
            SessionLog.log("ERROR: no se pudo abrir el accesorio (¿CarbitLink activo?)")
            return
        }
        accessoryFd = fd
        val input = BufferedInputStream(FileInputStream(fd.fileDescriptor), USB_READ_BUFFER)
        val output = FileOutputStream(fd.fileDescriptor)
        val adb = AdbDaemon(
            input, output,
            TcpServiceOpener(allowedPorts = setOf(MirrorServer.DATA_PORT, MirrorServer.CONTROL_PORT, PXC_PORT)),
            log = { SessionLog.log("[adb] $it") },
            onHostUuid = { SessionLog.log("[adb] UUID del auto recibido (${it.length} chars)") },
        )
        daemon = adb
        Thread({
            adb.run()
            SessionLog.log("Túnel ADB finalizado")
            usbEnded()
        }, "adb-daemon").start()
    }

    /**
     * Aviso de [CarPresenceService]. Al desconectarse el Bluetooth del auto se espera [BT_GRACE_MS] antes de detener el
     * servicio, por si solo fue un corte breve; por USB manda la desconexión del accesorio.
     */
    fun onCarBluetooth(connected: Boolean) {
        mainHandler.post {
            mainHandler.removeCallbacks(stopForBluetooth)
            if (connected) CarCalls.sync(this)
            if (!carConnected) armIdleClose()
            if (!connected && accessoryFd == null) mainHandler.postDelayed(stopForBluetooth, BT_GRACE_MS)
        }
    }

    override fun onDestroy() {
        SessionLog.log("Servicio detenido")
        StationService.stopAll()
        StreamStats.stop()
        carMic.stop()
        if (instance === this) instance = null
        ShizukuBridge.removeListener(onShizuku)
        CarCalls.sync(this) // las llamadas vuelven al auto
        mainHandler.removeCallbacks(stopForBluetooth)
        mainHandler.removeCallbacks(idleClose)
        mainHandler.removeCallbacks(stopIfNoWifiCar)
        quietly { unregisterReceiver(detachReceiver) }
        PhoneHotspot.turnOffIfOurs()
        wifi?.close()
        carNetwork?.close()
        carAp?.close()
        daemon?.close()
        pxc?.close()
        quietly { accessoryFd?.close() }
        mirror?.close()
        if (closeEverything) {
            // Con el auto conectado, primero CarDisplay restaura permisos y suelta los displays; después se cierran las apps.
            carDisplay?.let { it.onReleased = ::closeAppsAndShizuku } ?: closeAppsAndShizuku()
        }
        onMain { carDisplay?.close() }
        encoder?.close()
        super.onDestroy()
    }

    private fun onMain(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        val done = java.util.concurrent.CountDownLatch(1)
        mainHandler.post { try { block() } finally { done.countDown() } }
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** UUID estable propio de esta instalación (no es el de CarbitLink). */
    private fun phoneUuid(): String {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        return prefs.getString("phoneUuid", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("phoneUuid", it).apply()
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, tr(R.string.phone_notif_channel), NotificationManager.IMPORTANCE_LOW))
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            // Con «ubicación», la velocidad del auto ([Parked], [CarMotion]) también llega con el teléfono bloqueado. Android
            // no la da si el servicio arrancó sin la app a la vista (p. ej. por el Bluetooth del auto): entonces, sin ella.
            val device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val located = CarMotion.allowed(this) && runCatching {
                startForeground(NOTIFICATION_ID, notification, device or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            }.onFailure { SessionLog.log("Servicio sin ubicación (${it.javaClass.simpleName})") }.isSuccess
            if (!located) startForeground(NOTIFICATION_ID, notification, device)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /** El texto sigue al estado real (antes decía «Conectado» también mientras esperaba). */
    private fun updateNotification() = mainHandler.post {
        if (instance === this) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val close = android.app.PendingIntent.getService(
            this, 1, Intent(this, MirrorService::class.java).setAction(ACTION_CLOSE),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Headlink")
            .setContentText(tr(if (carConnected) R.string.phone_notif_connected else R.string.phone_notif_waiting))
            .setSmallIcon(R.drawable.ic_stat_headlink)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_close), tr(R.string.phone_action_close), close).build())
            .setOngoing(true)
            // Tocar la notificación abre la app (antes no hacía nada).
            .setContentIntent(
                android.app.PendingIntent.getActivity(
                    this, 0,
                    android.content.Intent(this, MainActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()
    }

    companion object {
        private const val ACTION_CLOSE = "headlink.app.CLOSE"
        /** Aviso interno a [MainActivity] de que se tocó «Cerrar» (solo a nuestro paquete). */
        const val ACTION_CLOSED = "headlink.app.CLOSED"
        private const val CHANNEL = "mirror"
        private const val NOTIFICATION_ID = 1
        private const val DEFAULT_WIDTH = 1920
        private const val DEFAULT_HEIGHT = 720
        private const val DEFAULT_BITRATE = 4_194_304
        private const val PXC_PORT = 10922
        private const val USB_READ_BUFFER = 256 * 1024
        private const val PREFS = "headlink"
        private const val BT_GRACE_MS = 60_000L

        /** Opciones del tiempo máximo con la red abierta sin auto ([idleClose]), en minutos. */
        val NETWORK_MINUTES = listOf(5, 15, 30, 60)
        private const val DEFAULT_NETWORK_MINUTES = 15

        fun networkMinutes(context: Context): Int = context.getSharedPreferences(PREFS, MODE_PRIVATE)
            .getInt("networkMinutes", DEFAULT_NETWORK_MINUTES).takeIf { it in NETWORK_MINUTES } ?: DEFAULT_NETWORK_MINUTES

        fun setNetworkMinutes(context: Context, minutes: Int) {
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("networkMinutes", minutes).apply()
            SessionLog.log("Red abierta sin auto: máximo $minutes min")
            instance?.let { if (!it.carConnected) it.armIdleClose() }
        }
        private const val WIFI_AFTER_USB_MS = 3 * 60_000L

        /** Servicio en marcha (mismo proceso), para que [CarPresenceService] le avise sin reiniciarlo. */
        @Volatile var instance: MirrorService? = null
            private set

        /** ¿Es el autoradio? (no se compara `version`: el auto real envía "1.0"). */
        fun UsbAccessory.isCarbitHeadUnit(): Boolean =
            manufacturer == "Carbit" && model == "CarbitDriverOversea"

        fun Intent.accessoryExtra(): UsbAccessory? =
            if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            else @Suppress("DEPRECATION") getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
    }
}
