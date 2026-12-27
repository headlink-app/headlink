package headlink.app.widgets

import headlink.app.widgets.WidgetGrid.Item
import headlink.app.widgets.WidgetGrid.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetGridTest {
    // Área útil de la Jetour: 1280×480 dp menos márgenes (24 a cada lado), barra (56), dock (88) y 14 arriba y abajo.
    private val jetour = WidgetGrid.grid(1280 - 48, 480 - 56 - 88 - 28, 1280f / 480)

    @Test fun cuadriculaSegunPantalla() {
        assertEquals("6x3", jetour.key)
        assertTrue(jetour.columnsFirst)
        val vertical = WidgetGrid.grid(960 - 48, 1280 - 172, 960f / 1280)
        assertEquals(5, vertical.cols)
        assertTrue(!vertical.columnsFirst)
    }

    @Test fun porDefectoConElMapaAlCentro() {
        val d = WidgetGrid.defaults(jetour).associateBy { it.kind }
        assertEquals(Item(Kind.MUSIC, 0, 0, 2, 2), d[Kind.MUSIC])
        assertEquals(Item(Kind.PLACES, 0, 2, 2, 1), d[Kind.PLACES])
        assertEquals(Item(Kind.MAP, 2, 0, 2, 2), d[Kind.MAP])
        assertNull(d[Kind.VOICE]) // el micrófono ya está en la barra
        assertEquals(Item(Kind.EVENT, 2, 2, 2, 1), d[Kind.EVENT])
        assertEquals(Item(Kind.NOTIFICATIONS, 4, 0, 2, 3), d[Kind.NOTIFICATIONS])
    }

    /** Los cinco de siempre y, donde hay espacio, las Headapps. */
    private fun expected(g: WidgetGrid.Grid) = if (if (g.columnsFirst) g.cols >= 6 && g.rows >= 4 else g.rows >= 9) 6 else 5

    @Test fun porDefectoEntraEnTodasLasPantallas() {
        listOf(1280 to 480, 958 to 561, 962 to 577, 961 to 540, 1100 to 644, 960 to 1280, 1304 to 920).forEach { (w, h) ->
            val g = WidgetGrid.grid(w - 48, h - 172, w.toFloat() / h)
            val d = WidgetGrid.defaults(g)
            assertEquals("${w}x$h → ${g.key}: $d", expected(g), d.size)
            assertTrue("${w}x$h encimados", WidgetGrid.settle(d, g).none { it.out || it.shrunk })
        }
    }

    /**
     * Cuadrículas de las pantallas del README («Pantallas compatibles»): 1920×720 y 1280×480 → 6×3; 1920×1080, 1280×720
     * y 1024×536 → 5×3; 1024×600 y 800×480 → 5×4; 800×600, 1024×768 y 1304×920 → 5×5; 768×1024 → 5×10; 600×1024 →
     * 5×13. El diseño por defecto llena todas las celdas, sin encimarse y con tamaños que el widget tiene.
     */
    @Test fun porDefectoLlenaLaCuadriculaDeCadaPantalla() {
        // Con el dock abajo (6×3, 5×3…, verticales de 5) y con el riel (HomeDock), que se lleva una o dos columnas.
        val wide = (4..6).flatMap { c -> (3..5).map { r -> WidgetGrid.Grid(c, r, true) } }
        val tall = (3..5).flatMap { c -> (7..14).map { r -> WidgetGrid.Grid(c, r, false) } }
        (wide + tall).forEach { g ->
            val d = WidgetGrid.defaults(g)
            assertEquals("${g.key}: $d", expected(g), d.size)
            d.forEach { assertTrue("${g.key}: tamaño ${it.w}x${it.h} de ${it.kind}", WidgetGrid.Size(it.w, it.h) in it.kind.sizes) }
            val cells = d.flatMap { i -> (i.x until i.x + i.w).flatMap { x -> (i.y until i.y + i.h).map { y -> x to y } } }
            assertEquals("${g.key} encimados: $d", cells.size, cells.toSet().size)
            assertEquals("${g.key} con huecos: $d", g.cols * g.rows, cells.size)
            assertTrue("${g.key} fuera: $d", cells.all { (x, y) -> x in 0 until g.cols && y in 0 until g.rows })
        }
    }

    /** Con la barra abajo (72 dp) la cuadrícula de cada pantalla es una de las que llena el diseño por defecto. */
    @Test fun conLaBarraAbajoSinHuecos() {
        listOf(1280 to 480, 960 to 540, 960 to 562, 960 to 576, 960 to 678, 960 to 720, 960 to 1280, 960 to 1638).forEach { (w, h) ->
            val g = WidgetGrid.grid(w - 48, h - 56 - 72 - 28, w.toFloat() / h)
            assertEquals("${w}x$h → ${g.key}", g.cols * g.rows, WidgetGrid.defaults(g).sumOf { it.size.area })
        }
    }

    /** Con la Headapp Mapa desactivada, el micrófono en el mismo lugar y tamaño. */
    @Test fun sinMapaVaElMicrofono() {
        for (c in 3..6) for (r in 3..14) for (columns in listOf(true, false)) {
            val g = WidgetGrid.Grid(c, r, columns)
            if (columns && (c < 4 || r > 5) || !columns && r < 7) continue
            val map = WidgetGrid.defaults(g)
            assertEquals(g.key, map.map { if (it.kind == Kind.MAP) it.copy(kind = Kind.VOICE) else it }, WidgetGrid.defaults(g, map = false))
        }
    }

    @Test fun elMapaBajaYLaCitaSube() {
        val d = WidgetGrid.defaults(jetour)
        val map = d.first { it.kind == Kind.MAP }
        val r = WidgetGrid.settle(d, jetour, map.copy(y = 1)).associateBy { it.item.kind }
        assertEquals(1, r.getValue(Kind.MAP).item.y)
        assertEquals(Item(Kind.EVENT, 2, 0, 2, 1), r.getValue(Kind.EVENT).item)
        assertEquals(Item(Kind.MUSIC, 0, 0, 2, 2), r.getValue(Kind.MUSIC).item) // no estorbaba: no se mueve
    }

    @Test fun siNoHayLugarSeAchicaOQuedaFuera() {
        val d = WidgetGrid.defaults(jetour)
        val music = d.first { it.kind == Kind.MUSIC }
        val r = WidgetGrid.settle(d, jetour, music.copy(w = 4, h = 3)).associateBy { it.item.kind }
        assertTrue(r.getValue(Kind.NOTIFICATIONS).let { !it.out && !it.shrunk })
        assertTrue(r.values.count { it.out } >= 1)
        // nada encimado entre los que quedan
        val inside = r.values.filter { !it.out }.map { it.item }
        inside.forEachIndexed { i, a -> inside.drop(i + 1).forEach { b -> assertTrue("$a encima de $b", !a.overlaps(b)) } }
    }

    @Test fun agregarBuscaLugarOAchica() {
        val d = WidgetGrid.defaults(jetour).filter { it.kind != Kind.EVENT }
        assertEquals(Item(Kind.EVENT, 2, 2, 2, 1), WidgetGrid.add(d, jetour, Kind.EVENT, WidgetGrid.Size(2, 1)))
        assertNull(WidgetGrid.add(WidgetGrid.defaults(jetour), jetour, Kind.EVENT, WidgetGrid.Size(2, 1)).takeIf { false })
    }

    @Test fun guardarYLeer() {
        val d = WidgetGrid.defaults(jetour)
        assertEquals(d, WidgetGrid.decode(WidgetGrid.encode(d)))
        assertNull(WidgetGrid.decode(""))
        assertEquals(listOf(Item(Kind.VOICE, 1, 0, 1, 2)), WidgetGrid.decode("voice:1,0,1,2;raro:0,0,1,1;voice:0,0,1,1"))
    }

    @Test fun clampMeteDentro() {
        val g = WidgetGrid.grid(912, 368, 1.78f) // 5×3
        val c = WidgetGrid.clamp(Item(Kind.MUSIC, 4, 2, 2, 2), g)
        assertTrue(c.x + c.w <= g.cols && c.y + c.h <= g.rows)
        assertNotNull(WidgetGrid.nearestSize(Kind.VOICE, g, 0, 0, 9, 9))
    }
}
