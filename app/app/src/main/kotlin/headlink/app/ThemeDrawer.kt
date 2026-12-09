package headlink.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Selector de temas (botón ◐ del dashboard): un panel que entra deslizándose desde la derecha con una miniatura viva
 * de cada tema (su fondo animado, tarjetas, micrófono y dock en pequeño), en dos columnas con desplazamiento.
 *
 * Tocar una miniatura llama a [onPick]; el dashboard se recrea con el tema nuevo y vuelve a abrir el panel sin
 * animación ([keepOpen]) para seguir probando. Las miniaturas solo existen mientras el panel está abierto: sus fondos
 * animados no gastan nada con el panel cerrado.
 */
class ThemeDrawer(context: Context, private val onPick: (HomeTheme.Choice) -> Unit) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private val scrim = View(context).apply {
        setBackgroundColor(Color.argb(0x99, 0, 0, 0))
        setOnClickListener { close() }
    }
    private val grid = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(PAD_DP), 0, dp(PAD_DP), dp(PAD_DP))
    }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(grid)
    }
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true // los toques en el panel no cierran
        background = GradientDrawable().apply {
            setColor(Color.argb(0xF5, 0x10, 0x13, 0x1A))
            val r = dpf(24f)
            cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) // redondeado solo del lado izquierdo
        }
        elevation = dpf(16f)
        addView(header(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(76)))
        addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    init {
        visibility = GONE
        elevation = dpf(30f)
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(panel, LayoutParams(dp(PANEL_DP), LayoutParams.MATCH_PARENT, Gravity.END))
    }

    val isOpen get() = visibility == VISIBLE

    /** Abre el panel; con [animate] entra desde la derecha y las miniaturas aparecen escalonadas. */
    fun open(animate: Boolean) {
        populate()
        visibility = VISIBLE
        scroll.post { scroll.scrollTo(0, lastScroll) }
        if (!animate) {
            scrim.alpha = 1f
            panel.translationX = 0f
            return
        }
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(240).start()
        panel.translationX = dpf(PANEL_DP.toFloat())
        panel.animate().translationX(0f).setDuration(380).setInterpolator(DecelerateInterpolator(2.2f)).start()
        for (i in 0 until grid.childCount) {
            val row = grid.getChildAt(i) as? LinearLayout ?: continue
            for (j in 0 until row.childCount) {
                val item = row.getChildAt(j)
                item.alpha = 0f
                item.translationX = dpf(48f)
                item.animate().alpha(1f).translationX(0f)
                    .setStartDelay(140L + (i * 2 + j) * 40L).setDuration(300)
                    .setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
        }
    }

    fun close() {
        if (!isOpen) return
        lastScroll = scroll.scrollY
        scrim.animate().alpha(0f).setDuration(220).start()
        panel.animate().translationX(dpf(PANEL_DP.toFloat())).setDuration(240).setInterpolator(AccelerateInterpolator(1.8f))
            .withEndAction {
                visibility = GONE
                grid.removeAllViews() // sin miniaturas animándose con el panel cerrado
            }.start()
    }

    private fun header() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(PAD_DP + 2), dp(8), dp(12), 0)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(context.tr(R.string.car_themes), 24f, Color.WHITE, bold = true))
            addView(label(context.tr(R.string.car_themes_hint), 14f, Color.argb(0x99, 0xFF, 0xFF, 0xFF)))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(0x22, 0xFF, 0xFF, 0xFF)) }
            with(Icons) { setIcon(R.drawable.ic_close, dp(24)) }
            contentDescription = context.tr(R.string.car_close)
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
    }

    /** Arma la grilla de miniaturas (dos por fila) con el tema elegido marcado. */
    private fun populate() {
        grid.removeAllViews()
        val selected = HomeTheme.choice(context)
        HomeTheme.Choice.entries.chunked(2).forEachIndexed { i, pair ->
            grid.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                pair.forEachIndexed { j, choice ->
                    addView(item(choice, choice == selected), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (j == 1) marginStart = dp(GAP_DP)
                    })
                }
                if (pair.size == 1) addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(GAP_DP) })
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (i > 0) topMargin = dp(GAP_DP)
            })
        }
    }

    private fun item(choice: HomeTheme.Choice, selected: Boolean): View {
        val theme = HomeTheme.of(choice)
        val w = dp((PANEL_DP - 2 * PAD_DP - GAP_DP) / 2)
        val h = w * 480 / 1280
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            contentDescription = context.tr(choice.labelRes)
            setOnClickListener {
                lastScroll = scroll.scrollY
                if (selected) return@setOnClickListener
                keepOpen = true
                onPick(choice)
            }
            addView(thumbnail(choice, theme, w, h, selected), LinearLayout.LayoutParams(w, h))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(8), dp(4), 0)
                addView(label(context.tr(choice.labelRes), 15f, if (selected) Color.WHITE else Color.argb(0xCC, 0xFF, 0xFF, 0xFF), bold = selected).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (selected) addView(View(context).apply { with(Icons) { setIcon(R.drawable.ic_check, dp(18), theme.glow ?: theme.accent) } },
                    LinearLayout.LayoutParams(dp(18), dp(18)))
            })
        }
    }

    /**
     * Miniatura con esquinas redondeadas y borde (el elegido, del color del tema). «Moderno · automático» muestra el
     * claro y el oscuro partidos por una diagonal: son dos temas en uno, según la hora.
     */
    private fun thumbnail(choice: HomeTheme.Choice, theme: HomeTheme, w: Int, h: Int, selected: Boolean) = FrameLayout(context).apply {
        val radius = dpf(12f)
        background = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = radius }
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        if (choice == HomeTheme.Choice.AUTO) {
            addView(preview(HomeTheme.LIGHT, w, h), LayoutParams(w, h))
            addView(DiagonalClip(context).apply { addView(preview(HomeTheme.DARK, w, h), LayoutParams(w, h)) }, LayoutParams(w, h))
            addView(DiagonalLine(context), LayoutParams(w, h))
        } else {
            addView(preview(theme, w, h), LayoutParams(w, h))
        }
        foreground = GradientDrawable().apply {
            cornerRadius = radius
            setStroke(if (selected) dp(3) else dp(1), if (selected) (theme.glow ?: theme.accent) else Color.argb(0x30, 0xFF, 0xFF, 0xFF))
        }
    }

    /** El dashboard en miniatura: fondo (animado si el tema lo tiene), tarjetas, micrófono y dock. */
    private fun preview(theme: HomeTheme, w: Int, h: Int) = FrameLayout(context).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.bgTop, theme.bgBottom))
        theme.backdropView(context)?.let { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }

        val cardRadius = dpf(4f) * theme.cornerScale
        fun card() = GradientDrawable().apply {
            setColor(theme.card)
            cornerRadius = cardRadius
            if (theme.glass) setStroke(1, theme.cardStroke ?: Color.argb(0x50, 0xFF, 0xFF, 0xFF))
        }
        fun box(x: Float, y: Float, bw: Float, bh: Float, drawable: android.graphics.drawable.Drawable) =
            addView(View(context).apply { background = drawable }, LayoutParams((w * bw).toInt(), (h * bh).toInt()).apply {
                leftMargin = (w * x).toInt(); topMargin = (h * y).toInt()
            })
        box(0.02f, 0.15f, 0.27f, 0.40f, card())
        box(0.02f, 0.58f, 0.27f, 0.22f, card())
        box(0.71f, 0.15f, 0.27f, 0.65f, card())
        // Micrófono con su halo.
        val mic = h * 0.30f
        box(0.5f - mic * 1.3f / w / 2, 0.42f - 0.30f * 1.3f / 2, mic * 1.3f / w, 0.30f * 1.3f,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(0x40, Color.red(theme.glow ?: theme.accent), Color.green(theme.glow ?: theme.accent), Color.blue(theme.glow ?: theme.accent))) })
        box(0.5f - mic / w / 2, 0.42f - 0.30f / 2, mic / w, 0.30f,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.accent); theme.micStroke?.let { setStroke(2, it) } })
        // Hora y dock.
        box(0.45f, 0.04f, 0.10f, 0.05f, GradientDrawable().apply { setColor(theme.fg); cornerRadius = dpf(2f) })
        box(0f, 0.82f, 1f, 0.18f, GradientDrawable().apply { setColor(theme.dock) })
        for (k in 0 until 6) {
            box(0.30f + k * 0.07f, 0.865f, 0.035f, 0.09f, GradientDrawable().apply { setColor(theme.dockButton); cornerRadius = dpf(2f) })
        }
    }

    /** Muestra a sus hijos solo a la derecha de la diagonal de la miniatura (de 58 % arriba a 42 % abajo). */
    private class DiagonalClip(context: Context) : FrameLayout(context) {
        private val path = android.graphics.Path()
        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            path.reset()
            path.moveTo(width * SLASH_TOP, 0f); path.lineTo(width.toFloat(), 0f)
            path.lineTo(width.toFloat(), height.toFloat()); path.lineTo(width * SLASH_BOTTOM, height.toFloat()); path.close()
            canvas.save()
            canvas.clipPath(path)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
    }

    /** La línea de la diagonal, fina y clara, para marcar el corte. */
    private class DiagonalLine(context: Context) : View(context) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(0xC0, 0xFF, 0xFF, 0xFF); strokeWidth = 2f * context.resources.displayMetrics.density
        }
        override fun onDraw(canvas: android.graphics.Canvas) =
            canvas.drawLine(width * SLASH_TOP, 0f, width * SLASH_BOTTOM, height.toFloat(), paint)
    }

    private fun label(text: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    companion object {
        /** El dashboard se recrea al elegir un tema: el nuevo debe abrir el panel otra vez. */
        @Volatile var keepOpen = false
        private var lastScroll = 0
        private const val PANEL_DP = 460
        private const val PAD_DP = 20
        private const val GAP_DP = 16
        private const val SLASH_TOP = 0.58f
        private const val SLASH_BOTTOM = 0.42f
    }
}
