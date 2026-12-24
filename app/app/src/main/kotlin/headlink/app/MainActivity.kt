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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import headlink.app.MirrorService.Companion.accessoryExtra
import headlink.app.MirrorService.Companion.isCarbitHeadUnit
import headlink.app.PhoneUi.State
import headlink.app.PhoneUi.button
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

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var carPill: TextView
    private lateinit var carDetail: TextView
    private lateinit var wifiMode: PhoneUi.Row
    private lateinit var carWifi: PhoneUi.Row
    private lateinit var wifiBand: PhoneUi.Row
    private lateinit var shizuku: PhoneUi.Row
    private lateinit var bluetooth: PhoneUi.Row
    private lateinit var mic: PhoneUi.Row
    private lateinit var calls: PhoneUi.Row
    private lateinit var carCalls: PhoneUi.Row
    private lateinit var music: PhoneUi.Row
    private lateinit var places: PhoneUi.Row
    private lateinit var log: PhoneUi.Row
    private lateinit var stats: PhoneUi.Row
    private lateinit var network: PhoneUi.Row
    private lateinit var calendar: PhoneUi.Row
    private lateinit var headApps: PhoneUi.Row
    private lateinit var usage: PhoneUi.Row
    private lateinit var events: PhoneUi.Row
    private lateinit var appMenu: PhoneUi.Row
    private lateinit var homeDock: PhoneUi.Row
    private lateinit var carScale: PhoneUi.Row
    private lateinit var dock: PhoneUi.Row
    private lateinit var language: PhoneUi.Row
    private lateinit var startupMusic: PhoneUi.Row
    private lateinit var messages: PhoneUi.Row
    private lateinit var basic: PhoneUi.Row
    private lateinit var safe: PhoneUi.Row
    private lateinit var compat: PhoneUi.Row
    private lateinit var compatSend: PhoneUi.Row
    private lateinit var updates: PhoneUi.Row
    private lateinit var version: PhoneUi.Row
    private lateinit var updateSlot: LinearLayout
    private var updateShown: UpdateCheck.Release? = null

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, REFRESH_MS)
        }
    }
    private val onShizuku: (IAppDisplay?) -> Unit = { runOnUiThread { refresh() } }
    private val onLine: (String) -> Unit = { line -> runOnUiThread { updateLog(line) } }

    /** onCreate ya arrancó el servicio ([handle]); el primer onResume no lo repite. */
    private var justCreated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        justCreated = true
        SessionLog.init(this)
        setContentView(screen {
            // Logo horizontal como título (sin modelo de auto: la app sirve para cualquier radio CarbitLink/EasyConn).
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.logo_headlink)
                contentDescription = getString(R.string.app_name)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_START
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(64)).apply { bottomMargin = dp(12) })
            addView(statusCard(), PhoneUi.matchWidth())
            updateSlot = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(updateSlot, PhoneUi.matchWidth())

            addView(section(tr(R.string.phone_section_settings)))
            addView(card {
                wifiMode = row(R.drawable.ic_swap, tr(R.string.phone_row_wifi_mode)) { openCarNetwork() }.also { addView(it.view) }
                carWifi = row(R.drawable.ic_wifi, tr(R.string.phone_row_car_wifi)) {
                    if (CarApLink.enabled(this@MainActivity)) openCarNetwork() else showCarWifi()
                }.also { addView(it.view) }
                wifiBand = row(R.drawable.ic_wifi, tr(R.string.phone_row_wifi_band)) { chooseWifiBand() }.also { addView(it.view) }
                shizuku = row(R.drawable.ic_extension, "Shizuku") { onShizukuRow() }.also { addView(it.view) }
                basic = row(R.drawable.ic_apps, tr(R.string.phone_row_apps), toggle = true) { onAppsToggle() }
                    .also { addView(it.view) }
                safe = row(R.drawable.ic_local_parking, tr(R.string.phone_safe_title), toggle = true) { onSafeDriving() }.also { addView(it.view) }
                bluetooth = row(R.drawable.ic_bluetooth, tr(R.string.phone_row_autostart)) { onBluetooth() }.also { addView(it.view) }
                mic = row(R.drawable.ic_mic, tr(R.string.phone_row_mic)) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2) }
                    .also { addView(it.view) }
                calls = row(R.drawable.ic_call, tr(R.string.phone_row_calls)) { onCallsRow() }.also { addView(it.view) }
                carCalls = row(R.drawable.ic_volume, tr(R.string.phone_row_car_calls), toggle = true) { onCarCalls() }.also { addView(it.view) }
                events = row(R.drawable.ic_event, tr(R.string.phone_row_events)) { onEventsRow() }.also { addView(it.view) }
                music = row(R.drawable.ic_music, tr(R.string.phone_row_music), divider = false) {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }.also { addView(it.view) }
            }, PhoneUi.matchWidth())

            addView(section(tr(R.string.phone_section_more)))
            addView(card {
                places = row(R.drawable.ic_home, tr(R.string.phone_places_title)) { startActivity(Intent(this@MainActivity, PlacesActivity::class.java)) }
                    .also { addView(it.view) }
                headApps = row(R.drawable.ic_headapps, HeadApps.NAME) { startActivity(Intent(this@MainActivity, HeadAppsActivity::class.java)) }
                    .also { addView(it.view) }
                usage = row(R.drawable.ic_data_usage, tr(R.string.phone_usage_title)) { startActivity(Intent(this@MainActivity, DataUsageActivity::class.java)) }
                    .also { addView(it.view) }
                dock = row(R.drawable.ic_keep, tr(R.string.phone_dock_title)) { startActivity(Intent(this@MainActivity, DockActivity::class.java)) }
                    .also { addView(it.view) }
                appMenu = row(R.drawable.ic_side_navigation, tr(R.string.phone_row_app_menu)) { chooseAppMenu() }
                    .also { addView(it.view) }
                homeDock = row(R.drawable.ic_dock_to_left, tr(R.string.phone_row_home_dock)) { chooseHomeDock() }
                    .also { addView(it.view) }
                carScale = row(R.drawable.ic_fullscreen, tr(R.string.phone_row_car_scale)) { chooseCarScale() }
                    .also { addView(it.view) }
                calendar = row(R.drawable.ic_calendar, tr(R.string.phone_row_calendar)) { chooseCalendar() }
                    .also { addView(it.view) }
                language = row(R.drawable.ic_language, tr(R.string.phone_row_language)) { chooseLanguage() }
                    .also { addView(it.view) }
                startupMusic = row(R.drawable.ic_music, tr(R.string.phone_row_startup_music), toggle = true) {
                    Leitmotiv.setEnabled(this@MainActivity, !Leitmotiv.enabled(this@MainActivity))
                    refresh()
                }.also { addView(it.view) }
                network = row(R.drawable.ic_timer, tr(R.string.phone_row_network)) { chooseNetworkMinutes() }
                    .also { addView(it.view) }
                stats = row(R.drawable.ic_stats, tr(R.string.phone_row_stats), toggle = true) {
                    StatsOverlay.setEnabled(this@MainActivity, !StatsOverlay.enabled(this@MainActivity))
                    refresh()
                }.also { addView(it.view) }
                messages = row(R.drawable.ic_chat, tr(R.string.phone_row_messages), toggle = true) {
                    CarMessages.setAutoRead(this@MainActivity, !CarMessages.autoRead(this@MainActivity))
                    refresh()
                }.also { addView(it.view) }
                log = row(R.drawable.ic_log, tr(R.string.phone_log_title), divider = false) { startActivity(Intent(this@MainActivity, LogActivity::class.java)) }
                    .also { addView(it.view) }
            }, PhoneUi.matchWidth())

            addView(section(tr(R.string.phone_section_updates)))
            addView(card {
                updates = row(R.drawable.ic_system_update, tr(R.string.phone_row_updates), toggle = true) {
                    UpdateCheck.setEnabled(this@MainActivity, !UpdateCheck.enabled(this@MainActivity))
                    UpdateCheck.checkIfDue(this@MainActivity)
                    refresh()
                }.also { addView(it.view) }
                version = row(R.drawable.ic_info, tr(R.string.phone_row_version), divider = false) {
                    UpdateCheck.checkNow(this@MainActivity)
                    refresh()
                }.also { addView(it.view) }
            }, PhoneUi.matchWidth())

            addView(section(tr(R.string.phone_section_help)))
            addView(card {
                compat = row(R.drawable.ic_bug, tr(R.string.phone_row_compat), toggle = true) {
                    CompatReport.setEnabled(this@MainActivity, !CompatReport.enabled(this@MainActivity))
                    refresh()
                }.also { addView(it.view) }
                compatSend = row(R.drawable.ic_go, tr(R.string.phone_row_compat_send), divider = false) { CompatReport.share(this@MainActivity) }
                    .also { addView(it.view) }
            }, PhoneUi.matchWidth())

            addView(text(
                tr(R.string.phone_footer),
                12f, PhoneUi.MUTED,
            ).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(24), dp(8), 0)
            }, PhoneUi.matchWidth())
        })

        // Solo lo imprescindible para conectar con el auto; el micrófono se pide desde su fila.
        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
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
        // La pantalla puede seguir abierta (o en recientes) después de que el servicio se detuvo al apagar el auto:
        // decía «Esperando el auto» con la red Wi‑Fi apagada y el auto no se conectaba al encender (2026-12-07).
        if (MirrorService.instance == null && !justCreated) handle(null)
        justCreated = false
        UpdateCheck.checkIfDue(this)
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

    /**
     * Permisos de «llama a Ana». Si Android ya no muestra el diálogo (se negó dos veces), se abren los ajustes de la
     * app para darlos a mano.
     */
    private fun onCallsRow() {
        if (Contacts.allowed(this)) return
        val ask = Contacts.PERMISSIONS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (ask.all { getSharedPreferences(PREFS_ASKED, MODE_PRIVATE).getBoolean(it, false) && !shouldShowRequestPermissionRationale(it) }) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            return
        }
        getSharedPreferences(PREFS_ASKED, MODE_PRIVATE).edit().apply { ask.forEach { putBoolean(it, true) } }.apply()
        requestPermissions(ask.toTypedArray(), REQUEST_CALLS)
    }

    /** Permiso de calendario para el widget «Próxima cita» (ADR 0012); si ya se negó, a los ajustes de la app. */
    private fun onEventsRow() {
        if (CarEvents.allowed(this)) return
        val asked = getSharedPreferences(PREFS_ASKED, MODE_PRIVATE)
        if (asked.getBoolean(CarEvents.PERMISSION, false) && !shouldShowRequestPermissionRationale(CarEvents.PERMISSION)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            return
        }
        asked.edit().putBoolean(CarEvents.PERMISSION, true).apply()
        requestPermissions(arrayOf(CarEvents.PERMISSION), REQUEST_EVENTS)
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

    /** Tarjeta «Headlink X disponible» ([UpdateCheck]); se rehace solo cuando cambia. */
    private fun refreshUpdate() {
        val on = UpdateCheck.enabled(this)
        updates.toggle(tr(if (on) R.string.phone_updates_on else R.string.phone_updates_off), on)
        val current = UpdateCheck.current(this)
        val newer = UpdateCheck.newer(this)
        version.update(
            when {
                !UpdateCheck.supported(this) -> tr(R.string.phone_version_dev, current)
                UpdateCheck.status == UpdateCheck.Status.CHECKING -> tr(R.string.phone_version_checking)
                UpdateCheck.status == UpdateCheck.Status.FAILED -> tr(R.string.phone_version_failed, current)
                newer != null -> tr(R.string.phone_version_newer, current, newer.version)
                UpdateCheck.status == UpdateCheck.Status.DONE -> tr(R.string.phone_version_latest, current)
                else -> current
            },
            State.OFF, tr(R.string.phone_action_check).takeIf { UpdateCheck.supported(this) },
        )
        val release = UpdateCheck.toShow(this)
        if (release == updateShown) return
        updateShown = release
        updateSlot.removeAllViews()
        if (release != null) updateSlot.addView(updateCard(release, current), PhoneUi.matchWidth().apply { topMargin = dp(14) })
    }

    private fun updateCard(release: UpdateCheck.Release, current: String) = card {
        setPadding(dp(20), dp(18), dp(20), dp(18))
        background = PhoneUi.rounded(PhoneUi.CARD, dp(22).toFloat(), PhoneUi.BLUE, dp(1))
        addView(text(tr(R.string.phone_update_title, release.version), 18f, bold = true))
        addView(text(tr(R.string.phone_update_detail, current), 14f, PhoneUi.MUTED).apply { setPadding(0, dp(6), 0, dp(14)) })
        addView(button(tr(R.string.phone_update_download)) { UpdateCheck.open(this@MainActivity, release.apk) }, PhoneUi.matchWidth())
        addView(LinearLayout(context).apply {
            fun half(start: Int) = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = start }
            addView(button(tr(R.string.phone_update_news), primary = false) { UpdateCheck.open(this@MainActivity, release.page) }, half(0))
            addView(button(tr(R.string.phone_update_skip), primary = false) { UpdateCheck.skip(this@MainActivity, release); refresh() }, half(dp(10)))
        }, PhoneUi.matchWidth().apply { topMargin = dp(10) })
    }

    private fun refresh() {
        refreshUpdate()
        val connected = MirrorService.instance?.isCarConnected == true
        val apps = ShizukuBridge.granted()
        carPill.text = tr(if (connected) R.string.phone_status_connected else R.string.phone_status_waiting)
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
            connected && ShizukuBridge.advanced() -> tr(R.string.phone_status_detail_apps)
            connected -> tr(R.string.phone_status_detail_basic)
            else -> tr(R.string.phone_status_detail_waiting)
        }

        val mode = WifiMode.get(this)
        val carMode = mode == WifiMode.CAR
        wifiMode.update(tr(when (mode) {
            WifiMode.CAR -> R.string.phone_wifi_mode_car
            WifiMode.PHONE -> R.string.phone_wifi_mode_phone
            WifiMode.HOTSPOT -> R.string.phone_wifi_mode_hotspot
        }), State.OFF, tr(R.string.phone_action_change))
        if (carMode) {
            val ap = CarApLink.saved(this)
            if (ap == null) carWifi.update(tr(R.string.phone_car_ap_none), State.TODO, tr(R.string.phone_action_configure))
            else carWifi.update(tr(R.string.phone_car_ap_detail, ap.ssid), State.OFF, tr(R.string.phone_action_change))
        } else {
            val creds = CarWifiNetwork.credentials(this)
            carWifi.update(tr(R.string.phone_car_wifi_detail, creds.ssid, creds.passphrase), State.OFF, tr(R.string.phone_action_view))
        }
        // La red de Headlink y su banda solo aplican cuando el teléfono crea la red Wi‑Fi Direct.
        carWifi.view.visibility = if (mode == WifiMode.HOTSPOT) android.view.View.GONE else android.view.View.VISIBLE
        wifiBand.view.visibility = if (mode == WifiMode.PHONE) android.view.View.VISIBLE else android.view.View.GONE
        wifiBand.update(CarWifiNetwork.bandLabel(this, CarWifiNetwork.band(this)), State.OFF, tr(R.string.phone_action_change))
        when {
            !ShizukuBridge.isInstalled(this) -> shizuku.update(tr(R.string.phone_shizuku_install_detail), State.TODO, tr(R.string.phone_action_install))
            !ShizukuBridge.running() -> shizuku.update(tr(R.string.phone_shizuku_not_running), State.TODO, tr(R.string.phone_action_configure))
            !apps -> shizuku.update(tr(R.string.phone_shizuku_no_permission), State.TODO, tr(R.string.phone_action_configure))
            else -> shizuku.update(tr(R.string.phone_ready), State.OK)
        }
        val car = CarBluetooth.associated(this)
        when {
            !CarBluetooth.supported -> bluetooth.update(tr(R.string.phone_bt_unsupported), State.OFF)
            // Opcional (2026-12-09): el radio de referencia solo busca el Wi‑Fi al encender, así que abrir la app con
            // el Bluetooth (después) no lo conecta. Queda para radios que sí siguen buscando.
            car == null -> bluetooth.update(tr(R.string.phone_bt_todo), State.OFF, tr(R.string.phone_action_link))
            else -> bluetooth.update(tr(R.string.phone_bt_ok, car), State.OK)
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            mic.update(tr(R.string.phone_mic_ok), State.OK)
        } else {
            mic.update(tr(R.string.phone_mic_todo), State.TODO, tr(R.string.phone_action_allow))
        }
        if (Contacts.allowed(this)) calls.update(tr(R.string.phone_calls_ok), State.OK)
        else calls.update(tr(R.string.phone_calls_todo), State.TODO, tr(R.string.phone_action_allow))
        CarCalls.isOnCar(this).let { carCalls.toggle(tr(if (it) R.string.phone_car_calls_on else R.string.phone_car_calls_off), it) }
        if (CarEvents.allowed(this)) events.update(tr(R.string.phone_events_ok), State.OK)
        else events.update(tr(R.string.phone_events_todo), State.TODO, tr(R.string.phone_action_allow))
        if (MediaControl.hasAccess(this)) music.update(tr(R.string.phone_music_ok), State.OK)
        else music.update(tr(R.string.phone_music_todo), State.TODO, tr(R.string.phone_action_allow))
        places.update(placesDetail(), State.OFF, tr(R.string.phone_action_edit))
        val docked = DockApps.pinned(this)
        dock.update(
            if (docked.isEmpty()) tr(R.string.phone_dock_none_detail)
            else docked.joinToString(" · ") { HeadApps.label(this, it) },
            State.OFF, tr(R.string.phone_action_edit),
        )
        SafeDriving.isOn(this).let { safe.toggle(tr(if (it) R.string.phone_safe_on else R.string.phone_safe_off), it) }
        startupMusic.toggle(tr(if (Leitmotiv.enabled(this)) R.string.phone_startup_music_on else R.string.phone_startup_music_off), Leitmotiv.enabled(this))
        language.update(AppLocale.chosen(this)?.let { t -> AppLocale.LANGUAGES.first { it.tag == t }.name }
            ?: tr(R.string.phone_language_auto), State.OFF, tr(R.string.phone_action_change))
        appMenu.update(AppMenu.label(this, AppMenu.style(this)), State.OFF, tr(R.string.phone_action_change))
        homeDock.update(HomeDock.label(this, HomeDock.chosen(this)), State.OFF, tr(R.string.phone_action_change))
        carScale.update(CarScale.label(this, CarScale.percent(this)), State.OFF, tr(R.string.phone_action_change))
        headApps.update(HeadApps.enabled(this).joinToString(" · ") { HeadApps.label(this, it.pkg) }.ifEmpty { tr(R.string.phone_headapps_none) },
            State.OFF, tr(R.string.phone_action_edit))
        usage.update("${DataUsage.size(this, DataUsage.total(this))} · ${DataUsage.sinceText(this)}", State.OFF, tr(R.string.phone_action_view))
        val calendars = CarCalendar.apps(this)
        val calendarApp = CarCalendar.preferred(this)
        when {
            calendars.isEmpty() -> calendar.update(tr(R.string.phone_calendar_none), State.OFF)
            calendarApp != null -> calendar.update(tr(R.string.phone_calendar_opens, CarCalendar.labels(this, calendars)[calendars.indexOf(calendarApp)]),
                State.OFF, tr(R.string.phone_action_change).takeIf { calendars.size > 1 })
            else -> calendar.update(tr(R.string.phone_calendar_ask), State.OFF, tr(R.string.phone_action_choose))
        }
        network.update(tr(R.string.phone_network_detail, MirrorService.networkMinutes(this)), State.OFF, tr(R.string.phone_action_change))
        if (StatsOverlay.enabled(this)) stats.toggle(
            tr(R.string.phone_stats_on) + (StreamStats.transport.takeIf { connected && it != "—" }?.let { " · $it" } ?: ""),
            true,
        )
        else stats.toggle(tr(R.string.phone_stats_off), false)
        when {
            !ShizukuBridge.forcedBasic && apps -> basic.toggle(tr(R.string.phone_apps_on), true)
            !ShizukuBridge.forcedBasic -> basic.toggle(tr(R.string.phone_apps_on_not_ready), true)
            apps -> basic.toggle(tr(R.string.phone_apps_off), false)
            else -> basic.toggle(tr(R.string.phone_apps_locked), false, locked = true)
        }
        if (CompatReport.enabled(this)) compat.toggle(tr(R.string.phone_compat_on), true)
        else compat.toggle(tr(R.string.phone_compat_off), false)
        compatSend.update(tr(R.string.phone_compat_send_detail), State.OFF, tr(R.string.phone_action_send))
        if (CarMessages.autoRead(this)) messages.toggle(tr(R.string.phone_messages_on), true)
        else // La orden citada («lee mis mensajes») es de voz: queda en español en todos los idiomas.
        messages.toggle(tr(R.string.phone_messages_off), false)
        updateLog(SessionLog.snapshot().lastOrNull())
    }

    /**
     * Configuración inicial de la red: el teléfono crea una red propia (ADR 0004) y en el radio se elige una vez en
     * Ajustes → Wi‑Fi con este nombre y esta clave. Desde aquí se ven, se copia la clave o se cambian.
     */
    private fun showCarWifi() {
        val creds = CarWifiNetwork.credentials(this)
        val builder = AlertDialog.Builder(this)
        val ctx = builder.context
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(dialogText(ctx, tr(R.string.phone_wifi_dialog_body), 15f, secondary = true))
            for ((label, value) in listOf(tr(R.string.phone_wifi_name) to creds.ssid, tr(R.string.phone_wifi_password) to creds.passphrase)) {
                addView(dialogText(ctx, label, 13f, secondary = true).apply { setPadding(0, dp(16), 0, 0) })
                addView(dialogText(ctx, value, 18f, bold = true).apply { setTextIsSelectable(true) })
            }
        }
        builder
            .setTitle(tr(R.string.phone_row_car_wifi))
            .setView(body)
            .setPositiveButton(tr(R.string.phone_wifi_copy)) { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText(tr(R.string.phone_wifi_password), creds.passphrase))
                android.widget.Toast.makeText(this, tr(R.string.phone_wifi_copied), android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton(tr(R.string.phone_action_change)) { _, _ -> editCarWifi() }
            .setNegativeButton(tr(R.string.phone_action_close), null)
            .show()
    }

    /** Texto con los colores del tema del diálogo (el del sistema, claro u oscuro), no los de la pantalla. */
    private fun dialogText(ctx: Context, value: CharSequence, sizeSp: Float, secondary: Boolean = false, bold: Boolean = false) =
        TextView(ctx).apply {
            text = value
            textSize = sizeSp
            val attr = if (secondary) android.R.attr.textColorSecondary else android.R.attr.textColorPrimary
            ctx.obtainStyledAttributes(intArrayOf(attr)).use { setTextColor(it.getColorStateList(0)) }
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        }

    private fun editCarWifi() {
        val creds = CarWifiNetwork.credentials(this)
        val builder = AlertDialog.Builder(this)
        val ctx = builder.context
        val name = EditText(ctx).apply {
            setText(CarWifiNetwork.nameOf(creds.ssid))
            hint = tr(R.string.phone_wifi_name)
            isSingleLine = true
        }
        val pass = EditText(ctx).apply {
            setText(creds.passphrase)
            hint = tr(R.string.phone_wifi_password_hint, CarWifiNetwork.PASS_LENGTH.first)
            isSingleLine = true
        }
        val form = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(dialogText(ctx, tr(R.string.phone_wifi_edit_note, CarWifiNetwork.SSID_PREFIX), 13f, secondary = true))
            addView(name, PhoneUi.matchWidth())
            addView(pass, PhoneUi.matchWidth())
        }
        val dialog = builder
            .setTitle(tr(R.string.phone_wifi_edit_title))
            .setView(form)
            .setPositiveButton(tr(R.string.phone_action_save), null)
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
        // Se valida antes de cerrar: con un error el diálogo queda abierto.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = name.text.toString().trim()
            val p = pass.text.toString()
            val error = CarWifiNetwork.validate(this, n, p)
            if (error != null) {
                android.widget.Toast.makeText(this, error, android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            CarWifiNetwork.setCredentials(this, n, p)
            SessionLog.log("[p2p] Nombre o clave de la red cambiados desde el teléfono")
            MirrorService.instance?.restartCarNetwork()
            dialog.dismiss()
            refresh()
        }
    }

    /**
     * Idioma de la interfaz (teléfono y auto): el del sistema o uno de los del README. Cada idioma va con su nombre
     * propio. Al elegir, esta pantalla se rehace; el auto lo toma solo al refrescar el inicio.
     */
    private fun chooseLanguage() {
        val tags = listOf<String?>(null) + AppLocale.LANGUAGES.map { it.tag }
        val names = listOf(tr(R.string.phone_language_auto)) + AppLocale.LANGUAGES.map { it.name }
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_row_language))
            .setSingleChoiceItems(names.toTypedArray(), tags.indexOf(AppLocale.chosen(this))) { d, i ->
                d.dismiss()
                if (tags[i] == AppLocale.chosen(this)) return@setSingleChoiceItems
                AppLocale.setChosen(this, tags[i])
                SessionLog.log("Idioma: ${tags[i] ?: "sistema"}")
                recreate()
            }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    /** Quién crea la red Wi‑Fi y la red del radio ([CarNetworkActivity]). */
    private fun openCarNetwork() = startActivity(Intent(this, CarNetworkActivity::class.java))

    /** Banda de la red para el radio (5 GHz por defecto; 2,4 GHz para radios viejos). Se aplica al momento. */
    private fun chooseWifiBand() {
        val bands = CarWifiNetwork.Band.entries
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_row_wifi_band))
            .setSingleChoiceItems(bands.map { CarWifiNetwork.bandLabel(this, it) }.toTypedArray(), bands.indexOf(CarWifiNetwork.band(this))) { d, i ->
                if (bands[i] != CarWifiNetwork.band(this)) {
                    CarWifiNetwork.setBand(this, bands[i])
                    SessionLog.log("[p2p] Banda cambiada desde el teléfono: ${bands[i].log}")
                    MirrorService.instance?.restartCarNetwork()
                }
                refresh()
                d.dismiss()
            }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    /**
     * Tamaño de la interfaz en el auto ([CarScale]): el automático se ajusta a la pantalla del radio; más chico deja
     * más lugar en pantallas angostas. Con el auto conectado se aplica al momento.
     */
    private fun chooseCarScale() {
        val steps = CarScale.STEPS
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_row_car_scale))
            .setSingleChoiceItems(steps.map { CarScale.label(this, it) }.toTypedArray(), steps.indexOf(CarScale.percent(this))) { d, i ->
                if (steps[i] != CarScale.percent(this)) {
                    CarScale.setPercent(this, steps[i])
                    MirrorService.instance?.applyCarScale()
                }
                refresh()
                d.dismiss()
            }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    /** Bolita flotante o la barra del inicio para cambiar de app en el auto ([AppMenu]). */
    private fun chooseAppMenu() {
        val styles = AppMenu.Style.entries
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_row_app_menu))
            .setSingleChoiceItems(styles.map { AppMenu.label(this, it) }.toTypedArray(), styles.indexOf(AppMenu.style(this))) { d, i ->
                AppMenu.set(this, styles[i])
                refresh()
                d.dismiss()
            }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    /** Dónde va la barra del auto, en el inicio y en las apps ([HomeDock]). */
    private fun chooseHomeDock() {
        val positions = listOf(null) + HomeDock.Position.entries
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_row_home_dock))
            .setSingleChoiceItems(positions.map { HomeDock.label(this, it) }.toTypedArray(), positions.indexOf(HomeDock.chosen(this))) { d, i ->
                HomeDock.setPosition(this, positions[i])
                refresh()
                d.dismiss()
            }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    /** Calendario que abre la hora del dashboard; «Preguntar en el auto» borra la elección. */
    private fun chooseCalendar() {
        val apps = CarCalendar.apps(this)
        if (apps.size < 2) return
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_row_calendar))
            .setSingleChoiceItems(CarCalendar.labels(this, apps).toTypedArray(), apps.indexOf(CarCalendar.chosen(this))) { d, i ->
                CarCalendar.setPreferred(this, apps[i])
                refresh()
                d.dismiss()
            }
            .setNeutralButton(tr(R.string.phone_calendar_ask_in_car)) { _, _ -> CarCalendar.setPreferred(this, null); refresh() }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    /**
     * Cuánto sigue la red Wi‑Fi abierta esperando al auto (al apagarlo o si nunca llega). Más tiempo reconecta solo
     * tras paradas más largas; menos ahorra batería.
     */
    private fun chooseNetworkMinutes() {
        val options = MirrorService.NETWORK_MINUTES
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_row_network))
            .setSingleChoiceItems(options.map { tr(R.string.phone_minutes_short, it) }.toTypedArray(), options.indexOf(MirrorService.networkMinutes(this))) { d, i ->
                MirrorService.setNetworkMinutes(this, options[i])
                refresh()
                d.dismiss()
            }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    /** Fila de Shizuku: sin instalar → Google Play; instalado → guía de configuración. */
    private fun onShizukuRow() {
        if (ShizukuBridge.isInstalled(this)) startActivity(Intent(this, SetupActivity::class.java))
        else ShizukuBridge.openStore(this)
    }

    /**
     * Apps del teléfono en el auto: se activan solo con Shizuku listo; apagarlas siempre se puede.
     * Con el auto conectado se confirma antes de apagarlas: un toque sin querer (p. ej. al buscar la huella con la
     * pantalla a oscuras) dejaba al auto sin apps.
     */
    private fun onAppsToggle() {
        val turningOn = ShizukuBridge.forcedBasic
        if (turningOn && !ShizukuBridge.granted()) {
            android.widget.Toast.makeText(this, tr(R.string.phone_toast_setup_shizuku_first), android.widget.Toast.LENGTH_SHORT).show()
            return onShizukuRow()
        }
        fun apply() {
            ShizukuBridge.setForcedBasic(this, !turningOn)
            refresh()
        }
        if (turningOn || MirrorService.instance?.isCarConnected != true) return apply()
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_apps_off_confirm_title))
            .setMessage(tr(R.string.phone_apps_off_confirm_message))
            .setPositiveButton(tr(R.string.phone_apps_off_confirm_action)) { _, _ -> apply() }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    /** Manos libres del auto o del teléfono, al momento (también en plena llamada). Cambiarlo necesita Shizuku. */
    private fun onCarCalls() {
        if (!ShizukuBridge.granted()) {
            android.widget.Toast.makeText(this, tr(R.string.phone_toast_setup_shizuku_first), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        CarCalls.set(this, !CarCalls.isOnCar(this))
        refresh()
    }

    /** Conducción segura; al encenderla se pide la ubicación, que es lo que dice mejor si el auto se mueve. */
    private fun onSafeDriving() = SafeDriving.toggle(this) {
        refresh()
        if (SafeDriving.isOn(this) && !CarMotion.allowed(this)) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQUEST_LOCATION)
        }
    }

    /** Casa y Trabajo: qué está guardado. */
    private fun placesDetail(): String {
        val saved = listOf(Places.HOME to tr(R.string.phone_place_home), Places.WORK to tr(R.string.phone_place_work)).filter { Places.get(this, it.first).isNotBlank() }.map { it.second }
        val app = Places.preferredApp(this)?.let { pkg ->
            runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
        }
        // La orden citada («llévame a casa») es de voz: queda en español en todos los idiomas.
        val places = if (saved.isEmpty()) tr(R.string.phone_places_none) else tr(R.string.phone_places_saved, saved.joinToString(" · "))
        return app?.let { tr(R.string.phone_places_with_app, places, it) } ?: places
    }

    /** El registro muestra su última línea (sin la hora). */
    private fun updateLog(line: String?) =
        log.update(line?.substringAfter(' ')?.take(LOG_PREVIEW) ?: tr(R.string.phone_log_empty), State.OFF, tr(R.string.phone_action_view))

    private fun onBluetooth() {
        if (!CarBluetooth.supported) return
        val car = CarBluetooth.associated(this) ?: return chooseCar()
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_row_autostart))
            .setMessage(tr(R.string.phone_bt_dialog_message, car))
            .setPositiveButton(tr(R.string.phone_action_done), null)
            .setNegativeButton(tr(R.string.phone_bt_unlink)) { _, _ ->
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
                .setTitle(tr(R.string.phone_bt_no_devices_title))
                .setMessage(tr(R.string.phone_bt_no_devices_message))
                .setPositiveButton(tr(R.string.phone_action_got_it), null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_bt_choose_title))
            .setItems(devices.map { it.label }.toTypedArray()) { _, i ->
                SessionLog.log("Vincular con «${devices[i].label}»")
                CarBluetooth.associate(this, devices[i].address)
            }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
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
        const val REQUEST_LOCATION = 6
        const val REQUEST_BLUETOOTH = 3
        const val REQUEST_CALLS = 4
        const val REQUEST_EVENTS = 5
        /** Permisos ya pedidos alguna vez (para saber si Android dejó de mostrar el diálogo). */
        const val PREFS_ASKED = "permissions_asked"
    }
}
