package headlink.app

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Por qué número de la calle va el auto (ADR 0022), sin Android. El mapa trae solo algunas puertas: con las conocidas de esa
 * calle se calcula el resto. Si no alcanzan o se contradicen, no se dice nada.
 */
object MapDoors {
    class Door(val number: Int, val at: MapMath.Point)

    /** El número de aquí, redondeado, el que se dejó atrás y el que viene (`null`: no se sabe hacia dónde crecen). */
    data class Strip(val behind: Int?, val here: Int, val ahead: Int?)

    /** Hasta dónde se miran puertas para calcular. */
    const val REACH_M = 300.0
    /** Más lejos de la calle, la puerta no es de ella. */
    private const val SIDE_M = 45.0
    /** Sin ninguna puerta conocida así de cerca, el cálculo sería adivinar. */
    private const val NEAR_M = 150.0
    /** Con muy pocas puertas, vale la que se tiene casi al frente. */
    private const val BESIDE_M = 50.0

    /** «401-B» → 401, «10–12» → 10; «Mz. A Lt. 3», «Cdra. 9» y «s/n» no dicen el número de una puerta. */
    fun number(text: String?): Int? = Regex("^\\s*(\\d{1,5})(?!\\d)").find(text.orEmpty())?.groupValues?.get(1)?.toInt()?.takeIf { it > 0 }

    /** Las puertas de la calle [name]: el mapa no dice de cuál son, se toma la que tienen más cerca. */
    fun of(name: String, doors: List<Door>, roads: List<MapMath.Road>): List<Door> {
        val (own, others) = roads.filter { it.name != null }.partition { it.name == name }
        return doors.distinctBy { Triple(it.number, Math.round(it.at.lat * 1e5), Math.round(it.at.lon * 1e5)) }.filter { door ->
            val off = own.minOfOrNull { off(door.at, it) } ?: return emptyList()
            off < SIDE_M && others.none { off(door.at, it) < off }
        }
    }

    private fun off(at: MapMath.Point, road: MapMath.Road): Double = road.points.zipWithNext().minOfOrNull { (a, b) ->
        val (ax, ay) = meters(at, a)
        val (bx, by) = meters(at, b)
        val dx = bx - ax; val dy = by - ay
        val length = dx * dx + dy * dy
        val t = if (length == 0.0) 0.0 else (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
        hypot(ax + dx * t, ay + dy * t)
    } ?: Double.MAX_VALUE

    /** Metros al este y al norte de [from]: a esta distancia la tierra es plana. */
    private fun meters(from: MapMath.Point, to: MapMath.Point) =
        (to.lon - from.lon) * DEGREE_M * cos(Math.toRadians(from.lat)) to (to.lat - from.lat) * DEGREE_M

    /** El número de [at] yendo hacia [bearing], con las puertas de esa calle ([of]). */
    fun strip(at: MapMath.Point, bearing: Double, doors: List<Door>): Strip? {
        val way = Math.toRadians(bearing)
        // Cada puerta, a cuántos metros hacia adelante está (atrás, negativo).
        val along = doors.map { d -> meters(at, d.at).let { (x, y) -> x * sin(way) + y * cos(way) } to d.number }.filter { abs(it.first) <= REACH_M }
        return computed(along) ?: along.minByOrNull { abs(it.first) }?.takeIf { abs(it.first) <= BESIDE_M }?.let { Strip(null, it.second, null) }
    }

    private fun computed(doors: List<Pair<Double, Int>>): Strip? {
        if (doors.size < 3) return null
        // Cuánto cambia el número por metro: la mediana, para que una puerta mal anotada no lo tuerza.
        val slopes = doors.flatMapIndexed { i, a -> doors.drop(i + 1).filter { abs(it.first - a.first) >= 20 }.map { (it.second - a.second) / (it.first - a.first) } }.sorted()
        if (slopes.size < 3) return null
        val slope = (slopes[slopes.size / 2] + slopes[(slopes.size - 1) / 2]) / 2
        if (abs(slope) !in 0.03..4.0 || slopes.count { it * slope > 0 } < slopes.size * 0.7) return null
        // Lo que cada puerta dice que toca aquí; pesan más las cercanas.
        val votes = doors.map { (x, n) -> Triple(n - slope * x, exp(-abs(x) / 80), x) }.sortedBy { it.first }
        var left = votes.sumOf { it.second } / 2
        val here = votes.first { left -= it.second; left <= 0 }.first
        val agree = votes.filter { abs(it.first - here) <= maxOf(20.0, 60 * abs(slope)) }
        if (agree.size < 3 || agree.minOf { abs(it.third) } > NEAR_M) return null
        // Pasos de unos 20 m: ni bailan ni prometen una exactitud que no hay.
        val step = (abs(slope) * 20).let { if (it < 6) 2 else if (it < 15) 10 else if (it < 35) 20 else 50 }
        val unit = minOf(step, 10)
        val rounded = (Math.round(here / unit) * unit).toInt()
        if (rounded <= 0) return null
        val next = if (slope > 0) step else -step
        return Strip((rounded - next).takeIf { it > 0 }, rounded, (rounded + next).takeIf { it > 0 })
    }

    private const val DEGREE_M = 111_195.0
}
