package headlink.app

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Cuentas de la Headapp «Mapa» (ADR 0022), sin Android. Ángulos en grados, distancias en metros. */
object MapMath {
    data class Point(val lat: Double, val lon: Double)

    /** Un grifo o una cochera del mapa. */
    data class Place(val name: String, val at: Point)

    private const val EARTH_M = 6_371_000.0

    fun distance(a: Point, b: Point): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).let { it * it } + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** El punto a [meters] de [from] hacia [bearing] (0 = norte, 90 = este). */
    fun ahead(from: Point, bearing: Double, meters: Double): Point {
        val d = meters / EARTH_M
        val b = Math.toRadians(bearing)
        val lat = Math.toRadians(from.lat)
        val lat2 = asin(sin(lat) * cos(d) + cos(lat) * sin(d) * cos(b))
        val lon2 = Math.toRadians(from.lon) + atan2(sin(b) * sin(d) * cos(lat), cos(d) - sin(lat) * sin(lat2))
        return Point(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    /** De [a] hacia [b]: 0 = norte, 90 = este. */
    fun bearing(a: Point, b: Point): Double {
        val dLon = Math.toRadians(b.lon - a.lon)
        val (la, lb) = Math.toRadians(a.lat) to Math.toRadians(b.lat)
        val deg = Math.toDegrees(atan2(sin(dLon) * cos(lb), cos(la) * sin(lb) - sin(la) * cos(lb) * cos(dLon)))
        return (deg + 360) % 360
    }

    /** Dónde se está y hacia dónde se va tras [meters] por [route]; `null` si ya se pasó del final. */
    fun along(route: List<Point>, meters: Double): Pair<Point, Double>? {
        var left = meters
        for ((a, b) in route.zipWithNext()) {
            val d = distance(a, b)
            if (d > 0 && left <= d) return between(a, b, left / d) to bearing(a, b)
            left -= d
        }
        return null
    }

    fun between(a: Point, b: Point, t: Double) = Point(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)

    /** Gira de [a] a [b] por el lado corto (de 350° a 10° pasa por el norte). */
    fun turn(a: Double, b: Double, t: Double): Double {
        val delta = ((b - a) % 360 + 540) % 360 - 180
        return ((a + delta * t) % 360 + 360) % 360
    }

    /** Una calle del mapa. [oneway]: 1 en el sentido de sus puntos, -1 al revés, 0 en los dos. [level]: puente, túnel o a nivel. */
    class Road(val points: List<Point>, val oneway: Int = 0, val name: String? = null, val level: String = "")

    /** El auto sobre una calle: dónde, hacia dónde va ella y a cuántos metros estaba. */
    class OnRoad(val at: Point, val bearing: Double, val off: Double, val road: Road)

    /**
     * La calle por la que va el auto en [at] hacia [bearing]: la más cercana y mejor alineada, a [max] metros como mucho;
     * `null` si ninguna (un estacionamiento, una calle que falta en el mapa). El GPS se desvía varios metros.
     */
    fun onRoad(at: Point, bearing: Double, roads: List<Road>, max: Double): OnRoad? {
        var best: OnRoad? = null
        var cost = Double.MAX_VALUE
        val east = Math.toRadians(1.0) * EARTH_M * cos(Math.toRadians(at.lat))
        val north = Math.toRadians(1.0) * EARTH_M
        for (road in roads) for ((a, b) in road.points.zipWithNext()) {
            // Metros alrededor del auto: a esta distancia la tierra es plana.
            val ax = (a.lon - at.lon) * east; val ay = (a.lat - at.lat) * north
            val dx = (b.lon - a.lon) * east; val dy = (b.lat - a.lat) * north
            val length = dx * dx + dy * dy
            if (length == 0.0) continue
            val t = (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
            val off = kotlin.math.hypot(ax + dx * t, ay + dy * t)
            if (off > max) continue
            var way = (Math.toDegrees(atan2(dx, dy)) + 360) % 360
            var turned = apart(way, bearing)
            if (road.oneway < 0 || (road.oneway == 0 && turned > 90)) { way = (way + 180) % 360; turned = apart(way, bearing) }
            if (turned > 45 || off + turned * 0.2 >= cost) continue
            cost = off + turned * 0.2
            best = OnRoad(between(a, b, t), way, off, road)
        }
        return best
    }

    /** Una flecha pintada en una calle de un solo sentido. [step]: su turno al encenderse (0, 1, 2), o -1 si va quieta. */
    data class Arrow(val at: Point, val bearing: Double, val step: Int)

    /**
     * Hacia dónde se puede ir por las calles a menos de [reach] metros: grupos de tres flechas por donde el auto puede
     * seguir ([MapWays]), y una sola en las demás.
     * Sin [Road.oneway] no lleva ninguna: el mapa no distingue
     * una calle de doble sentido de una que nadie anotó.
     */
    fun arrows(roads: List<Road>, from: Point, heading: Double, reach: Double): List<Arrow> {
        val ways = MapWays(roads, from, heading)
        val placed = mutableListOf<Pair<Point, Double>>()
        val out = mutableListOf<Arrow>()
        for (road in roads) {
            if (road.oneway == 0) continue
            val points = if (road.oneway < 0) road.points.reversed() else road.points
            val length = points.zipWithNext().sumOf { (a, b) -> distance(a, b) }
            if (length < 28) continue
            val groups = (length / 45).toInt().coerceAtLeast(1)
            for (i in 0 until groups) {
                val middle = length * (i + 0.5) / groups
                val (at, way) = along(points, middle) ?: continue
                if (distance(from, at) > reach) continue
                // Los mosaicos repiten en sus bordes el mismo tramo.
                if (placed.any { (p, w) -> distance(p, at) < 12 && apart(w, way) < 45 }) continue
                placed += at to way
                if (!ways.leadsTo(at, way)) out += Arrow(at, way, -1)
                else for (step in 0..2) along(points, middle + (step - 1) * 9)?.let { (p, w) -> out += Arrow(p, w, step) }
            }
        }
        return out
    }

    /** Grados entre dos rumbos, de 0 a 180. */
    fun apart(a: Double, b: Double) = kotlin.math.abs(((a - b) % 360 + 540) % 360 - 180)

    /** Más lejos cuanto más rápido, para ver con tiempo lo que viene. Con margen, para no ir y venir en el límite. */
    fun zoomFor(kmh: Double, now: Double): Double {
        val steps = listOf(30.0 to 16.5, 70.0 to 15.5, Double.MAX_VALUE to 14.5)
        val wanted = steps.first { kmh < it.first }.second
        val calmer = steps.first { kmh - 6 < it.first }.second
        val faster = steps.first { kmh + 6 < it.first }.second
        return if (now == calmer || now == faster) now else wanted
    }

    /**
     * Los [max] más cercanos. Los mosaicos repiten en sus bordes el mismo lugar: con el mismo nombre a menos de 60 m es
     * uno solo.
     */
    fun nearest(places: List<Place>, from: Point, max: Int): List<Pair<Place, Double>> {
        val out = mutableListOf<Pair<Place, Double>>()
        for (p in places.map { it to distance(from, it.at) }.sortedBy { it.second }) {
            if (out.none { it.first.name == p.first.name && distance(it.first.at, p.first.at) < 60 }) out += p
            if (out.size == max) break
        }
        return out
    }

    /** 340 → (340, metros); 1.240 → (1.2, km). De 10 en 10 m, para que el número no baile. */
    fun rounded(meters: Double): Pair<Double, Boolean> =
        if (meters < 995) (Math.round(meters / 10) * 10).toDouble() to false
        else (if (meters < 10_000) Math.round(meters / 100) / 10.0 else Math.round(meters / 1000).toDouble()) to true

}
