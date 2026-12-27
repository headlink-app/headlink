package headlink.app.widgets

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Cuadrícula del inicio con widgets (ADR 0012), en Kotlin puro para probarla en JVM.
 *
 * Cada widget tiene su lugar (x, y) y su tamaño (w, h) en celdas. [settle] acomoda los demás cuando uno se mueve o
 * cambia de tamaño: los que no lo tocan se quedan; los que sí buscan el lugar libre más cercano, después achicados y,
 * si no entran, quedan fuera ([Placed.out]: se quitan al soltar).
 */
object WidgetGrid {
    const val CELL_W_DP = 190
    const val CELL_H_DP = 100
    const val GAP_DP = 14
    /** Desde esta proporción (ancho/alto) el diseño por defecto llena columnas; por debajo, filas. */
    const val COLUMNS_FROM_RATIO = 1.2f
    /** Verticales: filas desde las que el diseño por defecto lleva las Headapps. */
    private const val HEADAPPS_FROM_ROWS = 9

    /** Tipos de widget y sus tamaños permitidos (columnas × filas). */
    enum class Kind(
        val key: String,
        val sizes: List<Size>,
        /** Tamaño al agregarlo, para los que no están en el diseño por defecto. */
        val initial: Size? = null,
    ) {
        VOICE("voice", sizes(1 to 1, 1 to 2, 1 to 3, 1 to 4, 1 to 5, 2 to 2, 2 to 3, 2 to 4, 2 to 5, 3 to 3), initial = Size(2, 2)),
        MUSIC("music", sizes(2 to 1, 2 to 2, 2 to 3, 3 to 2, 3 to 3, 3 to 4, 4 to 2, 4 to 3, 4 to 4, 5 to 2, 5 to 3, 5 to 4)),
        EVENT("event", sizes(1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2, 2 to 3, 2 to 4, 2 to 5, 3 to 2, 3 to 3, 3 to 4, 3 to 5)),
        NOTIFICATIONS("notifs", sizes(2 to 1, 2 to 2, 2 to 3, 2 to 4, 3 to 2, 3 to 3, 3 to 4, 3 to 5, 4 to 2, 4 to 3, 4 to 4, 4 to 5, 5 to 2, 5 to 3, 5 to 4, 5 to 5)),
        PLACES("places", sizes(1 to 1, 1 to 2, 1 to 3, 2 to 1, 3 to 1, 4 to 1, 5 to 1)),
        /** Contactos favoritos: no está en el diseño por defecto, se suma con «Agregar». */
        CONTACTS("contacts", sizes(1 to 1, 1 to 2, 1 to 3, 1 to 4, 2 to 1, 2 to 2, 2 to 3, 3 to 1, 3 to 2, 4 to 1, 4 to 2, 5 to 1, 5 to 2), initial = Size(2, 1)),
        /** Headapps a un toque: en el diseño por defecto solo donde no achica demasiado a los demás. */
        HEADAPPS("headapps", sizes(1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2, 2 to 3, 3 to 1, 3 to 2, 4 to 1, 5 to 1), initial = Size(2, 1)),
        /** El mapa que sigue al auto: en el diseño por defecto, al centro (el micrófono ya está en la barra). */
        MAP("map", sizes(1 to 1, 1 to 2, 1 to 3, 1 to 4, 1 to 5, 2 to 1, 2 to 2, 2 to 3, 2 to 4, 2 to 5, 3 to 1, 3 to 2, 3 to 3, 3 to 4, 3 to 5, 4 to 2, 4 to 3, 4 to 4, 4 to 5, 5 to 2, 5 to 3, 5 to 4, 5 to 5), initial = Size(2, 2));

        companion object {
            fun of(key: String): Kind? = entries.firstOrNull { it.key == key }
        }
    }

    data class Size(val w: Int, val h: Int) {
        val area get() = w * h
    }

    data class Item(val kind: Kind, val x: Int, val y: Int, val w: Int, val h: Int) {
        fun overlaps(o: Item) = x < o.x + o.w && o.x < x + w && y < o.y + o.h && o.y < y + h
        val size get() = Size(w, h)
    }

