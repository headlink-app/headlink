package headlink.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.transition.ChangeBounds
import android.transition.TransitionManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import headlink.app.widgets.WidgetGrid
import headlink.app.widgets.WidgetGrid.Item
import headlink.app.widgets.WidgetGrid.Kind
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Inicio con widgets (ADR 0012): ubica las tarjetas del inicio ([contents]) en la cuadrícula de [WidgetGrid] y las
 * deja editar en el auto. Mantener presionado un widget abre la edición: arrastrar mueve, la esquina cambia el tamaño,
 * el tamaño («2×2») pasa al siguiente, la × quita. Los demás se corren, se achican o se quitan al soltar, con una
 * animación corta. La edición se cierra sola si el auto se mueve ([CarMotion]).
 *
 * Ocupa todo el inicio, pero solo toma los toques de sus widgets (y de la barra y el catálogo mientras se edita): el
 * resto pasa a la barra de arriba y al dock que están debajo.
 */
class WidgetBoard(
    context: Context,
    private val theme: HomeTheme,
    private val contents: Map<Kind, View>,
    /** Adapta el contenido de un widget a su tamaño en dp. */
    private val adapt: (Kind, Int, Int) -> Unit,
    private val toast: (String) -> Unit,
    private val text: (Float, Int, Boolean) -> TextView,
) : FrameLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private var grid = WidgetGrid.Grid(6, 3, true)
    private var items: List<Item> = emptyList()
    /** Área de la cuadrícula en px. */
    private var areaLeft = 0f
    private var areaTop = 0f
    private var cellW = 0f
    private var cellH = 0f
    private val gap = WidgetGrid.GAP_DP * density

    var editing = false
        private set
    /** Se abrió o cerró la edición (el inicio corre los widgets si la barra de edición los tapa). */
    var onEditChange: (() -> Unit)? = null

    /** Lugar del riel del inicio: la barra de edición y el catálogo ocupan solo el ancho que queda. */
    fun setInsets(leftDp: Int, rightDp: Int) {
        listOf(editBar, sheet).forEach { v ->
            (v.layoutParams as? LayoutParams)?.let { it.leftMargin = (leftDp * density).roundToInt(); it.rightMargin = (rightDp * density).roundToInt() }
        }
    }
    private val frames = contents.mapValues { (kind, view) -> Frame(kind, view) }
    private val ghost = View(context).apply {
        background = GradientDrawable().apply {
            setColor(Color.argb(0x22, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)))
            setStroke(dp(2.5f), theme.accent, dp(10f).toFloat(), dp(6f).toFloat())
            cornerRadius = dp(18f) * theme.cornerScale
        }
        alpha = 0f
    }
    private val editHint = text(15f, theme.muted, false).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val editBar = editBar()
    private val sheetItems = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val sheet = sheet()

    init {
        clipChildren = true
        addView(ghost, LayoutParams(0, 0))
        frames.values.forEach { addView(it, LayoutParams(0, 0, Gravity.TOP or Gravity.START)) }
        addView(editBar, LayoutParams(LayoutParams.MATCH_PARENT, dp(HomeView.TOP_DP.toFloat()), Gravity.TOP))
        addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    // ---- Cuadrícula ----

    /**
     * Área útil del inicio en dp (sin la barra de arriba ni el dock) y proporción del lienzo. Si cambia la forma de la
     * cuadrícula, carga su diseño guardado ([HomeLayout]).
     */
    /**
     * [shapeHeightDp]: alto con el que se decide la forma (`cols×rows`) y, con ella, qué diseño guardado se usa. Si es
     * mayor que [heightDp] (p. ej. guiando con el riel, la barra de navegación ocupa el pie), las celdas se achican
     * pero el diseño es el mismo. [animate]: los widgets van a su lugar nuevo con la animación de siempre.
     */
    fun setArea(leftDp: Int, topDp: Int, widthDp: Int, heightDp: Int, ratio: Float, shapeHeightDp: Int = heightDp, animate: Boolean = false) {
        val g = WidgetGrid.grid(widthDp, shapeHeightDp, ratio)
        areaLeft = leftDp * density
        areaTop = topDp * density
        cellW = ((widthDp - (g.cols - 1) * WidgetGrid.GAP_DP).toFloat() / g.cols) * density
        cellH = ((heightDp - (g.rows - 1) * WidgetGrid.GAP_DP).toFloat() / g.rows) * density
        if (g != grid || items.isEmpty()) {
            grid = g
            items = HomeLayout.load(context, g)
            SessionLog.log("Inicio: cuadrícula ${g.key}, ${items.size} widgets")
            return apply(items.map { WidgetGrid.Placed(it) }, animate = false)
        }
        apply(items.map { WidgetGrid.Placed(it) }, animate = animate)
    }

    private fun left(it: Item) = areaLeft + it.x * (cellW + gap)
    private fun top(it: Item) = areaTop + it.y * (cellH + gap)
    private fun width(it: Item) = it.w * cellW + (it.w - 1) * gap
    private fun height(it: Item) = it.h * cellH + (it.h - 1) * gap

    /** Ubica los widgets según [placed]; los que no están, ocultos; los que quedarían fuera, desvanecidos. */
    private fun apply(placed: List<WidgetGrid.Placed>, animate: Boolean, still: Frame? = null) {
        if (animate) TransitionManager.beginDelayedTransition(this, ChangeBounds().apply {
            duration = ANIM_MS
            interpolator = EASE
            still?.let { excludeTarget(it, true) }
            excludeTarget(editBar, true)
            excludeTarget(sheet, true)
        })
        val byKind = placed.associateBy { it.item.kind }
        frames.values.forEach { f ->
            val p = byKind[f.kind]
            if (p == null) { f.visibility = GONE; return@forEach }
            f.visibility = VISIBLE
            f.doomed(p.out)
            if (p.out) return@forEach
            f.shrunk = p.shrunk
            f.size(p.item)
            if (f !== still) (f.layoutParams as LayoutParams).let {
                it.leftMargin = left(p.item).roundToInt(); it.topMargin = top(p.item).roundToInt()
                it.width = width(p.item).roundToInt(); it.height = height(p.item).roundToInt()
            }
            val wDp = (width(p.item) / density).roundToInt()
            val hDp = (height(p.item) / density).roundToInt()
            if (f.adapted != wDp to hDp) {
                val first = f.adapted == null
                f.adapted = wDp to hDp
                adapt(f.kind, wDp, hDp)
                // Cambió el diseño interno: el contenido nuevo aparece con un fundido corto.
                if (!first && animate) f.content.apply { alpha = 0.35f; animate().alpha(contentAlpha()).setDuration(ANIM_MS).start() }
            }
        }
        requestLayout()
    }

    // ---- Edición ----

    fun enterEdit() {
        if (editing) return
        if (CarMotion.moving(context)) return toast(context.tr(R.string.car_edit_moving))
        editing = true
        SessionLog.log("Inicio: edición abierta")
        editHint.text = context.tr(R.string.car_edit_hint)
        editHint.setTextColor(theme.muted)
        editBar.visibility = VISIBLE
        editBar.animate().alpha(1f).setDuration(ANIM_MS).start()
        frames.values.forEach { it.setEditing(true) }
        onEditChange?.invoke()
    }

    fun exitEdit() {
        if (!editing) return
        editing = false
        drag = null
        HomeLayout.save(context, grid, items)
        SessionLog.log("Inicio: edición cerrada (${WidgetGrid.encode(items)})")
        closeSheet()
        editBar.animate().alpha(0f).setDuration(ANIM_MS).withEndAction { if (!editing) editBar.visibility = GONE }.start()
        frames.values.forEach { it.setEditing(false) }
        apply(items.map { WidgetGrid.Placed(it) }, animate = true)
        onEditChange?.invoke()
    }

    /** Cada segundo, desde el inicio: si el auto empezó a moverse, se cierra la edición. */
    fun tick() {
        if (editing && CarMotion.moving(context)) {
            exitEdit()
            toast(context.tr(R.string.car_edit_moving))
        }
    }

    private class Drag(val frame: Frame, val base: List<Item>, val me: Item, val resize: Boolean) {
        var key = ""
        var result: List<WidgetGrid.Placed>? = null
    }
    private var drag: Drag? = null

    /** Muestra cómo quedaría todo con [lead] en su lugar nuevo (sin guardar). */
    private fun preview(d: Drag, lead: Item) {
        val key = "${lead.x},${lead.y},${lead.w},${lead.h}"
        if (key == d.key) return
        d.key = key
        val result = WidgetGrid.settle(d.base, grid, lead)
        d.result = result
        apply(result, animate = true, still = d.frame.takeIf { !d.resize })
        placeGhost(result.first().item)
        val doomed = result.filter { it.out }.map { name(it.item.kind) }
        editHint.text = if (doomed.isEmpty()) context.tr(R.string.car_edit_hint) else context.tr(R.string.car_edit_will_remove, doomed.joinToString(", "))
        editHint.setTextColor(if (doomed.isEmpty()) theme.muted else WARN)
    }

    private fun placeGhost(it: Item) {
        (ghost.layoutParams as LayoutParams).apply {
            leftMargin = left(it).roundToInt(); topMargin = top(it).roundToInt()
            width = width(it).roundToInt(); height = height(it).roundToInt()
        }
        ghost.requestLayout()
        ghost.animate().alpha(1f).setDuration(120).start()
    }

    /** Al soltar: se guarda lo que se veía y se quitan los que no entraron. */
    private fun commit(d: Drag) {
        ghost.animate().alpha(0f).setDuration(120).start()
        val result = d.result ?: return settleBack(d)
        val gone = result.filter { it.out }.map { it.item.kind }
        items = result.filter { !it.out }.map { it.item }
        if (!d.resize) {
            // El arrastrado sigue al dedo con translation: pasa a su lugar nuevo sin saltar y se acomoda animado.
            val f = d.frame
            val me = items.first { it.kind == f.kind }
            val lp = f.layoutParams as LayoutParams
            val fromX = lp.leftMargin + f.translationX
            val fromY = lp.topMargin + f.translationY
            lp.leftMargin = left(me).roundToInt(); lp.topMargin = top(me).roundToInt()
            f.translationX = fromX - lp.leftMargin
            f.translationY = fromY - lp.topMargin
            f.requestLayout()
            f.animate().translationX(0f).translationY(0f).translationZ(0f).setDuration(ANIM_MS).setInterpolator(EASE).start()
        }
        apply(items.map { WidgetGrid.Placed(it) }, animate = true, still = d.frame.takeIf { !d.resize })
        HomeLayout.save(context, grid, items)
        if (gone.isNotEmpty()) toast(context.tr(R.string.car_edit_removed, gone.joinToString(", ") { name(it) }))
        editHint.text = context.tr(R.string.car_edit_hint)
        editHint.setTextColor(theme.muted)
        refreshSheet()
    }

    private fun settleBack(d: Drag) {
        d.frame.animate().translationX(0f).translationY(0f).translationZ(0f).setDuration(ANIM_MS).setInterpolator(EASE).start()
    }

    private fun remove(kind: Kind) {
        items = items.filter { it.kind != kind }
        HomeLayout.save(context, grid, items)
        apply(items.map { WidgetGrid.Placed(it) }, animate = true)
        refreshSheet()
    }

    private fun nextSize(kind: Kind) {
        val me = items.first { it.kind == kind }
        val s = WidgetGrid.nextSize(me, grid)
        val lead = WidgetGrid.clamp(me.copy(w = s.w, h = s.h), grid)
        val d = Drag(frames.getValue(kind), items, me, resize = true)
        preview(d, lead)
        commit(d)
    }

    private fun add(kind: Kind) {
        val preferred = HomeLayout.defaults(context, grid).firstOrNull { it.kind == kind }?.size ?: kind.initial ?: WidgetGrid.sizesIn(kind, grid).first()
        val placed = WidgetGrid.add(items, grid, kind, preferred) ?: return toast(context.tr(R.string.car_edit_no_room))
        items = items + placed
        HomeLayout.save(context, grid, items)
        frames.getValue(kind).apply { alpha = 0f; scaleX = 0.85f; scaleY = 0.85f; animate().alpha(1f).scaleX(EDIT_SCALE).scaleY(EDIT_SCALE).setDuration(ANIM_MS).start() }
        apply(items.map { WidgetGrid.Placed(it) }, animate = true)
        closeSheet()
    }

    private fun resetDefaults() {
        HomeLayout.reset(context, grid)
        items = HomeLayout.defaults(context, grid)
        frames.values.forEach { if (it.visibility != VISIBLE) { it.alpha = 0f; it.animate().alpha(1f).setDuration(ANIM_MS).start() } }
        apply(items.map { WidgetGrid.Placed(it) }, animate = true)
        HomeLayout.save(context, grid, items)
        refreshSheet()
    }

    private fun name(kind: Kind) = if (kind == Kind.HEADAPPS) HeadApps.NAME else context.tr(when (kind) {
        Kind.VOICE -> R.string.car_widget_voice
        Kind.MUSIC -> R.string.car_widget_music
        Kind.EVENT -> R.string.car_widget_event
        Kind.NOTIFICATIONS -> R.string.car_widget_notifications
        Kind.PLACES -> R.string.car_widget_places
        Kind.CONTACTS -> R.string.car_widget_contacts
        Kind.MAP -> R.string.headapp_map
        Kind.HEADAPPS -> error("es marca: no se traduce")
    })

    private fun icon(kind: Kind) = when (kind) {
        Kind.VOICE -> R.drawable.ic_mic
        Kind.MUSIC -> R.drawable.ic_music
        Kind.EVENT -> R.drawable.ic_event
        Kind.NOTIFICATIONS -> R.drawable.ic_chat
        Kind.PLACES -> R.drawable.ic_home
        Kind.CONTACTS -> R.drawable.ic_star
        Kind.HEADAPPS -> R.drawable.ic_headapps
        Kind.MAP -> R.drawable.ic_map
    }

    // ---- Barra de edición y catálogo ----

    private fun editBar() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(24f), 0, dp(14f), 0)
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.bgTop or 0xFF000000.toInt(), theme.bgTop or 0xFF000000.toInt()))
        elevation = dp(8f).toFloat()
        isClickable = true
        alpha = 0f
        visibility = GONE
        addView(text(18f, theme.fg, true).apply { text = context.tr(R.string.car_edit_title); maxLines = 1 },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(14f) })
        addView(editHint, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(pill(R.drawable.ic_add, context.tr(R.string.car_edit_add), accent = false) { openSheet() }, pillParams())
        addView(pill(R.drawable.ic_restart_alt, context.tr(R.string.car_edit_defaults), accent = false) { resetDefaults() }, pillParams())
        addView(pill(R.drawable.ic_check, context.tr(R.string.car_edit_done), accent = true) { exitEdit() }, pillParams())
    }

    private fun pillParams() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44f)).apply { marginStart = dp(10f) }

    private fun pill(icon: Int, label: String, accent: Boolean, action: () -> Unit) = LinearLayout(context).apply {
        val fg = if (accent) theme.onAccent else theme.fg
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(14f), 0, dp(18f), 0)
        background = GradientDrawable().apply { setColor(if (accent) theme.accent else theme.cardDim); cornerRadius = dp(22f) * theme.cornerScale }
        contentDescription = label
        setOnClickListener { action() }
        addView(View(context).apply { with(Icons) { setIcon(icon, dp(22f), fg) } }, LinearLayout.LayoutParams(dp(22f), dp(22f)).apply { marginEnd = dp(8f) })
        addView(text(16f, fg, true).apply { text = label; maxLines = 1 })
    }

    private fun sheet() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24f), dp(16f), dp(24f), dp(18f))
        background = GradientDrawable().apply {
            setColor(theme.dock or 0xFF000000.toInt())
            val r = dp(24f) * theme.cornerScale
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        elevation = dp(20f).toFloat()
        isClickable = true
        visibility = GONE
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(text(18f, theme.dockIcon, true).apply { text = context.tr(R.string.car_edit_add_title) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(pill(R.drawable.ic_close, context.tr(R.string.car_close), accent = false) { closeSheet() }, pillParams())
        })
        addView(sheetItems, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(96f)).apply { topMargin = dp(14f) })
    }

    private fun refreshSheet() {
        sheetItems.removeAllViews()
        val missing = Kind.entries.filter { k -> k in contents && items.none { it.kind == k } }
        if (missing.isEmpty()) {
            sheetItems.addView(text(16f, theme.dockIcon, false).apply { text = context.tr(R.string.car_edit_all_added); gravity = Gravity.CENTER_VERTICAL },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
            return
        }
        missing.forEach { kind ->
            sheetItems.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { setColor(theme.cardDim); cornerRadius = dp(18f) * theme.cornerScale }
                contentDescription = name(kind)
                setOnClickListener { add(kind) }
                addView(View(context).apply { with(Icons) { setIcon(icon(kind), dp(30f), theme.fg) } }, LinearLayout.LayoutParams(dp(30f), dp(30f)))
                addView(text(15f, theme.fg, true).apply { text = name(kind); maxLines = 1 },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
            }, LinearLayout.LayoutParams(dp(170f), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginEnd = dp(14f) })
        }
    }

    private fun openSheet() {
        refreshSheet()
        sheet.visibility = VISIBLE
        sheet.post {
            sheet.translationY = sheet.height.toFloat()
            sheet.animate().translationY(0f).setDuration(ANIM_MS).setInterpolator(EASE).start()
        }
    }

    private fun closeSheet() {
        if (sheet.visibility != VISIBLE) return
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(ANIM_MS).setInterpolator(EASE)
            .withEndAction { sheet.visibility = GONE }.start()
    }

    private fun contentAlpha() = if (editing) CONTENT_EDIT_ALPHA else 1f

    // ---- Marco de cada widget ----

    /**
     * Marco de un widget: el contenido y, en edición, la × (arriba a la izquierda), el tamaño (abajo a la izquierda) y
     * la esquina para agrandar (abajo a la derecha). Fuera de edición, mantener presionado abre la edición sin que el
     * contenido reciba el toque (p. ej. el micrófono no empieza a escuchar).
     */
    private inner class Frame(val kind: Kind, val content: View) : FrameLayout(context) {
        var adapted: Pair<Int, Int>? = null
        var shrunk = false
            set(v) { field = v; outline.alpha = if (v && editing) 255 else 0 }
        private val outline = GradientDrawable().apply {
            setColor(Color.TRANSPARENT); setStroke(dp(2.5f), AMBER); cornerRadius = dp(18f) * theme.cornerScale; alpha = 0
        }
        private val editBack = GradientDrawable().apply {
            setColor(theme.card); cornerRadius = dp(18f) * theme.cornerScale; alpha = 0
        }
        private val close = View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(0xE6, 0x3B, 0x3F, 0x47)) }
            with(Icons) { setIcon(R.drawable.ic_close, dp(20f), Color.WHITE) }
            contentDescription = context.tr(R.string.car_edit_remove)
        }
        private val chip = TextView(context).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12f), 0, dp(12f), 0)
            background = GradientDrawable().apply { setColor(Color.argb(0xB0, 0, 0, 0)); cornerRadius = dp(15f).toFloat() }
        }
        private val grip = object : View(context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = dp(4.5f).toFloat(); strokeCap = Paint.Cap.ROUND
            }
            private val path = Path()
            override fun onDraw(canvas: Canvas) {
                val m = dp(10f).toFloat(); val l = dp(22f).toFloat(); val r = dp(10f).toFloat()
                val x = width - m; val y = height - m
                path.reset()
                path.moveTo(x, y - l); path.lineTo(x, y - r)
                path.quadTo(x, y, x - r, y)
                path.lineTo(x - l, y)
                canvas.drawPath(path, paint)
            }
        }
        private val overlay = FrameLayout(context).apply {
            alpha = 0f
            visibility = GONE
            addView(close, LayoutParams(dp(36f), dp(36f), Gravity.TOP or Gravity.START).apply { setMargins(dp(8f), dp(8f), 0, 0) })
            addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30f), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8f), 0, 0, dp(8f)) })
            addView(grip, LayoutParams(dp(48f), dp(48f), Gravity.BOTTOM or Gravity.END))
        }

        init {
            clipChildren = false
            background = editBack
            addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            foreground = outline
        }

        fun size(it: Item) { chip.text = "${it.w}×${it.h}" }

        fun doomed(out: Boolean) {
            val a = if (out) DOOMED_ALPHA else 1f
            val s = if (out) DOOMED_SCALE else if (editing) EDIT_SCALE else 1f
            if (alpha != a || scaleX != s) animate().alpha(a).scaleX(s).scaleY(s).setDuration(ANIM_MS).setInterpolator(EASE).start()
        }

        fun setEditing(on: Boolean) {
            val s = if (on) EDIT_SCALE else 1f
            animate().scaleX(s).scaleY(s).setDuration(ANIM_MS).setInterpolator(EASE).start()
            content.animate().alpha(if (on) CONTENT_EDIT_ALPHA else 1f).setDuration(ANIM_MS).start()
            // El micrófono no tiene tarjeta: en edición se ve su recuadro para saber qué se mueve.
            if (kind == Kind.VOICE) ValueAnimator.ofInt(editBack.alpha, if (on) 255 else 0).apply {
                duration = ANIM_MS
                addUpdateListener { editBack.alpha = it.animatedValue as Int }
            }.start()
            outline.alpha = if (on && shrunk) 255 else 0
            if (on) overlay.visibility = VISIBLE
            overlay.animate().alpha(if (on) 1f else 0f).setDuration(ANIM_MS).withEndAction { if (!editing) overlay.visibility = GONE }.start()
        }

        // -- Toques --

        private var downX = 0f
        private var downY = 0f
        private var moved = false
        private var longPressed = false
        private var target = 0 // 0 = mover, 1 = ×, 2 = tamaño, 3 = esquina
        private val longPress = Runnable {
            longPressed = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            enterEdit()
            // Como en Android: sin soltar, el mismo dedo ya arrastra el widget.
            val me = items.firstOrNull { it.kind == kind }
            if (editing && me != null) {
                target = 0; moved = false
                drag = Drag(this, items, me, resize = false)
                bringToFront()
                animate().translationZ(dp(12f).toFloat()).scaleX(DRAG_SCALE).scaleY(DRAG_SCALE).setDuration(120).start()
                placeGhost(me)
            }
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (editing) {
                // Gesto del toque largo que abrió la edición: el primer evento interceptado no llega a onTouchEvent;
                // si es el de soltar, se pasa a mano (si no, quedaría el arrastre empezado y el recuadro azul a la vista).
                if (longPressed && e.actionMasked != MotionEvent.ACTION_DOWN && e.actionMasked != MotionEvent.ACTION_MOVE) onTouchEvent(e)
                return true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; longPressed = false; handler.postDelayed(longPress, LONG_PRESS_MS) }
                MotionEvent.ACTION_MOVE -> if (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop) handler.removeCallbacks(longPress)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            // Tras el toque largo, el resto del gesto es del marco: el contenido recibe CANCEL y no un clic.
            return longPressed
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!editing) {
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) longPressed = false
                return longPressed
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; moved = false
                    target = when {
                        hit(close, e) -> 1
                        hit(chip, e) -> 2
                        hit(grip, e) -> 3
                        else -> 0
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val me = items.firstOrNull { it.kind == kind } ?: return false
                    if (target == 0 || target == 3) {
                        drag = Drag(this, items, me, resize = target == 3)
                        if (target == 0) { bringToFront(); animate().translationZ(dp(12f).toFloat()).scaleX(DRAG_SCALE).scaleY(DRAG_SCALE).setDuration(120).start() }
                        placeGhost(me)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    val d = drag ?: return true
                    if (!moved) return true
                    val me = d.me
                    if (!d.resize) {
                        translationX = dx; translationY = dy
                        val l = left(me) + dx
                        val t = top(me) + dy
                        val gx = ((l - areaLeft) / (cellW + gap)).roundToInt().coerceIn(0, grid.cols - me.w)
                        val gy = ((t - areaTop) / (cellH + gap)).roundToInt().coerceIn(0, grid.rows - me.h)
                        preview(d, me.copy(x = gx, y = gy))
                    } else {
                        val cols = ((width(me) + dx + gap) / (cellW + gap)).roundToInt().coerceAtLeast(1)
                        val rows = ((height(me) + dy + gap) / (cellH + gap)).roundToInt().coerceAtLeast(1)
                        WidgetGrid.nearestSize(kind, grid, me.x, me.y, cols, rows)?.let { preview(d, me.copy(w = it.w, h = it.h)) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    longPressed = false
                    val d = drag
                    drag = null
                    if (!moved) {
                        when (target) {
                            1 -> remove(kind)
                            2 -> nextSize(kind)
                        }
                        if (d != null) { ghost.animate().alpha(0f).setDuration(120).start(); settleBack(d) }
                        animate().scaleX(EDIT_SCALE).scaleY(EDIT_SCALE).setDuration(120).start()
                    } else if (d != null) {
                        commit(d)
                        animate().scaleX(EDIT_SCALE).scaleY(EDIT_SCALE).setDuration(ANIM_MS).start()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressed = false
                    drag?.let { d -> drag = null; d.result = null; settleBack(d); apply(items.map { WidgetGrid.Placed(it) }, animate = true) }
                    ghost.animate().alpha(0f).setDuration(120).start()
                    animate().scaleX(EDIT_SCALE).scaleY(EDIT_SCALE).setDuration(120).start()
                }
            }
            return true
        }

        private fun hit(v: View, e: MotionEvent): Boolean {
            if (overlay.visibility != VISIBLE) return false
            val r = android.graphics.Rect()
            v.getHitRect(r)
            // Un poco más grande que lo dibujado: se toca manejando… detenido, pero con el dedo.
            r.inset(-dp(8f), -dp(8f))
            return r.contains(e.x.toInt(), e.y.toInt())
        }
    }

    private fun dp(v: Float): Int = (v * density).roundToInt()

    companion object {
        const val ANIM_MS = 250L
        const val LONG_PRESS_MS = 550L
        private val EASE = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
        const val EDIT_SCALE = 0.965f
        const val DRAG_SCALE = 1.03f
        const val DOOMED_ALPHA = 0.18f
        const val DOOMED_SCALE = 0.8f
        const val CONTENT_EDIT_ALPHA = 0.6f
        private val AMBER = Color.rgb(0xF2, 0xA9, 0x3B)
        private val WARN = Color.rgb(0xFF, 0x8A, 0x80)
    }
}
