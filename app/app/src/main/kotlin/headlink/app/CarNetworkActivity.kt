package headlink.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import headlink.app.PhoneUi.BG
import headlink.app.PhoneUi.BLUE
import headlink.app.PhoneUi.CARD
import headlink.app.PhoneUi.CARD_HI
import headlink.app.PhoneUi.FG
import headlink.app.PhoneUi.GREEN
import headlink.app.PhoneUi.AMBER
import headlink.app.PhoneUi.MUTED
import headlink.app.PhoneUi.button
import headlink.app.PhoneUi.card
import headlink.app.PhoneUi.dp
import headlink.app.PhoneUi.matchWidth
import headlink.app.PhoneUi.pressable
import headlink.app.PhoneUi.row
import headlink.app.PhoneUi.rounded
import headlink.app.PhoneUi.screen
import headlink.app.PhoneUi.section
import headlink.app.PhoneUi.text
import headlink.transport.wifi.CarDiscovery

/**
 * Conexión Wi‑Fi con el auto ([WifiMode]): la red Wi‑Fi Direct de Headlink (el radio se une), la red del radio (el
 * teléfono se une: código QR con [QrScanActivity], redes cercanas o a mano) o el hotspot del teléfono (lo enciende el
 * usuario, el radio lo guarda y Headlink lo encuentra solo). Se configura con el auto detenido.
 */
