package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout

/**
 * Widget «Mapa» del inicio (ADR 0012 y 0022): en qué calle está el auto y por qué número, en grande, y el mapa en 3D a su alrededor. Un toque abre la Headapp.
 * El mapa se crea al ponerlo en el inicio y descansa mientras no se ve ([MapScene]).
 */
@SuppressLint("ViewConstructor")
class MapWidget(context: Context, private val theme: HomeTheme, onOpen: () -> Unit) : FrameLayout(context) {
    private val scene = MapScene(context, theme, inclined = true, touchable = false)
    private val handler = Handler(Looper.getMainLooper())
    /** Lo principal del widget: en qué calle se está, legible de un vistazo. */
    private val street = theme.textView(context, 23f, theme.fg, true).apply {
        maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; includeFontPadding = false
        visibility = GONE
    }
    /** Primero y con lugar para tres cifras: ni ella ni los números se corren al cambiar. */
    private val speed = theme.textView(context, 15f, theme.muted).apply {
        includeFontPadding = false; maxLines = 1
        minWidth = Math.ceil(paint.measureText("888 ${context.tr(R.string.car_map_kmh)}").toDouble()).toInt()
    }
    /** Por qué número va, si el mapa trae con qué calcularlo. */
    private val doors = theme.textView(context, 17f, theme.muted).apply {
        includeFontPadding = false; maxLines = 1; textDirection = TEXT_DIRECTION_LTR
        visibility = GONE
    }
    private val chip = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        setPadding(dp(14), dp(9), dp(14), dp(9))
        background = GradientDrawable().apply {
            setColor((MapStyle.over(theme.card, scene.tones.land) and 0xFFFFFF) or (0xE0 shl 24))
            cornerRadius = dp(14) * theme.cornerScale
        }
        addView(street, android.widget.LinearLayout.LayoutParams(WRAP, WRAP).apply { bottomMargin = dp(3) })
        addView(android.widget.LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(speed)
            addView(doors, android.widget.LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
        }, android.widget.LinearLayout.LayoutParams(WRAP, WRAP)) // con su propio ancho: el nombre de la calle puede ser más corto
        // El auto queda por encima del letrero; solo crece, para que el mapa no suba y baje con cada calle.
        addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ -> scene.bottomInset = maxOf(scene.bottomInset, bottom - top + dp(10)) }
        visibility = GONE
    }
    private val notice = theme.textView(context, 15f, theme.fg).apply { gravity = Gravity.CENTER; dp(14).let { setPadding(it, it, it, it) } }

    private val tick = object : Runnable {
        override fun run() {
            val waiting = scene.waiting()
            notice.visibility = if (waiting == null) GONE else VISIBLE
            waiting?.let { notice.text = context.tr(it) }
            chip.visibility = if (waiting == null) VISIBLE else GONE
            speed.text = "${Math.round(scene.speed * 3.6)} ${context.tr(R.string.car_map_kmh)}"
            val name = scene.street
            street.visibility = if (name == null) GONE else VISIBLE
            name?.let { street.text = it }
            val strip = scene.doors
            doors.visibility = if (strip == null) GONE else VISIBLE
            // Los números de atrás y de adelante, solo si entran enteros: depende de la letra del tema.
            strip?.let {
                val all = MapScene.doorsText(it, theme, around = true)
                val room = width - dp(20 + 12) - chip.paddingLeft - chip.paddingRight - maxOf(speed.minWidth.toFloat(), Layout.getDesiredWidth(speed.text, speed.paint))
                doors.text = if (Layout.getDesiredWidth(all, doors.paint) <= room) all else MapScene.doorsText(it, theme, around = false)
            }
            handler.postDelayed(this, 1000)
        }
    }

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(18) * theme.cornerScale)
        }
        clipToOutline = true
        addView(scene, LayoutParams(MATCH, MATCH))
        addView(notice, LayoutParams(WRAP, WRAP, Gravity.CENTER))
        addView(chip, LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.LEFT).apply { dp(10).let { setMargins(it, it, it, it) } })
        addView(theme.textView(context, 8f, theme.muted).apply { text = MapScene.ATTRIBUTION; maxLines = 1; setShadowLayer(3f, 0f, 0f, scene.tones.land) },
            LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.RIGHT).apply { topMargin = dp(5); rightMargin = dp(12) })
        // Borde como el de las demás tarjetas, y encima de todo: el mapa no debe quedarse con los toques.
        addView(View(context).apply {
            background = GradientDrawable().apply {
                setColor(0)
                cornerRadius = dp(18) * theme.cornerScale
                setStroke(dp(1), theme.cardStroke ?: ((theme.fg and 0xFFFFFF) or (0x40 shl 24)))
            }
            contentDescription = context.tr(R.string.headapp_map)
            setOnClickListener { onOpen() }
        }, LayoutParams(MATCH, MATCH))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        scene.bottomInset = 0
        street.maxWidth = (w - dp(48)).coerceAtLeast(dp(40))
        // Bajo, dos renglones llegarían hasta el auto.
        street.maxLines = if (h < dp(230)) 1 else 2
        street.textSize = if (w < dp(260)) 19f else if (w < dp(400)) 24f else 29f
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        handler.removeCallbacks(tick)
        if (isVisible) handler.post (tick)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val MATCH = LayoutParams.MATCH_PARENT
        const val WRAP = LayoutParams.WRAP_CONTENT
    }
}