    /** Resultado de [settle]: el widget ya ubicado, o fuera si no entró. */
    data class Placed(val item: Item, val out: Boolean = false, val shrunk: Boolean = false)

    data class Grid(val cols: Int, val rows: Int, val columnsFirst: Boolean) {
        val key get() = "${cols}x$rows"
    }

    /** Cuadrícula para un área útil de `widthDp`×`heightDp` (sin barra de arriba ni dock); `ratio` = ancho/alto del lienzo. */
    fun grid(widthDp: Int, heightDp: Int, ratio: Float): Grid = Grid(
        cols = ((widthDp + GAP_DP).toFloat() / (CELL_W_DP + GAP_DP)).roundToInt().coerceAtLeast(2),
        rows = ((heightDp + GAP_DP).toFloat() / (CELL_H_DP + GAP_DP)).roundToInt().coerceAtLeast(2),
        columnsFirst = ratio >= COLUMNS_FROM_RATIO,
    )

    /** Tamaños de [kind] que entran en la cuadrícula. */
    fun sizesIn(kind: Kind, g: Grid) = kind.sizes.filter { it.w <= g.cols && it.h <= g.rows }

    private class Occupancy(val g: Grid, items: List<Item>) {
        private val cells = Array(g.rows) { BooleanArray(g.cols) }
        init { items.forEach(::mark) }
        fun mark(it: Item) { for (j in it.y until it.y + it.h) for (i in it.x until it.x + it.w) cells[j][i] = true }
        fun free(x: Int, y: Int, w: Int, h: Int): Boolean {
            if (x < 0 || y < 0 || x + w > g.cols || y + h > g.rows) return false
            for (j in y until y + h) for (i in x until x + w) if (cells[j][i]) return false
            return true
        }
        /** Lugar libre para w×h más cercano a (x0, y0); un poco más caro moverse en vertical. */
        fun nearest(w: Int, h: Int, x0: Int, y0: Int): Pair<Int, Int>? {
            var best: Pair<Int, Int>? = null
            var bestD = Double.MAX_VALUE
            for (y in 0..g.rows - h) for (x in 0..g.cols - w) {
                if (!free(x, y, w, h)) continue
                val d = hypot((x - x0).toDouble(), (y - y0) * 1.2)
                if (d < bestD) { bestD = d; best = x to y }
            }
            return best
        }
    }

    /** Tamaños a probar para un widget desplazado: el suyo y después los permitidos más chicos que caben dentro. */
    private fun shrinkSteps(it: Item): List<Size> =
        listOf(it.size) + it.kind.sizes.filter { s -> s.w <= it.w && s.h <= it.h && s.area < it.w * it.h }.sortedByDescending { it.area }

    /**
     * Acomoda [items] con [lead] (el que se arrastra o cambia de tamaño) fijo en su lugar. Sin [lead], solo valida:
     * los que se encimen o se salgan se reubican igual.
     */
    fun settle(items: List<Item>, g: Grid, lead: Item? = null): List<Placed> {
        val out = mutableListOf<Placed>()
        val fixed = lead?.let { clamp(it, g) }
        if (fixed != null) out += Placed(fixed)
        val others = items.filter { it.kind != lead?.kind }
        val occ = Occupancy(g, listOfNotNull(fixed))
        val moved = mutableListOf<Item>()
        // Se quedan los que no tocan a [lead] ni a los ya ubicados y están dentro de la cuadrícula.
        others.forEach { i ->
            if (occ.free(i.x, i.y, i.w, i.h)) { occ.mark(i); out += Placed(i) } else moved += i
        }
        // Los desplazados, del más grande al más chico (los grandes son los que más cuesta ubicar).
        moved.sortedByDescending { it.w * it.h }.forEach { i ->
            for (s in shrinkSteps(i)) {
                if (s.w > g.cols || s.h > g.rows) continue
                val p = if (occ.free(i.x, i.y, s.w, s.h)) i.x to i.y else occ.nearest(s.w, s.h, i.x, i.y)
                if (p != null) {
                    val placed = i.copy(x = p.first, y = p.second, w = s.w, h = s.h)
                    occ.mark(placed)
                    out += Placed(placed, shrunk = s != i.size)
                    return@forEach
                }
            }
            out += Placed(i, out = true)
        }
        return out
    }

