package headlink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import headlink.app.Icons.setIcon
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Point as GeoPoint

/**
 * Headapp «Mapa» (ADR 0022): un copiloto, no otro navegador. El mapa sigue al auto con los colores del tema y encima
 * van el próximo giro (de la notificación de Maps), la velocidad y destinos de un toque; la guía la abren Maps o Waze.
 * No necesita Shizuku.
 */
@SuppressLint("ViewConstructor")
class MapPanel(context: Context, host: Host) : HeadAppView(context, host) {

    private val scene = MapScene(context, theme, inclined = false, touchable = true)
    private val tones = scene.tones
    private val handler = Handler(Looper.getMainLooper())

    /** Grifos o cocheras a la vista, o `null`. */
    private var kind: String? = null
    private var listed: List<Pair<MapMath.Place, Double>>? = null
    private var listedAt = 0L
    /** Cada fila de la lista con su distancia, en el orden de [listed]. */
    private val rows = mutableListOf<Pair<View, TextView>>()
    private var shownTurn: CarNavigation.Turn? = null

    // ---- Encima del mapa ----

    private val turnIcon = ImageView(context)
    private val turnDistance = theme.textView(context, 26f, theme.fg, true).apply { maxLines = 1 }
    private val turnText = theme.textView(context, 16f, theme.fg).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val turnSub = theme.textView(context, 14f, theme.muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val turnCard = plate(LinearLayout.HORIZONTAL).apply {
        addView(turnIcon, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(12) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(turnDistance); addView(turnText); addView(turnSub)
        })
        visibility = GONE
    }
    private val speedText = theme.textView(context, 34f, theme.fg, true).apply { gravity = Gravity.CENTER; includeFontPadding = false }
    private val speedCard = plate(LinearLayout.VERTICAL).apply {
        minimumWidth = dp(84)
        gravity = Gravity.CENTER
        addView(speedText)
        addView(theme.textView(context, 13f, theme.muted).apply { text = context.tr(R.string.car_map_kmh); gravity = Gravity.CENTER })
        visibility = GONE
    }
    private val zoomButtons = listOf(
        button(R.drawable.ic_add, context.tr(R.string.car_map_zoom_in)) { scene.zoomBy(1.0) },
        button(R.drawable.ic_remove, context.tr(R.string.car_map_zoom_out)) { scene.zoomBy(-1.0) },
    )
    private val modeButton = button(R.drawable.ic_navigation, "") { toggleMode() }
    private val side = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val places = plate(LinearLayout.HORIZONTAL).apply { dp(6).let { setPadding(it, it, it, it) } }
    private val fuelButton = button(R.drawable.ic_local_gas_station, context.tr(R.string.car_map_fuel)) { show(MapStyle.FUEL) }
    private val parkingButton = button(R.drawable.ic_local_parking, context.tr(R.string.car_map_parking)) { show(MapStyle.PARKING) }
    private val eventButton = button(R.drawable.ic_event, context.tr(R.string.car_map_event)) { goToEvent() }
    private val nearby = plate(LinearLayout.VERTICAL).apply { visibility = GONE }
    private val notice = theme.textView(context, 17f, theme.fg).apply {
        background = plateBackground()
        gravity = Gravity.CENTER
        dp(16).let { setPadding(it, it, it, it) }
    }
    private val street = theme.textView(context, 22f, theme.fg, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; includeFontPadding = false }
    private val doors = theme.textView(context, 17f, theme.muted).apply { maxLines = 1; includeFontPadding = false; textDirection = TEXT_DIRECTION_LTR }
    /** En qué calle va y por qué número. */
    private val streetCard = plate(LinearLayout.VERTICAL).apply {
        gravity = Gravity.LEFT
        addView(street, LinearLayout.LayoutParams(WRAP, WRAP))
        addView(doors, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(5) })
        visibility = GONE
    }
    private var compact = false
    /** En ⅓ de pantalla los destinos se abren con un solo botón. */
    private var placesOpen = false
    private val placesButton = button(R.drawable.ic_directions, context.tr(R.string.car_map_places)) { placesOpen = true; arrange() }

    init {
        isClickable = true
        if (!host.framed) {
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(18) * theme.cornerScale)
            }
            clipToOutline = true
        }
        // Los botones van sobre el mapa, siempre en el mismo lugar: nada se invierte en árabe.
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(scene, LayoutParams(MATCH, MATCH))
        scene.headingUp = headingUpChosen
        scene.onFollowing = ::modeIcon
        scene.onStyle = { kind?.let(::pins) }
        scene.onTap = { (kind != null).also { if (it) hidePlaces() } }
        host.close?.let { close -> side.addView(button(R.drawable.ic_close, context.tr(R.string.car_close), close), sized()) }
        side.addView(modeButton, sized())
        zoomButtons.forEach { side.addView(it, sized()) }
        places.addView(button(R.drawable.ic_home, Places.label(context, Places.HOME)) { go("nav:${Places.HOME}") }, sized())
        places.addView(button(R.drawable.ic_work, Places.label(context, Places.WORK)) { go("nav:${Places.WORK}") }, sized())
        listOf(eventButton, fuelButton, parkingButton).forEach { places.addView(it, sized()) }
        fun corner(v: View, gravity: Int) = addView(v, LayoutParams(WRAP, WRAP, gravity).apply { dp(12).let { setMargins(it, it, it, it) } })
        corner(turnCard, Gravity.TOP or Gravity.LEFT)
        corner(speedCard, Gravity.BOTTOM or Gravity.LEFT)
        corner(side, Gravity.TOP or Gravity.RIGHT)
        corner(places, Gravity.BOTTOM or Gravity.RIGHT)
        corner(placesButton, Gravity.BOTTOM or Gravity.RIGHT)
        placesButton.layoutParams = (placesButton.layoutParams as LayoutParams).apply { width = dp(BUTTON_DP); height = dp(BUTTON_DP) }
        corner(nearby, Gravity.BOTTOM or Gravity.RIGHT)
        addView(notice, LayoutParams(WRAP, WRAP, Gravity.CENTER).apply { dp(24).let { setMargins(it, it, it, it) } })
        addView(theme.textView(context, 9f, theme.muted).apply { text = MapScene.ATTRIBUTION; maxLines = 1; setShadowLayer(3f, 0f, 0f, tones.land) },
            LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        corner(streetCard, Gravity.BOTTOM or Gravity.LEFT)
        modeIcon()
        arrange()
    }

    // ---- Vida ----

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.post(tick)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        compact = w < dp(430)
        val short = h < dp(330)
        turnText.maxLines = if (short) 1 else 2
        turnText.maxWidth = (w - dp(if (compact) 180 else 250)).coerceIn(dp(80), dp(300))
        turnSub.maxWidth = turnText.maxWidth
        post { arrange() }
    }

    override fun back(): Boolean {
        if (kind != null) { hidePlaces(); return true }
        if (placesOpen) { placesOpen = false; arrange(); return true }
        return false
    }

    private fun toggleMode() {
        if (scene.following) { headingUpChosen = !headingUpChosen; scene.headingUp = headingUpChosen }
        scene.follow()
    }

    private fun modeIcon() {
        val following = scene.following
        modeButton.setIcon(if (scene.headingUp || !following) R.drawable.ic_navigation else R.drawable.ic_explore, dp(26), if (following) theme.fg else tones.accent)
        modeButton.contentDescription = context.tr(if (!following) R.string.car_map_center else if (scene.headingUp) R.string.car_map_north else R.string.car_map_heading)
    }

    // ---- Lo que cambia cada segundo ----

    private fun refresh() {
        val state = scene.waiting()
        notice.visibility = if (state == null) GONE else VISIBLE
        state?.let { notice.text = context.tr(it) }
        speedCard.visibility = if (state != null) GONE else VISIBLE
        speedText.text = Math.round(scene.speed * 3.6).toString()
        val event = eventAddress() != null
        if (event != (eventButton.visibility == VISIBLE)) eventButton.visibility = if (event) VISIBLE else GONE
        refreshTurn()
        refreshStreet()
        if (kind != null) list()
    }

    /** Abajo, junto a la velocidad; si los destinos no dejan lugar, encima de ella. */
    private fun refreshStreet() {
        val placesWidth = when {
            places.visibility == VISIBLE -> dp(12) + (0 until places.childCount).count { places.getChildAt(it).visibility == VISIBLE } * dp(BUTTON_DP + 6)
            placesButton.visibility == VISIBLE -> dp(BUTTON_DP)
            else -> 0
        }
        val beside = dp(12) + maxOf(speedCard.width, dp(84)) + dp(8)
        val room = width - beside - placesWidth - dp(24)
        val raised = room < dp(260)
        // En un lado bajo, encima de la velocidad taparía el giro o el auto.
        val name = scene.street?.takeIf { kind == null && !(raised && (height < dp(330) || (compact && placesOpen))) }
        streetCard.visibility = if (name == null) GONE else VISIBLE
        if (name == null) { scene.bottomInset = 0; return }
        street.text = name
        // Encima, sin llegar a los botones de la derecha.
        street.maxWidth = (if (raised) width - dp(24 + BUTTON_DP + 18) else room) - dp(24)
        val strip = scene.doors
        doors.visibility = if (strip == null) GONE else VISIBLE
        strip?.let { doors.text = MapScene.doorsText(it, theme, around = true) }
        val left = if (raised) dp(12) else beside
        val bottom = if (raised) dp(12) + maxOf(speedCard.height, dp(BUTTON_DP + 18)) + dp(8) else dp(12)
        val params = streetCard.layoutParams as LayoutParams
        if (params.leftMargin != left || params.bottomMargin != bottom) {
            params.leftMargin = left; params.bottomMargin = bottom
            streetCard.layoutParams = params
        }
        // Con lugar para los números aunque no se sepan: si no, el mapa subiría y bajaría con cada calle.
        scene.bottomInset = bottom + dp(76)
    }

    private fun refreshTurn() {
        // En el lugar de los widgets, el inicio ya muestra el giro en su barra de abajo.
        val turn = CarNavigation.current?.takeIf { it.hasTurns && host.framed }
        if (turn == shownTurn) return
        shownTurn = turn
        turnCard.visibility = if (turn == null) GONE else VISIBLE
        if (turn == null) return
        val icon = turn.icon?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
        if (icon != null && (turn.iconTint || turn.pkg == Places.MAPS)) icon.mutate().setTint(theme.fg)
        turnIcon.setImageDrawable(icon)
        turnIcon.visibility = if (icon == null) GONE else VISIBLE
        turnDistance.text = turn.distance
        turnDistance.visibility = if (turn.distance.isEmpty()) GONE else VISIBLE
        turnText.text = turn.maneuver.ifEmpty { turn.title.ifEmpty { turn.text } }
        turnSub.text = turn.sub
        turnSub.visibility = if (turn.sub.isEmpty()) GONE else VISIBLE
    }

    // ---- Destinos ----

    private fun arrange() {
        val listing = kind != null
        nearby.visibility = if (listing) VISIBLE else GONE
        placesButton.visibility = if (compact && !placesOpen && !listing) VISIBLE else GONE
        places.visibility = if ((!compact || placesOpen) && !listing) VISIBLE else GONE
        // Con la lista o los destinos abiertos en un lado angosto, la velocidad quedaría debajo.
        zoomButtons.forEach { it.visibility = if (listing) GONE else VISIBLE } // la lista llega hasta ahí
        speedCard.alpha = if (compact && (listing || placesOpen)) 0f else 1f
        refreshStreet()
        nearby.layoutParams = (nearby.layoutParams as LayoutParams).apply { width = (this@MapPanel.width - dp(24)).coerceIn(dp(200), dp(340)) }
    }

    private fun go(mode: String) {
        placesOpen = false
        arrange()
        host.navigate(mode)
    }

    private fun eventAddress() = CarEvents.upcoming(context, 1).firstOrNull()?.takeIf { it.location.isNotBlank() }

    private fun goToEvent() { eventAddress()?.let { go("navto:${it.location.replace('\n', ' ')}\n${it.title}") } }

    private fun show(what: String) {
        kind = what
        listed = null
        placesOpen = false
        // Se ve más alrededor; más lejos que 14 el mapa no trae los lugares.
        scene.fixedZoom = 14.2 to 14.0
        pins(what)
        scene.follow()
        list()
        arrange()
    }

    private fun hidePlaces() {
        kind = null
        listed = null
        scene.style?.removeLayer(MapStyle.POI)
        scene.fixedZoom = null
        scene.follow()
        arrange()
    }

    /**
     * Muchas cocheras del mapa son privadas o la calle misma: se muestran solo las que tienen nombre. Entre los grifos
     * vienen los cargadores eléctricos, que no lo son.
     */
    private fun filter(what: String): Expression {
        val isKind = Expression.eq(Expression.get("class"), what)
        return if (what == MapStyle.PARKING) Expression.all(isKind, Expression.has("name")) else Expression.all(isKind, Expression.eq(Expression.get("subclass"), what))
    }

    private fun pins(what: String) {
        val s = scene.style ?: return
        s.removeLayer(MapStyle.POI)
        s.addLayer(CircleLayer(MapStyle.POI, MapStyle.SOURCE).apply {
            sourceLayer = "poi"
            setFilter(filter(what))
            setProperties(PropertyFactory.circleRadius(9f), PropertyFactory.circleColor(MapStyle.hex(tones.label)),
                PropertyFactory.circleStrokeWidth(3f), PropertyFactory.circleStrokeColor(MapStyle.hex(tones.land)))
        })
    }

    private fun list() {
        val what = kind ?: return
        val at = scene.shown
        // Entre una búsqueda y otra solo cambian las distancias: si las filas se rehicieran, se perdería un toque.
        val now = android.os.SystemClock.elapsedRealtime()
        if (at != null && !listed.isNullOrEmpty() && (now - listedAt < LIST_MS || rows.any { it.first.isPressed })) {
            listed?.zip(rows) { (place, _), (_, text) -> text.text = distanceText(MapMath.distance(at, place.at)) }
            return
        }
        val source = scene.style?.getSourceAs<VectorSource>(MapStyle.SOURCE)
        val found = if (at == null || source == null) null else {
            val all = source.querySourceFeatures(arrayOf("poi"), filter(what)).mapNotNull { f ->
                (f.geometry() as? GeoPoint)?.let { MapMath.Place(f.getStringProperty("name").orEmpty(), MapMath.Point(it.latitude(), it.longitude())) }
            }
            MapMath.nearest(all, at, if (height < dp(330)) 3 else 4)
        }
        if (found != null && found == listed) return
        listed = found
        listedAt = now
        rows.clear()
        nearby.removeAllViews()
        nearby.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(theme.textView(context, 17f, theme.fg, true).apply {
                text = context.tr(if (what == MapStyle.FUEL) R.string.car_map_fuel else R.string.car_map_parking); maxLines = 1
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(button(R.drawable.ic_close, context.tr(R.string.car_close)) { hidePlaces() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        })
        if (found.isNullOrEmpty()) nearby.addView(theme.textView(context, 16f, theme.muted).apply {
            text = context.tr(R.string.car_map_none_near); setPadding(0, dp(8), 0, dp(8))
        }) else found.forEach { (place, meters) -> nearby.addView(placeRow(what, place, meters), LinearLayout.LayoutParams(MATCH, dp(54)).apply { topMargin = dp(6) }) }
    }

    private fun placeRow(what: String, place: MapMath.Place, meters: Double) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, dp(14), 0)
        background = GradientDrawable().apply { setColor(buttonColor()); cornerRadius = dp(14) * theme.cornerScale }
        val name = place.name.ifEmpty { context.tr(if (what == MapStyle.FUEL) R.string.car_map_fuel_one else R.string.car_map_parking_one) }
        addView(theme.textView(context, 17f, theme.fg, true).apply { text = name; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, WRAP, 1f))
        val distance = theme.textView(context, 16f, theme.muted).apply { text = distanceText(meters); maxLines = 1 }
        rows += this to distance
        addView(distance,
            LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(10) })
        setOnClickListener {
            hidePlaces()
            go(String.format(java.util.Locale.US, "navto:%.6f,%.6f\n%s", place.at.lat, place.at.lon, name.replace('\n', ' ')))
        }
    }

    private fun distanceText(meters: Double): String {
        val (value, km) = MapMath.rounded(meters)
        val format = java.text.NumberFormat.getInstance(AppLocale.resources(context).configuration.locales[0]).apply { maximumFractionDigits = 1 }
        return context.tr(if (km) R.string.car_map_km else R.string.car_map_m, format.format(value))
    }

    // ---- Piezas ----

    private fun buttonColor() = MapStyle.mix(plateColor(), MapStyle.over(theme.fg, tones.land), 0.12f)

    private fun plateColor() = MapStyle.over(theme.card, tones.land)

    private fun plateBackground() = GradientDrawable().apply {
        setColor((plateColor() and 0xFFFFFF) or (0xE8 shl 24))
        cornerRadius = dp(18) * theme.cornerScale
        setStroke(dp(1), (theme.fg and 0xFFFFFF) or (0x26 shl 24))
    }

    private fun plate(direction: Int) = LinearLayout(context).apply {
        orientation = direction
        gravity = Gravity.CENTER_VERTICAL
        background = plateBackground()
        isClickable = true // un toque en la tarjeta no mueve el mapa
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun button(icon: Int, label: String, onClick: () -> Unit) = View(context).apply {
        setIcon(icon, dp(26), theme.fg)
        contentDescription = label
        background = GradientDrawable().apply { setColor(buttonColor()); cornerRadius = dp(14) * theme.cornerScale }
        setOnClickListener { onClick() }
    }

    private fun sized() = LinearLayout.LayoutParams(dp(BUTTON_DP), dp(BUTTON_DP)).apply { dp(3).let { setMargins(it, it, it, it) } }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MATCH = LayoutParams.MATCH_PARENT
        private const val WRAP = LayoutParams.WRAP_CONTENT
        private const val BUTTON_DP = 54
        private const val LIST_MS = 10_000L

        private var headingUpChosen = true

        /** Permiso de ubicación, en la fila de la Headapp en el teléfono. */
        val setting = HeadAppSetting(
            R.drawable.ic_location_on, R.string.phone_map_location,
            value = { it.tr(if (CarMotion.allowed(it)) R.string.phone_map_location_on else R.string.phone_map_location_off) },
            change = ::askLocation,
        )

        private fun askLocation(activity: Activity, @Suppress("UNUSED_PARAMETER") done: () -> Unit) {
            // La pantalla se refresca al volver del permiso (onResume).
            val asked = activity.getSharedPreferences("map", Context.MODE_PRIVATE)
            val canAsk = !asked.getBoolean("asked", false) || activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
            if (!CarMotion.allowed(activity) && canAsk) {
                asked.edit().putBoolean("asked", true).apply()
                activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
            } else activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
        }
    }
}
