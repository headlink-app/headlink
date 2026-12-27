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
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Apps del auto con la **barra** fija (alternativa a la bolita, se elige en el teléfono: [AppMenu]). Una o dos
 * apps junto a la barra, cada una en un [TextureView] que alimenta un display de Shizuku propio (los mismos slots que
 * la pantalla dividida, [SplitScreen.LEFT]/[SplitScreen.RIGHT]); Android las compone en nuestra ventana, que ya va al
 * encoder, así que se puede animar y dibujar alrededor sin tocar las apps.
 *
 * La barra (del lado del conductor) es la misma que la del inicio ([CarBar], maqueta `barra-auto`): hora o próximo
 * giro, Inicio, las apps de la barra del dashboard (las que están en pantalla, marcadas), «Más» y Voz. Qué pasa al
 * tocar una app lo decide [CarDisplay]: con una app, otra parte la pantalla a la mitad; con dos, otra reemplaza a la
 * que está junto a la barra (la de la raya de color); tocar
 * esa alterna entre pantalla completa y la pareja, y tocar la del otro lado las invierte.
 *
 * Con dos apps, el tamaño de los lados se cambia con el asa del divisor, como en la pantalla dividida de la bolita
 * ([SplitScreen]): se ajusta a ⅓, ½ o ⅔ al soltar, y contra un borde deja la otra app a pantalla completa. Las
 * primeras veces que se parte la pantalla el asa se mueve hacia el
 * borde y un aviso lo explica.
 *
 * Arrastrar la barra la lleva a la izquierda, a la derecha o abajo, igual que en el inicio ([HomeDock], que también se
 * cambia desde el teléfono). Abajo las dos apps la tocan: la principal es la del lado [onRight].
 *
 * Los paneles que no se ven se quitan: su superficie se suelta, pero la app sigue viva en su display.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class RailScreen(
    context: Context,
    position: HomeDock.Position,
    onRight: Boolean,
    private val onSurface: (slot: Int, surface: Surface?, width: Int, height: Int) -> Unit,
    private val onTouch: (slot: Int, event: MotionEvent) -> Unit,
    /** Para las Headapps ([HeadApps]), que se dibujan aquí en vez de en un display. */
    private val headAppHost: HeadAppView.Host,
    /** Se tocó dentro de una Headapp. */
    private val onHeadAppTouch: (slot: Int) -> Unit,
    /** La desactivaron en el teléfono mientras estaba a la vista. */
    private val onHeadAppOff: (slot: Int) -> Unit,
    /** Se tocó una app de la barra (componente). */
    private val onApp: (String) -> Unit,
    /** Una opción del «Más» de la barra (Todas las apps, Espejo…). */
    private val onAction: (CarBar.Action) -> Unit,
    /** Nuevo tamaño del lado izquierdo (una de [SplitScreen.SNAPS]). */
    private val onRatio: (Float) -> Unit,
    /** El divisor se soltó contra un borde: la app de `slot` sigue a pantalla completa. */
    private val onFullscreen: (slot: Int) -> Unit,
    /** La barra se mudó: arrastrándola, o sola porque se cambió en el teléfono. `swap` = la app principal cambia de lado. */
    private val onMoved: (position: HomeDock.Position, swap: Boolean, byFinger: Boolean) -> Unit,
    private val onSayTurn: () -> Unit,
    private val onVoice: () -> Unit,
    onVoiceCancel: () -> Unit,
    private val onHome: () -> Unit,
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val theme = HomeTheme.current(context)

    private var position = position
    private val atBottom get() = position == HomeDock.Position.BOTTOM
    /** Lado de la app principal (`true` = derecha): el de la barra; con la barra abajo, el último que tuvo. */
    var onRight = onRight
        private set

    /** Slots a la vista, de izquierda a derecha, y su app (paquete). */
    private var slots: List<Int> = emptyList()
    private var shown: Map<Int, String> = emptyMap()
    private var ratio = 0.5f
    /** Lado activo, el que está junto a la barra (donde se abre la próxima app): su raya va en color. */
    private var activeSlot = -1

    private val holders = HashMap<Int, FrameLayout>()

    /** La Headapp de un lado, si lo que hay ahí es una. */
    fun headApp(slot: Int): HeadAppView? = holders[slot]?.getChildAt(0) as? HeadAppView
    fun headApp(app: HeadApp): HeadAppView? = holders.keys.firstOrNull { HeadApps.of(shown[it]) == app }?.let(::headApp)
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
    /**
     * Asa del divisor (maqueta `asa-divisor`): en reposo, una cápsula oscura con borde fino y una raya del color del
     * tema (variante B); al tocarla, o cuando se asoma para explicar el gesto, se transforma con una animación en una
     * perilla redonda del color de acento con flechas ‹ › (variante E), que dice que se mueve a los lados. La vista es
     * más grande que la cápsula: el dedo no tiene que acertarle justo.
     */
    private val grip = GripView(context, theme.accent, theme.dockIcon).apply {
        visibility = GONE
        setOnTouchListener { v, e -> dragDivider(v, e); true }
    }
    private val rail = CarBar(context, this, inApps = true, listener = object : CarBar.Listener {
        override fun onApp(pkg: String, component: String) = this@RailScreen.onApp(component)
        override fun onHome() = this@RailScreen.onHome()
        override fun onVoice() = this@RailScreen.onVoice()
        override fun onAction(action: CarBar.Action) = this@RailScreen.onAction(action)
        override fun onHint(text: String) = notice(text)
        override fun onSayTurn() = this@RailScreen.onSayTurn()
        override fun onDragStart() { if (!sideDragging) startSideDrag() }
        override fun onDragMove(dx: Float, dy: Float, rawX: Float, rawY: Float) = moveSideDrag(dx, dy, rawX, rawY)
        override fun onDragEnd(dx: Float, dy: Float, rawX: Float, rawY: Float, cancel: Boolean) = endSideDrag(if (cancel) null else targetAt(rawX, rawY))
    }).also { bar -> bar.onRight = position == HomeDock.Position.RIGHT; bar.inRow = position == HomeDock.Position.BOTTOM }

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
        stage.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        stage.addView(guide, LayoutParams(dp(SplitScreen.GUIDE_DP), LayoutParams.MATCH_PARENT))
        stage.addView(grip, LayoutParams(dp(GRIP_TOUCH_W_DP), dp(GRIP_TOUCH_H_DP), Gravity.CENTER_VERTICAL or Gravity.LEFT))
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
        post { refresh() }
    }

    /**
     * Qué se ve: `visible` son los slots de izquierda a derecha (uno = pantalla completa) y `apps` su paquete. Un
     * panel nuevo entra deslizándose desde su borde; uno que se va sale hacia el suyo y se quita al terminar.
     */
    fun show(visible: List<Int>, apps: Map<Int, String>, ratio: Float, active: Int) {
        val before = slots
        // Los paneles que siguen cambian de tamaño: su app se redibuja y el primer cuadro sale negro.
        if (before != visible || this.ratio != ratio) for (slot in visible) holders[slot]?.let(::freeze)
        slots = visible
        shown = apps
        this.ratio = ratio
        activeSlot = active
        for (slot in before - visible.toSet()) {
            val h = holders.remove(slot) ?: continue
            val toRight = before.indexOf(slot) == before.lastIndex && before.size > 1
            h.animate().alpha(0f).translationX(if (toRight) h.width * 0.3f else -h.width * 0.3f).setDuration(ANIM_MS * 2 / 3)
                .withEndAction { content.removeView(h); relayout() }.start()
        }
        visible.forEachIndexed { i, slot ->
            val h = holders[slot]
            // Entra o sale una Headapp: se reemplaza lo de adentro (superficie o vista), con el último cuadro encima.
            if (h != null && h.getChildAt(0).tag != HeadApps.of(apps[slot])) {
                freeze(h)
                h.removeViewAt(0)
                h.addView(inside(slot), 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            }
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
        // Orden de izquierda a derecha según `visible`. Se mueve el lado que no es una Headapp (no se rehace su vista).
        if (visible.size > 1) {
            val a = holders.getValue(visible[0])
            val b = holders.getValue(visible[1])
            if (content.indexOfChild(a) > content.indexOfChild(b)) {
                val move = if (a.getChildAt(0) is HeadAppView) b else a
                content.removeView(move)
                content.addView(move, if (move === a) content.indexOfChild(b) else content.indexOfChild(a) + 1)
            }
        }
        relayout()
        val two = visible.size > 1
        paneMarks()
        if (two && before.size < 2) dividerHint()
        refresh()
    }

    /**
     * Las primeras [DIVIDER_HINTS] veces que se parte la pantalla: el asa se asoma hacia el borde y un aviso explica
     * que arrastrarla hasta allí deja una sola app.
     */
    private fun dividerHint() {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val shown = prefs.getInt(KEY_DIVIDER_HINTS, 0)
        if (shown >= DIVIDER_HINTS) return
        prefs.edit().putInt(KEY_DIVIDER_HINTS, shown + 1).apply()
        postDelayed({
            if (slots.size < 2 || grip.visibility != VISIBLE) return@postDelayed
            notice(context.tr(R.string.car_divider_hint))
            grip.lit = true
            val nudge = dp(18).toFloat()
            grip.animate().translationXBy(nudge).setDuration(HINT_NUDGE_MS).setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    grip.animate().translationXBy(-nudge).setDuration(HINT_NUDGE_MS).setInterpolator(OvershootInterpolator(2f))
                        .withEndAction { grip.lit = false; placeGrip() }.start()
                }.start()
        }, ANIM_MS + FREEZE_MS)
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
                grip.lit = true
                moveGuide(x)
            }
            MotionEvent.ACTION_MOVE -> moveGuide(x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                guide.visibility = GONE
                grip.lit = false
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
        paneMarks(full)
    }

    /** Oscurece el panel que se va a ir (divisor contra el borde, `edgeFull` = el que queda). */
    private fun paneMarks(edgeFull: Int? = null) {
        holders.forEach { (slot, h) ->
            h.foreground = if (edgeFull != null && slot != edgeFull) android.graphics.drawable.ColorDrawable(SplitScreen.EDGE_SHADE) else null
        }
    }

    // ---- Lugar de la barra ----

    /** Barra pegada a su borde y las apps en el resto (por márgenes: los paneles no se quitan). */
    private fun applySide() {
        (stage.layoutParams as LayoutParams).apply {
            leftMargin = if (position == HomeDock.Position.LEFT) dp(RAIL_DP) else 0
            rightMargin = if (position == HomeDock.Position.RIGHT) dp(RAIL_DP) else 0
            bottomMargin = if (atBottom) dp(ROW_DP) else 0
        }
        place(rail, position)
        (voicePanel.layoutParams as? LayoutParams)?.bottomMargin = dp(16 + if (atBottom) ROW_DP else 0)
        requestLayout()
    }

    private fun place(v: View, at: HomeDock.Position) {
        val row = at == HomeDock.Position.BOTTOM
        v.layoutParams = LayoutParams(if (row) LayoutParams.MATCH_PARENT else dp(RAIL_DP), if (row) dp(ROW_DP) else LayoutParams.MATCH_PARENT,
            when (at) { HomeDock.Position.LEFT -> Gravity.LEFT; HomeDock.Position.RIGHT -> Gravity.RIGHT; HomeDock.Position.BOTTOM -> Gravity.BOTTOM })
    }

    private var sideDragging = false
    /** Mientras se arrastra: el borde donde quedaría. */
    private var dragTarget: HomeDock.Position? = null

    private fun targetAt(rawX: Float, rawY: Float): HomeDock.Position {
        val loc = IntArray(2).also { getLocationOnScreen(it) }
        return HomeDock.targetAt((rawX - loc[0]) / width.coerceAtLeast(1), (rawY - loc[1]) / height.coerceAtLeast(1), position)
    }

    private fun startSideDrag() {
        sideDragging = true
        dragTarget = null
        rail.animate().cancel()
        stage.animate().cancel()
        rail.elevation = dp(16).toFloat()
        stage.animate().alpha(DIM_ALPHA).setDuration(ANIM_MS).start()
    }

    /** La barra sigue al dedo y se ilumina el borde donde quedaría. */
    private fun moveSideDrag(dx: Float, dy: Float, rawX: Float, rawY: Float) {
        rail.translationX = dx
        rail.translationY = dy
        val target = targetAt(rawX, rawY)
        if (target == dragTarget) return
        dragTarget = target
        place(dropZone, target)
        dropZone.visibility = VISIBLE
        dropZone.alpha = 0f
        dropZone.animate().alpha(DROP_ALPHA).setDuration(ANIM_MS / 2).start()
    }

    /** Suelta la barra: en otro borde se muda; si no, vuelve con un rebote. */
    private fun endSideDrag(target: HomeDock.Position?) {
        dropZone.visibility = GONE
        if (target != null && target != position) return moveTo(target, byFinger = true)
        rail.animate().translationX(0f).translationY(0f).setDuration(ANIM_MS).setInterpolator(OvershootInterpolator(1.2f))
            .withEndAction { endSideVisuals() }.start()
        stage.animate().alpha(1f).setDuration(ANIM_MS).start()
    }

    private fun moveTo(target: HomeDock.Position, byFinger: Boolean) {
        val right = when (target) { HomeDock.Position.LEFT -> false; HomeDock.Position.RIGHT -> true; HomeDock.Position.BOTTOM -> onRight }
        // De un costado al otro las apps no cambian de tamaño; de o hacia abajo, sí: se tapan con su último cuadro.
        if (atBottom || target == HomeDock.Position.BOTTOM) holders.values.forEach(::freeze)
        val swap = right != onRight
        position = target
        onRight = right
        rail.onRight = target == HomeDock.Position.RIGHT // la raya de «en pantalla» va del lado de las apps
        rail.inRow = atBottom
        applySide()
        refresh()
        // Entra deslizándose desde su borde.
        rail.translationX = when (target) { HomeDock.Position.LEFT -> -dp(RAIL_DP).toFloat(); HomeDock.Position.RIGHT -> dp(RAIL_DP).toFloat(); else -> 0f }
        rail.translationY = if (atBottom) dp(ROW_DP).toFloat() else 0f
        rail.animate().translationX(0f).translationY(0f).setDuration(SIDE_MS).setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction { endSideVisuals() }.start()
        stage.animate().alpha(1f).setDuration(SIDE_MS).start()
        onMoved(target, swap, byFinger)
    }

    private fun endSideVisuals() {
        sideDragging = false
        rail.elevation = 0f
    }

    /** El lugar se cambió en el teléfono: la barra se muda sola. */
    private fun followPhone() {
        if (sideDragging || width == 0 || !AppMenu.rail(context)) return
        val now = HomeDock.position(context)
        if (now != position) moveTo(now, byFinger = false)
    }

    // ---- Barra ----

    /** Hora, giro y apps de la barra (cada [REFRESH_MS]; la barra solo rehace lo que cambió). */
    fun refresh() {
        followPhone()
        slots.firstOrNull { s -> HeadApps.of(shown[s])?.let { !HeadApps.enabled(context, it) } == true }?.let { return onHeadAppOff(it) }
        // Cambió el tema (hora del día, o desde el teléfono): la Headapp abierta se rehace con los colores nuevos.
        for (slot in slots) headApp(slot)?.takeIf { it.theme != HomeTheme.current(context) }?.let { old ->
            holders.getValue(slot).run { removeView(old); addView(inside(slot), 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        }
        rail.setState(slots.mapNotNull { shown[it] }.toSet(), two = slots.size > 1, active = shown[activeSlot])
        rail.setBasic(CarBar.basicText(context))
        rail.refresh()
    }

    private fun inside(slot: Int): View =
        HeadApps.of(shown[slot])?.let { app -> app.create(context, headAppHost).apply { tag = app } } ?: pane(slot)

    private fun holder(slot: Int) = object : FrameLayout(context) {
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN && getChildAt(0) is HeadAppView) onHeadAppTouch(slot)
            return false
        }
    }.apply {
        addView(inside(slot), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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
                if (holders[slot]?.getChildAt(0).let { it !is TextureView || it === self }) onSurface(slot, null, 0, 0)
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
        const val RAIL_DP = CarBar.BAR_DP
        const val ROW_DP = CarBar.ROW_DP
        const val DIVIDER_PX = 4
        const val ANIM_MS = 260L
        const val REFRESH_MS = 1_000L
        const val FREEZE_MS = 450L
        const val SIDE_MS = 420L
        const val DIM_ALPHA = 0.6f
        const val DROP_ALPHA = 0.38f
        /** Zona táctil del asa (la cápsula y la perilla que se ven son más chicas). */
        const val GRIP_TOUCH_W_DP = 56
        const val GRIP_TOUCH_H_DP = 128
        const val DIVIDER_HINTS = 3
        const val HINT_NUDGE_MS = 380L
        const val PREFS = "rail"
        const val KEY_DIVIDER_HINTS = "divider_hints"
    }
}

/**
 * Lo que se ve del asa del divisor de [RailScreen]: en reposo, cápsula oscura (26 × 108 dp) con borde fino y una raya
 * del color del tema; con [lit], perilla redonda (44 dp) del mismo color con flechas ‹ ›. Entre una y otra, todo se
 * interpola (tamaño, esquinas, colores, raya que se desvanece y flechas que aparecen) en [MORPH_MS].
 */
private class GripView(context: Context, private val accent: Int, ink: Int) : View(context) {
    private val line = Contrast.toward(accent, ink, CAPSULE, 6f)
    private val density = resources.displayMetrics.density
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val rect = android.graphics.RectF()
    private val arrows = android.graphics.Path()
    /** 0 = cápsula (B), 1 = perilla con flechas (E). */
    private var t = 0f
    private var anim: android.animation.ValueAnimator? = null

    var lit = false
        set(value) {
            if (field == value) return
            field = value
            anim?.cancel()
            anim = android.animation.ValueAnimator.ofFloat(t, if (value) 1f else 0f).apply {
                duration = (MORPH_MS * kotlin.math.abs((if (value) 1f else 0f) - t)).toLong().coerceAtLeast(1)
                interpolator = if (value) OvershootInterpolator(1.6f) else DecelerateInterpolator()
                addUpdateListener { t = it.animatedValue as Float; invalidate() }
                start()
            }
        }

    private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f

    override fun onDraw(canvas: android.graphics.Canvas) {
        val d = density
        val f = t.coerceIn(0f, 1f)
        // Tamaño: con el rebote la perilla crece un poco más allá y vuelve.
        val w = lerp(26f, 44f, t) * d
        val h = lerp(108f, 44f, t).coerceAtLeast(lerp(26f, 44f, t)) * d
        val cx = width / 2f
        val cy = height / 2f
        rect.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        val r = minOf(w, h) / 2
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = blend(CAPSULE, accent, f)
        canvas.drawRoundRect(rect, r, r, paint)
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = 1.5f * d
        paint.color = blend(BORDER, accent, f)
        canvas.drawRoundRect(rect, r, r, paint)
        // Raya del color del tema, que se encoge y se desvanece.
        if (f < 1f) {
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = line
            paint.alpha = ((1f - f) * 255).toInt()
            val lw = 4f * d
            val lh = lerp(44f, 8f, f) * d
            rect.set(cx - lw / 2, cy - lh / 2, cx + lw / 2, cy + lh / 2)
            canvas.drawRoundRect(rect, lw / 2, lw / 2, paint)
        }
        // Flechas ‹ › que aparecen y se separan.
        if (f > 0f) {
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = 2.5f * d
            paint.strokeCap = android.graphics.Paint.Cap.ROUND
            paint.strokeJoin = android.graphics.Paint.Join.ROUND
            paint.color = Color.WHITE
            paint.alpha = (f * 255).toInt()
            val gap = lerp(2f, 6f, f) * d
            val aw = 4.5f * d
            val ah = 6.5f * d
            arrows.reset()
            arrows.moveTo(cx - gap, cy - ah); arrows.lineTo(cx - gap - aw, cy); arrows.lineTo(cx - gap, cy + ah)
            arrows.moveTo(cx + gap, cy - ah); arrows.lineTo(cx + gap + aw, cy); arrows.lineTo(cx + gap, cy + ah)
            canvas.drawPath(arrows, paint)
        }
        paint.alpha = 255
    }

    private fun blend(a: Int, b: Int, f: Float) = android.graphics.Color.argb(
        lerp(Color.alpha(a).toFloat(), Color.alpha(b).toFloat(), f).toInt(),
        lerp(Color.red(a).toFloat(), Color.red(b).toFloat(), f).toInt(),
        lerp(Color.green(a).toFloat(), Color.green(b).toFloat(), f).toInt(),
        lerp(Color.blue(a).toFloat(), Color.blue(b).toFloat(), f).toInt(),
    )

    private companion object {
        const val MORPH_MS = 220L
        val CAPSULE = Color.argb(0xE6, 0x16, 0x18, 0x1C)
        val BORDER = Color.argb(0x38, 0xFF, 0xFF, 0xFF)
    }
}
