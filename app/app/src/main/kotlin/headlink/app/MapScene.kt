package headlink.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point as GeoPoint
import java.util.concurrent.Executors

/**
 * El mapa que sigue al auto (ADR 0022), sin nada encima: lo comparten la Headapp ([MapPanel]) y el widget del inicio
 * ([MapWidget]). Con [inclined] se ve en 3D: inclinado, con edificios y el fondo perdiéndose a lo lejos.
 *
 * Trabaja solo mientras se ve: tapado por una app no pide la ubicación ni dibuja.
 */
@SuppressLint("ViewConstructor")
class MapScene(context: Context, private val theme: HomeTheme, private val inclined: Boolean, private val touchable: Boolean) : FrameLayout(context) {

    val tones = MapStyle.palette(theme)
    private val handler = Handler(Looper.getMainLooper())
    private val position = MapPosition(context, ::onFix)

    private var mapView: MapView? = null
    private var map: MapLibreMap? = null
    var style: Style? = null
        private set
    /** El estilo está listo (también al volver a abrirse). */
    var onStyle: (() -> Unit)? = null
    /** Dejó de seguir al auto o volvió a seguirlo. */
    var onFollowing: (() -> Unit)? = null
    /** Tocaron el mapa; `true` si se usó. */
    var onTap: (() -> Boolean)? = null

    /** Dónde se dibuja el auto ahora: entre la última posición y la que se calcula para el próximo segundo. */
    var shown: MapMath.Point? = null
        private set
    var speed = 0.0
        private set
    /** La calle por la que va, o `null`. */
    var street: String? = null
        private set
    /** Por qué número de [street] va, o `null` si no hay con qué calcularlo. */
    var doors: MapDoors.Strip? = null
        private set
    private var streetDoors = emptyList<MapDoors.Door>()
    private var doorsOf: String? = null
    private var doorsFrom: MapMath.Point? = null
    private var doorsAt = 0L
    /** Lo que ocupan abajo los letreros, en píxeles: el auto se dibuja más arriba. */
    var bottomInset = 0
        set(value) { if (field != value) { field = value; camera() } }
    private var unnamed = 0
    private var bearing = 0.0
    private var zoom = 16.5
    private var targetZoom = 16.5
    private var glide: ValueAnimator? = null

    /** Lo que se acercó o alejó con los botones, sobre lo que pide la velocidad. */
    var zoomBy = 0.0
        private set
    /** Acercamiento fijo en lugar del que pide la velocidad, y el mínimo mientras dure (`null` = no hay). */
    var fixedZoom: Pair<Double, Double>? = null
        set(value) { field = value; zoomBy = 0.0; camera() }
    var headingUp = true
        set(value) { field = value; camera() }
    var following = true
        private set

    /** Hacia dónde se puede ir por cada calle. */
    private val arrows = MapArrows(context, tones)

