package headlink.app

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Direcciones de Casa y Trabajo para la tarjeta *Navegar* del auto ([Places]). Se configura en el teléfono con el auto
 * detenido; mientras se conduce todo se maneja desde la pantalla del auto.
 */
class PlacesActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fields = HashMap<String, EditText>()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(24), dp(48), dp(24), dp(24))
            addView(label("Casa y Trabajo", 24f))
            addView(label(
                "Dirección o \"latitud,longitud\". Desde los accesos del auto (Casa, Trabajo, «Ir a…» y por voz) se abre " +
                    "la app de navegación elegida abajo, ya navegando. Si lo dejas vacío y usas Waze, se usan sus favoritos.",
                14f,
            ).apply { setPadding(0, dp(8), 0, dp(16)) })
            for (which in listOf(Places.HOME, Places.WORK)) {
                addView(label(Places.label(which), 16f).apply { setPadding(0, dp(12), 0, dp(4)) })
                addView(EditText(this@PlacesActivity).apply {
                    setText(Places.get(this@PlacesActivity, which))
                    setTextColor(FG)
                    setHintTextColor(MUTED)
                    hint = "Av. Ejemplo 123, Lima"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
                    fields[which] = this
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            addView(label("App de navegación", 16f).apply { setPadding(0, dp(24), 0, dp(4)) })
            addView(appList, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(Button(this@PlacesActivity).apply {
                text = "Guardar"
                setOnClickListener {
                    fields.forEach { (which, field) -> Places.set(this@PlacesActivity, which, field.text.toString()) }
                    SessionLog.log("Casa/Trabajo guardados")
                    // Coordenadas para Waze (ver Places.wazeUri), ya ahora: en el auto se abre sin esperar.
                    val addresses = fields.keys.map { Places.get(this@PlacesActivity, it) }.filter { it.isNotEmpty() }
                    val app = applicationContext
                    Thread({ addresses.forEach { a -> Places.coordinates(app, a) } }, "geocode").start()
                    Toast.makeText(this@PlacesActivity, "Guardado", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(24)
            })
        }
        actionBar?.hide()
        @Suppress("DEPRECATION")
        column.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(dp(24), insets.systemWindowInsetTop + dp(24), dp(24), insets.systemWindowInsetBottom + dp(24))
            insets
        }
        setContentView(android.widget.ScrollView(this).apply { setBackgroundColor(BG); addView(column) })
    }

    private val appList by lazy { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } }

    /**
     * Google Maps y Waze (las únicas soportadas, [Places.NAV_APPS]); tocar una instalada la elige al instante. Si no
     * está instalada se ve en gris y tocarla abre su ficha en Google Play. Sin elección guardada vale la primera
     * instalada (Maps; si no, Waze), y se marca esa.
     */
    private fun refreshApps() {
        appList.removeAllViews()
        val chosen = Places.appFor(this)
        for (app in Places.NAV_APPS) {
            val installed = Places.installed(this, app.pkg)
            val selected = installed && app.pkg == chosen
            appList.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                isClickable = true
                alpha = if (installed) 1f else 0.4f
                setOnClickListener {
                    if (installed) {
                        Places.setPreferredApp(this@PlacesActivity, app.pkg)
                        refreshApps()
                    } else {
                        openStore(app.pkg)
                    }
                }
                addView(ImageView(this@PlacesActivity).apply {
                    val icon = if (installed) runCatching { packageManager.getApplicationIcon(app.pkg) }.getOrNull() else null
                    if (icon != null) setImageDrawable(icon) else with(Icons) { setIcon(R.drawable.ic_map, dp(28), FG) }
                }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
                addView(LinearLayout(this@PlacesActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(app.label, 16f))
                    val note = when {
                        !installed -> "No instalada · toca para instalarla desde Google Play"
                        app.pkg == Places.MAPS -> "Abre ya navegando · indicaciones en la barra del auto"
                        // Su notificación no trae los giros (2026-12-05): la barra solo dice que navega y a dónde.
                        else -> "Abre ya navegando · la barra del auto dice «Navegando con Waze», sin los giros (Waze no los publica)"
                    }
                    addView(label(note, 13f).apply { setTextColor(MUTED) })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(View(this@PlacesActivity).apply {
                    if (selected) with(Icons) { setIcon(R.drawable.ic_check, dp(24), GREEN) }
                }, LinearLayout.LayoutParams(dp(28), dp(28)))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (Places.NAV_APPS.none { Places.installed(this, it.pkg) }) {
            appList.addView(label("Instala Google Maps o Waze para navegar desde el auto.", 13f).apply {
                setTextColor(MUTED)
                setPadding(0, dp(6), 0, 0)
            })
        }
    }

    /** Ficha en Google Play; si no está la tienda, en el navegador. */
    private fun openStore(pkg: String) {
        try {
            startActivity(Places.storeIntent(pkg))
        } catch (_: android.content.ActivityNotFoundException) {
            runCatching { startActivity(Places.storeWebIntent(pkg)) }
        }
    }

    /** Al volver de Google Play la app pudo quedar instalada. */
    override fun onResume() {
        super.onResume()
        refreshApps()
    }

    private fun label(text: String, size: Float) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(FG)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        val BG = Color.rgb(0x0E, 0x10, 0x13)
        val FG = Color.rgb(0xE7, 0xE9, 0xEE)
        val MUTED = Color.rgb(0x8A, 0x90, 0x99)
        val GREEN = Color.rgb(0x34, 0xA8, 0x53)
    }
}
