package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * La TV en el widget de música del inicio (ADR 0018): mientras suena un canal ocupa el lugar de la carátula, con su imagen,
 * su nombre y los controles. Es el mismo canal que el de la Headapp: al abrirla o cerrarla solo cambia dónde se pinta
 * ([TvService]). En marcha, con el modo seguro, queda el logo.
 */
@SuppressLint("ViewConstructor")
class TvWidget(context: Context, private val theme: HomeTheme, private val onOpen: () -> Unit) : FrameLayout(context) {
    private var screen: TvScreen? = null
    private val logo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private var logoOf: String? = null
    private val name = theme.textView(context, 18f, Color.WHITE, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val playPause = button { if (paused) StationService.resume(context, TvService::class.java, TvChannels) else pause() }
    private val previous = button { StationService.step(context, HeadApp.TV, -1) }.apply { with(Icons) { setIcon(R.drawable.ic_previous, dp(30), Color.WHITE) } }
    private val next = button { StationService.step(context, HeadApp.TV, 1) }.apply { with(Icons) { setIcon(R.drawable.ic_next, dp(30), Color.WHITE) } }
    private val row = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, Color.argb(0xD0, 0, 0, 0)))
        setPadding(dp(14), 0, dp(6), 0)
        addView(name, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        for (b in listOf(previous, playPause, next)) addView(b, LinearLayout.LayoutParams(dp(BUTTON_DP), dp(BUTTON_DP)))
    }

    /** Se pausó aquí: se queda, para poder seguir, hasta que suene otra cosa. */
    private var paused = false
        set(value) {
            field = value
            with(Icons) { playPause.setIcon(if (value) R.drawable.ic_play else R.drawable.ic_pause, dp(30), Color.WHITE) }
        }

    init {
        setBackgroundColor(Color.BLACK)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(18) * theme.cornerScale)
        }
        clipToOutline = true
        visibility = GONE
        paused = false
        addView(logo)
        addView(row)
        setOnClickListener { onOpen() }
    }

    /** Cada segundo: aparece si suena un canal; `true` si está. `other` = suena otra cosa. */
    fun tick(other: Boolean): Boolean {
        val playing = TvChannels.playing
        if (playing || other) { if (paused) paused = false }
        val on = playing || paused
        if (on != (visibility == VISIBLE)) {
            // La pantalla solo existe mientras hay canal: mide si el auto está detenido y eso gasta batería.
            screen?.let(::removeView)
            screen = if (on) TvScreen(context, theme, widget = true).also { addView(it, 1); place(width, height) } else null
            visibility = if (on) VISIBLE else GONE
        }
        if (!on) return false
        val s = TvChannels.last(context) ?: return true
        if (name.text != s.name) { name.text = s.name; contentDescription = s.name }
        if (logoOf != s.id) {
            logoOf = s.id
            logo.setImageDrawable(null)
            s.logo?.let { ArtLoader.load(context, Uri.parse(it), LOGO_PX, { logoOf == s.id }, HeadApp.TV) { image -> if (logoOf == s.id) logo.setImageDrawable(image) } }
        }
        return true
    }

    private fun pause() {
        paused = true
        StationService.pause(HeadApp.TV)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { place(width, height) }
    }

    /** La imagen arriba, a lo ancho, y los controles abajo; en el widget bajo, uno al lado del otro. */
    private fun place(w: Int, h: Int) {
        if (w == 0 || h == 0) return
        val low = h < dp(LOW_DP)
        val videoW = if (low) minOf(h * 16 / 9, w / 2) else w
        val videoH = if (low) h else minOf(h, w * 9 / 16)
        screen?.layoutParams = LayoutParams(videoW, videoH, Gravity.TOP or Gravity.LEFT)
        val side = minOf(videoW, videoH) / 2
        logo.layoutParams = LayoutParams(side, side, Gravity.TOP or Gravity.LEFT).apply { leftMargin = (videoW - side) / 2; topMargin = (videoH - side) / 2 }
        row.layoutParams = LayoutParams(if (low) w - videoW else w, if (low) h else dp(ROW_DP), Gravity.BOTTOM or Gravity.RIGHT)
        // Angosto: antes que un nombre de dos letras, sin Anterior y Siguiente.
        val narrow = w - (if (low) videoW else 0) < dp(NARROW_DP)
        previous.visibility = if (narrow) GONE else VISIBLE
        next.visibility = previous.visibility
    }

    private fun button(action: () -> Unit) = View(context).apply { setOnClickListener { action() } }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val ROW_DP = 60
        const val BUTTON_DP = 52
        const val LOW_DP = 150
        const val NARROW_DP = 260
        const val LOGO_PX = 480
    }
}
