package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Pantalla dividida: dos apps nativas lado a lado dentro del dashboard. Cada panel es un [TextureView] cuya
 * superficie alimenta un display de Shizuku propio (slots 1 y 2 de [AppDisplayService]); Android compone ambos
 * paneles en nuestra ventana, que ya va al encoder. Así el auto recibe un solo video y podemos dibujar controles
 * propios encima.
 *
 * Controles en una sola bolita flotante sobre el divisor, con los colores del tema ([BallStyle]). Arriba al empezar;
 * se arrastra en vertical a lo largo del divisor (sin pisar el asa del centro) para no tapar botones de las apps, y
 * recuerda dónde quedó. Al tocarla
 * se despliega una cápsula de botones grandes con nombre: arriba, cada costado cambia su app o va atrás en su lado,
 * con Cerrar al centro; abajo, Inicio, Voz e Invertir (intercambiar lados). Cualquier opción salvo Atrás recoge el
 * menú. El selector se abre encima del panel que se cambia; mientras está abierto, la app de ese lado sigue viva
 * debajo.
 *
 * El divisor se arrastra desde su asa (‖, al centro). Durante el arrastre solo se mueve una guía; al soltar se ajusta
 * a ⅓, ½ o ⅔ y recién ahí cambian de tamaño los paneles (y sus displays): redimensionar las apps en cada frame del
 * arrastre sería pesado y el auto se iría a saltos. Los controles siguen al divisor.
 *
 * Los toques llegan a cada panel en coordenadas locales (0..ancho del panel), que son las del display de su app.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class SplitScreen(
    context: Context,
    /** Superficie de un panel lista (o `null` al destruirse), con su tamaño en píxeles. */
    private val onSurface: (slot: Int, surface: Surface?, width: Int, height: Int) -> Unit,
    private val onTouch: (slot: Int, event: MotionEvent) -> Unit,
    /** Se eligió en el selector una app para un panel. */
    private val onChoose: (slot: Int, component: String) -> Unit,
    private val onSwap: () -> Unit,
    /** "Atrás" en la app de un lado. */
    private val onBack: (slot: Int) -> Unit,
    /** Se cerró el selector de un lado sin elegir (si ese lado quedó vacío hay que volver a poner su app). */
    private val onPickerClosed: (slot: Int) -> Unit,
    /** Fracción del ancho para el panel izquierdo (una de [SNAPS]). */
    private var ratio: Float,
    /** El usuario soltó el divisor en una nueva posición. */
    private val onRatio: (Float) -> Unit,
    /** El divisor se soltó contra un borde: la app de ese lado (`slot`) pasa a pantalla completa. */
    private val onFullscreen: (slot: Int) -> Unit,
    /** 🎤: orden de voz; tocar el panel de voz la cancela. */
    private val onVoice: () -> Unit,
    onVoiceCancel: () -> Unit,
    private val onHome: () -> Unit,
) : FrameLayout(context) {

    private val holders = HashMap<Int, FrameLayout>()
    private val pickers = HashMap<Int, AppsScreen>()
    /** Cápsula del menú; ancho fijo (la cápsula abierta) para poder centrarla en el divisor. */
    private val controls: FrameLayout
    private val prefs = context.getSharedPreferences("split", Context.MODE_PRIVATE)
    /** Centro de la bolita: x sigue al divisor; y la elige el usuario arrastrando (−1 = aún sin medir). */
    private var dividerX = 0f
    private var ballCy = -1f
    private val ball: View
    private lateinit var menu: LinearLayout
    private var menuLanguage = AppLocale.chosen(context)
    private val style = BallStyle(context, resources.displayMetrics.density)
    private var expanded = false
    private val grip: TextView
    private val guide: View

    /** Panel de voz abajo al centro (arriba está la bolita). */
    private val voicePanel = VoicePanel(
        context, resources.displayMetrics.density, dp(700),
        onCancel = onVoiceCancel,
        onShow = { it.visibility = VISIBLE; it.bringToFront() },
        onHide = { it.visibility = GONE },
    )

    fun voice(text: String?) = voicePanel.voice(text)
    fun notice(message: String) = voicePanel.notice(message)

    init {
        setBackgroundColor(Color.BLACK)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(holder(LEFT), LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, ratio))
        row.addView(View(context).apply { setBackgroundColor(DIVIDER_COLOR) }, LinearLayout.LayoutParams(DIVIDER_PX, LayoutParams.MATCH_PARENT))
        row.addView(holder(RIGHT), LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f - ratio))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // Al cambiar el tamaño de los paneles, controles y asa se recolocan sobre el divisor.
        holders.getValue(LEFT).addOnLayoutChangeListener { _, _, _, right, _, _, _, oldRight, _ ->
            if (right != oldRight) placeOnDivider(right + DIVIDER_PX / 2f)
        }

        guide = View(context).apply {
            setBackgroundColor(GUIDE_COLOR)
            visibility = GONE
        }
        addView(guide, LayoutParams(dp(GUIDE_DP), LayoutParams.MATCH_PARENT))

        grip = TextView(context).apply {
            text = "‖"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(GRIP_W_DP) / 2f
                setColor(0xCC1E2126.toInt())
                setStroke(2, DIVIDER_COLOR)
            }
            setOnTouchListener { v, e -> dragDivider(v, e); true }
        }
        addView(grip, LayoutParams(dp(GRIP_W_DP), dp(GRIP_H_DP), Gravity.CENTER_VERTICAL or Gravity.START))

        val size = dp(BallStyle.BALL_DP)
        controls = FrameLayout(context).apply { clipChildren = false }
        // Arriba: lo de cada lado en su costado (cambiar app, atrás) y Cerrar al centro. Abajo: lo que afecta a ambos.
        menu = buildMenu()
        controls.addView(menu, LayoutParams(style.menuWidth(5), style.menuHeight(2), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        ball = style.ball().apply { setOnTouchListener(DragOrTap { expand() }) }
        // Fuera de los botones los toques siguen llegando a los paneles.
        addView(controls, LayoutParams(style.menuWidth(5), style.menuHeight(2), Gravity.TOP or Gravity.START))
        addView(ball, LayoutParams(size, size, Gravity.TOP or Gravity.START))
        addView(voicePanel.also { it.visibility = GONE }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = dp(16) })
        controls.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            holders[LEFT]?.let { if (it.width > 0) placeOnDivider(it.right + DIVIDER_PX / 2f) }
        }
    }

    private fun buildMenu(): LinearLayout =
        style.menu(listOf(
            listOf(
                BallStyle.Item(R.drawable.ic_apps, context.tr(R.string.car_app_left)) { togglePicker(LEFT) },
                BallStyle.Item(R.drawable.ic_back, context.tr(R.string.car_back_left), keepOpen = true) { onBack(LEFT) },
                BallStyle.Item(R.drawable.ic_close, context.tr(R.string.car_close)) {},
                BallStyle.Item(R.drawable.ic_back, context.tr(R.string.car_back_right), keepOpen = true) { onBack(RIGHT) },
                BallStyle.Item(R.drawable.ic_apps, context.tr(R.string.car_app_right)) { togglePicker(RIGHT) },
            ),
            listOf(
                BallStyle.Item(R.drawable.ic_home, context.tr(R.string.car_home), action = onHome),
                BallStyle.Item(R.drawable.ic_mic, context.tr(R.string.car_voice), accent = true, action = onVoice),
                BallStyle.Item(R.drawable.ic_swap, context.tr(R.string.car_swap)) { closePickers(); onSwap() },
            ),
        )) { item ->
            if (!item.keepOpen) collapse()
            item.action()
        }.apply { visibility = INVISIBLE }

    /** El idioma se cambia en el teléfono con el auto conectado: los textos del menú se rehacen al abrirlo. */
    private fun refreshLanguage() {
        val language = AppLocale.chosen(context)
        if (language == menuLanguage) return
        menuLanguage = language
        val old = menu
        menu = buildMenu().also { it.pivotX = old.pivotX; it.pivotY = old.pivotY }
        controls.removeView(old)
        controls.addView(menu, 0, LayoutParams(style.menuWidth(5), style.menuHeight(2), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    private fun expand() {
        if (expanded) return
        expanded = true
        refreshLanguage()
        ball.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(ANIM_MS / 2)
            .withEndAction { if (expanded) ball.visibility = INVISIBLE }.start()
        // La cápsula crece desde la bolita y los botones aparecen del centro hacia afuera.
        place()
        menu.visibility = VISIBLE
        menu.alpha = 0f
        menu.scaleX = 0.2f
        menu.scaleY = 0.3f
        menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ANIM_MS)
            .setInterpolator(android.view.animation.OvershootInterpolator(0.9f)).start()
        for (r in 0 until menu.childCount) {
            val row = menu.getChildAt(r) as android.view.ViewGroup
            for (i in 0 until row.childCount) {
                val b = row.getChildAt(i)
                b.alpha = 0f
                b.animate().alpha(1f).setStartDelay(ANIM_MS / 2 + (kotlin.math.abs(i - row.childCount / 2) + r) * STAGGER_MS)
                    .setDuration(ANIM_MS / 2).start()
            }
        }
    }

    private fun collapse() {
        if (!expanded) return
        expanded = false
        menu.animate().alpha(0f).scaleX(0.2f).scaleY(0.3f).setDuration(ANIM_MS * 3 / 4)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction { if (!expanded) menu.visibility = INVISIBLE }.start()
        ball.visibility = VISIBLE
        ball.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(ANIM_MS / 3).setDuration(ANIM_MS / 2).start()
    }

    /** Centra controles y asa en `x` (píxeles desde el borde izquierdo). */
    private fun placeOnDivider(x: Float) {
        dividerX = x
        grip.translationX = x - grip.width / 2f
        place()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { place() }
    }

    /**
     * Bolita sobre el divisor a la altura elegida; la cápsula se centra en el divisor y, si no cabe debajo de la
     * bolita, sube lo justo para caber entera. Crece desde donde está la bolita.
     */
    private fun place() {
        if (height == 0) return
        val size = ball.layoutParams.width
        if (ballCy < 0) ballCy = prefs.getFloat(KEY_BALL_Y, -1f).let { if (it < 0) topBallCy() else it * height }
        ballCy = clampBallY(ballCy)
        ball.translationX = dividerX - size / 2f
        ball.translationY = ballCy - size / 2f
        val cw = controls.layoutParams.width
        val ch = controls.layoutParams.height
        val m = size / 6f
        controls.translationX = (dividerX - cw / 2f).coerceIn(0f, (width - cw).coerceAtLeast(0).toFloat())
        controls.translationY = (ballCy - size / 2f).coerceIn(m, (height - ch - m).coerceAtLeast(m))
        menu.pivotX = dividerX - controls.translationX
        menu.pivotY = ballCy - controls.translationY
    }

    /** Posición inicial: arriba, con el mismo margen de antes. */
    private fun topBallCy() = ball.layoutParams.width.let { it / 6f + it / 2f }

    /**
     * La bolita va de arriba a abajo por el divisor, pero nunca encima del asa (al centro): si el dedo la lleva a
     * esa franja, se queda pegada al borde más cercano del asa.
     */
    private fun clampBallY(y: Float): Float {
        val half = ball.layoutParams.width / 2f
        val top = topBallCy()
        val bottom = height - top
        if (bottom <= top) return top
        val gripTop = (height - dp(GRIP_H_DP)) / 2f
        val above = gripTop - dp(GRIP_GAP_DP) - half
        val below = gripTop + dp(GRIP_H_DP) + dp(GRIP_GAP_DP) + half
        val c = y.coerceIn(top, bottom)
        return when {
            c <= above || c >= below -> c
            c - above < below - c -> above
            else -> below
        }
    }

    /** Arrastrar en vertical mueve la bolita (y guarda la altura); un toque corto abre el menú. */
    private inner class DragOrTap(private val action: () -> Unit) : OnTouchListener {
        private var startY = 0f
        private var startX = 0f
        private var origCy = 0f
        private var dragging = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX; startY = e.rawY; origCy = ballCy; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX
                    val dy = e.rawY - startY
                    if (dragging || dx * dx + dy * dy > dp(12) * dp(12)) {
                        dragging = true
                        ballCy = clampBallY(origCy + dy)
                        place()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) {
                    prefs.edit().putFloat(KEY_BALL_Y, ballCy / height).apply()
                } else {
                    action()
                }
            }
            return true
        }
    }

    private fun dragDivider(v: View, e: MotionEvent) {
        if (width == 0) return
        // Posición del dedo en coordenadas de esta vista (el asa se mueve durante el arrastre).
        val x = (e.x + v.left + v.translationX).coerceIn(0f, width.toFloat())
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                closePickers()
                guide.visibility = VISIBLE
                moveGuide(x)
            }
            MotionEvent.ACTION_MOVE -> moveGuide(x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                guide.visibility = GONE
                val edge = edgeSlot(x)
                markEdge(null)
                if (edge != null && e.actionMasked == MotionEvent.ACTION_UP) {
                    // Contra el borde: se queda la app del otro lado, a pantalla completa.
                    placeOnDivider(holders.getValue(LEFT).right + DIVIDER_PX / 2f)
                    return onFullscreen(edge)
                }
                val snapped = SNAPS.minBy { kotlin.math.abs(it - x.coerceIn(width * SNAPS.first(), width * SNAPS.last()) / width) }
                setRatio(snapped)
                if (e.actionMasked == MotionEvent.ACTION_UP) onRatio(snapped)
            }
        }
    }

    private fun moveGuide(x: Float) {
        guide.translationX = x - guide.width / 2f
        grip.translationX = x - grip.width / 2f
        markEdge(edgeSlot(x))
    }

    /** Lado que quedaría a pantalla completa si se suelta en `x` (cerca de un borde), o `null`. */
    private fun edgeSlot(x: Float): Int? = when {
        width == 0 -> null
        x < width * EDGE -> RIGHT
        x > width * (1 - EDGE) -> LEFT
        else -> null
    }

    /** Mientras se arrastra al borde: la guía cambia de color y el lado que se va se oscurece. */
    private fun markEdge(full: Int?) {
        guide.setBackgroundColor(if (full != null) EDGE_COLOR else GUIDE_COLOR)
        holders.forEach { (slot, h) ->
            h.foreground = if (full != null && slot != full) android.graphics.drawable.ColorDrawable(EDGE_SHADE) else null
        }
    }

    private fun setRatio(value: Float) {
        if (value == ratio) {
            holders[LEFT]?.let { placeOnDivider(it.right + DIVIDER_PX / 2f) } // vuelve el asa a su sitio
            return
        }
        ratio = value
        (holders.getValue(LEFT).layoutParams as LinearLayout.LayoutParams).weight = value
        (holders.getValue(RIGHT).layoutParams as LinearLayout.LayoutParams).weight = 1f - value
        holders.getValue(LEFT).requestLayout()
    }

    private fun holder(slot: Int) = FrameLayout(context).apply {
        addView(pane(slot), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        holders[slot] = this
    }

    private fun togglePicker(slot: Int) {
        if (pickers.containsKey(slot)) {
            closePicker(slot, cancelled = true)
            return
        }
        val title = if (slot == LEFT) context.tr(R.string.car_left_side) else context.tr(R.string.car_right_side)
        val picker = AppsScreen(context, onHome = { closePicker(slot, cancelled = true) }, title = title, columns = PICKER_COLUMNS, closeIsHome = false) { component ->
            closePicker(slot)
            onChoose(slot, component)
        }
        pickers[slot] = picker
        // Deja libre la franja de los controles para poder cerrar o cambiar de lado.
        holders[slot]?.addView(picker, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            topMargin = dp(BallStyle.BALL_DP) + dp(BallStyle.BALL_DP) / 3
        })
    }

    /** Abre el selector de un lado (si no estaba abierto). */
    fun openPicker(slot: Int) {
        if (!pickers.containsKey(slot)) togglePicker(slot)
    }

    /** `cancelled`: se cerró sin elegir app. */
    private fun closePicker(slot: Int, cancelled: Boolean = false) {
        val picker = pickers.remove(slot) ?: return
        holders[slot]?.removeView(picker)
        if (cancelled) onPickerClosed(slot)
    }

    private fun closePickers() {
        closePicker(LEFT, cancelled = true)
        closePicker(RIGHT, cancelled = true)
    }

    private fun pane(slot: Int) = TextureView(context).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            private var surface: Surface? = null

            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                st.setDefaultBufferSize(width, height)
                surface = Surface(st).also { onSurface(slot, it, width, height) }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                st.setDefaultBufferSize(width, height)
                surface?.let { onSurface(slot, it, width, height) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                onSurface(slot, null, 0, 0) // el display deja de dibujar aquí antes de soltar la superficie
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) collapse() // tocar una app recoge el menú
            onTouch(slot, event)
            true
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val LEFT = 1
        const val RIGHT = 2
        private const val DIVIDER_PX = 4
        private const val DIVIDER_COLOR = 0xFF2A2D33.toInt()
        private const val ANIM_MS = BallStyle.ANIM_MS
        private const val STAGGER_MS = BallStyle.STAGGER_MS
        private const val PICKER_COLUMNS = 4
        private const val GRIP_W_DP = 28
        private const val GRIP_H_DP = 72
        /** Separación mínima entre la bolita y el asa del divisor. */
        private const val GRIP_GAP_DP = 12
        private const val KEY_BALL_Y = "ballY"
        private const val GUIDE_DP = 6
        private const val GUIDE_COLOR = 0xFF4C8DFF.toInt()

        /** Fracción del ancho junto a cada borde donde soltar el divisor pasa una app a pantalla completa. */
        private const val EDGE = 0.12f
        private const val EDGE_COLOR = 0xFFFFFFFF.toInt()
        private val EDGE_SHADE = android.graphics.Color.argb(0xA0, 0, 0, 0)

        /** Posiciones del divisor: ⅓, ½, ⅔ (mapa grande + música, o al revés); contra un borde, pantalla completa. */
        val SNAPS = listOf(1f / 3, 0.5f, 2f / 3)
    }
}