class CarNetworkActivity : Activity() {

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var phoneMode: LinearLayout
    private lateinit var carMode: LinearLayout
    private lateinit var hotspotMode: LinearLayout
    private lateinit var phoneSection: View
    private lateinit var carSection: View
    private lateinit var hotspotSection: View
    private lateinit var hotspotStatus: TextView
    private lateinit var hotspotAuto: PhoneUi.Row
    private lateinit var hotspotNoData: PhoneUi.Row
    private lateinit var status: TextView
    private lateinit var name: EditText
    private lateinit var pass: EditText
    private lateinit var ip: EditText
    private lateinit var note: TextView
    private lateinit var networks: LinearLayout
    private var passVisible = false
    private val modeIcons = HashMap<View, Int>()
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = CarApLink.saved(this)
        setContentView(screen {
            addView(text(tr(R.string.phone_net_title), 26f, bold = true).apply { setPadding(dp(4), dp(8), 0, dp(6)) })
            addView(text(tr(R.string.phone_net_intro), 14f, MUTED).apply { setPadding(dp(4), 0, dp(4), 0) })

            addView(section(tr(R.string.phone_row_wifi_mode)))
            phoneMode = modeCard(R.drawable.ic_smartphone, tr(R.string.phone_net_mode_phone_title), tr(R.string.phone_net_mode_phone_detail)) { setMode(WifiMode.PHONE) }
            addView(phoneMode, matchWidth())
            carMode = modeCard(R.drawable.ic_directions_car, tr(R.string.phone_net_mode_car_title), tr(R.string.phone_net_mode_car_detail)) { setMode(WifiMode.CAR) }
            addView(carMode, matchWidth().apply { topMargin = dp(10) })
            hotspotMode = modeCard(R.drawable.ic_wifi_tethering, tr(R.string.phone_net_mode_hotspot_title), tr(R.string.phone_net_mode_hotspot_detail)) { setMode(WifiMode.HOTSPOT) }
            addView(hotspotMode, matchWidth().apply { topMargin = dp(10) })

            // Modo teléfono: la red de Headlink se ve y se cambia en la pantalla principal.
            phoneSection = card {
                setPadding(dp(18), dp(16), dp(18), dp(16))
                val creds = CarWifiNetwork.credentials(this@CarNetworkActivity)
                addView(text(tr(R.string.phone_wifi_name), 12f, MUTED))
                addView(text(creds.ssid, 18f, bold = true).apply { setTextIsSelectable(true) })
                addView(text(tr(R.string.phone_wifi_password), 12f, MUTED).apply { setPadding(0, dp(10), 0, 0) })
                addView(LinearLayout(this@CarNetworkActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(text(creds.passphrase, 18f, bold = true).apply { setTextIsSelectable(true) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(iconButton(R.drawable.ic_content_copy) {
                        getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText(tr(R.string.phone_wifi_password), creds.passphrase))
                        Toast.makeText(this@CarNetworkActivity, tr(R.string.phone_wifi_copied), Toast.LENGTH_SHORT).show()
                    })
                })
                addView(text(tr(R.string.phone_net_phone_note), 13f, MUTED).apply { setPadding(0, dp(12), 0, 0) })
            }
            addView(phoneSection, matchWidth().apply { topMargin = dp(18) })

            carSection = LinearLayout(this@CarNetworkActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(section(tr(R.string.phone_row_car_ap)))
                status = text("", 13f, bold = true).apply {
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    compoundDrawablePadding = dp(8)
                }
                addView(status, PhoneUi.wrap().apply { bottomMargin = dp(12) })
                addView(LinearLayout(this@CarNetworkActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(tile(R.drawable.ic_qr_code_scanner, tr(R.string.phone_car_ap_scan_qr), tr(R.string.phone_net_scan_qr_detail)) { scanQr() },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(6) })
                    addView(tile(R.drawable.ic_wifi_find, tr(R.string.phone_car_ap_find), tr(R.string.phone_net_find_detail)) { findNetworks() },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(6) })
                }, matchWidth())
                networks = card { visibility = View.GONE }
                addView(networks, matchWidth().apply { topMargin = dp(12) })
                addView(section(tr(R.string.phone_net_or_type)))
                addView(card {
                    setPadding(dp(16), dp(12), dp(16), dp(16))
                    name = field(saved?.ssid, tr(R.string.phone_wifi_name), InputType.TYPE_CLASS_TEXT)
                    addView(label(tr(R.string.phone_wifi_name)))
                    addView(name, matchWidth())
                    addView(label(tr(R.string.phone_car_ap_pass_hint)))
                    pass = field(saved?.passphrase, "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                    addView(passwordRow(), matchWidth())
                    addView(label(tr(R.string.phone_car_ap_ip_hint)))
                    ip = field(saved?.ip, "192.168.…", InputType.TYPE_CLASS_TEXT)
                    addView(ip, matchWidth())
                }, matchWidth())
                note = text("", 13f, GREEN).apply { setPadding(dp(4), dp(10), dp(4), 0); visibility = View.GONE }
                addView(note, matchWidth())
                addView(button(tr(R.string.phone_net_save_connect)) { save() }, matchWidth().apply { topMargin = dp(16) })
                addView(text(tr(R.string.phone_net_first_time), 13f, MUTED).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(10), dp(8), 0)
                }, matchWidth())
            }
            addView(carSection, matchWidth())

