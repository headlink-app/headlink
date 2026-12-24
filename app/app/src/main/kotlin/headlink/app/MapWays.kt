package headlink.app

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Por dónde puede seguir el auto (ADR 0022): de frente por su calle y, en cada cruce cercano, las que salen de él en su
 * sentido; no las que llegan. No conoce los giros prohibidos: los mosaicos no los traen. Sin Android.
 */
class MapWays(roads: List<MapMath.Road>, private val from: MapMath.Point, heading: Double) {

    /** Una calle en metros alrededor del auto, en el sentido en que se recorre. [s]: metros desde su inicio. */
    private class Line(val road: MapMath.Road, val x: DoubleArray, val y: DoubleArray) {
        val s = DoubleArray(x.size).also { for (i in 1 until x.size) it[i] = it[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1]) }
        val length get() = s.last()
        val left = x.min(); val right = x.max(); val bottom = y.min(); val top = y.max()

        fun heading(at: Double): Double {
            var i = 1
            while (i < s.size - 1 && s[i] <= at) i++
            return (Math.toDegrees(atan2(x[i] - x[i - 1], y[i] - y[i - 1])) + 360) % 360
        }

        /** A cuántos metros pasa de un punto, y dónde. */
        fun nearest(px: Double, py: Double): Pair<Double, Double> {
            var best = Double.MAX_VALUE; var where = 0.0
            for (i in 1 until x.size) {
                val dx = x[i] - x[i - 1]; val dy = y[i] - y[i - 1]
                val l = dx * dx + dy * dy
                val t = if (l == 0.0) 0.0 else (((px - x[i - 1]) * dx + (py - y[i - 1]) * dy) / l).coerceIn(0.0, 1.0)
                val off = hypot(x[i - 1] + dx * t - px, y[i - 1] + dy * t - py)
                if (off < best) { best = off; where = s[i - 1] + (s[i] - s[i - 1]) * t }
            }
            return best to where
        }
    }

    /** Un tramo que se puede recorrer: de [a] a [b] metros de [line], hacia adelante (1) o hacia atrás (-1). */
    private class Reach(val line: Line, val dir: Int, val a: Double, val b: Double, val turned: Boolean)

    private val north = Math.toRadians(1.0) * 6_371_000.0
    private val east = north * cos(Math.toRadians(from.lat))
    private val lines = roads.filter { it.points.size > 1 }.map { r ->
        val points = if (r.oneway < 0) r.points.reversed() else r.points
        Line(r, DoubleArray(points.size) { (points[it].lon - from.lon) * east }, DoubleArray(points.size) { (points[it].lat - from.lat) * north })
    }.filter { it.length > 0 && it.left < AREA_M && it.right > -AREA_M && it.bottom < AREA_M && it.top > -AREA_M }
    private val joints = HashMap<Line, List<Triple<Double, Line, Double>>>()
    private val reached = mutableListOf<Reach>()

    init {
        MapMath.onRoad(from, heading, lines.map { it.road }, OWN_M)?.let { own ->
            val line = lines.first { it.road === own.road }
            val at = line.nearest(0.0, 0.0).second
            val dir = if (own.road.oneway != 0 || MapMath.apart(line.heading(at), own.bearing) < 90) 1 else -1
            follow(line, at, dir, AHEAD_M, false)
        }
    }

    /** ¿Se puede pasar por [at] yendo hacia [bearing]? */
    fun leadsTo(at: MapMath.Point, bearing: Double): Boolean {
        val x = (at.lon - from.lon) * east; val y = (at.lat - from.lat) * north
        return reached.any { r ->
            val (off, s) = r.line.nearest(x, y)
            off < SAME_M && s in r.a..r.b && MapMath.apart(way(r.line, s, r.dir), bearing) < 45
        }
    }

    private fun way(line: Line, at: Double, dir: Int) = line.heading(at).let { if (dir > 0) it else (it + 180) % 360 }

    private fun follow(line: Line, at: Double, dir: Int, left: Double, turned: Boolean) {
        val end = if (dir > 0) minOf(line.length, at + left) else maxOf(0.0, at - left)
        val a = minOf(at, end); val b = maxOf(at, end)
        if (b - a < 1 || reached.size > MOST) return
        if (reached.any { it.line === line && it.dir == dir && it.a <= a + 1 && it.b >= b - 1 && (turned || !it.turned) }) return
        reached += Reach(line, dir, a, b, turned)
        for ((s, other, there) in joints.getOrPut(line) { jointsOf(line) }) {
            val gone = (s - at) * dir
            if (gone < -SAME_M || gone > left) continue
            // Justo antes del cruce: en él, la calle puede estar doblando.
            val heading = way(line, (s - dir * 2.0).coerceIn(0.0, line.length), dir)
            for (to in if (other.road.oneway != 0) listOf(1) else listOf(1, -1)) {
                val bend = MapMath.apart(way(other, (there + to * 2.0).coerceIn(0.0, other.length), to), heading)
                if (bend > U_TURN) continue
                val turns = bend > TURN
                // Un solo giro: lo que sigue después se verá al llegar.
                if (turns && turned) continue
                follow(other, there, to, if (turns) TURNED_M else left - gone.coerceAtLeast(0.0), turned || turns)
            }
        }
    }

    /** Los cruces de [line]: dónde, con cuál y en qué punto de la otra. */
    private fun jointsOf(line: Line): List<Triple<Double, Line, Double>> {
        val out = mutableListOf<Triple<Double, Line, Double>>()
        for (o in lines) {
            if (o === line || o.left > line.right + SAME_M || o.right < line.left - SAME_M || o.bottom > line.top + SAME_M || o.top < line.bottom - SAME_M) continue
            fun add(s: Double, there: Double) { if (out.none { it.second === o && abs(it.first - s) < SAME_M }) out += Triple(s, o, there) }
            for (i in intArrayOf(0, o.x.size - 1)) line.nearest(o.x[i], o.y[i]).let { (off, s) -> if (off < TOUCH_M) add(s, o.s[i]) }
            for (i in intArrayOf(0, line.x.size - 1)) o.nearest(line.x[i], line.y[i]).let { (off, s) -> if (off < TOUCH_M) add(line.s[i], s) }
            // Un puente cruza por encima, no se dobla en él.
            if (o.road.level != line.road.level) continue
            for (i in 1 until line.x.size) for (j in 1 until o.x.size) {
                val ax = line.x[i] - line.x[i - 1]; val ay = line.y[i] - line.y[i - 1]
                val bx = o.x[j] - o.x[j - 1]; val by = o.y[j] - o.y[j - 1]
                val cross = ax * by - ay * bx
                if (abs(cross) < 1e-6) continue
                val cx = o.x[j - 1] - line.x[i - 1]; val cy = o.y[j - 1] - line.y[i - 1]
                val t = (cx * by - cy * bx) / cross
                val u = (cx * ay - cy * ax) / cross
                if (t in 0.0..1.0 && u in 0.0..1.0) add(line.s[i - 1] + t * (line.s[i] - line.s[i - 1]), o.s[j - 1] + u * (o.s[j] - o.s[j - 1]))
            }
        }
        return out
    }

    private companion object {
        /** Cuánto se mira por la calle propia, y tras doblar en otra. */
        const val AHEAD_M = 150.0
        const val TURNED_M = 75.0
        const val AREA_M = 300.0
        const val OWN_M = 18.0
        /** Dos puntas que se tocan; los mosaicos redondean a medio metro. */
        const val TOUCH_M = 2.0
        const val SAME_M = 4.0
        const val TURN = 35.0
        const val U_TURN = 150.0
        const val MOST = 200
    }
}
