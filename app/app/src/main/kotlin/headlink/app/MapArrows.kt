package headlink.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * El sentido de las calles pintado sobre ellas (ADR 0022), como las flechas de turbo de un videojuego: están fijas y se
 * encienden en orden ([MapMath.arrows]). Cada turno es una capa y solo cambia su transparencia: el mapa no rehace nada.
 */
class MapArrows(private val context: Context, private val tones: MapStyle.Palette) {
    private val handler = Handler(Looper.getMainLooper())
    private var source: GeoJsonSource? = null
    private var lit = emptyList<SymbolLayer>()
    private var shown = emptyList<MapMath.Arrow>()
    private var step = 0
    private var movedAt = 0L

    private val wave = object : Runnable {
        override fun run() {
            // Estacionado, quedan quietas: moverlas obliga a redibujar el mapa.
            val resting = SystemClock.uptimeMillis() - movedAt > REST_MS
            lit.forEachIndexed { i, layer -> layer.setProperties(PropertyFactory.iconOpacity(if (resting) 0.8f else if (i == step) 1f else 0.35f)) }
            step = (step + 1) % (STEPS + 1) // un turno con todas apagadas separa una pasada de la otra
            handler.postDelayed(this, if (resting) 1000 else STEP_MS)
        }
    }

    fun start() {
        movedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(wave)
        handler.post(wave)
    }

    fun stop() = handler.removeCallbacks(wave)

    fun attach(style: Style) {
        style.addImage(ICON, icon())
        val source = GeoJsonSource(SOURCE)
        style.addSource(source)
        var below = MapStyle.ARROWS_ABOVE
        val layers = (-1 until STEPS).map { step ->
            val big = if (step < 0) 1.1f else 1.5f
            SymbolLayer("$SOURCE$step", SOURCE).withFilter(Expression.eq(Expression.get("step"), Expression.literal(step))).withProperties(
                PropertyFactory.iconImage(ICON),
                PropertyFactory.iconRotate(Expression.get("bearing")),
                // Acostadas sobre la calle.
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconSize(Expression.interpolate(Expression.exponential(1.6f), Expression.zoom(),
                    Expression.stop(15, 0.5f * big), Expression.stop(17, big), Expression.stop(19, 2f * big))),
                PropertyFactory.iconOpacity(if (step < 0) 0.5f else 0.35f),
            ).apply {
                minZoom = MapStyle.ARROWS_ZOOM.toFloat()
                iconOpacityTransition = TransitionOptions(STEP_MS, 0)
                style.addLayerAbove(this, below)
                below = id
            }
        }
        lit = layers.drop(1)
        this.source = source
        shown = emptyList()
    }

    fun detach() {
        source = null
        lit = emptyList()
    }

    fun show(arrows: List<MapMath.Arrow>, moving: Boolean) {
        if (moving) movedAt = SystemClock.uptimeMillis()
        val source = source ?: return
        if (arrows == shown) return
        shown = arrows
        source.setGeoJson(FeatureCollection.fromFeatures(arrows.map {
            Feature.fromGeometry(Point.fromLngLat(it.at.lon, it.at.lat)).apply {
                addNumberProperty("bearing", it.bearing)
                addNumberProperty("step", it.step)
            }
        }))
    }

    /** Una punta de flecha hacia el norte, del color del texto y con borde del fondo: con el acento se perdería en las calles, que ya lo llevan. */
    private fun icon(): Bitmap {
        val metrics = context.resources.displayMetrics
        val size = SIZE_DP * metrics.density
        val bitmap = Bitmap.createBitmap(size.toInt(), size.toInt(), Bitmap.Config.ARGB_8888).apply { density = metrics.densityDpi }
        val chevron = Path().apply { moveTo(size * 0.2f, size * 0.66f); lineTo(size * 0.5f, size * 0.34f); lineTo(size * 0.8f, size * 0.66f) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        Canvas(bitmap).run {
            drawPath(chevron, paint.apply { color = tones.land; strokeWidth = size * 0.32f })
            drawPath(chevron, paint.apply { color = tones.label; strokeWidth = size * 0.17f })
        }
        return bitmap
    }

    private companion object {
        const val SOURCE = "arrows"
        const val ICON = "arrow"
        const val STEPS = 3
        const val STEP_MS = 180L
        const val REST_MS = 30_000L
        const val SIZE_DP = 18
    }
}
