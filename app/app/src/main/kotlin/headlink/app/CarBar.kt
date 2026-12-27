package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * La barra del auto, **la misma en el inicio y en las apps** (maqueta `barra-auto`): el riel del inicio
 * ([HomeView], dock a un costado) y la barra de las apps ([RailScreen]) son esta misma vista, con los mismos botones en
 * el mismo lugar y los mismos gestos. De arriba abajo:
 * - la cabecera: en las apps, la hora (o el próximo giro mientras se guía; tocarlo lo lee); en el inicio queda vacía,
 *   porque la hora va en la barra de arriba, al lado (así lo de abajo no se corre entre una pantalla y otra);
 * - **Inicio**;
 * - las apps de la barra ([DockApps]) que entran; una raya del lado de las apps marca las que están en pantalla y, más
 *   tenue, las que quedaron abiertas al volver al inicio (tocarlas vuelve todo como estaba);
 * - **Más**: las apps que no entraron, Todas las apps, Pantalla dividida, Invertir (con dos apps), Espejo y Cerrar apps;
 * - y abajo, **Voz**.
 *
 * Qué pasa al tocar una app lo decide [CarDisplay] (opción C: la segunda app divide). Mantener presionada una app la fija
 * o desfija ([DockMenu]); mantener presionado Inicio explica que la barra se arrastra; arrastrar la barra desde cualquier
 * botón la lleva a otro borde ([HomeDock]).
 *
 * Abajo ([inRow]) va en fila y más baja: Inicio, las apps, «Más», la hora o el giro y Voz; las rayas quedan encima de los
 * íconos y «Más» se abre hacia arriba.
 */
