package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Espejo (⧉): la pantalla del teléfono dentro del dashboard. Al centro, un [TextureView] con la proporción exacta del
 * teléfono (vertical u horizontal, se adapta al girar) cuya superficie alimenta el display espejo del servicio `shell`
 * ([AppDisplayService.createMirror]); a los costados, donde irían franjas negras, botones grandes del tema
 * ([BallStyle]): Inicio, Voz y Atrás a la izquierda; Teléfono (su inicio) y Recientes a la derecha.
 *
 * Los toques sobre la imagen llegan en coordenadas locales (0..ancho de la imagen), que son las del display espejo.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class MirrorScreen(
    context: Context,
    /** Superficie lista (o `null` al destruirse), con su tamaño en píxeles. */
    private val onSurface: (surface: Surface?, width: Int, height: Int) -> Unit,
    private val onTouch: (event: MotionEvent) -> Unit,
    onHome: () -> Unit,
    onVoice: () -> Unit,
    onVoiceCancel: () -> Unit,
    onBack: () -> Unit,
    onPhoneHome: () -> Unit,
    onRecents: () -> Unit,
) : FrameLayout(context) {

    private val style = BallStyle(context, resources.displayMetrics.density)
    private val theme = style.theme
    private val phoneDisplay: Display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    private val voicePanel = VoicePanel(
        context, resources.displayMetrics.density, dp(700),
        onCancel = onVoiceCancel,
        onShow = { it.visibility = VISIBLE; it.bringToFront() },
        onHide = { it.visibility = GONE },
    )

    fun voice(text: String?) = voicePanel.voice(text)
    fun notice(message: String) = voicePanel.notice(message)

    private val image = TextureView(context).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            private var surface: Surface? = null

            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                st.setDefaultBufferSize(width, height)
                surface = Surface(st).also { onSurface(it, width, height) }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                st.setDefaultBufferSize(width, height)
                surface?.let { onSurface(it, width, height) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                onSurface(null, 0, 0) // el espejo se suelta antes de liberar la superficie
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        setOnTouchListener { _, event -> onTouch(event); true }
    }

    private val rotation = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) post { layoutImage() }
        }
    }

    init {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.bgTop, theme.bgBottom))
        theme.backdropView(context)?.let { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        addView(image, LayoutParams(1, 1, Gravity.CENTER))
        addView(column(
            BallStyle.Item(R.drawable.ic_home, context.tr(R.string.car_home)) { onHome() },
            BallStyle.Item(R.drawable.ic_mic, context.tr(R.string.car_voice), accent = true) { onVoice() },
            BallStyle.Item(R.drawable.ic_back, context.tr(R.string.car_back)) { onBack() },
        ), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
        addView(column(
            BallStyle.Item(R.drawable.ic_mirror, context.tr(R.string.car_phone)) { onPhoneHome() },
            BallStyle.Item(R.drawable.ic_apps, context.tr(R.string.car_recents)) { onRecents() },
        ), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        addView(voicePanel.also { it.visibility = GONE }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = dp(24) })
    }

    /** Columna de botones grandes en un costado. */
    private fun column(vararg items: BallStyle.Item) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(SIDE_PAD_DP), 0, dp(SIDE_PAD_DP), 0)
        items.forEachIndexed { i, item ->
            addView(style.button(item) { item.action() }, LinearLayout.LayoutParams(dp(BallStyle.BUTTON_W_DP), dp(BallStyle.BUTTON_H_DP))
                .apply { if (i > 0) topMargin = dp(BallStyle.GAP_DP * 2) })
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.getSystemService(DisplayManager::class.java).registerDisplayListener(rotation, handler)
    }

    override fun onDetachedFromWindow() {
        context.getSystemService(DisplayManager::class.java).unregisterDisplayListener(rotation)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { layoutImage() }
    }

    /** La imagen ocupa lo más posible entre las columnas, con la proporción actual del teléfono. */
    private fun layoutImage() {
        if (width == 0 || height == 0) return
        val phone = android.graphics.Point().also { @Suppress("DEPRECATION") phoneDisplay.getRealSize(it) }
        if (phone.x <= 0 || phone.y <= 0) return
        val side = dp(BallStyle.BUTTON_W_DP + 2 * SIDE_PAD_DP)
        val availW = width - 2 * side
        val scale = minOf(availW.toFloat() / phone.x, height.toFloat() / phone.y)
        // Pares: algunos encoders/displays rechazan tamaños impares.
        val w = ((phone.x * scale).toInt() / 2) * 2
        val h = ((phone.y * scale).toInt() / 2) * 2
        val lp = image.layoutParams as LayoutParams
        if (lp.width == w && lp.height == h) return
        lp.width = w
        lp.height = h
        image.layoutParams = lp
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val SIDE_PAD_DP = 12
    }
}
