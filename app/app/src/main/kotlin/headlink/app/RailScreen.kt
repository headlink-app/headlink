package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Apps del auto con **barra lateral** fija (alternativa a la bolita, se elige en el teléfono: [AppMenu]). Una o dos
 * apps junto a la barra, cada una en un [TextureView] que alimenta un display de Shizuku propio (los mismos slots que
 * la pantalla dividida, [SplitScreen.LEFT]/[SplitScreen.RIGHT]); Android las compone en nuestra ventana, que ya va al
 * encoder, así que se puede animar y dibujar alrededor sin tocar las apps.
 *
 * La barra (del lado del conductor) lleva la hora, el próximo giro si hay guía, las apps de la barra del dashboard
 * ([DockApps]; las que están en pantalla, marcadas), Invertir (con dos apps), Dividir / Pantalla completa, Voz e
 * Inicio. Qué pasa al tocar una app lo decide [CarDisplay] (como en Android Auto: otra app → pantalla partida; una que
 * ya está → pantalla completa, y de nuevo → vuelve la pareja).
 *
 * Con dos apps, el tamaño de los lados se cambia con el asa del divisor, como en la pantalla dividida de la bolita
 * ([SplitScreen]): se ajusta a ⅓, ½ o ⅔ al soltar, y contra un borde deja la otra app a pantalla completa.
 *
 * Arrastrar Inicio hacia el otro lado lleva la barra entera allí (las apps se corren sin cambiar de tamaño, así que
 * no se redibujan); el lado se guarda en [AppMenu], que también se cambia desde el teléfono.
 *
 * Los paneles que no se ven se quitan: su superficie se suelta, pero la app sigue viva en su display.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class RailScreen(
    context: Context,
    onRight: Boolean,
    private val onSurface: (slot: Int, surface: Surface?, width: Int, height: Int) -> Unit,
    private val onTouch: (slot: Int, event: MotionEvent) -> Unit,
    /** Se tocó una app de la barra (componente). */
    private val onApp: (String) -> Unit,
    private val onSwap: () -> Unit,
    /** Nuevo tamaño del lado izquierdo (una de [SplitScreen.SNAPS]). */
    private val onRatio: (Float) -> Unit,
    /** El divisor se soltó contra un borde: la app de `slot` sigue a pantalla completa. */
    private val onFullscreen: (slot: Int) -> Unit,
    /** Botón Dividir (con una app) o Pantalla completa (con dos). */
    private val onSplit: () -> Unit,
    /** La barra pasó al otro lado arrastrando Inicio (`true` = derecha). */
    private val onSide: (Boolean) -> Unit,
    private val onSayTurn: () -> Unit,
    private val onVoice: () -> Unit,
    onVoiceCancel: () -> Unit,
    private val onHome: () -> Unit,
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val theme = HomeTheme.current(context)
    private val pm = context.packageManager

    /** Lado de la barra (`true` = derecha). */
    var onRight = onRight
        private set

    /** Slots a la vista, de izquierda a derecha, y su app (paquete). */
    private var slots: List<Int> = emptyList()
    private var shown: Map<Int, String> = emptyMap()
    private var ratio = 0.5f

    private val holders = HashMap<Int, FrameLayout>()
    private val content = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    /** Las apps con el asa y la guía del divisor encima; va al lado de la barra (margen del ancho de la barra). */
    private val stage = FrameLayout(context)
    /** Al arrastrar la barra: el lugar donde va a quedar, que se ilumina al pasar la mitad. */
    private val dropZone = View(context).apply {
        background = GradientDrawable().apply { setColor(theme.accent); cornerRadius = dp(18).toFloat() }
        visibility = GONE
    }
    private val guide = View(context).apply {
        setBackgroundColor(SplitScreen.GUIDE_COLOR)
        visibility = GONE
    }
    private val grip = TextView(context).apply {
        text = "‖"
        textSize = 20f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = dp(SplitScreen.GRIP_W_DP) / 2f
            setColor(GRIP_FILL)
            setStroke(2, SplitScreen.DIVIDER_COLOR)
        }
        visibility = GONE
        setOnTouchListener { v, e -> dragDivider(v, e); true }
    }
    private val rail = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(10), 0, dp(10))
        background = GradientDrawable().apply { setColor(opaque(theme.dock)) }
        isClickable = true // los toques en la barra no pasan a las apps
    }
    private val clock = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f * density)
        setTextColor(theme.fg)
        typeface = theme.typeface(context) ?: Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
    }
    private val turn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { setColor(TURN_GREEN); cornerRadius = dp(14).toFloat() * theme.cornerScale.coerceAtLeast(0.15f) }
        setPadding(dp(4), dp(6), dp(4), dp(6))
        setOnClickListener { press(this); onSayTurn() }
        visibility = GONE
    }
    private val turnIcon = ImageView(context)
    private val turnText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 14f * density)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
    }
    private val appsBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    private val splitBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    private val swapButton = railButton(R.drawable.ic_swap, context.tr(R.string.car_swap), theme.dockButton, theme.dockIcon) { onSwap() }
        .apply { visibility = GONE }
    private val splitButton = railButton(R.drawable.ic_split, context.tr(R.string.car_split), theme.dockButton, theme.dockIcon) { onSplit() }
    /** Icono que muestra [splitButton] (cambia entre Dividir y Pantalla completa). */
    private var splitIcon = R.drawable.ic_split

    private val voicePanel = VoicePanel(
        context, density, dp(700),
        onCancel = onVoiceCancel,
        onShow = { it.visibility = VISIBLE; it.bringToFront() },
        onHide = { it.visibility = GONE },
    )

    fun voice(text: String?) = voicePanel.voice(text)
    fun notice(message: String) = voicePanel.notice(message)

    init {
        setBackgroundColor(Color.BLACK)
        // El lado de la barra es el del conductor, no depende del idioma (en árabe no se da vuelta).
        layoutDirection = LAYOUT_DIRECTION_LTR
        rail.addView(clock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)))
        turn.addView(turnIcon, LinearLayout.LayoutParams(dp(32), dp(32)))
        turn.addView(turnText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        rail.addView(turn, LinearLayout.LayoutParams(dp(72), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        rail.addView(appsBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        rail.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        splitBox.addView(swapButton, buttonParams())
        splitBox.addView(splitButton, buttonParams())
        rail.addView(splitBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        rail.addView(railButton(R.drawable.ic_mic, context.tr(R.string.car_voice), theme.accent, theme.onAccent, round = true) { onVoice() },
            LinearLayout.LayoutParams(dp(64), dp(64)).apply { topMargin = dp(GAP_DP) })
        rail.addView(railButton(R.drawable.ic_home, context.tr(R.string.car_home), theme.dockButton, theme.dockIcon) {}.apply {
            setOnClickListener(null)
            setOnTouchListener(SideDrag())
        }, buttonParams())

        stage.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        stage.addView(guide, LayoutParams(dp(SplitScreen.GUIDE_DP), LayoutParams.MATCH_PARENT))
        stage.addView(grip, LayoutParams(dp(SplitScreen.GRIP_W_DP), dp(SplitScreen.GRIP_H_DP), Gravity.CENTER_VERTICAL or Gravity.LEFT))
        // El asa sigue al divisor cuando cambian los tamaños de los paneles.
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeGrip() }
        grip.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeGrip() }
        addView(stage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(dropZone, LayoutParams(dp(RAIL_DP), LayoutParams.MATCH_PARENT))
        addView(rail, LayoutParams(dp(RAIL_DP), LayoutParams.MATCH_PARENT))
        applySide()
        addView(voicePanel.also { it.visibility = GONE }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = dp(16) })
        // La barra se llena al aparecer ([onAttachedToWindow]): aquí todavía no están listos los campos de abajo.
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            postDelayed(this, REFRESH_MS)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Entra con un fundido corto (desde el dashboard).
        alpha = 0f
        scaleX = 0.97f
        scaleY = 0.97f
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ANIM_MS).setInterpolator(DecelerateInterpolator()).start()
        post(ticker)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { shownApps = null; refresh() }
    }

    /**
     * Qué se ve: `visible` son los slots de izquierda a derecha (uno = pantalla completa) y `apps` su paquete. Un
     * panel nuevo entra deslizándose desde su borde; uno que se va sale hacia el suyo y se quita al terminar.
     */
    fun show(visible: List<Int>, apps: Map<Int, String>, ratio: Float) {
        val before = slots
        // Los paneles que siguen cambian de tamaño: su app se redibuja y el primer cuadro sale negro.
        if (before != visible || this.ratio != ratio) for (slot in visible) holders[slot]?.let(::freeze)
        slots = visible
        shown = apps
        this.ratio = ratio
        for (slot in before - visible.toSet()) {
            val h = holders.remove(slot) ?: continue
            val toRight = before.indexOf(slot) == before.lastIndex && before.size > 1
            h.animate().alpha(0f).translationX(if (toRight) h.width * 0.3f else -h.width * 0.3f).setDuration(ANIM_MS * 2 / 3)
                .withEndAction { content.removeView(h); relayout() }.start()
        }
        visible.forEachIndexed { i, slot ->
            val h = holders[slot]
            if (h == null) {
                val holder = holder(slot)
                content.addView(holder, i.coerceAtMost(content.childCount), LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                if (before.isNotEmpty()) {
                    // Desde el borde de su lado: el de la derecha entra por la derecha.
                    val fromRight = i == visible.lastIndex && visible.size > 1
                    holder.alpha = 0f
                    holder.translationX = if (fromRight) dp(160).toFloat() else -dp(160).toFloat()
                    holder.animate().alpha(1f).translationX(0f).setDuration(ANIM_MS).setInterpolator(DecelerateInterpolator(1.6f)).start()
                }
            }
        }
        // Orden de izquierda a derecha según `visible` (tras intercambiar o entrar del otro lado).
        visible.forEachIndexed { i, slot -> holders[slot]?.let { if (content.indexOfChild(it) != i) { content.removeView(it); content.addView(it, i) } } }
        relayout()
        val two = visible.size > 1
        swapButton.visibility = if (two) VISIBLE else GONE
        setSplitIcon(if (two) R.drawable.ic_fullscreen else R.drawable.ic_split, context.tr(if (two) R.string.car_fullscreen else R.string.car_split))
        shownApps = null
        refresh()
    }

    private fun setSplitIcon(icon: Int, label: String) {
        splitButton.contentDescription = label
        if (icon == splitIcon) return
        splitIcon = icon
        with(Icons) { splitButton.setIcon(icon, dp(30), theme.dockIcon) }
        press(splitButton)
    }

    /** Una app cambió dentro de su panel: un destello corto para que se note dónde. */
    fun flash(slot: Int) {
        val h = holders[slot] ?: return
        h.alpha = 0.35f
        h.animate().alpha(1f).setDuration(ANIM_MS).start()
    }

    private fun setRatio(value: Float) {
        holders.values.forEach(::freeze)
        ratio = value
        relayout()
    }

    /**
     * Tapa el panel con su último cuadro mientras la app se redibuja al nuevo tamaño (si no, se ve negro un instante)
     * y lo desvanece después.
     */
    private fun freeze(holder: FrameLayout) {
        val texture = holder.getChildAt(0) as? TextureView ?: return
        if (holder.childCount > 1) return // ya tapado
        val shot = runCatching { texture.bitmap }.getOrNull() ?: return
        val cover = ImageView(context).apply {
            setImageBitmap(shot)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        holder.addView(cover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        cover.postDelayed({
            cover.animate().alpha(0f).setDuration(ANIM_MS).withEndAction {
                holder.removeView(cover)
                shot.recycle()
            }.start()
        }, FREEZE_MS)
    }

    private fun relayout() {
        val visible = slots.filter { holders.containsKey(it) }
        visible.forEachIndexed { i, slot ->
            val lp = holders.getValue(slot).layoutParams as LinearLayout.LayoutParams
            lp.weight = when {
                visible.size == 1 -> 1f
                i == 0 -> ratio
                else -> 1f - ratio
            }
            lp.leftMargin = if (i > 0) DIVIDER_PX else 0
        }
        grip.visibility = if (visible.size > 1) VISIBLE else GONE
        content.requestLayout()
    }

    // ---- Divisor ----

    /** El asa al centro del divisor entre los dos paneles. */
    private fun placeGrip() {
        val left = slots.firstOrNull()?.let { holders[it] }
        if (slots.size < 2 || left == null || grip.width == 0) return
        grip.translationX = left.right + DIVIDER_PX / 2f - grip.width / 2f
    }

    /**
     * Como en [SplitScreen]: mientras se arrastra solo se mueve una guía; al soltar se ajusta a ⅓, ½ o ⅔, y contra
     * un borde la app del otro lado queda a pantalla completa.
     */
    private fun dragDivider(v: View, e: MotionEvent) {
        val w = stage.width
        if (w == 0 || slots.size < 2) return
        val x = (e.x + v.left + v.translationX).coerceIn(0f, w.toFloat())
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                guide.visibility = VISIBLE
                moveGuide(x)
            }
            MotionEvent.ACTION_MOVE -> moveGuide(x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                guide.visibility = GONE
                val edge = edgeSlot(x)
                markEdge(null)
                if (edge != null && e.actionMasked == MotionEvent.ACTION_UP) {
                    placeGrip()
                    return onFullscreen(edge)
                }
                val snaps = SplitScreen.SNAPS
                val snapped = snaps.minBy { kotlin.math.abs(it - x.coerceIn(w * snaps.first(), w * snaps.last()) / w) }
                if (snapped == ratio || e.actionMasked != MotionEvent.ACTION_UP) return placeGrip()
                setRatio(snapped)
                onRatio(snapped)
            }
        }
    }

    private fun moveGuide(x: Float) {
        guide.translationX = x - guide.width / 2f
        grip.translationX = x - grip.width / 2f
        markEdge(edgeSlot(x))
    }

    /** Slot que quedaría a pantalla completa si se suelta en `x` (cerca de un borde), o `null`. */
    private fun edgeSlot(x: Float): Int? {
        val w = stage.width
        return when {
            w == 0 -> null
            x < w * SplitScreen.EDGE -> slots.getOrNull(1)
            x > w * (1 - SplitScreen.EDGE) -> slots.getOrNull(0)
            else -> null
        }
    }

    /** Mientras se arrastra al borde: la guía cambia de color y el lado que se va se oscurece. */
    private fun markEdge(full: Int?) {
        guide.setBackgroundColor(if (full != null) SplitScreen.EDGE_COLOR else SplitScreen.GUIDE_COLOR)
        holders.forEach { (slot, h) ->
            h.foreground = if (full != null && slot != full) android.graphics.drawable.ColorDrawable(SplitScreen.EDGE_SHADE) else null
        }
    }

    // ---- Lado de la barra ----

    /** Barra pegada a su borde y las apps en el resto (por márgenes: los paneles no se quitan ni cambian de tamaño). */
    private fun applySide() {
        val railW = dp(RAIL_DP)
        (stage.layoutParams as LayoutParams).apply {
            leftMargin = if (onRight) 0 else railW
            rightMargin = if (onRight) railW else 0
        }
        (rail.layoutParams as LayoutParams).gravity = if (onRight) Gravity.RIGHT else Gravity.LEFT
        (dropZone.layoutParams as LayoutParams).gravity = if (onRight) Gravity.LEFT else Gravity.RIGHT
        requestLayout()
    }

    private var sideDragging = false
    /** Recorrido de la barra hasta el otro borde, y hacia dónde (+1 = a la derecha). */
    private val sideTravel get() = (width - dp(RAIL_DP)).coerceAtLeast(1).toFloat()
    private val sideDir get() = if (onRight) -1f else 1f

    private fun startSideDrag() {
        sideDragging = true
        rail.animate().cancel()
        stage.animate().cancel()
        rail.elevation = dp(16).toFloat()
        dropZone.visibility = VISIBLE
        dropZone.alpha = 0f
        dropZone.scaleX = 0.85f
        dropZone.scaleY = 0.92f
        stage.animate().alpha(DIM_ALPHA).setDuration(ANIM_MS).start()
    }

    /** `dx`: cuánto se movió el dedo; la barra lo sigue y las apps se corren de a poco hacia el lado que se libera. */
    private fun moveSideDrag(dx: Float) {
        val t = (dx * sideDir).coerceIn(0f, sideTravel)
        val f = t / sideTravel
        rail.translationX = t * sideDir
        stage.translationX = -sideDir * dp(RAIL_DP) * f
        val near = f > COMMIT_FRACTION
        dropZone.alpha = (f / COMMIT_FRACTION).coerceAtMost(1f) * if (near) DROP_ALPHA_NEAR else DROP_ALPHA
        val s = if (near) 1f else 0.85f + 0.1f * f
        dropZone.scaleX = s
        dropZone.scaleY = if (near) 1f else 0.92f
    }

    /** Suelta la barra: pasada [COMMIT_FRACTION] del camino termina en el otro borde; si no, vuelve con un rebote. */
    private fun endSideDrag(dx: Float, notify: Boolean = true) {
        val f = (dx * sideDir).coerceIn(0f, sideTravel) / sideTravel
        if (f < COMMIT_FRACTION) {
            rail.animate().translationX(0f).setDuration(ANIM_MS).setInterpolator(OvershootInterpolator(1.2f)).start()
            stage.animate().translationX(0f).alpha(1f).setDuration(ANIM_MS).setInterpolator(DecelerateInterpolator()).start()
            dropZone.animate().alpha(0f).setDuration(ANIM_MS / 2).withEndAction { endSideVisuals() }.start()
            return
        }
        // Desde el teléfono cruza entera; con el dedo, solo lo que falta.
        val ms = if (!notify) SIDE_MS else (SIDE_MS * (1f - f)).toLong().coerceAtLeast(ANIM_MS / 2)
        dropZone.animate().alpha(0f).scaleX(1.15f).setDuration(ms + ANIM_MS).start()
        stage.animate().translationX(-sideDir * dp(RAIL_DP)).setDuration(ms).setInterpolator(DecelerateInterpolator(1.6f)).start()
        rail.animate().translationX(sideTravel * sideDir).setDuration(ms).setInterpolator(DecelerateInterpolator(1.6f)).withEndAction {
            onRight = !onRight
            rail.translationX = 0f
            stage.translationX = 0f
            applySide()
            shownApps = null // la raya de «en pantalla» va del lado de las apps
            refresh()
            stage.animate().alpha(1f).setDuration(ANIM_MS).start()
            // Pequeño asentamiento contra el borde.
            rail.translationX = -sideDir * dp(10)
            rail.animate().translationX(0f).setDuration(ANIM_MS).setInterpolator(OvershootInterpolator(2f)).withEndAction { endSideVisuals() }.start()
            if (notify) onSide(onRight)
        }.start()
    }

    private fun endSideVisuals() {
        sideDragging = false
        rail.elevation = 0f
        dropZone.visibility = GONE
        dropZone.scaleX = 1f
        dropZone.scaleY = 1f
    }

    /** El lado se cambió en el teléfono: la barra cruza sola con la misma animación. */
    private fun followPhoneSide() {
        if (sideDragging || width == 0 || !AppMenu.rail(context)) return
        if (AppMenu.railOnRight(context) == onRight) return
        startSideDrag()
        endSideDrag(sideTravel * sideDir, notify = false)
    }

    /**
     * Inicio: un toque vuelve al dashboard; arrastrarlo hacia el otro lado lleva la barra entera. Mantenerlo sin
     * moverse muestra cómo se hace.
     */
    private inner class SideDrag : OnTouchListener {
        private var startX = 0f
        private var dragging = false
        private var hinted = false
        private val hint = Runnable {
            hinted = true
            notice(context.tr(R.string.car_rail_move_hint))
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX
                    dragging = false
                    hinted = false
                    v.animate().cancel()
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(ANIM_MS / 2).start()
                    postDelayed(hint, HINT_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX
                    if (!dragging && !sideDragging && kotlin.math.abs(dx) > dp(DRAG_SLOP_DP)) {
                        dragging = true
                        removeCallbacks(hint)
                        v.animate().scaleX(1f).scaleY(1f).setDuration(ANIM_MS / 2).start()
                        startSideDrag()
                    }
                    if (dragging) moveSideDrag(dx)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(hint)
                    when {
                        dragging -> endSideDrag(if (e.actionMasked == MotionEvent.ACTION_UP) e.rawX - startX else 0f)
                        hinted || e.actionMasked == MotionEvent.ACTION_CANCEL ->
                            v.animate().scaleX(1f).scaleY(1f).setDuration(ANIM_MS / 2).start()
                        else -> { press(v); onHome() }
                    }
                }
            }
            return true
        }
    }

    // ---- Barra ----

    private var shownApps: List<String>? = null

    /** Hora sin «a. m./p. m.» (en la barra no cabe; en 12 horas se entiende igual). */
    private val clockFormat by lazy { java.text.SimpleDateFormat(
        android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(),
            if (android.text.format.DateFormat.is24HourFormat(context)) "Hm" else "hm").replace("a", "").trim(),
        java.util.Locale.getDefault(),
    ) }
    private var shownTurn: CarNavigation.Turn? = null

    /** Hora, giro y apps de la barra (cada [REFRESH_MS]; solo se rehace lo que cambió). */
    fun refresh() {
        followPhoneSide()
        clock.text = clockFormat.format(java.util.Date())
        val t = CarNavigation.current?.takeIf { it.hasTurns }
        if (t != shownTurn) {
            shownTurn = t
            turn.visibility = if (t != null) VISIBLE else GONE
            if (t != null) {
                val icon = t.icon?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
                icon?.mutate()?.setTint(Color.WHITE)
                turnIcon.setImageDrawable(icon)
                turnIcon.visibility = if (icon != null) VISIBLE else GONE
                turnText.text = t.distance.ifEmpty { t.title }.take(10)
            }
            shownApps = null
        }
        val list = railApps()
        if (list == shownApps) return markActive()
        shownApps = list
        appsBox.removeAllViews()
        val pinned = DockApps.pinned(context)
        list.forEachIndexed { i, pkg ->
            appsBox.addView(appButton(pkg, pinned = pkg in pinned), LinearLayout.LayoutParams(dp(RAIL_DP), dp(APP_DP)).apply {
                if (i > 0) topMargin = dp(APP_GAP_DP)
            })
        }
        markActive()
    }

    /**
     * Las de la barra del dashboard que caben; las que están en pantalla siempre, en el lugar de las últimas (así las
     * fijadas no se mueven).
     */
    private fun railApps(): List<String> {
        val fits = maxOf(MIN_APPS, appSlotsThatFit())
        // Las que están en pantalla reemplazan a las últimas que no lo están, sin mover al resto.
        val all = DockApps.items(context).map { it.pkg }.filter { launcher(it) != null }
        val onScreen = slots.mapNotNull { shown[it] }.filter { launcher(it) != null }
        val base = all.take(fits).toMutableList()
        for (pkg in onScreen) if (pkg !in base) {
            val replace = base.indexOfLast { it !in onScreen }
            if (replace >= 0) base[replace] = pkg else base += pkg
        }
        return base
    }

    private fun appSlotsThatFit(): Int {
        val h = height.takeIf { it > 0 } ?: return MIN_APPS
        var used = dp(10 + 10) + dp(36) + dp(6) + dp(64 + GAP_DP) + dp(BUTTON_DP + GAP_DP) + dp(6)
        if (turn.visibility == VISIBLE) used += dp(6) + dp(74)
        // Siempre con lugar para Invertir: así las apps no cambian de lugar al partir la pantalla.
        used += dp(BUTTON_DP + GAP_DP) * 2
        return (h - used + dp(APP_GAP_DP)) / dp(APP_DP + APP_GAP_DP)
    }

    private fun appButton(pkg: String, pinned: Boolean) = FrameLayout(context).apply {
        tag = pkg
        contentDescription = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)) }.getOrNull()
        // Marca de «en pantalla»: una raya del lado de las apps.
        addView(View(context).apply {
            background = GradientDrawable().apply { setColor(theme.fg); cornerRadius = dp(2).toFloat() }
            scaleY = 0f
        }, LayoutParams(dp(4), dp(28), Gravity.CENTER_VERTICAL or if (onRight) Gravity.LEFT else Gravity.RIGHT).apply {
            if (onRight) leftMargin = dp(4) else rightMargin = dp(4)
        })
        addView(ImageView(context).apply {
            setImageDrawable(runCatching { pm.getApplicationIcon(pkg) }.getOrNull())
            alpha = if (pinned) 1f else RECENT_ALPHA
        }, LayoutParams(dp(ICON_DP), dp(ICON_DP), Gravity.CENTER))
        setOnClickListener {
            press(getChildAt(1))
            launcher(pkg)?.let(onApp)
        }
    }

    /** Raya de las apps en pantalla, animada al cambiar. */
    private fun markActive() {
        val active = slots.mapNotNull { shown[it] }.toSet()
        for (i in 0 until appsBox.childCount) {
            val b = appsBox.getChildAt(i) as? FrameLayout ?: continue
            val on = b.tag in active
            val mark = b.getChildAt(0)
            val target = if (on) 1f else 0f
            if (mark.scaleY != target) {
                mark.animate().scaleY(target).setDuration(ANIM_MS).setInterpolator(if (on) OvershootInterpolator(1.4f) else DecelerateInterpolator()).start()
            }
        }
    }

    private fun launcher(pkg: String): String? = pm.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()

    private fun railButton(icon: Int, label: String, fill: Int, fg: Int, round: Boolean = false, action: () -> Unit) = View(context).apply {
        background = if (round) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) } else buttonBackground(fill)
        with(Icons) { setIcon(icon, dp(if (round) 34 else 30), fg) }
        contentDescription = label
        setOnClickListener { press(this); action() }
    }

    private fun buttonBackground(fill: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(16).toFloat() * theme.cornerScale.coerceAtLeast(0.15f)
    }

    private fun buttonParams() = LinearLayout.LayoutParams(dp(BUTTON_DP), dp(BUTTON_DP)).apply { topMargin = dp(GAP_DP) }

    /** Al tocar: se encoge y vuelve con un pequeño rebote (se nota de reojo). */
    private fun press(v: View) {
        v.animate().cancel()
        v.scaleX = 0.82f
        v.scaleY = 0.82f
        v.animate().scaleX(1f).scaleY(1f).setDuration(ANIM_MS).setInterpolator(OvershootInterpolator(2.5f)).start()
    }

    private fun holder(slot: Int) = FrameLayout(context).apply {
        addView(pane(slot), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        holders[slot] = this
    }

    private fun pane(slot: Int): TextureView = TextureView(context).apply {
        val self = this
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
                // El display deja de dibujar aquí antes de soltar la superficie, salvo que ya haya otro panel para el
                // mismo slot (se volvió a mostrar mientras este salía): ese ya le dio la suya.
                if (holders[slot]?.getChildAt(0).let { it == null || it === self }) onSurface(slot, null, 0, 0)
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        setOnTouchListener { _, event ->
            onTouch(slot, event)
            true
        }
    }

    private fun opaque(color: Int) = Color.rgb(Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(v: Int): Int = (v * density).toInt()

    private companion object {
        const val RAIL_DP = 88
        const val APP_DP = 50
        const val APP_GAP_DP = 6
        const val ICON_DP = 44
        const val BUTTON_DP = 56
        const val GAP_DP = 8
        const val MIN_APPS = 2
        const val DIVIDER_PX = 4
        const val ANIM_MS = 260L
        const val REFRESH_MS = 1_000L
        const val FREEZE_MS = 450L
        const val RECENT_ALPHA = 0.55f
        const val SIDE_MS = 420L
        const val HINT_MS = 700L
        const val DRAG_SLOP_DP = 18
        /** Fracción del camino a partir de la cual, al soltar, la barra se queda del otro lado. */
        const val COMMIT_FRACTION = 0.4f
        const val DIM_ALPHA = 0.6f
        const val DROP_ALPHA = 0.18f
        const val DROP_ALPHA_NEAR = 0.38f
        const val GRIP_FILL = 0xCC1E2126.toInt()
        val TURN_GREEN = Color.rgb(0x0F, 0x7B, 0x55)
    }
}
