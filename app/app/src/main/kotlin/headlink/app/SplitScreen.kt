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
 * Controles en una sola bolita flotante arriba, sobre el divisor, con los colores del tema ([BallStyle]). Al tocarla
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
    onVoice: () -> Unit,
    onVoiceCancel: () -> Unit,
    onHome: () -> Unit,
) : FrameLayout(context) {

    private val holders = HashMap<Int, FrameLayout>()
    private val pickers = HashMap<Int, AppsScreen>()
    /** Bolita + cápsula; ancho fijo (la cápsula abierta) para poder centrarla en el divisor. */
    private val controls: FrameLayout
    private val ball: View
    private val menu: LinearLayout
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
        menu = style.menu(listOf(
            listOf(
                BallStyle.Item(R.drawable.ic_apps, "App izq.") { togglePicker(LEFT) },
                BallStyle.Item(R.drawable.ic_back, "Atrás izq.", keepOpen = true) { onBack(LEFT) },
                BallStyle.Item(R.drawable.ic_close, "Cerrar") {},
                BallStyle.Item(R.drawable.ic_back, "Atrás der.", keepOpen = true) { onBack(RIGHT) },
                BallStyle.Item(R.drawable.ic_apps, "App der.") { togglePicker(RIGHT) },
            ),
            listOf(
                BallStyle.Item(R.drawable.ic_home, "Inicio", action = onHome),
                BallStyle.Item(R.drawable.ic_mic, "Voz", accent = true, action = onVoice),
                BallStyle.Item(R.drawable.ic_swap, "Invertir") { closePickers(); onSwap() },
            ),
        )) { item ->
            if (!item.keepOpen) collapse()
            item.action()
        }.apply { visibility = INVISIBLE }
        controls.addView(menu, LayoutParams(style.menuWidth(5), style.menuHeight(2), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        ball = style.ball().apply { setOnClickListener { expand() } }
        controls.addView(ball, LayoutParams(size, size, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        // Fuera de los botones los toques siguen llegando a los paneles.
        addView(controls, LayoutParams(style.menuWidth(5), style.menuHeight(2), Gravity.TOP or Gravity.START)
            .apply { topMargin = size / 6 })
        addView(voicePanel.also { it.visibility = GONE }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = dp(16) })
        controls.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            holders[LEFT]?.let { if (it.width > 0) placeOnDivider(it.right + DIVIDER_PX / 2f) }
        }
    }

    private fun expand() {
        if (expanded) return
        expanded = true
        ball.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(ANIM_MS / 2)
            .withEndAction { if (expanded) ball.visibility = INVISIBLE }.start()
        // La cápsula crece desde la bolita (arriba al centro) y los botones aparecen del centro hacia afuera.
        menu.visibility = VISIBLE
        menu.pivotX = menu.width / 2f
        menu.pivotY = dp(BallStyle.BALL_DP) / 2f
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
        controls.translationX = (x - controls.width / 2f).coerceIn(0f, (width - controls.width).coerceAtLeast(0).toFloat())
        grip.translationX = x - grip.width / 2f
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
        val title = if (slot == LEFT) "Lado izquierdo" else "Lado derecho"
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
