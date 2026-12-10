package headlink.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.view.ViewGroup

/**
 * Menú flotante sobre las apps abiertas a pantalla completa en el auto (ADR 0005). Una bolita con los colores del
 * tema ([BallStyle]); al tocarla se despliega una cápsula con botones grandes con nombre: Inicio y Voz a la izquierda,
 * Cerrar al centro (donde estaba la bolita) y Atrás y Dividir a la derecha. Atrás deja el menú abierto (suele
 * pulsarse varias veces). Mientras se escucha, muestra arriba su propio panel de voz. La bolita se arrastra a
 * cualquier lugar (también a las esquinas) y la posición se recuerda; por defecto va arriba al centro. Si está junto a
 * un borde, la cápsula se abre corrida hacia adentro. Tras unos segundos sin toques se recoge y queda semitransparente.
 *
 * Es una ventana superpuesta nuestra dentro del display de apps (requiere SYSTEM_ALERT_WINDOW, concedido vía Shizuku
 * con `appops`). La ventana mide lo que la bolita y solo se agranda mientras el menú está abierto, para no robarle
 * toques a la app. Debe usarse en el hilo principal.
 */
class FloatingNav(
    context: Context,
    displayId: Int,
    private val onHome: () -> Unit,
    private val onBack: () -> Unit,
    private val onVoice: () -> Unit,
    private val onVoiceCancel: () -> Unit,
    private val onSplit: () -> Unit,
) : AutoCloseable {

    private val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        ?: error("display $displayId no visible para la app")
    private val ctx = context.createDisplayContext(display)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    /** Tamaño fijo (densidad del dashboard), no la del display: cada app puede tener su densidad (YouTube va a 192). */
    private val density = CarDisplay.DEFAULT_DPI / 160f
    private val style = BallStyle(ctx, density)
    private val prefs = context.getSharedPreferences("nav", Context.MODE_PRIVATE)

    private val screenW = display.mode.physicalWidth
    private val screenH = display.mode.physicalHeight
    private val size = dp(BallStyle.BALL_DP)
    private val menuW = style.menuWidth(5)
    private val menuH = style.menuHeight(1)
    /** Margen de la cápsula abierta con el borde del display (que no se corte su contorno). */
    private val edge = dp(8)

    /** Centro horizontal y vertical de la bolita, en píxeles del display. */
    private var cx = 0f
    private var cy = 0f

    private var expanded = false

    private val params = WindowManager.LayoutParams(
        size,
        size,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private val root = FrameLayout(ctx).apply { clipChildren = false; clipToPadding = false }
    private val ball = style.ball().apply { setOnTouchListener(DragOrTap { expand() }) }

    /** Inicio y Voz | Cerrar | Atrás y Dividir. Se rehace al abrirla si cambió el idioma ([refreshLanguage]). */
    private var menu = buildMenu()
    private var menuLanguage = AppLocale.chosen(ctx)

    private fun buildMenu() = style.menu(listOf(listOf(
        BallStyle.Item(R.drawable.ic_home, ctx.tr(R.string.car_home)) { onHome() },
        BallStyle.Item(R.drawable.ic_mic, ctx.tr(R.string.car_voice), accent = true) { onVoice() },
        BallStyle.Item(R.drawable.ic_close, ctx.tr(R.string.car_close)) {},
        BallStyle.Item(R.drawable.ic_back, ctx.tr(R.string.car_back), keepOpen = true) { onBack() },
        BallStyle.Item(R.drawable.ic_split, ctx.tr(R.string.car_split)) { onSplit() },
    ))) { item ->
        if (!item.keepOpen) collapse()
        item.action()
        poke()
    }.apply { visibility = View.INVISIBLE }

    // ---- Panel de voz: ventana aparte, arriba al centro ----

    private val voiceParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = dp(16)
    }
    private val voicePanel = VoicePanel(
        ctx, density, (screenW * 0.6f).toInt(),
        onCancel = { onVoiceCancel() },
        onShow = { quietly { wm.addView(it, voiceParams) }; poke() },
        onHide = { quietly { wm.removeView(it) } },
    )

    /** Panel de voz con lo que se va entendiendo; `null` lo oculta. */
    fun voice(text: String?) = voicePanel.voice(text)

    /** Aviso breve en el mismo panel (p. ej. «No encontré la app…»). */
    fun notice(message: String) = voicePanel.notice(message)

    /** Igual que en el dashboard: el encoder no repite frames, así que se redibuja ~10 veces por segundo. */
    private val ticker = object : Runnable {
        override fun run() {
            root.invalidate()
            root.postDelayed(this, 100)
        }
    }

    init {
        root.addView(menu, FrameLayout.LayoutParams(menuW, menuH, Gravity.CENTER))
        root.addView(ball, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        cx = clampX(prefs.getFloat(KEY_X, 0.5f) * screenW)
        cy = clampY(prefs.getFloat(KEY_Y, -1f).let { if (it < 0) menuH / 2f + edge else it * screenH })
        place()
        wm.addView(root, params)
        root.post(ticker)
        scheduleIdle()
    }

    /**
     * Ventana del tamaño de la bolita o de la cápsula abierta. La cápsula se centra en la bolita, pero si la bolita
     * está cerca de un borde (o en una esquina) se corre hacia adentro para caber entera en el display.
     */
    private fun place() {
        params.width = if (expanded) menuW else size
        params.height = if (expanded) menuH else size
        val m = if (expanded) edge else 0
        params.x = (cx - params.width / 2f).toInt().coerceIn(m, (screenW - params.width - m).coerceAtLeast(m))
        params.y = (cy - params.height / 2f).toInt().coerceIn(m, (screenH - params.height - m).coerceAtLeast(m))
        // La bolita (y el punto desde donde crece la cápsula) queda donde está aunque la ventana se haya corrido.
        val bx = cx - params.x - params.width / 2f
        val by = cy - params.y - params.height / 2f
        ball.translationX = bx
        ball.translationY = by
        menu.pivotX = menuW / 2f + bx
        menu.pivotY = menuH / 2f + by
    }

    private fun update() = quietly { wm.updateViewLayout(root, params) }

    // La bolita va a cualquier lugar, esquinas incluidas: basta con que ella misma quede dentro del display.
    private fun clampX(x: Float) = (size / 2f).let { x.coerceIn(it, (screenW - it).coerceAtLeast(it)) }
    private fun clampY(y: Float) = (size / 2f).let { y.coerceIn(it, (screenH - it).coerceAtLeast(it)) }

    private fun expand() {
        if (expanded) return
        expanded = true
        refreshLanguage()
        place()
        update()
        ball.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(BallStyle.ANIM_MS / 2)
            .withEndAction { if (expanded) ball.visibility = View.INVISIBLE }.start()
        // La cápsula crece desde la bolita y los botones aparecen del centro hacia afuera.
        menu.visibility = View.VISIBLE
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
            .withEndAction {
                if (expanded) return@withEndAction
                menu.visibility = View.INVISIBLE
                // La ventana vuelve al tamaño de la bolita cuando termina la animación.
                place()
                update()
            }.start()
        ball.visibility = View.VISIBLE
        ball.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(BallStyle.ANIM_MS / 3).setDuration(BallStyle.ANIM_MS / 2).start()
    }

    /** Arrastrar mueve la bolita (y guarda la posición); un toque corto abre el menú. */
    private inner class DragOrTap(private val action: () -> Unit) : View.OnTouchListener {
        private var startX = 0f
        private var startY = 0f
        private var origCx = 0f
        private var origCy = 0f
        private var dragging = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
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
                        update()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) {
                    prefs.edit().putFloat(KEY_X, cx / screenW).putFloat(KEY_Y, cy / screenH).apply()
                } else {
                    action()
                }
            }
            return true
        }
    }

    private val idle = Runnable {
        collapse()
        // Semitransparente pero visible: nunca alfa 0 ni GONE (el encoder no repite frames y el video se congela).
        root.animate().alpha(IDLE_ALPHA).setDuration(300).start()
    }

    private fun scheduleIdle() {
        root.removeCallbacks(idle)
        root.postDelayed(idle, IDLE_AFTER_MS)
    }

    /** Cualquier toque del auto sobre la app vuelve a mostrar la bolita del todo. */
    fun poke() {
        if (root.alpha < 1f) {
            root.animate().cancel()
            root.animate().alpha(1f).setDuration(150).start()
        }
        scheduleIdle()
    }

    fun setVisible(visible: Boolean) {
        root.visibility = if (visible) View.VISIBLE else View.GONE
    }

    override fun close() {
        voicePanel.hide()
        root.removeCallbacks(ticker)
        root.removeCallbacks(idle)
        quietly { wm.removeView(root) }
    }

    /** El idioma se cambia en el teléfono con el auto conectado: los textos del menú se rehacen al abrirlo. */
    private fun refreshLanguage() {
        val language = AppLocale.chosen(ctx)
        if (language == menuLanguage) return
        menuLanguage = language
        val index = root.indexOfChild(menu)
        root.removeView(menu)
        menu = buildMenu()
        root.addView(menu, index, FrameLayout.LayoutParams(menuW, menuH, Gravity.CENTER))
    }

    private fun dp(v: Int) = (v * density).toInt()

    private companion object {
        const val IDLE_AFTER_MS = 5_000L
        const val IDLE_ALPHA = 0.6f
        const val KEY_X = "x"
        const val KEY_Y = "cy" // centro de la bolita (antes "y" era su borde superior)
    }
}