    /** Mete [it] dentro de la cuadrícula (achicándolo si hace falta). */
    fun clamp(it: Item, g: Grid): Item {
        val s = if (it.w <= g.cols && it.h <= g.rows) it.size
            else sizesIn(it.kind, g).filter { s -> s.w <= it.w && s.h <= it.h }.maxByOrNull { s -> s.area }
                ?: sizesIn(it.kind, g).minByOrNull { s -> s.area } ?: Size(1, 1)
        return it.copy(w = s.w, h = s.h, x = it.x.coerceIn(0, g.cols - s.w), y = it.y.coerceIn(0, g.rows - s.h))
    }

    /** Lugar para agregar [kind] con el tamaño `preferred` (o más chico); null si no hay. */
    fun add(items: List<Item>, g: Grid, kind: Kind, preferred: Size): Item? {
        val occ = Occupancy(g, items)
        val tries = listOf(preferred) + sizesIn(kind, g).filter { it.area < preferred.area }.sortedByDescending { it.area }
        for (s in tries) {
            if (s.w > g.cols || s.h > g.rows) continue
            occ.nearest(s.w, s.h, 0, 0)?.let { (x, y) -> return Item(kind, x, y, s.w, s.h) }
        }
        return null
    }

    /** El tamaño permitido más cercano a `cols`×`rows` que entra desde (x, y). */
    fun nearestSize(kind: Kind, g: Grid, x: Int, y: Int, cols: Int, rows: Int): Size? =
        kind.sizes.filter { x + it.w <= g.cols && y + it.h <= g.rows }
            .minByOrNull { kotlin.math.abs(it.w - cols) + kotlin.math.abs(it.h - rows) }

    /** El tamaño siguiente al actual (el botón «2×2» en edición). */
    fun nextSize(it: Item, g: Grid): Size {
        val sizes = sizesIn(it.kind, g)
        val i = sizes.indexOf(it.size)
        return sizes[(i + 1) % sizes.size]
    }

