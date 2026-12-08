package headlink.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Piezas comunes de las pantallas del teléfono (inicio, asistente de Shizuku, registro): tema oscuro como el
 * dashboard del auto, tarjetas redondeadas y filas con estado. Vistas simples, sin dependencias.
 */
object PhoneUi {
    val BG = Color.rgb(0x0E, 0x10, 0x13)
    val CARD = Color.rgb(0x1A, 0x1D, 0x22)
    val CARD_HI = Color.rgb(0x24, 0x28, 0x2F)
    val FG = Color.rgb(0xE7, 0xE9, 0xEE)
    val MUTED = Color.rgb(0x8A, 0x90, 0x99)
    val BLUE = Color.rgb(0x1A, 0x73, 0xE8)
    val GREEN = Color.rgb(0x34, 0xA8, 0x53)
    val AMBER = Color.rgb(0xF9, 0xAB, 0x00)
    val RED = Color.rgb(0xEA, 0x43, 0x35)

    enum class State(val color: Int, val icon: Int) {
        OK(GREEN, R.drawable.ic_check), TODO(AMBER, R.drawable.ic_alert), OFF(MUTED, R.drawable.ic_remove), ERROR(RED, R.drawable.ic_close)
    }

    fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun rounded(color: Int, radiusPx: Float, stroke: Int? = null, strokePx: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx
        if (stroke != null) setStroke(strokePx, stroke)
    }

    /** Fondo con efecto de toque. */
    fun pressable(color: Int, radiusPx: Float) =
        RippleDrawable(ColorStateList.valueOf(Color.argb(0x33, 0xFF, 0xFF, 0xFF)), rounded(color, radiusPx), rounded(Color.WHITE, radiusPx))

    fun Activity.text(value: CharSequence, sizeSp: Float, color: Int = FG, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setLineSpacing(0f, 1.1f)
    }

    /** Raíz con scroll, fondo oscuro y márgenes que respetan las barras del sistema (Android 15+ borde a borde). */
    fun Activity.screen(content: LinearLayout.() -> Unit): ScrollView {
        actionBar?.hide()
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            content()
        }
        return ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(column)
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { _, insets ->
                column.setPadding(dp(20), insets.systemWindowInsetTop + dp(16), dp(20), insets.systemWindowInsetBottom + dp(24))
                insets
            }
        }
    }

    /** Título de sección en mayúsculas pequeñas. */
    fun Activity.section(title: String) = text(title.uppercase(), 12f, MUTED, bold = true).apply {
        letterSpacing = 0.08f
        setPadding(dp(4), dp(22), 0, dp(8))
    }

    /** Tarjeta que agrupa filas. */
    fun Activity.card(content: LinearLayout.() -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, dp(18).toFloat())
        clipToOutline = true
        content()
    }

    /** Círculo con un ícono de estado ([icon]) o con un número de paso ([symbol]). */
    fun Activity.badge(symbol: String, color: Int, sizeDp: Int = 28, icon: Int? = null) = TextView(this).apply {
        text = if (icon != null) "" else symbol
        if (icon != null) with(Icons) { setIcon(icon, dp(sizeDp * 4 / 7), Color.WHITE) }
        gravity = Gravity.CENTER
        textSize = 13f
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /**
     * Fila de ajuste: ícono, título, detalle y estado a la derecha (ícono de estado o la acción pendiente, p. ej.
     * «Configurar ›»).
     * Devuelve la fila; [Row.update] cambia detalle y estado.
     */
    class Row(val view: LinearLayout, private val detail: TextView, private val status: TextView, private val switch: ToggleSwitch? = null) {
        /** Fila con interruptor ([row] con `toggle = true`): detalle y posición del interruptor. */
        fun toggle(detailText: CharSequence, on: Boolean, locked: Boolean = false) {
            detail.text = detailText
            switch?.setOn(on)
            switch?.alpha = if (locked) LOCKED_ALPHA else 1f
        }

        fun update(detailText: CharSequence, state: State, action: String? = null) {
            detail.text = detailText
            if (state == State.OK || action == null) {
                status.text = ""
                with(Icons) { status.setIcon(state.icon, (status.resources.displayMetrics.density * 16).toInt(), Color.WHITE) }
                status.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(state.color) }
                status.setPadding(0, 0, 0, 0)
            } else {
                status.text = "$action ›"
                status.setTextColor(state.color)
                status.background = null
                status.foreground = null
            }
        }
    }

    private const val LOCKED_ALPHA = 0.35f

    /** [icon] = ícono de `res/drawable` (Material Symbols); nunca emojis en la interfaz (AGENTS.md). */
    fun Activity.row(icon: Int, title: String, divider: Boolean = true, toggle: Boolean = false, onClick: (() -> Unit)?): Row {
        val detail = text("", 13f, MUTED)
        val switch = if (toggle) ToggleSwitch(this, BLUE, CARD_HI) else null
        val status = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            minWidth = dp(26)
            minHeight = dp(26)
        }
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            if (onClick != null) {
                background = pressable(CARD, 0f)
                setOnClickListener { onClick() }
            }
            addView(View(this@row).apply { with(Icons) { setIcon(icon, dp(24), FG) } }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
            addView(LinearLayout(this@row).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(title, 16f, bold = true))
                addView(detail)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (switch != null) addView(switch, LinearLayout.LayoutParams(dp(48), dp(28)).apply { marginStart = dp(12) })
            else addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        }
        if (!divider) return Row(view, detail, status, switch)
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(view)
            addView(View(this@row).apply { setBackgroundColor(CARD_HI) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(68) })
        }
        return Row(wrap, detail, status, switch)
    }

    /** Botón principal (azul) o secundario. */
    fun Activity.button(label: String, primary: Boolean = true, onClick: () -> Unit) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (primary) Color.WHITE else FG)
        background = pressable(if (primary) BLUE else CARD_HI, dp(24).toFloat())
        setPadding(dp(20), dp(12), dp(20), dp(12))
        setOnClickListener { onClick() }
    }

    fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    fun matchWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
