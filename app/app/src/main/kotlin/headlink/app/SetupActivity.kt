package headlink.app

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import headlink.app.PhoneUi.badge
import headlink.app.PhoneUi.button
import headlink.app.PhoneUi.card
import headlink.app.PhoneUi.dp
import headlink.app.PhoneUi.screen
import headlink.app.PhoneUi.text

/**
 * Asistente de configuración de Shizuku (ADR 0005), para hacerlo una vez con el auto detenido: instalar Shizuku,
 * opciones de desarrollador, Bloqueador automático de Samsung, iniciar Shizuku por depuración inalámbrica, arranque
 * automático y permiso para Headlink. Cada paso muestra si ya está hecho (lo que se puede detectar) y abre la
 * pantalla donde se hace. Lo que no se puede detectar se confirma a mano.
 */
class SetupActivity : Activity() {

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private class Step(
        val title: String,
        val how: String,
        /** `true` hecho, `false` pendiente, `null` no se puede saber (se confirma a mano con [confirmKey]). */
        val done: () -> Boolean?,
        val actionLabel: String?,
        val action: (() -> Unit)?,
        val confirmKey: String? = null,
        /** Texto del botón de confirmar a mano; sin él, «Ya lo hice». */
        val confirmLabel: String? = null,
    )

    private val prefs by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private lateinit var list: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, REFRESH_MS)
        }
    }
    private val onShizuku: (IAppDisplay?) -> Unit = { runOnUiThread { render() } }

    /** Cómo se inicia Shizuku: por depuración inalámbrica (sin computadora) o con una computadora por USB. */
    private var usb: Boolean
        get() = prefs.getBoolean("usb", false)
        set(value) { prefs.edit().putBoolean("usb", value).apply() }

    private fun steps(): List<Step> = listOfNotNull(
        Step(
            tr(R.string.phone_setup_install_title),
            tr(R.string.phone_setup_install_how),
            done = { ShizukuBridge.isInstalled(this) },
            actionLabel = tr(R.string.phone_setup_install_action),
            action = { ShizukuBridge.openStore(this) },
        ),
        Step(
            tr(R.string.phone_setup_dev_title),
            tr(R.string.phone_setup_dev_how),
            done = { Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 },
            actionLabel = tr(R.string.phone_setup_dev_action),
            action = { open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) },
        ),
        if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) Step(
            tr(R.string.phone_setup_blocker_title),
            tr(R.string.phone_setup_blocker_how),
            done = ::autoBlockerOff,
            actionLabel = tr(R.string.phone_setup_blocker_action),
            action = { open(Intent(Settings.ACTION_SECURITY_SETTINGS)) },
            confirmKey = "autoblocker",
            confirmLabel = tr(R.string.phone_setup_blocker_confirm),
        ) else null,
    ) + (if (usb) usbSteps() else wifiSteps()) + Step(
        tr(R.string.phone_setup_permit_title),
        tr(R.string.phone_setup_permit_how),
        done = { ShizukuBridge.granted() },
        actionLabel = tr(R.string.phone_setup_permit_action),
        action = { ShizukuBridge.requestPermission() },
    )

    private fun wifiSteps() = listOf(
        Step(
            tr(R.string.phone_setup_wifi_start_title),
            tr(R.string.phone_setup_wifi_start_how),
            done = { ShizukuBridge.running() },
            actionLabel = tr(R.string.phone_setup_open_shizuku),
            action = ::openShizuku,
        ),
        Step(
            tr(R.string.phone_setup_autostart_title),
            tr(R.string.phone_setup_autostart_how),
            done = { null },
            actionLabel = tr(R.string.phone_setup_open_shizuku),
            action = ::openShizuku,
            confirmKey = "autostart",
            confirmLabel = tr(R.string.phone_setup_autostart_confirm),
        ),
    )

    private fun usbSteps() = listOf(
        Step(
            tr(R.string.phone_setup_usb_debug_title),
            tr(R.string.phone_setup_usb_debug_how),
            done = { Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1 },
            actionLabel = tr(R.string.phone_setup_usb_debug_action),
            action = { open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) },
        ),
        Step(
            tr(R.string.phone_setup_adb_title),
            tr(R.string.phone_setup_adb_how),
            done = { null },
            actionLabel = tr(R.string.phone_setup_adb_action),
            action = ::shareUsbGuide,
            confirmKey = "adb",
            confirmLabel = tr(R.string.phone_setup_adb_confirm),
        ),
        Step(
            tr(R.string.phone_setup_usb_start_title),
            tr(R.string.phone_setup_usb_start_how),
            done = { ShizukuBridge.running() },
            actionLabel = tr(R.string.phone_setup_open_shizuku),
            action = ::openShizuku,
        ),
    )

    /** Instrucciones de la computadora por WhatsApp, correo… para abrirlas allá. */
    private fun shareUsbGuide() {
        val text = tr(R.string.phone_setup_share_text, tr(R.string.phone_setup_adb_how))
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
            tr(R.string.phone_setup_share_chooser),
        ))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ShizukuBridge.install(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(screen {
            addView(LinearLayout(this@SetupActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(text("‹", 30f).apply {
                    setPadding(0, 0, dp(16), dp(4))
                    setOnClickListener { finish() }
                })
                addView(text(tr(R.string.phone_setup_title), 24f, bold = true))
            })
            addView(text(
                tr(R.string.phone_setup_intro),
                14f, PhoneUi.MUTED,
            ).apply { setPadding(0, dp(8), 0, dp(8)) })
            addView(list, PhoneUi.matchWidth())
        })
        ShizukuBridge.addListener(onShizuku)
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        ShizukuBridge.removeListener(onShizuku)
        super.onDestroy()
    }

    private fun isDone(step: Step): Boolean =
        step.done() ?: (step.confirmKey != null && prefs.getBoolean(step.confirmKey, false))

    /** Redibuja la lista: hechos con ✓, el primero pendiente abierto con su explicación y botones. */
    private fun render() {
        list.removeAllViews()
        list.addView(methodPicker(), PhoneUi.matchWidth())
        val steps = steps()
        val states = steps.map(::isDone)
        val current = states.indexOfFirst { !it }
        steps.forEachIndexed { i, step -> list.addView(stepView(i, step, states[i], i == current), PhoneUi.matchWidth().apply { topMargin = dp(10) }) }
        if (current < 0) {
            list.addView(card {
                setPadding(dp(18), dp(18), dp(18), dp(18))
                addView(text(tr(R.string.phone_setup_done_title), 20f, PhoneUi.GREEN, bold = true))
                if (ShizukuBridge.forcedBasic) {
                    addView(text(tr(R.string.phone_setup_done_enable), 14f, PhoneUi.MUTED).apply { setPadding(0, dp(6), 0, dp(14)) })
                    addView(button(tr(R.string.phone_setup_done_enable_action)) {
                        ShizukuBridge.setForcedBasic(this@SetupActivity, false)
                        finish()
                    }, PhoneUi.wrap())
                } else {
                    addView(text(tr(R.string.phone_setup_done_ready), 14f, PhoneUi.MUTED).apply { setPadding(0, dp(6), 0, dp(14)) })
                    addView(button(tr(R.string.phone_setup_back)) { finish() }, PhoneUi.wrap())
                }
            }, PhoneUi.matchWidth().apply { topMargin = dp(16) })
        }
    }

    private fun stepView(index: Int, step: Step, done: Boolean, current: Boolean) = card {
        setPadding(dp(16), dp(14), dp(16), dp(14))
        if (current) background = PhoneUi.rounded(PhoneUi.CARD, dp(18).toFloat(), PhoneUi.BLUE, dp(2))
        addView(LinearLayout(this@SetupActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val color = when {
                done -> PhoneUi.GREEN
                current -> PhoneUi.BLUE
                else -> PhoneUi.CARD_HI
            }
            addView(badge("${index + 1}", color, icon = if (done) R.drawable.ic_check else null).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(12)
            })
            addView(text(step.title, 16f, if (done || current) PhoneUi.FG else PhoneUi.MUTED, bold = true))
        })
        if (!current) return@card
        addView(text(step.how, 14f, PhoneUi.MUTED).apply { setPadding(dp(40), dp(8), 0, dp(12)) })
        addView(LinearLayout(this@SetupActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(40), 0, 0, 0)
            if (step.action != null && step.actionLabel != null) addView(button(step.actionLabel) { step.action.invoke() }, PhoneUi.wrap())
            step.confirmKey?.let { key ->
                addView(button(step.confirmLabel ?: tr(R.string.phone_setup_confirm_default), primary = false) {
                    prefs.edit().putBoolean(key, true).apply()
                    render()
                }, PhoneUi.wrap().apply { marginStart = dp(8) })
            }
        })
    }

    /** Elegir cómo iniciar Shizuku: los pasos cambian según el camino. */
    private fun methodPicker() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(4), 0, dp(4))
        addView(button(tr(R.string.phone_setup_method_wifi), primary = !usb) { usb = false; render() }, PhoneUi.wrap())
        addView(button(tr(R.string.phone_setup_method_usb), primary = usb) { usb = true; render() }, PhoneUi.wrap().apply { marginStart = dp(8) })
    }

    /**
     * Estado del Bloqueador automático de Samsung (ajustes `rampart_*`). Android puede no dejar leerlos a las apps:
     * entonces `null` y se confirma a mano.
     */
    private fun autoBlockerOff(): Boolean? = try {
        val main = Settings.Secure.getString(contentResolver, "rampart_main_switch_enabled")
        val auto = Settings.Secure.getString(contentResolver, "rampart_auto_enabled_switch_enabled")
        if (main == null) null else main == "0" && auto != "1"
    } catch (_: SecurityException) {
        null
    }

    private fun openShizuku() {
        ShizukuBridge.openAppIntent(this)?.let(::open) ?: ShizukuBridge.openStore(this)
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private companion object {
        const val REFRESH_MS = 1_500L
    }
}