            // Modo hotspot: Android no deja a las apps encenderlo; se explica cómo y se muestra lo que se encuentra.
            hotspotSection = LinearLayout(this@CarNetworkActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(section(tr(R.string.phone_net_hotspot_section)))
                hotspotStatus = text("", 13f, bold = true).apply {
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    compoundDrawablePadding = dp(8)
                }
                addView(hotspotStatus, PhoneUi.wrap().apply { bottomMargin = dp(12) })
                addView(card {
                    hotspotAuto = row(R.drawable.ic_power, tr(R.string.phone_net_hotspot_auto_title), toggle = true) { toggleHotspotAuto() }
                    addView(hotspotAuto.view, matchWidth())
                    hotspotNoData = row(R.drawable.ic_mobiledata_off, tr(R.string.phone_net_hotspot_nodata_title), divider = false, toggle = true) { toggleHotspotNoData() }
                    addView(hotspotNoData.view, matchWidth())
                }, matchWidth().apply { bottomMargin = dp(12) })
                addView(card {
                    setPadding(dp(18), dp(14), dp(18), dp(16))
                    listOf(R.string.phone_net_hotspot_step1, R.string.phone_net_hotspot_step2, R.string.phone_net_hotspot_step3)
                        .forEachIndexed { i, step -> addView(stepRow(i + 1, tr(step)), matchWidth()) }
                }, matchWidth())
                addView(button(tr(R.string.phone_net_hotspot_open_settings)) { openHotspotSettings() }, matchWidth().apply { topMargin = dp(16) })
                addView(text(tr(R.string.phone_net_hotspot_note), 13f, MUTED).apply { setPadding(dp(4), dp(12), dp(4), 0) }, matchWidth())
            }
            addView(hotspotSection, matchWidth())
        })
        applyMode()
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    // --- Modo --------------------------------------------------------------------------------------

    private fun setMode(mode: WifiMode) {
        if (mode == WifiMode.get(this)) return
        if (mode == WifiMode.CAR && Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, tr(R.string.phone_car_ap_err_old), Toast.LENGTH_LONG).show()
            return
        }
        WifiMode.set(this, mode)
        SessionLog.log(when (mode) {
            WifiMode.CAR -> "[radio] Modo red del radio (el teléfono se une) elegido en el teléfono"
            WifiMode.PHONE -> "[p2p] Modo red del teléfono (el radio se une) elegido en el teléfono"
            WifiMode.HOTSPOT -> "[hotspot] Modo hotspot del teléfono (el radio se une al hotspot) elegido en el teléfono"
        })
        MirrorService.instance?.restartCarNetwork()
        applyMode()
    }

    private fun applyMode() {
        val mode = WifiMode.get(this)
        markMode(phoneMode, mode == WifiMode.PHONE)
        markMode(carMode, mode == WifiMode.CAR)
        markMode(hotspotMode, mode == WifiMode.HOTSPOT)
        phoneSection.visibility = if (mode == WifiMode.PHONE) View.VISIBLE else View.GONE
        carSection.visibility = if (mode == WifiMode.CAR) View.VISIBLE else View.GONE
        hotspotSection.visibility = if (mode == WifiMode.HOTSPOT) View.VISIBLE else View.GONE
        refreshStatus()
    }

    /** Paso numerado de las instrucciones del hotspot. */
    private fun stepRow(n: Int, value: String) = LinearLayout(this).apply {
        gravity = Gravity.TOP
        setPadding(0, dp(6), 0, dp(6))
        addView(text(n.toString(), 13f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BLUE) }
        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
        addView(text(value, 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    /**
     * Ajustes del hotspot. No hay una acción pública para esa pantalla: se prueba la de la mayoría de los teléfonos y,
     * si no existe, la de redes o los ajustes generales.
     */
    private fun openHotspotSettings() {
        val intents = listOf(
            Intent("android.settings.TETHER_SETTINGS"),
            Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
            Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        )
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (_: android.content.ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
    }

    private fun modeCard(icon: Int, title: String, detail: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        setOnClickListener { onClick() }
        modeIcons[this] = icon
        addView(View(this@CarNetworkActivity).apply { tag = TAG_ICON },
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) })
        addView(LinearLayout(this@CarNetworkActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 16f, bold = true))
            addView(text(detail, 13f, MUTED))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(View(this@CarNetworkActivity).apply { tag = TAG_CHECK }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(8) })
    }

    private fun markMode(cardView: LinearLayout, selected: Boolean) {
        val r = dp(18).toFloat()
        cardView.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.argb(0x33, 0xFF, 0xFF, 0xFF)),
            rounded(if (selected) Color.rgb(0x16, 0x26, 0x3D) else CARD, r, if (selected) BLUE else CARD_HI, dp(if (selected) 2 else 1)),
            rounded(Color.WHITE, r),
        )
        val icon = cardView.findViewWithTag<View>(TAG_ICON)
        icon.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (selected) BLUE else CARD_HI) }
        with(Icons) { icon.setIcon(modeIcons.getValue(cardView), dp(24), Color.WHITE) }
        val check = cardView.findViewWithTag<View>(TAG_CHECK)
        if (selected) with(Icons) { check.setIcon(R.drawable.ic_check, dp(22), BLUE) } else check.foreground = null
    }

    // --- Estado ------------------------------------------------------------------------------------

    private fun refreshStatus() {
        if (!::status.isInitialized) return
        if (WifiMode.get(this) == WifiMode.HOTSPOT) return refreshHotspotStatus()
        val saved = CarApLink.saved(this)
        val joined = CarDiscovery.carNetwork != null
        val car = MirrorService.instance?.isCarConnected == true
        val (label, color) = when {
            saved == null -> tr(R.string.phone_net_status_none) to MUTED
            car && joined -> tr(R.string.phone_net_status_car, saved.ssid) to GREEN
            joined -> tr(R.string.phone_net_status_joined, saved.ssid) to GREEN
            CarApLink.failed == saved.ssid -> tr(R.string.phone_net_status_failed, saved.ssid) to PhoneUi.RED
            else -> tr(R.string.phone_net_status_searching, saved.ssid) to AMBER
        }
        showStatus(status, label, color)
    }

    /** Opción «Encender el hotspot automáticamente» ([PhoneHotspot]): pide Shizuku. */
    private fun toggleHotspotAuto() {
        val on = !PhoneHotspot.enabled(this)
        PhoneHotspot.setEnabled(this, on)
        SessionLog.log("[hotspot] Encendido automático del hotspot ${if (on) "activado" else "desactivado"} en el teléfono")
        if (on && !ShizukuBridge.granted()) Toast.makeText(this, tr(R.string.phone_net_hotspot_auto_needs_shizuku), Toast.LENGTH_LONG).show()
        MirrorService.instance?.restartCarNetwork()
        refreshHotspotAuto()
    }

    /** Opción «Sin compartir datos móviles» ([PhoneHotspot.noData]): solo con el encendido automático. */
    private fun toggleHotspotNoData() {
        if (!ShizukuBridge.granted() || !PhoneHotspot.enabled(this)) {
            Toast.makeText(this, tr(R.string.phone_net_hotspot_nodata_needs_auto), Toast.LENGTH_LONG).show()
            return
        }
        val on = !PhoneHotspot.noData(this)
        PhoneHotspot.setNoData(this, on)
        SessionLog.log("[hotspot] Hotspot sin compartir datos móviles ${if (on) "activado" else "desactivado"} en el teléfono")
        MirrorService.instance?.restartCarNetwork()
        refreshHotspotAuto()
    }

    private fun refreshHotspotAuto() {
        val on = PhoneHotspot.enabled(this)
        val shizuku = ShizukuBridge.granted()
        hotspotAuto.toggle(
            tr(when {
                !shizuku -> R.string.phone_net_hotspot_auto_needs_shizuku
                on -> R.string.phone_net_hotspot_auto_on
                else -> R.string.phone_net_hotspot_auto_off
            }),
            on,
            locked = !shizuku,
        )
        val usable = shizuku && on
        val noData = PhoneHotspot.noData(this)
        hotspotNoData.toggle(
            tr(when {
                !usable -> R.string.phone_net_hotspot_nodata_needs_auto
                noData -> R.string.phone_net_hotspot_nodata_on
                else -> R.string.phone_net_hotspot_nodata_off
            }),
            noData && usable,
            locked = !usable,
        )
    }

    private fun refreshHotspotStatus() {
        refreshHotspotAuto()
        val service = MirrorService.instance
        val state = WifiCarLinker.hotspot
        val (label, color) = when {
            // Algunos radios no escuchan en :10930 y se conectan solos al teléfono (issue #10): el barrido no los «encuentra».
            service?.isCarConnected == true && (state is WifiCarLinker.HotspotState.Found || state is WifiCarLinker.HotspotState.Searching) ->
                tr(R.string.phone_net_hotspot_status_car) to GREEN
            service == null || state == WifiCarLinker.HotspotState.Idle -> tr(R.string.phone_net_hotspot_status_idle) to MUTED
            state == WifiCarLinker.HotspotState.Off -> tr(R.string.phone_net_hotspot_status_off) to AMBER
            state is WifiCarLinker.HotspotState.Found -> tr(R.string.phone_net_hotspot_status_found, state.ip) to GREEN
            state is WifiCarLinker.HotspotState.Searching && state.devices == 0 -> tr(R.string.phone_net_hotspot_status_empty) to AMBER
            state is WifiCarLinker.HotspotState.Searching && state.devices != null ->
                trPlural(R.plurals.phone_net_hotspot_status_devices, state.devices, state.devices) to AMBER
            else -> tr(R.string.phone_net_hotspot_status_searching) to AMBER
        }
        showStatus(hotspotStatus, label, color)
    }

    private fun showStatus(view: TextView, label: String, color: Int) {
        view.text = label
        view.setTextColor(color)
        view.background = rounded(Color.argb(0x26, Color.red(color), Color.green(color), Color.blue(color)), dp(14).toFloat())
        view.setCompoundDrawablesRelative(GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setBounds(0, 0, dp(8), dp(8))
        }, null, null, null)
    }

    // --- Formulario --------------------------------------------------------------------------------

    private fun label(value: String) = text(value, 12f, MUTED).apply { setPadding(dp(2), dp(12), 0, dp(6)) }

    private fun field(value: String?, hint: String, type: Int) = EditText(this).apply {
        setText(value.orEmpty())
        this.hint = hint
        inputType = type
        isSingleLine = true
        textSize = 16f
        setTextColor(FG)
        setHintTextColor(Color.rgb(0x5C, 0x62, 0x6B))
        background = rounded(CARD_HI, dp(12).toFloat())
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    /** Clave con el botón para mostrarla u ocultarla. */
    private fun passwordRow() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(CARD_HI, dp(12).toFloat())
        pass.background = null
        addView(pass, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        lateinit var eye: View
        eye = iconButton(R.drawable.ic_visibility) {
            passVisible = !passVisible
            val sel = pass.selectionEnd
            pass.inputType = InputType.TYPE_CLASS_TEXT or
                if (passVisible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            pass.setSelection(sel.coerceIn(0, pass.text.length))
            with(Icons) { eye.setIcon(if (passVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility, dp(22), MUTED) }
        }
        addView(eye)
    }

    private fun iconButton(icon: Int, onClick: () -> Unit) = View(this).apply {
        with(Icons) { setIcon(icon, dp(22), MUTED) }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(0x33, 0xFF, 0xFF, 0xFF)), null,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** Botón grande con ícono para escanear el QR o buscar redes. */
    private fun tile(icon: Int, title: String, detail: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(12), dp(18), dp(12), dp(16))
        background = pressable(CARD, dp(18).toFloat())
        setOnClickListener { onClick() }
        addView(View(this@CarNetworkActivity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(0x16, 0x26, 0x3D)) }
            with(Icons) { setIcon(icon, dp(28), Color.rgb(0x8A, 0xB4, 0xF8)) }
        }, LinearLayout.LayoutParams(dp(56), dp(56)).apply { bottomMargin = dp(10) })
        addView(text(title, 15f, bold = true).apply { gravity = Gravity.CENTER })
        addView(text(detail, 12f, MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0) })
    }

    private fun fill(ap: CarApLink.CarAp, message: String) {
        name.setText(ap.ssid)
        pass.setText(ap.passphrase)
        ip.setText(ap.ip.orEmpty())
        note.text = message
        note.visibility = View.VISIBLE
        if (ap.passphrase.isEmpty()) pass.requestFocus()
    }

    private fun save() {
        val ap = CarApLink.CarAp(name.text.toString().trim(), pass.text.toString(), ip.text.toString().trim().ifEmpty { null })
        val error = CarApLink.validate(this, ap)
        if (error != null) {
            Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
            return
        }
        CarApLink.save(this, ap)
        SessionLog.log("[radio] Red del radio cambiada desde el teléfono: \"${ap.ssid}\"")
        MirrorService.instance?.restartCarNetwork()
        note.visibility = View.GONE
        Toast.makeText(this, tr(R.string.phone_saved), Toast.LENGTH_SHORT).show()
        refreshStatus()
    }

    // --- Código QR ---------------------------------------------------------------------------------

    private fun scanQr() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, QrScanActivity::class.java), QrScanActivity.REQUEST_SCAN)
    }

    @Deprecated("Activity clásica")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != QrScanActivity.REQUEST_SCAN || resultCode != RESULT_OK) return
        val ap = data?.getStringExtra(QrScanActivity.EXTRA_TEXT)?.let(CarApLink::parseQr)
        if (ap == null) {
            SessionLog.log("[radio] El código QR escaneado no trae una red Wi‑Fi")
            Toast.makeText(this, tr(R.string.phone_car_ap_err_qr), Toast.LENGTH_LONG).show()
            return
        }
        SessionLog.log("[radio] Código QR del radio leído: red \"${ap.ssid}\"${ap.ip?.let { ", IP $it" } ?: ""}")
        fill(ap, tr(R.string.phone_net_qr_read))
    }

    // --- Redes cercanas ----------------------------------------------------------------------------

    /**
     * Android solo entrega las redes cercanas con permiso de ubicación (aunque se tenga «Dispositivos cercanos"): se
     * pide aquí, al tocar el botón, explicando que no se usa la ubicación.
     */
    private fun findNetworks() {
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        if (wifi == null || !wifi.isWifiEnabled) {
            Toast.makeText(this, tr(R.string.phone_car_ap_wifi_off), Toast.LENGTH_LONG).show()
            return
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            android.app.AlertDialog.Builder(this)
                .setMessage(tr(R.string.phone_car_ap_location_why))
                .setPositiveButton(tr(R.string.phone_action_allow)) { _, _ ->
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQUEST_LOCATION)
                }
                .setNegativeButton(tr(R.string.phone_action_cancel), null)
                .show()
            return
        }
        val location = getSystemService(android.location.LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= 28 && location?.isLocationEnabled == false) {
            Toast.makeText(this, tr(R.string.phone_car_ap_location_off), Toast.LENGTH_LONG).show()
            return
        }
        networks.removeAllViews()
        networks.visibility = View.VISIBLE
        networks.addView(text(tr(R.string.phone_car_ap_searching), 14f, MUTED).apply { setPadding(dp(18), dp(16), dp(18), dp(16)) })
        var done = false
        lateinit var receiver: BroadcastReceiver
        val finish = Runnable {
            if (done) return@Runnable
            done = true
            runCatching { unregisterReceiver(receiver) }
            if (!isFinishing) showNetworks(wifi)
        }
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = finish.run()
        }
        registerReceiver(receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        @Suppress("DEPRECATION")
        val started = runCatching { wifi.startScan() }.getOrDefault(false)
        handler.postDelayed(finish, if (started) SCAN_WAIT_MS else 300L)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) findNetworks()
    }

    private data class Net(val ssid: String, val level: Int, val secured: Boolean, val mhz: Int)

    @android.annotation.SuppressLint("MissingPermission")
    private fun showNetworks(wifi: WifiManager) {
        val results = runCatching { wifi.scanResults }.onFailure { SessionLog.log("[radio] No se pudieron leer las redes: ${it.message}") }
            .getOrDefault(emptyList())
        val list = results.mapNotNull { r ->
            val ssid = ssidOf(r) ?: return@mapNotNull null
            Net(ssid, r.level, SECURED.any { r.capabilities.contains(it) }, r.frequency)
        }.groupBy { it.ssid }.map { (_, same) -> same.maxBy { it.level } }.sortedByDescending { it.level }
        SessionLog.log("[radio] Redes cercanas: ${list.size}")
        networks.removeAllViews()
        if (list.isEmpty()) {
            networks.addView(text(tr(R.string.phone_car_ap_no_networks), 14f, MUTED).apply { setPadding(dp(18), dp(16), dp(18), dp(16)) })
            return
        }
        networks.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(6), dp(4))
            addView(text(tr(R.string.phone_car_ap_networks_title).uppercase(), 12f, MUTED, bold = true).apply { letterSpacing = 0.08f },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(iconButton(R.drawable.ic_close) { networks.visibility = View.GONE })
        })
        list.take(MAX_NETWORKS).forEachIndexed { i, net ->
            networks.addView(networkRow(net, divider = i < minOf(list.size, MAX_NETWORKS) - 1), matchWidth())
        }
    }

    /** Nombre visible de la red, o `null` si es oculta (vacía o con bytes nulos: salía como un renglón en blanco). */
    private fun ssidOf(r: ScanResult): String? {
        @Suppress("DEPRECATION")
        val raw = if (Build.VERSION.SDK_INT >= 33) r.wifiSsid?.toString()?.removeSurrounding("\"") else r.SSID
        val ssid = raw?.filterNot { it.isISOControl() }?.trim().orEmpty()
        if (ssid.isEmpty() || ssid == "<unknown ssid>" || ssid.startsWith(CarWifiNetwork.SSID_PREFIX)) return null
        return ssid
    }

    private fun networkRow(net: Net, divider: Boolean) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(this@CarNetworkActivity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = pressable(CARD, 0f)
            setOnClickListener {
                val same = CarApLink.saved(this@CarNetworkActivity)?.takeIf { it.ssid == net.ssid }
                fill(CarApLink.CarAp(net.ssid, same?.passphrase.orEmpty(), same?.ip), tr(R.string.phone_net_picked, net.ssid))
                networks.visibility = View.GONE
            }
            val bars = WifiManager.calculateSignalLevel(net.level, 4)
            addView(View(this@CarNetworkActivity).apply {
                with(Icons) { setIcon(SIGNAL[bars.coerceIn(0, 3)], dp(22), FG) }
            }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(14) })
            addView(LinearLayout(this@CarNetworkActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(net.ssid, 15f, bold = true).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(text(tr(when {
                    net.mhz >= 5925 -> R.string.phone_band_short_6
                    net.mhz >= 4900 -> R.string.phone_band_short_5
                    else -> R.string.phone_band_short_2_4
                }), 12f, MUTED))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (net.secured) addView(View(this@CarNetworkActivity).apply { with(Icons) { setIcon(R.drawable.ic_lock, dp(18), MUTED) } },
                LinearLayout.LayoutParams(dp(20), dp(20)))
        }, matchWidth())
        if (divider) addView(View(this@CarNetworkActivity).apply { setBackgroundColor(CARD_HI) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(58) })
    }

    private companion object {
        const val REFRESH_MS = 1_000L
        const val SCAN_WAIT_MS = 6_000L
        const val MAX_NETWORKS = 15
        const val REQUEST_LOCATION = 1
        const val TAG_ICON = "icon"
        const val TAG_CHECK = "check"
        val SECURED = listOf("WPA", "WEP", "SAE", "PSK", "EAP")
        val SIGNAL = intArrayOf(R.drawable.ic_network_wifi_1_bar, R.drawable.ic_network_wifi_2_bar, R.drawable.ic_network_wifi_3_bar, R.drawable.ic_wifi)
    }
}