    private val mapHolder = FrameLayout(context)
    private val car = ImageView(context).apply {
        setImageResource(R.drawable.ic_navigation)
        setColorFilter(tones.onAccent)
        dp(if (inclined) 8 else 10).let { setPadding(it, it, it, it) }
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(tones.accent); setStroke(dp(3), tones.onAccent) }
        // Acostado sobre la calle, como el mapa.
        if (inclined) { rotationX = CAR_TILT; cameraDistance = 8000 * resources.displayMetrics.density }
        visibility = GONE
    }

    init {
        setBackgroundColor(tones.land)
        layoutDirection = LAYOUT_DIRECTION_LTR // coordenadas de la pantalla: nada se invierte en árabe
        addView(mapHolder, LayoutParams(MATCH, MATCH))
        if (inclined) addView(View(context).apply {
            // Lo lejano se funde con el fondo: da profundidad y tapa el detalle ilegible.
            val clear = tones.land and 0xFFFFFF
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(clear or (0xE0 shl 24), clear or (0x60 shl 24), clear, clear))
        }, LayoutParams(MATCH, MATCH))
        addView(car, LayoutParams(dp(CAR_DP), dp(CAR_DP)))
    }

    // ---- Vida ----

    private val closeMap = Runnable { release() }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == working) return
        working = isVisible
        handler.removeCallbacks(closeMap)
        if (isVisible) {
            if (mapView == null) open() else mapView?.run { onStart(); onResume() }
            position.start()
            arrows.start()
        } else {
            position.stop()
            arrows.stop()
            glide?.cancel()
            mapView?.run { onPause(); onStop() }
            handler.postDelayed(closeMap, KEEP_HIDDEN_MS)
        }
    }

    private var working = false

    /** Un cambio de tamaño la quita y la pone de nuevo: el mapa se suelta solo si no vuelve enseguida. */
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacksAndMessages(null)
        arrows.stop()
        handler.postDelayed(closeMap, KEEP_DETACHED_MS)
    }

    private fun open() {
        MapLibre.getInstance(context.applicationContext)
        countData(context.applicationContext)
        // TextureView: el mapa se recorta y se mueve con la pantalla, y así llega al video del auto.
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true).foregroundLoadColor(tones.land)
            .compassEnabled(false).logoEnabled(false).attributionEnabled(false).rotateGesturesEnabled(false).tiltGesturesEnabled(false)
        last?.let { options.camera(CameraPosition.Builder().target(it.latLng()).zoom(zoom).build()) }
        val view = MapView(context, options)
        mapView = view
        mapHolder.addView(view, LayoutParams(MATCH, MATCH))
        view.onCreate(null)
        view.setMaximumFps(FPS)
        view.addOnDidFailLoadingMapListener { SessionLog.log("Mapa: no se pudo cargar ($it)") }
        view.onStart()
        view.onResume()
        view.getMapAsync { m ->
            if (mapView !== view) return@getMapAsync
            map = m
            m.setMaxZoomPreference(19.0)
            if (!touchable) m.uiSettings.setAllGesturesEnabled(false)
            m.addOnCameraMoveStartedListener { reason -> if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) leave() }
            m.addOnCameraMoveListener { if (!following) placeCar() }
            m.addOnMapClickListener { onTap?.invoke() ?: false }
            m.setStyle(Style.Builder().fromJson(MapStyle.json(tones, AppLocale.resources(context).configuration.locales[0].language, inclined))) {
                style = it
                arrows.attach(it)
                onStyle?.invoke()
            }
            camera()
        }
    }

    private fun release() {
        val view = mapView ?: return
        mapView = null
        map = null
        style = null
        arrows.detach()
        mapHolder.removeAllViews()
        view.onDestroy()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { camera() }
    }

    // ---- Seguir al auto ----

    private fun onFix(fix: MapPosition.Fix) {
        last = fix.at
        speed = fix.mps
        val from = shown
        paintArrows(fix)
        val (target, toBearing) = next(fix)
        val fromBearing = bearing
        val fromZoom = zoom
        val toZoom = MapMath.zoomFor(fix.mps * 3.6, targetZoom).also { targetZoom = it }
        glide?.cancel()
        if (from == null || MapMath.distance(from, target) > 500) {
            shown = target; bearing = toBearing; zoom = toZoom
            return moved()
        }
        if (MapMath.distance(from, target) < 1.5 && fromZoom == toZoom && fix.bearing == null) return // detenido: nada que redibujar
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MapPosition.PERIOD_MS + 100
            interpolator = LinearInterpolator()
            var frame = 0L
            addUpdateListener {
                // Al ritmo del video del auto: dibujar más seguido solo gastaría batería.
                if (it.currentPlayTime - frame < 1000 / FPS - 4 && it.animatedFraction < 1f) return@addUpdateListener
                frame = it.currentPlayTime
                val t = it.animatedFraction.toDouble()
                shown = MapMath.between(from, target, t)
                bearing = MapMath.turn(fromBearing, toBearing, t)
                zoom = fromZoom + (toZoom - fromZoom) * t
                moved()
            }
            start()
        }
    }

    /**
     * Dónde estará en un segundo, cuando llegue la próxima posición (si no, se dibujaría siempre atrasado), y hacia dónde
     * mira. Si va por una calle, sobre ella.
     */
    private fun next(fix: MapPosition.Fix): Pair<MapMath.Point, Double> {
        // Detenido, el GPS baila: se queda donde estaba, salvo que se haya alejado de verdad.
        val heading = fix.bearing ?: return shown?.takeIf { MapMath.distance(it, fix.at) < STILL_M }.let { (it ?: fix.at) to bearing }
        val step = fix.mps * MapPosition.PERIOD_MS / 1000
        val road = MapMath.onRoad(fix.at, heading, roads(fix.at, SNAP_M + step, MapStyle.ROADS), SNAP_M)
        val name = MapMath.onRoad(road?.at ?: fix.at, road?.bearing ?: heading, roads(fix.at, SNAP_M, listOf(MapStyle.ROAD_NAMES)), SNAP_M)?.road?.name
        // Los cruces no tienen nombre: el anterior dura unos segundos.
        if (name != null) { street = name; unnamed = 0 } else if (++unnamed > 4) street = null
        doors = street?.let { doorNumbers(it, road?.at ?: fix.at, road?.bearing ?: heading) }
        if (road == null) return MapMath.ahead(fix.at, heading, step) to heading
        val straight = MapMath.ahead(road.at, road.bearing, step)
        val curve = MapMath.onRoad(straight, road.bearing, roads(straight, SNAP_M, MapStyle.ROADS), SNAP_M / 2)
        return (curve?.at ?: straight) to (curve?.bearing ?: road.bearing)
    }

    /** Las puertas se buscan al cambiar de calle o avanzar: recorrer todas las del mapa cada segundo sería un desperdicio. */
    private fun doorNumbers(name: String, at: MapMath.Point, heading: Double): MapDoors.Strip? {
        val now = SystemClock.elapsedRealtime()
        val moved = doorsFrom?.let { MapMath.distance(it, at) > DOORS_AGAIN_M } ?: true
        // Sin ninguna, quizá el mapa aún está bajando.
        if (name != doorsOf || moved || (streetDoors.isEmpty() && now - doorsAt > DOORS_RETRY_MS)) {
            if (name != doorsOf) streetDoors = emptyList()
            doorsOf = name; doorsFrom = at; doorsAt = now
            findDoors(name, at)
        }
        return MapDoors.strip(at, heading, streetDoors)
    }

    /** Al mapa solo se le puede preguntar desde aquí, en dos turnos; las cuentas van aparte, para no detener el dibujo. */
    private fun findDoors(name: String, at: MapMath.Point) {
        val numbers = style?.getSourceAs<VectorSource>(MapStyle.SOURCE)?.querySourceFeatures(arrayOf("housenumber"), null)
        if (numbers.isNullOrEmpty()) { streetDoors = emptyList(); return }
        handler.post {
            val named = style?.getSourceAs<VectorSource>(MapStyle.SOURCE)?.querySourceFeatures(arrayOf("transportation_name"), Expression.has("name")) ?: return@post
            doorWork.execute {
                val own = doorsOn(name, at, numbers, named)
                handler.post { if (doorsOf == name) streetDoors = own }
            }
        }
    }

    private fun doorsOn(name: String, at: MapMath.Point, numbers: List<Feature>, named: List<Feature>): List<MapDoors.Door> {
        val reach = MapDoors.REACH_M + DOORS_AGAIN_M
        val found = numbers.mapNotNull { f ->
            val p = (f.geometry() as? GeoPoint)?.let { MapMath.Point(it.latitude(), it.longitude()) } ?: return@mapNotNull null
            if (MapMath.distance(at, p) > reach || !f.hasProperty("housenumber")) return@mapNotNull null
            MapDoors.number(f.getStringProperty("housenumber"))?.let { MapDoors.Door(it, p) }
        }
        val corners = listOf(0.0, 90.0, 180.0, 270.0).map { MapMath.ahead(at, it, reach + 50) }
        val lats = corners.minOf { it.lat }..corners.maxOf { it.lat }
        val lons = corners.minOf { it.lon }..corners.maxOf { it.lon }
        val roads = named.flatMap(::roadsOf).filter { r ->
            r.points.minOf { it.lat } <= lats.endInclusive && r.points.maxOf { it.lat } >= lats.start &&
                r.points.minOf { it.lon } <= lons.endInclusive && r.points.maxOf { it.lon } >= lons.start
        }
        return MapDoors.of(name, found, roads)
    }

    private fun paintArrows(fix: MapPosition.Fix) {
        val m = map ?: return
        if (style == null) return
        val roads = if (m.cameraPosition.zoom < MapStyle.ARROWS_ZOOM) emptyList()
            else roads(RectF(0f, 0f, width.toFloat(), height.toFloat()), MapStyle.ROADS) { it.getStringProperty("class") !in MapStyle.YARDS }
        arrows.show(MapMath.arrows(roads, shown ?: fix.at, bearing, if (inclined) ARROWS_M else ARROWS_FLAT_M), moving = fix.bearing != null)
    }

    /** Las calles que el mapa tiene dibujadas a unos [meters] de [at]. */
    private fun roads(at: MapMath.Point, meters: Double, layers: List<String>): List<MapMath.Road> {
        val m = map ?: return emptyList()
        val corners = listOf(0.0, 90.0, 180.0, 270.0).map { m.projection.toScreenLocation(MapMath.ahead(at, it, meters).latLng()) }
        val box = RectF(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
        return roads(box, layers)
    }

    private fun roads(box: RectF, layers: List<String>, only: (Feature) -> Boolean = { true }): List<MapMath.Road> {
        val m = map ?: return emptyList()
        if (style == null) return emptyList()
        return m.queryRenderedFeatures(box, *layers.toTypedArray()).filter(only).flatMap(::roadsOf)
    }

    private fun roadsOf(f: Feature): List<MapMath.Road> {
        val lines = when (val g = f.geometry()) {
            is LineString -> listOf(g.coordinates())
            is MultiLineString -> g.coordinates()
            else -> emptyList()
        }
        val oneway = if (f.hasProperty("oneway")) f.getNumberProperty("oneway").toInt() else 0
        val name = if (f.hasProperty("name")) f.getStringProperty("name") else null
        val level = listOf("brunnel", "layer").joinToString { if (f.hasProperty(it)) f.getProperty(it).asString else "" }
        return lines.filter { it.size > 1 }.map { line -> MapMath.Road(line.map { MapMath.Point(it.latitude(), it.longitude()) }, oneway, name, level) }
    }

    private fun moved() {
        if (following) camera() else placeCar()
    }

    private fun carHeight(): Float {
        val wanted = if (inclined) 0.74f else if (headingUp) 0.65f else 0.5f
        if (bottomInset == 0 || height == 0) return wanted
        return minOf(wanted, 1 - (bottomInset + dp(CAR_DP / 2 + 8)) / height.toFloat()).coerceAtLeast(0.5f)
    }

    private fun camera() {
        val m = map ?: return
        val at = shown ?: return
        if (!following || height == 0) return placeCar()
        // Yendo hacia arriba, el auto va más abajo: se ve más de lo que viene.
        m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(at.latLng())
            .zoom(shownZoom()).bearing(if (headingUp) bearing else 0.0).tilt(if (inclined) TILT else 0.0)
            .padding(0.0, height * (2.0 * carHeight() - 1), 0.0, 0.0).build()))
        placeCar()
    }

    private fun shownZoom(): Double {
        val fixed = fixedZoom
        return ((fixed?.first ?: zoom) + zoomBy + (if (inclined) 0.4 else 0.0)).coerceIn(fixed?.second ?: 4.0, 19.0)
    }

    private fun placeCar() {
        val at = shown
        val m = map
        car.visibility = if (at != null && m != null) VISIBLE else GONE
        if (at == null || m == null) return
        val p = if (following) PointF(width / 2f, height * carHeight()) else m.projection.toScreenLocation(at.latLng())
        car.translationX = p.x - car.layoutParams.width / 2f
        car.translationY = p.y - car.layoutParams.height / 2f
        car.rotation = (bearing - m.cameraPosition.bearing).toFloat()
    }

    /** Se movió el mapa con el dedo: deja de seguir al auto y vuelve solo, para no tener que tocarlo manejando. */
    private fun leave() {
        following = false
        onFollowing?.invoke()
        handler.removeCallbacks(comeBack)
        handler.postDelayed(comeBack, COME_BACK_MS)
    }

    private val comeBack = Runnable { follow() }

    fun follow() {
        handler.removeCallbacks(comeBack)
        following = true
        onFollowing?.invoke()
        camera()
    }

    fun zoomBy(by: Double) {
        val m = map ?: return
        if (following) { zoomBy = (zoomBy + by).coerceIn(-6.0, 3.0); camera() }
        else { m.animateCamera(CameraUpdateFactory.zoomBy(by), 200); leave() }
    }

    fun waiting() = MapPosition.waiting(context, shown != null)

    private fun MapMath.Point.latLng() = LatLng(lat, lon)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MATCH = LayoutParams.MATCH_PARENT
        private const val CAR_DP = 48
        private const val CAR_TILT = 48f
        /** Casi el máximo de MapLibre (60): más, y se vería el borde del mapa. */
        private const val TILT = 57.0
        /** El video del auto va a 30. */
        private const val FPS = 30
        /** Más lejos que esto de una calle, el auto no va por ella. */
        private const val SNAP_M = 18.0
        private const val STILL_M = 15.0
        /** Más allá, las flechas de las calles ya no se distinguen. */
        private const val ARROWS_M = 320.0
        /** Desde arriba se distinguen todas: hasta el borde de la pantalla. */
        private const val ARROWS_FLAT_M = 550.0
        private const val DOORS_AGAIN_M = 150.0
        private const val DOORS_RETRY_MS = 4000L
        private const val COME_BACK_MS = 10_000L
        private const val KEEP_HIDDEN_MS = 30_000L
        private const val KEEP_DETACHED_MS = 500L

        /** Obligatorio por las licencias de los datos (ODbL y OpenMapTiles). */
        const val ATTRIBUTION = "© OpenStreetMap · OpenMapTiles"

        /** «4520 › ≈ 4540 › 4560»: atrás, aquí (en grande) y adelante; sin [around], solo aquí. */
        fun doorsText(strip: MapDoors.Strip, theme: HomeTheme, around: Boolean): CharSequence = SpannableStringBuilder().apply {
            if (around) strip.behind?.let { append("$it  ›  ") }
            val from = length
            append("≈ ${strip.here}")
            setSpan(ForegroundColorSpan(theme.fg), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(1.25f), from, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (around) strip.ahead?.let { append("  ›  $it") }
        }

        private val doorWork = Executors.newSingleThreadExecutor()

        private var counting = false

        /** El mapa baja por aquí todo lo suyo: calles, letras y estilo. Lo que ya tenía guardado no pasa por la red. */
        private fun countData(app: Context) {
            if (counting) return
            counting = true
            HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder()
                .dispatcher(Dispatcher().apply { maxRequestsPerHost = 20 }) // como el de MapLibre
                .eventListener(object : EventListener() {
                    override fun responseBodyEnd(call: Call, byteCount: Long) = DataUsage.add(app, HeadApp.MAP, byteCount)
                }).build())
        }

        /** Solo en memoria: al volver al mapa se empieza donde estaba. */
        private var last: MapMath.Point? = null
    }
}
