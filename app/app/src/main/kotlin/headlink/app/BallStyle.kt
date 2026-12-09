package headlink.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Estilo común de los menús flotantes en bolita (apps a pantalla completa y pantalla dividida), con los colores del
 * tema elegido ([HomeTheme]).
 *
 * Pensado para tocarse en una parada rápida sin errarle: la bolita mide [BALL_DP] y el menú se despliega como una
 * cápsula con botones grandes ([BUTTON_W_DP]×[BUTTON_H_DP]) con ícono y nombre.
 */
class BallStyle(context: Context, private val density: Float) {

    val theme = HomeTheme.current(context)
    private val ctx = context

    fun dp(v: Int) = (v * density).toInt()

    /** Una opción del menú; [accent] la resalta (voz); [keepOpen] no recoge el menú al usarla (atrás). */
    data class Item(val icon: Int, val label: String, val accent: Boolean = false, val keepOpen: Boolean = false, val action: () -> Unit)

    private val surface = opaque(theme.dock, 0xEE)
    private val iconColor = theme.dockIcon

    /** La bolita: disco del color del dock del tema, borde del acento y tres puntos al centro. */
    fun ball(): View = View(ctx).apply {
        background = if (theme.gel) GelDrawable(theme.dockButton.takeIf { Color.alpha(it) == 0xFF } ?: theme.accent, oval = true,
            stroke = theme.accent, strokeWidth = dp(3).toFloat())
        else GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(surface)
            setStroke(dp(3), theme.glow ?: theme.accent)
        }
        elevation = dp(8).toFloat()
        with(Icons) { setIcon(R.drawable.ic_more, dp(34), iconColor) }
        contentDescription = ctx.tr(R.string.car_menu)
    }

    /** Fondo de la cápsula del menú desplegado. */
    fun panel(): Drawable = GradientDrawable().apply {
        setColor(surface)
        cornerRadius = dp(PANEL_RADIUS_DP) * theme.cornerScale.coerceAtLeast(0.15f)
        setStroke(dp(2), theme.cardStroke ?: Color.argb(0x30, 0xFF, 0xFF, 0xFF))
    }

    /** Botón grande con ícono y nombre. */
    fun button(item: Item, onClick: () -> Unit): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        val fill = if (item.accent) theme.accent else theme.dockButton
        val radius = dp(BUTTON_RADIUS_DP) * theme.cornerScale.coerceAtLeast(0.15f)
        val base: Drawable = if (theme.gel && Color.alpha(fill) == 0xFF) GelDrawable(fill, radius = radius)
            else GradientDrawable().apply { setColor(fill); cornerRadius = radius }
        // Al tocar, un destello: confirma el toque aunque se mire de reojo.
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(0x60, 0xFF, 0xFF, 0xFF)), base, null)
        contentDescription = item.label
        val fg = if (item.accent) theme.onAccent else iconColor
        addView(View(ctx).apply { with(Icons) { setIcon(item.icon, dp(ICON_DP), fg) } }, LinearLayout.LayoutParams(dp(ICON_DP), dp(ICON_DP)))
        addView(TextView(ctx).apply {
            text = item.label
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f * density)
            setTextColor(fg)
            typeface = theme.typeface(ctx) ?: if (theme.mono) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        setOnClickListener { onClick() }
    }

    /**
     * Cápsula con filas de botones (null = hueco del tamaño de un botón, para alinear). Cada fila va centrada.
     * [onItem] se llama al tocar cualquiera.
     */
    fun menu(rows: List<List<Item?>>, onItem: (Item) -> Unit): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = panel()
        elevation = dp(12).toFloat()
        setPadding(dp(PAD_DP), dp(PAD_DP), dp(PAD_DP), dp(PAD_DP))
        rows.forEachIndexed { r, row ->
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                row.forEachIndexed { i, item ->
                    val v = item?.let { button(it) { onItem(it) } } ?: View(ctx)
                    addView(v, LinearLayout.LayoutParams(dp(BUTTON_W_DP), dp(BUTTON_H_DP)).apply { if (i > 0) marginStart = dp(GAP_DP) })
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (r > 0) topMargin = dp(GAP_DP)
            })
        }
    }

    /** Ancho (px) de una cápsula con [buttons] botones por fila. */
    fun menuWidth(buttons: Int) = dp(2 * PAD_DP + buttons * BUTTON_W_DP + (buttons - 1) * GAP_DP)

    /** Alto (px) de una cápsula con [rows] filas. */
    fun menuHeight(rows: Int) = dp(2 * PAD_DP + rows * BUTTON_H_DP + (rows - 1) * GAP_DP)

    private fun opaque(color: Int, minAlpha: Int) = Color.argb(maxOf(Color.alpha(color), minAlpha), Color.red(color), Color.green(color), Color.blue(color))

    companion object {
        const val BALL_DP = 64
        const val BUTTON_W_DP = 92
        const val BUTTON_H_DP = 80
        const val GAP_DP = 10
        const val PAD_DP = 10
        const val ICON_DP = 32
        const val BUTTON_RADIUS_DP = 18
        const val PANEL_RADIUS_DP = 28
        const val ANIM_MS = 240L
        const val STAGGER_MS = 30L
    }
}