    /**
     * Diseño por defecto: en la Jetour (6×3), música y accesos | mapa y próxima cita | notificaciones. Se ubica en orden:
     * por columnas en pantallas anchas, por filas en las verticales. Sin [map] (Headapp desactivada), en su lugar va el
     * micrófono.
     */
    fun defaults(g: Grid, map: Boolean = true): List<Item> {
        val center = if (map) Kind.MAP else Kind.VOICE
        val c = g.cols
        val r = g.rows
        val wanted: List<Item> = when {
            // Verticales: accesos abajo y el resto en tres franjas parecidas (música; mapa y cita; notificaciones).
            !g.columnsFirst -> {
                val own = if (r >= HEADAPPS_FROM_ROWS) 1 else 0 // Headapps, encima de los accesos
                val free = r - 1 - own
                val band = free / 3
                val rest = free % 3
                val notifs = band + (if (rest > 0) 1 else 0)
                val middle = band + (if (rest > 1) 1 else 0)
                val centerW = if (c >= 4) 2 else 1
                listOfNotNull(
                    Item(Kind.MUSIC, 0, 0, c, band),
                    Item(center, 0, band, centerW, middle),
                    Item(Kind.EVENT, centerW, band, c - centerW, middle),
                    Item(Kind.NOTIFICATIONS, 0, band + middle, c, notifs),
                    Item(Kind.HEADAPPS, 0, r - 2, c, 1).takeIf { own > 0 },
                    Item(Kind.PLACES, 0, r - 1, c, 1),
                )
            }
            // Jetour (6×3) y otras 8:3: como el inicio de antes, con la cita bajo el mapa.
            c >= 6 && r == 3 -> listOf(
                Item(Kind.MUSIC, 0, 0, 2, 2), Item(Kind.PLACES, 0, 2, 2, 1),
                Item(center, 2, 0, c - 4, 2), Item(Kind.EVENT, 2, 2, c - 4, 1),
                Item(Kind.NOTIFICATIONS, c - 2, 0, 2, 3),
            )
            // Cuatro columnas (el riel se lleva una): música y mapa a la izquierda; notificaciones, cita y accesos
            // a la derecha. Con tres filas no entra todo a lo ancho: mapa y accesos de una columna.
            c == 4 && r == 3 -> listOf(
                Item(Kind.MUSIC, 0, 0, 2, 1), Item(center, 0, 1, 1, 2), Item(Kind.PLACES, 1, 1, 1, 2),
                Item(Kind.NOTIFICATIONS, 2, 0, 2, 2), Item(Kind.EVENT, 2, 2, 2, 1),
            )
            c == 4 -> {
                val low = r / 2
                listOf(
                    Item(Kind.MUSIC, 0, 0, 2, r - low), Item(center, 0, r - low, 2, low),
                    Item(Kind.NOTIFICATIONS, 2, 0, 2, r - 2), Item(Kind.EVENT, 2, r - 2, 2, 1), Item(Kind.PLACES, 2, r - 1, 2, 1),
                )
            }
            // 16:9 de tres filas: la cita bajo la música y los accesos bajo las notificaciones.
            r == 3 -> listOf(
                Item(Kind.MUSIC, 0, 0, 2, 2), Item(Kind.EVENT, 0, 2, 2, 1),
                Item(center, 2, 0, c - 4, 3),
                Item(Kind.NOTIFICATIONS, c - 2, 0, 2, 2), Item(Kind.PLACES, c - 2, 2, 2, 1),
            )
            // Más filas (1024×600, 4:3, casi cuadradas): tres columnas que llegan hasta abajo.
            else -> {
                val event = r / 2
                // Con dos columnas al centro, las Headapps van bajo el mapa.
                val own = if (c >= 6) 1 else 0
                listOfNotNull(
                    Item(Kind.MUSIC, 0, 0, 2, r - event), Item(Kind.EVENT, 0, r - event, 2, event),
                    Item(center, 2, 0, c - 4, r - own),
                    Item(Kind.HEADAPPS, 2, r - 1, c - 4, 1).takeIf { own > 0 },
                    Item(Kind.NOTIFICATIONS, c - 2, 0, 2, r - 1), Item(Kind.PLACES, c - 2, r - 1, 2, 1),
                )
            }
        }
        // Si alguna pantalla rara pide un tamaño que el widget no tiene, se usa el más grande que entre en su lugar.
        val items = mutableListOf<Item>()
        wanted.forEach { want ->
            val size = Size(want.w, want.h).takeIf { it in want.kind.sizes }
                ?: want.kind.sizes.filter { it.w <= want.w && it.h <= want.h }.maxByOrNull { it.area }
                ?: return@forEach
            val item = clamp(want.copy(w = size.w, h = size.h), g)
            if (Occupancy(g, items).free(item.x, item.y, item.w, item.h)) items += item
        }
        return items
    }

    /** Texto para guardar: `music:0,0,2,2;voice:2,0,2,2`. */
    fun encode(items: List<Item>) = items.joinToString(";") { "${it.kind.key}:${it.x},${it.y},${it.w},${it.h}" }

    fun decode(text: String?): List<Item>? {
        if (text.isNullOrBlank()) return null
        return text.split(';').mapNotNull { part ->
            val kind = Kind.of(part.substringBefore(':')) ?: return@mapNotNull null
            val n = part.substringAfter(':').split(',').mapNotNull { it.toIntOrNull() }
            if (n.size != 4 || n[2] < 1 || n[3] < 1) null else Item(kind, n[0], n[1], n[2], n[3])
        }.distinctBy { it.kind }
    }
}

private fun sizes(vararg s: Pair<Int, Int>) = s.map { WidgetGrid.Size(it.first, it.second) }