@SuppressLint("ViewConstructor")
class CarBar(
    context: Context,
    /** Donde se abren la lista del «Más», la confirmación de Cerrar apps y el menú de fijar. */
    private val host: FrameLayout,
    /** En las apps: la cabecera muestra la hora o el próximo giro. */
    private val inApps: Boolean,
    private val listener: Listener,
) : FrameLayout(context) {

    interface Listener {
        fun onApp(pkg: String, component: String)
        fun onHome()
        fun onVoice()
        fun onAction(action: Action)
        fun onHint(text: String)
        fun onSayTurn() {}
        fun onDragStart() {}
        fun onDragMove(dx: Float, dy: Float, rawX: Float, rawY: Float) {}
        fun onDragEnd(dx: Float, dy: Float, rawX: Float, rawY: Float, cancel: Boolean) {}
    }

    enum class Action { ALL_APPS, SPLIT, MIRROR, CLOSE_APPS }

    private val density = resources.displayMetrics.density
    private val theme = HomeTheme.current(context)
    private val pm = context.packageManager
    private val handler = Handler(Looper.getMainLooper())
    private val monoFilter = theme.monochrome?.let { (dark, light) -> LcdBackground.monochrome(dark, light) }

    /** Abajo, en fila; si no, de arriba abajo a un costado. */
    var inRow = false
        set(value) {
            if (field == value) return
            field = value
            arrange()
            fit = fits(width, height)
            shownApps = null
            refresh()
        }
    /** En el inicio, abajo y sin lugar para la barra de navegación grande: el próximo giro va aquí, como en las apps. */
    var headTurn = inApps

    /** Lado de la barra (`true` = derecha): la raya de las apps va del lado de las apps. */
    var onRight = false
        set(value) {
            if (field == value) return
            field = value
            shownApps = null
            refresh()
        }

    /** Apps en pantalla, apps abiertas que no se ven (en el inicio) y si hay dos apps (Invertir en el «Más»). */
    private var onScreen: Set<String> = emptySet()
    private var kept: Set<String> = emptySet()
    /** Con dos apps: la del lado activo (su raya va del color del borde del panel). */
    private var active: String? = null
    private var basic = ""
    private var shownApps: List<DockApps.Item>? = null
    private var shownTurn: CarNavigation.Turn? = null
    /** Cambió el ancho: el texto del giro se rehace. */
    private var turnStale = false
    private var fit = 0

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(PAD_DP), 0, dp(PAD_DP))
        clipChildren = false
    }
    private val head = FrameLayout(context)
    private val clock = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f * density)
        setTextColor(theme.dockIcon)
        typeface = theme.typeface(context) ?: Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        visibility = if (inApps) VISIBLE else GONE
    }
    private val turn = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { setColor(TURN_GREEN); cornerRadius = dp(12).toFloat() * theme.cornerScale.coerceAtLeast(0.15f) }
        setPadding(dp(4), 0, dp(6), 0)
        contentDescription = context.tr(R.string.car_repeat_instruction)
        setOnClickListener { press(this); listener.onSayTurn() }
        visibility = GONE
    }
    private val turnIcon = ImageView(context)
    private val turnText = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 14f * density)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
    }
    private val homeButton = button(R.drawable.ic_home, context.tr(R.string.car_home)) { listener.onHome() }.apply {
        setOnLongClickListener { listener.onHint(context.tr(R.string.car_rail_move_hint)); true }
    }
    private val apps = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false // la raya de cada app sale del botón, hacia el borde de la barra
    }
    private val moreButton = button(R.drawable.ic_more, context.tr(R.string.car_more)) { toggleMore() }
    private val voiceButton = button(R.drawable.ic_mic, context.tr(R.string.car_voice), round = true) { listener.onVoice() }
    private val basicButton = button(R.drawable.ic_info, "") { listener.onHint(basic) }.apply { visibility = GONE }
    private val separator = View(context).apply {
        val lightDock = Color.luminance(theme.dock) > 0.5f
        setBackgroundColor(if (lightDock) Color.argb(0x30, 0, 0, 0) else Color.argb(0x40, 0xFF, 0xFF, 0xFF))
    }

    init {
        setBackgroundColor(Color.rgb(Color.red(theme.dock), Color.green(theme.dock), Color.blue(theme.dock)))
        isClickable = true // los toques en la barra no pasan a lo de abajo
        layoutDirection = LAYOUT_DIRECTION_LTR // el lado es el del conductor, no depende del idioma
        turn.addView(turnIcon, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(2) })
        turn.addView(turnText)
        head.addView(clock, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        head.addView(turn, LayoutParams(dp(BAR_DP - 12), dp(HEAD_DP - 8), Gravity.CENTER))
        arrange()
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Ordena la barra a lo alto (a un costado) o a lo ancho (abajo). */
    private fun arrange() {
        val row = inRow
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        column.removeAllViews()
        column.orientation = if (row) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        column.gravity = if (row) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
        if (row) column.setPadding(dp(ROW_PAD_DP), 0, dp(ROW_PAD_DP), 0) else column.setPadding(0, dp(PAD_DP), 0, dp(PAD_DP))
        apps.orientation = column.orientation
        apps.gravity = column.gravity
        head.minimumWidth = if (row) dp(HEAD_W_DP) else 0
        clock.layoutParams = LayoutParams(if (row) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
        turn.layoutParams = LayoutParams(if (row) LayoutParams.WRAP_CONTENT else dp(BAR_DP - 12), dp(HEAD_DP - 8), Gravity.CENTER)
        turnText.ellipsize = android.text.TextUtils.TruncateAt.END
        turnStale = true
        turn.visibility = GONE
        clock.visibility = if (inApps) VISIBLE else GONE
        if (!row) column.addView(head, LinearLayout.LayoutParams(match, dp(HEAD_DP)))
        column.addView(homeButton, square(BTN_DP))
        column.addView(separator, LinearLayout.LayoutParams(dp(if (row) 2 else 48), dp(if (row) 40 else 2)).apply {
            if (row) { leftMargin = dp(SEP_DP); rightMargin = dp(SEP_DP) } else { topMargin = dp(SEP_DP); bottomMargin = dp(SEP_DP) }
        })
        column.addView(apps, if (row) LinearLayout.LayoutParams(wrap, match) else LinearLayout.LayoutParams(match, wrap))
        column.addView(basicButton, spaced(BTN_DP))
        column.addView(moreButton, spaced(BTN_DP))
        column.addView(View(context), if (row) LinearLayout.LayoutParams(0, 1, 1f) else LinearLayout.LayoutParams(1, 0, 1f))
        if (row) column.addView(head, LinearLayout.LayoutParams(wrap, match).apply { leftMargin = dp(GAP_DP); rightMargin = dp(GAP_DP) })
        column.addView(voiceButton, spaced(VOICE_DP))
    }

    /** Cuadrado separado del anterior a lo largo de la barra. */
    private fun spaced(size: Int) = square(size).apply { if (inRow) leftMargin = dp(GAP_DP) else topMargin = dp(GAP_DP) }

    // ---- Estado ----

    /**
     * Apps en pantalla (`onScreen`), abiertas detrás del inicio (`kept`), si hay dos y, con dos, la del
     * lado activo (`active`).
     */
    fun setState(onScreen: Set<String>, kept: Set<String> = emptySet(), two: Boolean = false, active: String? = null) {
        val activeNow = active.takeIf { two }
        if (onScreen == this.onScreen && kept == this.kept && activeNow == this.active) return
        this.onScreen = onScreen
        this.kept = kept
        this.active = activeNow
        refresh()
    }

    /**
     * Sin Shizuku solo se abren las Headapps, que dibuja Headlink; el «Más» pasa a explicar por qué (`""` = con Shizuku),
     * y si alguna no entra en la barra, también las lista.
     */
    fun setBasic(text: String) {
        if (text == basic) return
        basic = text
        if (text.isNotEmpty()) closeMore()
        shownApps = null
        basicButton.contentDescription = text
        refresh()
    }

    /** Hora, giro y apps (cada segundo desde quien la usa; solo se rehace lo que cambió). */
    fun refresh() {
        if (inApps) clock.text = clockFormat.format(java.util.Date())
        if (headTurn || shownTurn != null || turnStale) {
            val t = CarNavigation.current?.takeIf { headTurn && it.hasTurns }
            if (t != shownTurn || turnStale) {
                turnStale = false
                shownTurn = t
                turn.visibility = if (t != null) VISIBLE else GONE
                clock.visibility = if (t != null || !inApps) GONE else VISIBLE
                if (t != null) {
                    val icon = t.icon?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
                    icon?.mutate()?.setTint(Color.WHITE)
                    turnIcon.setImageDrawable(icon)
                    turnIcon.visibility = if (icon != null) VISIBLE else GONE
                    // Abajo y con ancho, también la maniobra.
                    val wide = inRow && width >= dp(WIDE_ROW_DP)
                    val short = t.distance.ifEmpty { t.title }
                    turnText.maxWidth = if (wide) dp(TURN_TEXT_DP) else Int.MAX_VALUE
                    turnText.text = if (wide && t.maneuver.isNotEmpty() && t.maneuver != short) "$short · ${t.maneuver}" else short.take(if (wide) 60 else 8)
                }
            }
        }
        val list = barApps()
        if (list != shownApps) {
            shownApps = list
            apps.removeAllViews()
            list.forEachIndexed { i, item ->
                appButton(item)?.let { apps.addView(it, if (i > 0) spaced(BTN_DP) else square(BTN_DP)) }
            }
        }
        val more = basic.isEmpty() || overflow().isNotEmpty()
        moreButton.visibility = if (more) VISIBLE else GONE
        basicButton.visibility = if (more) GONE else VISIBLE
        mark()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) { turnStale = true; post { refresh() } }
        val n = fits(w, h)
        if (n != fit) {
            fit = n
            post { shownApps = null; refresh() }
        }
    }

    /** Cuántas apps entran entre Inicio y «Más» en una barra de `w`×`h` (px). */
    private fun fits(w: Int, h: Int): Int {
        if (inRow) {
            val turnW = if (w >= dp(WIDE_ROW_DP)) TURN_TEXT_DP + 44 else HEAD_W_DP
            val used = 2 * ROW_PAD_DP + BTN_DP + (2 + 2 * SEP_DP) + GAP_DP + BTN_DP + 2 * GAP_DP + turnW + GAP_DP + VOICE_DP
            return ((w / density - used + GAP_DP) / (BTN_DP + GAP_DP)).toInt().coerceIn(0, DockApps.SLOTS)
        }
        val used = 2 * PAD_DP + HEAD_DP + BTN_DP + (2 + 2 * SEP_DP) + GAP_DP + BTN_DP + GAP_DP + VOICE_DP
        return ((h / density - used + GAP_DP) / (BTN_DP + GAP_DP)).toInt().coerceIn(0, DockApps.SLOTS)
    }

    /**
     * Las de [DockApps] que entran; las que están en pantalla (o abiertas) siempre, en el lugar de las últimas que no
     * lo están, así las fijadas no se mueven.
     */
    private fun barApps(): List<DockApps.Item> {
        val all = allApps()
        val base = all.take(fit).toMutableList()
        for (pkg in onScreen + kept) if (base.none { it.pkg == pkg } && launcher(pkg) != null) {
            val item = all.firstOrNull { it.pkg == pkg } ?: DockApps.Item(pkg, pinned = false)
            val replace = base.indexOfLast { it.pkg !in onScreen && it.pkg !in kept }
            if (replace >= 0) base[replace] = item else if (base.size < fit) base += item
        }
        return base
    }

    /** Las de la barra, entren o no; sin Shizuku, solo las Headapps (con el Mapa primero: no hay otro en el auto). */
    private fun allApps(): List<DockApps.Item> =
        if (basic.isNotEmpty()) HeadApps.enabled(context).sortedByDescending { it == HeadApp.MAP }.map { DockApps.Item(it.pkg, pinned = true) }
        else DockApps.items(context).filter { launcher(it.pkg) != null }

    /** Las apps que no entraron (para el «Más»). */
    private fun overflow(): List<DockApps.Item> {
        val shown = shownApps.orEmpty().map { it.pkg }.toSet()
        return allApps().filter { it.pkg !in shown }
    }

    private fun appButton(item: DockApps.Item): View? {
        val pkg = item.pkg
        val component = launcher(pkg) ?: return null
        return FrameLayout(context).apply {
            tag = pkg
            clipChildren = false
            contentDescription = HeadApps.label(context, pkg)
            // Raya del lado de las apps: llena = en pantalla, tenue = abierta detrás del inicio.
            addView(View(context).apply {
                background = GradientDrawable().apply { setColor(theme.barMarkKept); cornerRadius = dp(2).toFloat() }
                if (inRow) scaleX = 0f else scaleY = 0f
            }, if (inRow) LayoutParams(dp(28), dp(4), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = -dp((ROW_DP - BTN_DP) / 2 - 1) }
            else LayoutParams(dp(4), dp(28), Gravity.CENTER_VERTICAL or if (onRight) Gravity.LEFT else Gravity.RIGHT).apply {
                val m = -dp((BAR_DP - BTN_DP) / 2 - 6)
                if (onRight) leftMargin = m else rightMargin = m
            })
            addView(ImageView(context).apply {
                colorFilter = monoFilter
                setImageDrawable(HeadApps.icon(context, pkg))
                alpha = if (item.pinned) 1f else RECENT_ALPHA
            }, LayoutParams(dp(ICON_DP), dp(ICON_DP), Gravity.CENTER))
            if (pkg == HomeView.CHATGPT) addView(View(context).apply {
                // ChatGPT abre en su chat de voz: un micrófono chico para que se entienda.
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(theme.accent)
                    setStroke(dp(2), theme.dock or 0xFF000000.toInt())
                }
                with(Icons) { setIcon(R.drawable.ic_mic, dp(13), theme.onAccent) }
            }, LayoutParams(dp(22), dp(22), Gravity.BOTTOM or Gravity.END))
            setOnClickListener { press(getChildAt(1)); listener.onApp(pkg, component) }
            setOnLongClickListener { DockMenu.show(host, pkg) { shownApps = null; refresh() }; true }
        }
    }

    /**
     * Rayas de las apps en pantalla (llenas; la del lado activo, el que está junto a la barra, en color) y abiertas detrás del inicio
     * (tenues), animadas al cambiar.
     */
    private fun mark() {
        for (i in 0 until apps.childCount) {
            val b = apps.getChildAt(i) as? FrameLayout ?: continue
            val pkg = b.tag as? String ?: continue
            val m = b.getChildAt(0)
            val target = if (pkg in onScreen || pkg in kept) 1f else 0f
            val alpha = if (pkg in onScreen) 1f else KEPT_ALPHA
            if (m.alpha != alpha) m.alpha = alpha
            val color = when {
                pkg !in onScreen -> theme.barMarkKept
                active == null || pkg == active -> theme.barMark
                else -> theme.barMarkQuiet
            }
            if (m.tag != color) {
                m.tag = color
                (m.background as? GradientDrawable)?.setColor(color)
            }
            if ((if (inRow) m.scaleX else m.scaleY) != target) m.animate().run { if (inRow) scaleX(target) else scaleY(target) }.setDuration(ANIM_MS)
                .setInterpolator(if (target > 0f) OvershootInterpolator(1.4f) else DecelerateInterpolator()).start()
        }
    }

    // ---- «Más» ----

    private var scrim: View? = null
    private var menu: LinearLayout? = null
    private val closeLater = Runnable { closeMore() }

    private fun toggleMore() = if (menu?.visibility == VISIBLE) closeMore() else openMore()

    /** Lista junto al «Más», hacia las apps y creciendo hacia arriba; se cierra al tocar fuera o a los [MORE_CLOSE_MS]. */
    private fun openMore() {
        val s = scrim ?: View(context).apply {
            setBackgroundColor(Color.argb(0x47, 0, 0, 0))
            elevation = dp(24).toFloat()
            setOnClickListener { closeMore() }
            host.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }.also { scrim = it }
        val m = menu ?: LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply { setColor(theme.menu); cornerRadius = dp(22).toFloat() * theme.cornerScale }
            elevation = dp(26).toFloat()
            isClickable = true
            host.addView(this, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT))
        }.also { menu = it }
        s.bringToFront()
        m.bringToFront()
        // En una columna; si no entra en el alto (muchas apps que no caben en la barra), las apps a un lado y las
        // opciones al otro.
        var inColumns = false
        fillMore(m, columns = false)
        m.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        if (m.measuredHeight > (if (inRow) host.height - height else host.height) - dp(16)) {
            inColumns = true
            fillMore(m, columns = true)
            m.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        }
        val bar = IntArray(2).also { getLocationInWindow(it) }
        val more = IntArray(2).also { moreButton.getLocationInWindow(it) }
        val me = IntArray(2).also { host.getLocationInWindow(it) }
        val lp = m.layoutParams as LayoutParams
        lp.width = m.measuredWidth.coerceAtMost(dp(if (inColumns) 2 * MORE_MAX_DP else MORE_MAX_DP))
        val barLeft = bar[0] - me[0]
        lp.leftMargin = when {
            inRow -> (more[0] - me[0] + moreButton.width / 2 - lp.width / 2).coerceIn(dp(8), (host.width - lp.width - dp(8)).coerceAtLeast(dp(8)))
            onRight -> barLeft - dp(10) - lp.width
            else -> barLeft + width + dp(10)
        }
        lp.topMargin = if (inRow) (bar[1] - me[1] - dp(10) - m.measuredHeight).coerceAtLeast(dp(8)) else (more[1] - me[1] + moreButton.height + dp(8) - m.measuredHeight)
            .coerceIn(dp(8), (host.height - m.measuredHeight - dp(8)).coerceAtLeast(dp(8)))
        m.layoutParams = lp
        s.visibility = VISIBLE
        s.alpha = 0f
        s.animate().alpha(1f).setDuration(MORE_ANIM_MS).start()
        m.visibility = VISIBLE
        m.alpha = 0f
        m.translationX = if (inRow) 0f else dp(if (onRight) 16 else -16).toFloat()
        m.translationY = if (inRow) dp(16).toFloat() else 0f
        m.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(MORE_ANIM_MS).start()
        moreButton.isActivated = true
        handler.removeCallbacks(closeLater)
        handler.postDelayed(closeLater, MORE_CLOSE_MS)
    }

    fun closeMore() {
        handler.removeCallbacks(closeLater)
        val m = menu ?: return
        if (m.visibility != VISIBLE) return
        moreButton.isActivated = false
        scrim?.let { s -> s.animate().alpha(0f).setDuration(MORE_ANIM_MS).withEndAction { s.visibility = GONE }.start() }
        m.animate().alpha(0f).setDuration(MORE_ANIM_MS).withEndAction { m.visibility = GONE }.start()
    }

    /**
     * Arriba, las Headapps; luego las apps que no entraron en la barra y, debajo de una línea (o en otra columna, con `columns`), Todas las apps,
     * Dividir (solo con la bolita), Espejo y Cerrar apps.
     */
    private fun fillMore(m: LinearLayout, columns: Boolean) {
        m.removeAllViews()
        val own = HeadApps.enabled(context)
        // Las Headapps van juntas arriba, estén o no en la barra.
        if (own.isNotEmpty()) {
            m.addView(LinearLayout(context).apply {
                own.forEach { addView(headAppButton(it), LinearLayout.LayoutParams(0, dp(MORE_HEADAPP_DP), 1f)) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val rowParams = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(MORE_ROW_DP)) }
        val appsCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val actionsCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        overflow().filter { HeadApps.of(it.pkg) == null }.forEach { item ->
            val component = launcher(item.pkg) ?: return@forEach
            val label = HeadApps.label(context, item.pkg)
            val icon = ImageView(context).apply {
                colorFilter = monoFilter
                setImageDrawable(HeadApps.icon(context, item.pkg))
                if (!item.pinned) alpha = RECENT_ALPHA
            }
            appsCol.addView(moreRow(icon, label, theme.fg) { listener.onApp(item.pkg, component) }, rowParams())
        }
        if (basic.isNotEmpty()) actionsCol.addView(moreRow(actionIcon(R.drawable.ic_info), context.tr(R.string.car_basic_mode), theme.fg) { listener.onHint(basic) }, rowParams())
        else buildList {
            add(Triple(R.drawable.ic_apps, R.string.car_all_apps, Action.ALL_APPS))
            // Con la barra no hace falta: tocar otra app ya parte la pantalla. Con la bolita (riel del inicio), sí.
            if (!AppMenu.rail(context)) add(Triple(R.drawable.ic_split, R.string.car_split, Action.SPLIT))
            add(Triple(R.drawable.ic_mirror, R.string.car_mirror, Action.MIRROR))
            add(Triple(R.drawable.ic_close_all, R.string.car_close_apps, Action.CLOSE_APPS))
        }.forEach { (icon, label, action) ->
            val danger = action == Action.CLOSE_APPS
            actionsCol.addView(moreRow(actionIcon(icon), context.tr(label), if (!danger) theme.fg else if (Color.luminance(theme.menu) > 0.2f) DANGER_ON_LIGHT else DANGER) {
                if (danger) confirmCloseApps() else listener.onAction(action)
            }, rowParams())
        }
        val line = { View(context).apply { background = separator.background.constantState?.newDrawable() ?: separator.background } }
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        fun across() { m.addView(line(), LinearLayout.LayoutParams(match, dp(2)).apply { setMargins(dp(8), dp(4), dp(8), dp(4)) }) }
        if (own.isNotEmpty()) across()
        if (appsCol.childCount > 0 && columns) {
            m.addView(LinearLayout(context).apply {
                addView(appsCol, LinearLayout.LayoutParams(wrap, wrap))
                addView(line(), LinearLayout.LayoutParams(dp(2), match).apply { setMargins(dp(4), dp(8), dp(4), dp(8)) })
                addView(actionsCol, LinearLayout.LayoutParams(wrap, wrap))
            }, LinearLayout.LayoutParams(wrap, wrap))
            return
        }
        if (appsCol.childCount > 0) {
            m.addView(appsCol, LinearLayout.LayoutParams(match, wrap))
            across()
        }
        m.addView(actionsCol, LinearLayout.LayoutParams(match, wrap))
    }

    private fun actionIcon(icon: Int) = ImageView(context).apply {
        setImageResource(icon)
        setColorFilter(theme.dockIcon)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = GradientDrawable().apply { setColor(theme.menuButton); cornerRadius = dp(12).toFloat() * theme.cornerScale }
        val p = dp(9); setPadding(p, p, p, p)
    }

    /** Una Headapp arriba del «Más»: ícono y, debajo, su nombre. */
    private fun headAppButton(app: HeadApp) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumWidth = dp(MORE_HEADAPP_MIN_W_DP)
        val label = context.tr(app.label)
        contentDescription = label
        setOnClickListener { closeMore(); listener.onApp(app.pkg, app.component) }
        addView(ImageView(context).apply { colorFilter = monoFilter; setImageDrawable(HeadApps.icon(context, app.pkg)) },
            LinearLayout.LayoutParams(dp(MORE_ICON_DP + 6), dp(MORE_ICON_DP + 6)))
        addView(TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f * density)
            setTextColor(theme.fg)
            typeface = theme.typeface(context) ?: Typeface.DEFAULT_BOLD
            text = label
            maxLines = 1
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
    }

    /** Fila del «Más»: ícono y nombre; tocarla cierra la lista y hace lo suyo. */
    private fun moreRow(icon: View, label: String, color: Int, action: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), 0, dp(22), 0)
        isClickable = true
        contentDescription = label
        setOnClickListener { closeMore(); action() }
        addView(icon, LinearLayout.LayoutParams(dp(MORE_ICON_DP), dp(MORE_ICON_DP)))
        addView(TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f * density)
            setTextColor(color)
            typeface = theme.typeface(context) ?: Typeface.DEFAULT_BOLD
            text = label
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(14) })
    }

    // ---- Cerrar apps ----

    private var confirmView: View? = null
    private val dismissConfirm = Runnable { closeConfirm() }

    /**
     * «Cerrar apps» pide confirmación (para no tocarlo por error): dos botones grandes del estilo de la bolita, con un
     * hueco entre ellos. Tocar fuera, «Cancelar» o esperar [CONFIRM_TIMEOUT_MS] la cierra sin hacer nada.
     */
    fun confirmCloseApps() {
        closeConfirm()
        val style = BallStyle(context, density)
        val panel = style.menu(listOf(listOf(
            BallStyle.Item(R.drawable.ic_close, context.tr(R.string.car_cancel)) {},
            null,
            BallStyle.Item(R.drawable.ic_close_all, context.tr(R.string.car_close), accent = true) { listener.onAction(Action.CLOSE_APPS) },
        ))) { item ->
            closeConfirm()
            item.action()
        }
        val label = { size: Float, bold: Boolean, value: String -> TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size * density)
            setTextColor(theme.dockIcon)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            text = value
            gravity = Gravity.CENTER
        } }
        panel.addView(label(20f, true, context.tr(R.string.car_close_all_apps_question)), 0,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
        panel.addView(label(14f, false, context.tr(R.string.car_close_all_apps_detail)).apply { alpha = 0.75f }, 1,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(14) })
        panel.setPadding(dp(28), dp(22), dp(28), dp(22))
        panel.isClickable = true
        val veil = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(0x88, 0, 0, 0))
            isClickable = true
            elevation = dp(28).toFloat()
            setOnClickListener { closeConfirm() }
            addView(panel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            alpha = 0f
        }
        host.addView(veil, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        veil.animate().alpha(1f).setDuration(BallStyle.ANIM_MS).start()
        panel.scaleX = 0.85f
        panel.scaleY = 0.85f
        panel.animate().scaleX(1f).scaleY(1f).setDuration(BallStyle.ANIM_MS).setInterpolator(OvershootInterpolator(0.9f)).start()
        confirmView = veil
        handler.postDelayed(dismissConfirm, CONFIRM_TIMEOUT_MS)
    }

    private fun closeConfirm() {
        handler.removeCallbacks(dismissConfirm)
        confirmView?.let { host.removeView(it) }
        confirmView = null
    }

    // ---- Arrastrar la barra ----

    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    private fun beyondSlop(e: MotionEvent) = kotlin.math.hypot(e.rawX - downX, e.rawY - downY) > dp(DRAG_SLOP_DP)

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false }
            MotionEvent.ACTION_MOVE -> if (!dragging && beyondSlop(e)) { startDrag(); return true }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && beyondSlop(e)) startDrag()
                if (dragging) listener.onDragMove(e.rawX - downX, e.rawY - downY, e.rawX, e.rawY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) listener.onDragEnd(e.rawX - downX, e.rawY - downY, e.rawX, e.rawY, e.actionMasked == MotionEvent.ACTION_CANCEL)
                dragging = false
            }
        }
        return true
    }

    private fun startDrag() {
        dragging = true
        closeMore()
        listener.onDragStart()
    }

    // ---- Ayudas ----

    /** Hora sin «a. m./p. m.» (en la barra no cabe; en 12 horas se entiende igual). */
    private val clockFormat by lazy { java.text.SimpleDateFormat(
        android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(),
            if (android.text.format.DateFormat.is24HourFormat(context)) "Hm" else "hm").replace("a", "").trim(),
        java.util.Locale.getDefault(),
    ) }

    private fun launcher(pkg: String): String? = HeadApps.launcher(context, pkg)

    private fun button(icon: Int, label: String, round: Boolean = false, action: () -> Unit) = View(context).apply {
        val fill = if (round) theme.accent else theme.dockButton
        background = when {
            round -> GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }
            theme.gel && Color.alpha(fill) == 0xFF -> GelDrawable(fill, radius = dp(14).toFloat() * theme.cornerScale)
            else -> GradientDrawable().apply { setColor(fill); cornerRadius = dp(14).toFloat() * theme.cornerScale.coerceAtLeast(0.15f) }
        }
        with(Icons) { setIcon(icon, dp(if (round) 32 else 28), if (round) theme.onAccent else theme.dockIcon) }
        contentDescription = label
        setOnClickListener { press(this); action() }
    }

    /** Al tocar: se encoge y vuelve con un pequeño rebote (se nota de reojo). */
    private fun press(v: View) {
        v.animate().cancel()
        v.scaleX = 0.82f
        v.scaleY = 0.82f
        v.animate().scaleX(1f).scaleY(1f).setDuration(ANIM_MS).setInterpolator(OvershootInterpolator(2.5f)).start()
    }

    private fun square(size: Int) = LinearLayout.LayoutParams(dp(size), dp(size))

    private fun dp(v: Int): Int = (v * density).toInt()

    companion object {
        /**
         * Apps que quedaron abiertas al volver al inicio desde la barra (paquetes): en el riel del inicio llevan la raya
         * tenue, y tocar una vuelve todo como estaba. Lo mantiene [CarDisplay].
         */
        @Volatile var kept: Set<String> = emptySet()

        /** Por qué no hay apps del teléfono en el auto; `""` con Shizuku ([setBasic]). */
        fun basicText(context: Context) = when {
            ShizukuBridge.forcedBasic -> context.tr(R.string.car_basic_mode_notice)
            !ShizukuBridge.granted() -> context.tr(R.string.car_shizuku_inactive_notice)
            else -> ""
        }

        /** Ancho de la barra (dp), igual en el inicio y en las apps. */
        const val BAR_DP = 96
        /** Alto de la barra abajo (dp). */
        const val ROW_DP = 72
        private const val ROW_PAD_DP = 14
        /** Lugar de la hora con la barra abajo. */
        private const val HEAD_W_DP = 88
        /** Desde este ancho la barra de abajo muestra también la maniobra, no solo la distancia. */
        private const val WIDE_ROW_DP = 940
        private const val TURN_TEXT_DP = 250
        private const val HEAD_DP = 48
        private const val PAD_DP = 10
        private const val BTN_DP = 56
        private const val ICON_DP = 48
        private const val VOICE_DP = 60
        private const val GAP_DP = 8
        private const val SEP_DP = 8
        private const val ANIM_MS = 260L
        private const val DRAG_SLOP_DP = 28
        private const val RECENT_ALPHA = 0.55f
        private const val KEPT_ALPHA = 0.4f
        private const val MORE_ANIM_MS = 160L
        private const val MORE_CLOSE_MS = 5000L
        private const val MORE_ROW_DP = 56
        private const val MORE_ICON_DP = 42
        private const val MORE_HEADAPP_DP = 84
        private const val MORE_HEADAPP_MIN_W_DP = 78
        private const val MORE_MAX_DP = 380
        private const val CONFIRM_TIMEOUT_MS = 8_000L
        private val DANGER = Color.rgb(0xFF, 0x8A, 0x80)
        private val DANGER_ON_LIGHT = Color.rgb(0x8C, 0x10, 0x10)
        private val TURN_GREEN = Color.rgb(0x0F, 0x7B, 0x55)
    }
}
