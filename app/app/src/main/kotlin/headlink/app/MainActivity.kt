package headlink.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import headlink.app.MirrorService.Companion.accessoryExtra
import headlink.app.MirrorService.Companion.isCarbitHeadUnit
import headlink.app.PhoneUi.State
import headlink.app.PhoneUi.card
import headlink.app.PhoneUi.dp
import headlink.app.PhoneUi.row
import headlink.app.PhoneUi.screen
import headlink.app.PhoneUi.section
import headlink.app.PhoneUi.text

/**
 * Pantalla del teléfono: estado de la conexión con el auto y lo que falta configurar (Shizuku, arranque automático,
 * micrófono, música, Casa y Trabajo), con el registro de la sesión a un toque. Android la abre al conectar el
 * autoradio (intent `USB_ACCESSORY_ATTACHED` con el accesorio Carbit) y desde ahí se arranca [MirrorService].
 * Todo se configura una vez con el auto detenido; manejando, el control es desde el autoradio.
 */
class MainActivity : Activity() {

    private lateinit var carPill: TextView
    private lateinit var carDetail: TextView
    private lateinit var shizuku: PhoneUi.Row
    private lateinit var bluetooth: PhoneUi.Row
    private lateinit var mic: PhoneUi.Row
    private lateinit var music: PhoneUi.Row
    private lateinit var places: PhoneUi.Row
    private lateinit var log: PhoneUi.Row
    private lateinit var stats: PhoneUi.Row
    private lateinit var messages: PhoneUi.Row
    private lateinit var basic: PhoneUi.Row
    private lateinit var compat: PhoneUi.Row
    private lateinit var compatSend: PhoneUi.Row

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, REFRESH_MS)
        }
    }
    private val onShizuku: (IAppDisplay?) -> Unit = { runOnUiThread { refresh() } }
    private val onLine: (String) -> Unit = { line -> runOnUiThread { updateLog(line) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SessionLog.init(this)
        setContentView(screen {
            addView(text("Headlink", 30f, bold = true))
            addView(text("Jetour X70 Plus", 15f, PhoneUi.MUTED).apply { setPadding(0, dp(2), 0, dp(16)) })
            addView(statusCard(), PhoneUi.matchWidth())

            addView(section("Configuración"))
            addView(card {
                shizuku = row(R.drawable.ic_extension, "Shizuku") { startActivity(Intent(this@MainActivity, SetupActivity::class.java)) }
                    .also { addView(it.view) }
                basic = row(R.drawable.ic_science, "Modo básico (sin Shizuku)", toggle = true) {
                    ShizukuBridge.setForcedBasic(this@MainActivity, !ShizukuBridge.forcedBasic)
                    refresh()
                }.also { addView(it.view) }
                bluetooth = row(R.drawable.ic_bluetooth, "Arranque automático") { onBluetooth() }.also { addView(it.view) }
                mic = row(R.drawable.ic_mic, "Micrófono") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2) }
                    .also { addView(it.view) }
                music = row(R.drawable.ic_music, "Música en el dashboard", divider = false) {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }.also { addView(it.view) }
            }, PhoneUi.matchWidth())

            addView(section("Más"))
            addView(card {
                places = row(R.drawable.ic_home, "Casa y Trabajo") { startActivity(Intent(this@MainActivity, PlacesActivity::class.java)) }
                    .also { addView(it.view) }
                stats = row(R.drawable.ic_stats, "Estadísticas en el auto", toggle = true) {
                    StatsOverlay.setEnabled(this@MainActivity, !StatsOverlay.enabled(this@MainActivity))
                    refresh()
                }.also { addView(it.view) }
                messages = row(R.drawable.ic_chat, "Leer mensajes al llegar", toggle = true) {
                    CarMessages.setAutoRead(this@MainActivity, !CarMessages.autoRead(this@MainActivity))
                    refresh()
                }.also { addView(it.view) }
                log = row(R.drawable.ic_log, "Registro", divider = false) { startActivity(Intent(this@MainActivity, LogActivity::class.java)) }
                    .also { addView(it.view) }
            }, PhoneUi.matchWidth())

            addView(section("Ayúdanos con otros radios"))
            addView(card {
                compat = row(R.drawable.ic_bug, "Informe de compatibilidad", toggle = true) {
                    CompatReport.setEnabled(this@MainActivity, !CompatReport.enabled(this@MainActivity))
                    refresh()
                }.also { addView(it.view) }
                compatSend = row(R.drawable.ic_go, "Enviar informe", divider = false) { CompatReport.share(this@MainActivity) }
                    .also { addView(it.view) }
            }, PhoneUi.matchWidth())

            addView(text(
                "Configúralo con el auto detenido. Manejando, todo se controla desde la pantalla del auto.",
                12f, PhoneUi.MUTED,
            ).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(24), dp(8), 0)
            }, PhoneUi.matchWidth())
        })

        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.RECORD_AUDIO)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.RECORD_AUDIO)
        }
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        // Shizuku (ADR 0005): apps nativas en el auto. El binder llega asíncrono y se reconecta solo.
        ShizukuBridge.install(this)
        ShizukuBridge.addListener(onShizuku)
        CarBluetooth.observeAll(this)
        SessionLog.addListener(onLine)
        val filter = android.content.IntentFilter(MirrorService.ACTION_CLOSED)
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(onClosed, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(onClosed, filter)
        handle(intent)
    }

    /** «Cerrar» de la notificación: también se va la pantalla del teléfono (y sus subpantallas) y sale de recientes. */
    private val onClosed = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) = finishAndRemoveTask()
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onDestroy() {
        quietly { unregisterReceiver(onClosed) }
        SessionLog.removeListener(onLine)
        ShizukuBridge.removeListener(onShizuku)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
        if (requestCode == REQUEST_BLUETOOTH && CarBluetooth.canListPaired(this)) chooseCar()
    }

    @Deprecated("Activity clásica: el diálogo de CompanionDeviceManager vuelve por aquí")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CarBluetooth.REQUEST_ASSOCIATE) {
            if (resultCode == RESULT_OK) {
                CarBluetooth.observeAll(this)
                SessionLog.log("Auto vinculado: la app arrancará sola al conectarse su Bluetooth")
            }
            refresh()
        }
    }

    /** Tarjeta grande de arriba: auto conectado o esperando. */
    private fun statusCard() = card {
        setPadding(dp(20), dp(20), dp(20), dp(20))
        background = PhoneUi.rounded(PhoneUi.CARD, dp(22).toFloat())
        carPill = TextView(this@MainActivity).apply {
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        addView(carPill, PhoneUi.wrap())
        carDetail = text("", 14f, PhoneUi.MUTED).apply { setPadding(0, dp(12), 0, 0) }
        addView(carDetail)
    }

    private fun refresh() {
        val connected = MirrorService.instance?.isCarConnected == true
        val apps = ShizukuBridge.granted()
        carPill.text = if (connected) "Conectado al auto" else "Esperando el auto"
        carPill.setCompoundDrawablesRelative(GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (connected) setColor(PhoneUi.GREEN) else { setColor(Color.TRANSPARENT); setStroke(dp(2), PhoneUi.MUTED) }
            setBounds(0, 0, dp(10), dp(10))
        }, null, null, null)
        carPill.compoundDrawablePadding = dp(8)
        carPill.setTextColor(if (connected) PhoneUi.GREEN else PhoneUi.MUTED)
        carPill.background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(if (connected) 0x2234A853 else PhoneUi.CARD_HI)
        }
        carDetail.text = when {
            connected && apps -> "Dashboard y apps del teléfono en la pantalla del auto."
            connected -> "Dashboard en la pantalla del auto. Para abrir tus apps, configura Shizuku."
            else -> "Conecta el teléfono por USB o enciende el auto: se conecta solo por Wi‑Fi."
        }

        when {
            !ShizukuBridge.running() -> shizuku.update("No está activo: las apps no se abrirán en el auto", State.TODO, "Configurar")
            !apps -> shizuku.update("Falta dar permiso a Headlink", State.TODO, "Configurar")
            else -> shizuku.update("Activo: tus apps se abren en el auto", State.OK)
        }
        val car = CarBluetooth.associated(this)
        when {
            !CarBluetooth.supported -> bluetooth.update("Requiere Android 12 o superior", State.OFF)
            car == null -> bluetooth.update("Abrir sola al conectarse el Bluetooth del auto", State.TODO, "Vincular")
            else -> bluetooth.update("Se abre sola con $car", State.OK)
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            mic.update("Órdenes por voz desde el auto", State.OK)
        } else {
            mic.update("Para las órdenes por voz", State.TODO, "Permitir")
        }
        if (MediaControl.hasAccess(this)) music.update("Canción actual y controles", State.OK)
        else music.update("Ver y controlar lo que suena", State.TODO, "Permitir")
        places.update(placesDetail(), State.OFF, "Editar")
        if (StatsOverlay.enabled(this)) stats.toggle(
            "Video, red y toques arriba a la izquierda" + (StreamStats.transport.takeIf { connected && it != "—" }?.let { " · $it" } ?: ""),
            true,
        )
        else stats.toggle("Para diagnosticar retrasos", false)
        if (ShizukuBridge.forcedBasic) basic.toggle("Activo: el auto funciona como si Shizuku no estuviera (sin apps, espejo ni dividida)", true)
        else basic.toggle("Apagado: se usa Shizuku. Actívalo para probar qué hay sin él (música, mensajes, navegación y voz)", false)
        if (CompatReport.enabled(this)) compat.toggle("Guarda lo que tu radio cuenta de sí mismo, sin datos personales", true)
        else compat.toggle("Apagado. Actívalo si tu radio no es una Jetour X70 Plus y quieres ayudar a soportarlo", false)
        compatSend.update("Revisas el texto y lo compartes tú; no se envía nada solo", State.OFF, "Enviar")
        if (CarMessages.autoRead(this)) messages.toggle("En voz alta en el auto; también se apaga desde el auto", true)
        else messages.toggle("Solo al decir «lee mis mensajes» o tocar el altavoz del mensaje", false)
        updateLog(SessionLog.snapshot().lastOrNull())
    }

    /** Casa y Trabajo: qué está guardado. */
    private fun placesDetail(): String {
        val saved = listOf(Places.HOME to "Casa", Places.WORK to "Trabajo").filter { Places.get(this, it.first).isNotBlank() }.map { it.second }
        val app = Places.preferredApp(this)?.let { pkg ->
            runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
        }
        val places = if (saved.isEmpty()) "Destinos para «llévame a casa»" else saved.joinToString(" · ") + " guardados"
        return places + (app?.let { " · con $it" } ?: "")
    }

    /** El registro muestra su última línea (sin la hora). */
    private fun updateLog(line: String?) =
        log.update(line?.substringAfter(' ')?.take(LOG_PREVIEW) ?: "Sin mensajes todavía", State.OFF, "Ver")

    private fun onBluetooth() {
        if (!CarBluetooth.supported) return
        val car = CarBluetooth.associated(this) ?: return chooseCar()
        AlertDialog.Builder(this)
            .setTitle("Arranque automático")
            .setMessage("La app se abre sola al conectarse el Bluetooth de «$car».")
            .setPositiveButton("Listo", null)
            .setNegativeButton("Quitar vínculo") { _, _ ->
                CarBluetooth.forget(this)
                refresh()
            }
            .show()
    }

    /** Lista de los Bluetooth emparejados, con sus nombres de Ajustes, para elegir el del auto. */
    private fun chooseCar() {
        if (!CarBluetooth.canListPaired(this)) {
            return requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BLUETOOTH)
        }
        val devices = CarBluetooth.paired(this)
        if (devices.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Sin dispositivos")
                .setMessage("Empareja primero el teléfono con el Bluetooth del auto (Ajustes → Bluetooth) y vuelve a intentarlo.")
                .setPositiveButton("Entendido", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("¿Cuál es el Bluetooth del auto?")
            .setItems(devices.map { it.label }.toTypedArray()) { _, i ->
                SessionLog.log("Vincular con «${devices[i].label}»")
                CarBluetooth.associate(this, devices[i].address)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun handle(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED) {
            val accessory = intent.accessoryExtra()
            SessionLog.log("Autoradio detectado: ${accessory?.manufacturer} ${accessory?.model}")
            startForegroundService(Intent(this, MirrorService::class.java).putExtra(UsbManager.EXTRA_ACCESSORY, accessory))
        } else {
            val usb = getSystemService(UsbManager::class.java)
            val accessory = usb.accessoryList?.firstOrNull { it.isCarbitHeadUnit() }
            when {
                accessory == null -> {
                    // Modo prueba: los servidores quedan escuchando en 127.0.0.1 (accesibles con `adb forward`).
                    SessionLog.log("Esperando autoradio por USB…")
                    startForegroundService(Intent(this, MirrorService::class.java))
                }
                usb.hasPermission(accessory) -> startWithAccessory(accessory)
                else -> {
                    SessionLog.log("Autoradio conectado; pidiendo permiso USB…")
                    requestAccessoryPermission(usb, accessory)
                }
            }
        }
    }

    private fun startWithAccessory(accessory: UsbAccessory) {
        SessionLog.log("Autoradio: ${accessory.manufacturer} ${accessory.model} v${accessory.version}")
        startForegroundService(Intent(this, MirrorService::class.java).putExtra(UsbManager.EXTRA_ACCESSORY, accessory))
    }

    /** Si otra app (CarbitLink) es la predeterminada, Android no nos manda el intent: pedimos permiso a mano. */
    private fun requestAccessoryPermission(usb: UsbManager, accessory: UsbAccessory) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                quietly { unregisterReceiver(this) }
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) startWithAccessory(accessory)
                else SessionLog.log("Permiso USB denegado")
            }
        }
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(receiver, filter)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName), flags)
        usb.requestPermission(accessory, pending)
    }

    private companion object {
        const val ACTION_USB_PERMISSION = "headlink.app.USB_PERMISSION"
        const val REFRESH_MS = 1_000L
        const val LOG_PREVIEW = 80
        const val REQUEST_BLUETOOTH = 3
    }
}
