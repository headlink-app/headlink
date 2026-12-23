package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout

/**
 * Una app a pantalla completa en el auto con el menú en bolita (ADR 0005 y 0017). La app se dibuja en un [TextureView]
 * cuya superficie alimenta su display de Shizuku (slot 0), igual que los lados de [SplitScreen] y [RailScreen]: el video
 * sale siempre de nuestra ventana, que se redibuja sola, y no se detiene aunque la app esté quieta u oculte las ventanas
 * flotantes (Ajustes).
 *
 * El menú es una bolita con los colores del tema ([BallStyle]); al tocarla se despliega una cápsula con botones grandes con nombre: Inicio y Voz a la izquierda,
 * Cerrar al centro (donde estaba la bolita) y Atrás y Dividir a la derecha. Atrás deja el menú abierto (suele
 * pulsarse varias veces). Mientras se escucha, muestra arriba su propio panel de voz. La bolita se arrastra a
 * cualquier lugar (también a las esquinas) y la posición se recuerda; por defecto va arriba al centro. Si está junto a
 * un borde, la cápsula se abre corrida hacia adentro. Tras unos segundos sin toques se recoge y queda semitransparente.
 *
 * Los toques fuera del menú llegan a la app en coordenadas locales, que son las de su display.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class AppScreen(
    context: Context,
    /** Superficie de la app lista (o `null` al destruirse), con su tamaño en píxeles. */
    private val onSurface: (surface: Surface?, width: Int, height: Int) -> Unit,
    private val onAppTouch: (event: MotionEvent) -> Unit,
    private val onHome: () -> Unit,
    private val onBack: () -> Unit,
    private val onVoice: () -> Unit,
    onVoiceCancel: () -> Unit,
    private val onSplit: () -> Unit,
) : FrameLayout(context) {

    /** El display de la app ya tiene dónde dibujar. */
    var ready = false
        private set

    private val density = resources.displayMetrics.density
    private val style = BallStyle(context, density)
    private val prefs = context.getSharedPreferences("nav", Context.MODE_PRIVATE)

    private val size = dp(BallStyle.BALL_DP)
    private val menuW = style.menuWidth(5)
    private val menuH = style.menuHeight(1)
    /** Margen de la cápsula abierta con el borde de la pantalla (que no se corte su contorno). */
    private val edge = dp(8)

    /** Centro horizontal y vertical de la bolita, en píxeles. */
    private var cx = 0f
    private var cy = 0f

    private var expanded = false

    private val ball = style.ball().apply { setOnTouchListener(DragOrTap { expand() }) }

    private val image = TextureView(context).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            private var surface: Surface? = null

            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                st.setDefaultBufferSize(width, height)
                ready = true
                surface = Surface(st).also { onSurface(it, width, height) }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                st.setDefaultBufferSize(width, height)
                surface?.let { onSurface(it, width, height) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                ready = false
                onSurface(null, 0, 0) // el display deja de dibujar aquí antes de soltar la superficie
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        setOnTouchListener { _, event ->
            poke()
            onAppTouch(event)
            true
        }
    }

    /** Inicio y Voz | Cerrar | Atrás y Dividir. Se rehace al abrirla si cambió el idioma ([refreshLanguage]). */
    private var menu = buildMenu()
    private var menuLanguage = AppLocale.chosen(context)

    private fun buildMenu() = style.menu(listOf(listOf(
        BallStyle.Item(R.drawable.ic_home, context.tr(R.string.car_home)) { onHome() },
        BallStyle.Item(R.drawable.ic_mic, context.tr(R.string.car_voice), accent = true) { onVoice() },
        BallStyle.Item(R.drawable.ic_close, context.tr(R.string.car_close)) {},
        BallStyle.Item(R.drawable.ic_back, context.tr(R.string.car_back), keepOpen = true) { onBack() },
        BallStyle.Item(R.drawable.ic_split, context.tr(R.string.car_split)) { onSplit() },
    ))) { item ->
        if (!item.keepOpen) collapse()
        item.action()
        poke()
    }.apply { visibility = INVISIBLE; isClickable = true } // entre botones, el toque no pasa a la app

    private val voicePanel = VoicePanel(
        context, density, dp(700),
        onCancel = onVoiceCancel,
        onShow = { it.visibility = VISIBLE; it.bringToFront(); poke() },
        onHide = { it.visibility = GONE },
    )

    /** Panel de voz con lo que se va entendiendo; `null` lo oculta. */
    fun voice(text: String?) = voicePanel.voice(text)

    /** Aviso breve en el mismo panel (p. ej. «No encontré la app…»). */
    fun notice(message: String) = voicePanel.notice(message)

    init {
        setBackgroundColor(Color.BLACK)
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(menu, LayoutParams(menuW, menuH, Gravity.TOP or Gravity.START))
        addView(ball, LayoutParams(size, size, Gravity.TOP or Gravity.START))
        addView(voicePanel.also { it.visibility = GONE }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = dp(16) })
        scheduleIdle()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cx = clampX(prefs.getFloat(KEY_X, 0.5f) * w)
        cy = clampY(prefs.getFloat(KEY_Y, -1f).let { if (it < 0) menuH / 2f + edge else it * h })
        place()
    }

    /**
     * La cápsula se centra en la bolita, pero si la bolita está cerca de un borde (o en una esquina) se corre hacia
     * adentro para caber entera. Crece desde donde está la bolita.
     */
    private fun place() {
        ball.translationX = cx - size / 2f
        ball.translationY = cy - size / 2f
        menu.translationX = (cx - menuW / 2f).coerceIn(edge.toFloat(), (width - menuW - edge).coerceAtLeast(edge).toFloat())
        menu.translationY = (cy - menuH / 2f).coerceIn(edge.toFloat(), (height - menuH - edge).coerceAtLeast(edge).toFloat())
        menu.pivotX = cx - menu.translationX
        menu.pivotY = cy - menu.translationY
    }

    // La bolita va a cualquier lugar, esquinas incluidas: basta con que ella misma quede dentro de la pantalla.
    private fun clampX(x: Float) = (size / 2f).let { x.coerceIn(it, (width - it).coerceAtLeast(it)) }
    private fun clampY(y: Float) = (size / 2f).let { y.coerceIn(it, (height - it).coerceAtLeast(it)) }

    private fun expand() {
        if (expanded) return
        expanded = true
        refreshLanguage()
        place()
        ball.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(BallStyle.ANIM_MS / 2)
            .withEndAction { if (expanded) ball.visibility = INVISIBLE }.start()
        // La cápsula crece desde la bolita y los botones aparecen del centro hacia afuera.
        menu.visibility = VISIBLE
        menu.alpha = 0f
        menu.scaleX = size.toFloat() / menuW
        menu.scaleY = size.toFloat() / menuH
        menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(BallStyle.ANIM_MS)
            .setInterpolator(OvershootInterpolator(0.9f)).start()
        val row = menu.getChildAt(0) as ViewGroup
        for (i in 0 until row.childCount) {
            val b = row.getChildAt(i)
            b.alpha = 0f
            b.animate().alpha(1f).setStartDelay(BallStyle.ANIM_MS / 2 + kotlin.math.abs(i - row.childCount / 2) * BallStyle.STAGGER_MS)
                .setDuration(BallStyle.ANIM_MS / 2).start()
        }
    }

    private fun collapse() {
        if (!expanded) return
        expanded = false
        menu.animate().alpha(0f).scaleX(size.toFloat() / menuW).scaleY(size.toFloat() / menuH)
            .setDuration(BallStyle.ANIM_MS * 3 / 4).setInterpolator(AccelerateInterpolator())
            .withEndAction { if (!expanded) menu.visibility = INVISIBLE }.start()
        ball.visibility = VISIBLE
        ball.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(BallStyle.ANIM_MS / 3).setDuration(BallStyle.ANIM_MS / 2).start()
    }

    /** Arrastrar mueve la bolita (y guarda la posición); un toque corto abre el menú. */
    private inner class DragOrTap(private val action: () -> Unit) : OnTouchListener {
        private var startX = 0f
        private var startY = 0f
        private var origCx = 0f
        private var origCy = 0f
        private var dragging = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    poke()
                    startX = e.rawX; startY = e.rawY; origCx = cx; origCy = cy; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX
                    val dy = e.rawY - startY
                    if (dragging || dx * dx + dy * dy > dp(12) * dp(12)) {
                        dragging = true
                        cx = clampX(origCx + dx)
                        cy = clampY(origCy + dy)
                        place()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) {
                    prefs.edit().putFloat(KEY_X, cx / width).putFloat(KEY_Y, cy / height).apply()
                } else {
                    action()
                }
            }
            return true
        }
    }

    private val idle = Runnable {
        collapse()
        ball.animate().alpha(IDLE_ALPHA).setStartDelay(BallStyle.ANIM_MS).setDuration(300).start()
    }

    private fun scheduleIdle() {
        removeCallbacks(idle)
        postDelayed(idle, IDLE_AFTER_MS)
    }

    /** Cualquier toque del auto sobre la app vuelve a mostrar la bolita del todo. */
    private fun poke() {
        if (!expanded && ball.alpha < 1f) ball.animate().alpha(1f).setStartDelay(0).setDuration(150).start()
        scheduleIdle()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(idle)
        voicePanel.hide()
        super.onDetachedFromWindow()
    }

    /** El idioma se cambia en el teléfono con el auto conectado: los textos del menú se rehacen al abrirlo. */
    private fun refreshLanguage() {
        val language = AppLocale.chosen(context)
        if (language == menuLanguage) return
        menuLanguage = language
        val index = indexOfChild(menu)
        removeView(menu)
        menu = buildMenu()
        addView(menu, index, LayoutParams(menuW, menuH, Gravity.TOP or Gravity.START))
    }

    private fun dp(v: Int) = (v * density).toInt()

    private companion object {
        const val IDLE_AFTER_MS = 5_000L
        const val IDLE_ALPHA = 0.6f
        const val KEY_X = "x"
        const val KEY_Y = "cy" // centro de la bolita (antes "y" era su borde superior)
    }
}
