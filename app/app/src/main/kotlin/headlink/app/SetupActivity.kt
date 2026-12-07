package headlink.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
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

    private class Step(
        val title: String,
        val how: String,
        /** `true` hecho, `false` pendiente, `null` no se puede saber (se confirma a mano con [confirmKey]). */
        val done: () -> Boolean?,
        val actionLabel: String?,
        val action: (() -> Unit)?,
        val confirmKey: String? = null,
        val confirmLabel: String = "Ya lo hice",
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

    private val steps: List<Step> by lazy {
        listOfNotNull(
            Step(
                "Instalar Shizuku",
                "Shizuku le da a Headlink los permisos para abrir tus apps en la pantalla del auto. Es gratuito y " +
                    "de código abierto.",
                done = { packageManager.getLaunchIntentForPackage(ShizukuBridge.SHIZUKU_PACKAGE) != null },
                actionLabel = "Abrir en Play Store",
                action = ::openStore,
            ),
            Step(
                "Activar las opciones de desarrollador",
                "Ajustes → Acerca del teléfono → Información de software → toca 7 veces «Número de compilación».",
                done = { Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 },
                actionLabel = "Abrir Acerca del teléfono",
                action = { open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) },
            ),
            if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) Step(
                "Desactivar el Bloqueador automático",
                "Ajustes → Seguridad y privacidad → Bloqueador automático → Desactivado. Si ofrece volver a activarse " +
                    "solo, apaga también esa opción: al reactivarse corta la depuración y detiene Shizuku.",
                done = ::autoBlockerOff,
                actionLabel = "Abrir Seguridad",
                action = { open(Intent(Settings.ACTION_SECURITY_SETTINGS)) },
                confirmKey = "autoblocker",
                confirmLabel = "Ya está desactivado",
            ) else null,
            Step(
                "Iniciar Shizuku",
                "Conéctate a un Wi‑Fi y abre Shizuku → «Iniciar mediante depuración inalámbrica».\n" +
                    "La primera vez toca «Vincular»: Android pide abrir Ajustes → Opciones de desarrollador → " +
                    "Depuración inalámbrica → «Vincular dispositivo con código» y escribir ese código en la " +
                    "notificación de Shizuku. Después, «Iniciar».",
                done = { ShizukuBridge.running() },
                actionLabel = "Abrir Shizuku",
                action = ::openShizuku,
            ),
            Step(
                "Que Shizuku arranque solo",
                "En Shizuku → Ajustes, activa «Iniciar en el arranque». Desde entonces se inicia solo al encender el " +
                    "teléfono, sin la computadora, si estás en un Wi‑Fi de confianza.",
                done = { null },
                actionLabel = "Abrir Shizuku",
                action = ::openShizuku,
                confirmKey = "autostart",
                confirmLabel = "Ya lo activé",
            ),
            Step(
                "Permitir a Headlink",
                "Toca «Dar permiso» y elige «Permitir siempre».",
                done = { ShizukuBridge.granted() },
                actionLabel = "Dar permiso",
                action = { ShizukuBridge.requestPermission() },
            ),
        )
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
                addView(text("Configurar Shizuku", 24f, bold = true))
            })
            addView(text(
                "Una sola vez y con el auto detenido. Cada paso se marca solo cuando está listo.",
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
        val states = steps.map(::isDone)
        val current = states.indexOfFirst { !it }
        steps.forEachIndexed { i, step -> list.addView(stepView(i, step, states[i], i == current), PhoneUi.matchWidth().apply { topMargin = dp(10) }) }
        if (current < 0) {
            list.addView(card {
                setPadding(dp(18), dp(18), dp(18), dp(18))
                addView(text("Listo", 20f, PhoneUi.GREEN, bold = true))
                addView(text("Las apps del teléfono ya se pueden abrir en la pantalla del auto.", 14f, PhoneUi.MUTED).apply { setPadding(0, dp(6), 0, dp(14)) })
                addView(button("Volver") { finish() }, PhoneUi.wrap())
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
                addView(button(step.confirmLabel, primary = false) {
                    prefs.edit().putBoolean(key, true).apply()
                    render()
                }, PhoneUi.wrap().apply { marginStart = dp(8) })
            }
        })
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
        ShizukuBridge.openAppIntent(this)?.let(::open) ?: openStore()
    }

    private fun openStore() {
        val pkg = ShizukuBridge.SHIZUKU_PACKAGE
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
        } catch (_: Exception) {
            open(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
        }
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
