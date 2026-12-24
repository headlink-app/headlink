package headlink.app

import org.json.JSONObject
import kotlin.math.abs
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MapTest {
    private val center = MapMath.Point(37.7793, -122.4193)

    @Test fun `avanza lo pedido hacia donde va`() {
        for (b in listOf(0.0, 90.0, 215.0)) {
            val p = MapMath.ahead(center, b, 500.0)
            assertTrue(abs(MapMath.distance(center, p) - 500) < 1, "$b")
        }
        assertTrue(MapMath.ahead(center, 90.0, 500.0).lon > center.lon)
        assertTrue(MapMath.ahead(center, 0.0, 500.0).lat > center.lat)
    }

    @Test fun `recorre una ruta por sus esquinas`() {
        val corner = MapMath.ahead(center, 0.0, 100.0)
        val route = listOf(center, corner, corner, MapMath.ahead(corner, 90.0, 100.0))
        assertEquals(0.0, MapMath.along(route, 50.0)!!.second, 0.1)
        assertEquals(90.0, MapMath.along(route, 150.0)!!.second, 0.1)
        assertEquals(50.0, MapMath.distance(corner, MapMath.along(route, 150.0)!!.first), 0.5)
        assertEquals(null, MapMath.along(route, 250.0))
    }

    @Test fun `el auto va sobre su calle, no por la de al lado ni la que cruza`() {
        fun road(from: MapMath.Point, bearing: Double, name: String, oneway: Int = 0) =
            MapMath.Road(listOf(MapMath.ahead(from, bearing + 180, 200.0), MapMath.ahead(from, bearing, 200.0)), oneway, name)
        val north = road(center, 0.0, "norte")
        val beside = road(MapMath.ahead(center, 90.0, 30.0), 0.0, "paralela")
        val cross = road(center, 90.0, "cruce")
        val gps = MapMath.ahead(center, 90.0, 9.0) // desviado 9 m al este
        for ((heading, along) in listOf(8.0 to 0.0, 172.0 to 180.0)) {
            val on = MapMath.onRoad(gps, heading, listOf(cross, beside, north), 18.0)!!
            assertEquals("norte", on.road.name)
            assertTrue(MapMath.apart(along, on.bearing) < 0.5)
            assertEquals(0.0, MapMath.distance(center, on.at), 0.5)
            assertEquals(9.0, on.off, 0.1)
        }
        assertEquals(null, MapMath.onRoad(MapMath.ahead(center, 270.0, 25.0), 0.0, listOf(cross, north).drop(1), 18.0), "lejos")
        assertEquals(null, MapMath.onRoad(gps, 180.0, listOf(road(center, 0.0, "contra", oneway = 1)), 18.0), "contra el tránsito")
        assertEquals("al revés", MapMath.onRoad(gps, 180.0, listOf(road(center, 0.0, "al revés", oneway = -1)), 18.0)?.road?.name)
    }

    @Test fun `gira por el lado corto`() {
        assertEquals(0.0, MapMath.turn(350.0, 10.0, 0.5), 1e-9)
        assertEquals(0.0, MapMath.turn(10.0, 350.0, 0.5), 1e-9)
        assertEquals(350.0, MapMath.turn(10.0, 350.0, 1.0), 1e-9)
    }

    @Test fun `el acercamiento no va y viene en el limite`() {
        assertEquals(16.5, MapMath.zoomFor(0.0, 0.0))
        assertEquals(16.5, MapMath.zoomFor(33.0, 16.5))
        assertEquals(15.5, MapMath.zoomFor(40.0, 16.5))
        assertEquals(15.5, MapMath.zoomFor(27.0, 15.5))
        assertEquals(16.5, MapMath.zoomFor(20.0, 15.5))
        assertEquals(14.5, MapMath.zoomFor(100.0, 16.5))
    }

    @Test fun `los mas cercanos, sin los repetidos por los mosaicos`() {
        fun at(m: Double, name: String) = MapMath.Place(name, MapMath.ahead(center, 90.0, m))
        val found = MapMath.nearest(listOf(at(900.0, "B"), at(300.0, "A"), at(301.0, "A"), at(1500.0, "A"), at(5000.0, "C")), center, 3)
        assertEquals(listOf("A", "B", "A"), found.map { it.first.name })
    }

    private fun line(from: MapMath.Point, way: Double, meters: Double) = listOf(from, MapMath.ahead(from, way, meters))
    private fun arrows(vararg roads: MapMath.Road) = MapMath.arrows(roads.toList(), center, 0.0, 300.0)
    private fun lit(vararg roads: MapMath.Road) = arrows(*roads).filter { it.step >= 0 }

    @Test fun `flechas solo donde se sabe el sentido, y por turnos en la calle propia`() {
        val own = MapMath.Road(line(center, 0.0, 80.0), 1)
        val parallel = MapMath.Road(line(MapMath.ahead(center, 90.0, 60.0), 0.0, 70.0), 1)
        val unknown = MapMath.Road(line(MapMath.ahead(center, 0.0, 80.0), 270.0, 60.0), 0)
        val far = MapMath.Road(line(MapMath.ahead(center, 0.0, 900.0), 0.0, 80.0), 1)

        assertEquals(listOf(0, 1, 2), arrows(own).map { it.step })
        assertTrue(arrows(own).all { MapMath.apart(it.bearing, 0.0) < 1 })
        // Se encienden hacia adelante.
        assertTrue(arrows(own).map { MapMath.distance(center, it.at) }.zipWithNext().all { (a, b) -> a < b })
        assertEquals(listOf(-1), arrows(parallel).map { it.step })
        assertEquals(emptyList(), arrows(unknown, far))
        // El mismo tramo en dos mosaicos.
        assertEquals(3, arrows(own, own).size)
    }

    @Test fun `en el cruce con una avenida de dos calzadas se encienden las que salen, no las que llegan`() {
        val own = MapMath.Road(line(center, 0.0, 95.0), 1)
        val near = MapMath.ahead(center, 0.0, 80.0) // la calzada que va a la derecha (este)
        val across = MapMath.ahead(center, 0.0, 95.0) // la que va a la izquierda (oeste)
        val straight = MapMath.Road(line(across, 0.0, 60.0), 1)
        val opposite = MapMath.Road(line(MapMath.ahead(MapMath.ahead(center, 270.0, 14.0), 0.0, 80.0), 180.0, 80.0), 1)
        fun check(vararg avenue: MapMath.Road) {
            val on = lit(own, straight, opposite, *avenue)
            fun side(a: MapMath.Arrow) = Math.round((a.at.lon - center.lon) * 1e4) // más o menos 10 m
            assertTrue(on.any { side(it) > 1 && MapMath.apart(it.bearing, 90.0) < 1 }, "derecha")
            assertTrue(on.any { side(it) < -1 && MapMath.apart(it.bearing, 270.0) < 1 }, "izquierda")
            assertTrue(on.any { it.at.lat > across.lat + 1e-4 }, "de frente")
            assertTrue(on.none { MapMath.apart(it.bearing, 180.0) < 1 }, "en contra")
            assertTrue(on.none { side(it) > 1 && MapMath.apart(it.bearing, 270.0) < 1 }, "la que llega de la derecha")
            assertTrue(on.none { side(it) < -1 && MapMath.apart(it.bearing, 90.0) < 1 }, "la que llega de la izquierda")
        }
        // Partida en el cruce, y de corrido.
        check(MapMath.Road(line(MapMath.ahead(near, 270.0, 60.0), 90.0, 60.0), 1), MapMath.Road(line(near, 90.0, 60.0), 1),
            MapMath.Road(line(MapMath.ahead(across, 90.0, 60.0), 270.0, 60.0), 1), MapMath.Road(line(across, 90.0, -60.0), 1))
        check(MapMath.Road(line(MapMath.ahead(near, 270.0, 67.0), 90.0, 134.0), 1), MapMath.Road(line(MapMath.ahead(across, 90.0, 67.0), 90.0, -134.0), 1))
    }

    @Test fun `no se dobla hacia un puente que pasa por encima`() {
        val own = MapMath.Road(line(center, 0.0, 140.0), 1)
        val over = line(MapMath.ahead(MapMath.ahead(center, 0.0, 70.0), 270.0, 67.0), 90.0, 134.0)
        assertTrue(lit(own, MapMath.Road(over, 1)).any { MapMath.apart(it.bearing, 90.0) < 1 })
        assertTrue(lit(own, MapMath.Road(over, 1, level = "bridge, 1")).none { MapMath.apart(it.bearing, 90.0) < 1 })
    }

    @Test fun `distancias redondas`() {
        assertEquals(340.0 to false, MapMath.rounded(338.0))
        assertEquals(1.0 to true, MapMath.rounded(996.0))
        assertEquals(1.2 to true, MapMath.rounded(1240.0))
        assertEquals(23.0 to true, MapMath.rounded(23_400.0))
    }

    /** [HomeTheme] usa colores de Android, que no hay en los tests: se prueban fondos y acentos de todo tipo. */
    @Test fun `las calles y los nombres se distinguen con cualquier acento`() {
        val accents = listOf(0x1A73E8, 0x3CFF7A, 0xFF2E88, 0x8B0000, 0x101010, 0xF5F5F5, 0xFFC400, 0x5A2A20).map { it or (0xFF shl 24) }
        for ((dark, bg, fg) in listOf(Triple(true, 0xFF14161A.toInt(), -1), Triple(true, 0xFF4A1018.toInt(), -1), Triple(true, 0xFF12083A.toInt(), 0xFFE8E0FF.toInt()),
            Triple(false, 0xFFE8ECF2.toInt(), 0xFF15181C.toInt()), Triple(false, 0xFF9BA88A.toInt(), 0xFF1C2414.toInt()))) for (accent in accents) {
            val p = MapStyle.palette(dark, bg, bg, fg, accent, -1, false)
            val case = "${MapStyle.hex(bg)} con ${MapStyle.hex(accent)}"
            assertTrue(MapStyle.contrast(p.label, p.land) >= 4.5, "nombres, $case: ${MapStyle.contrast(p.label, p.land)}")
            assertTrue(MapStyle.contrast(p.major, p.land) >= 1.25, "avenidas, $case: ${MapStyle.contrast(p.major, p.land)}")
            assertTrue(MapStyle.contrast(p.onAccent, p.accent) >= 2.0, "flecha del auto, $case")
        }
    }

    @Test fun `el estilo es JSON valido y sin ids repetidos`() {
        val layers = JSONObject(MapStyle.json(MapStyle.palette(true, -0x1000000, -0x1000000, -1, -1, -1, false), "es")).getJSONArray("layers")
        val ids = (0 until layers.length()).map { layers.getJSONObject(it).getString("id") }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue("road-major" in ids)
    }

    /** Una calle hacia el norte con [numbers]: metros adelante del auto → número. */
    private fun doors(vararg numbers: Pair<Int, Int>) =
        numbers.map { (m, n) -> MapDoors.Door(n, MapMath.ahead(MapMath.ahead(center, 0.0, m.toDouble()), if (n % 2 == 0) 90.0 else 270.0, 12.0)) }

    @Test fun `calcula por que numero va con las puertas conocidas`() {
        val known = doors(-150 to 4390, -60 to 4481, 45 to 4584, 130 to 4671)
        assertEquals(MapDoors.Strip(4520, 4540, 4560), MapDoors.strip(center, 0.0, known))
        assertEquals(MapDoors.Strip(4560, 4540, 4520), MapDoors.strip(center, 180.0, known), "de vuelta, bajan")
        val wrong = known + doors(30 to 87)
        assertEquals(4540, MapDoors.strip(center, 0.0, wrong)!!.here, "una puerta mal anotada no lo tuerce")
    }

    @Test fun `sin puertas suficientes no inventa el numero`() {
        assertEquals(null, MapDoors.strip(center, 0.0, emptyList()))
        assertEquals(null, MapDoors.strip(center, 0.0, doors(90 to 300, 200 to 410)), "dos y lejos")
        assertEquals(null, MapDoors.strip(center, 0.0, doors(180 to 700, 220 to 740, 280 to 800)), "todas lejos")
        assertEquals(MapDoors.Strip(null, 312, null), MapDoors.strip(center, 0.0, doors(20 to 312)), "una al frente")
    }

    @Test fun `cada puerta es de la calle que tiene mas cerca`() {
        fun road(from: MapMath.Point, bearing: Double, name: String) =
            MapMath.Road(listOf(MapMath.ahead(from, bearing + 180, 300.0), MapMath.ahead(from, bearing, 300.0)), name = name)
        val roads = listOf(road(center, 0.0, "norte"), road(MapMath.ahead(center, 0.0, 100.0), 90.0, "cruce"))
        val own = doors(40 to 140)
        val corner = MapDoors.Door(900, MapMath.ahead(MapMath.ahead(center, 0.0, 105.0), 90.0, 30.0))
        val far = MapDoors.Door(77, MapMath.ahead(center, 90.0, 60.0))
        assertEquals(listOf(140), MapDoors.of("norte", own + own + corner + far, roads).map { it.number })
        assertEquals(listOf(900), MapDoors.of("cruce", own + corner + far, roads).map { it.number })
    }

    @Test fun `lee el numero de la puerta`() {
        assertEquals(listOf(401, 10, 1810, 2596), listOf("401-B", "10–12", "1810, Lote 7", "2596 2592").map(MapDoors::number))
        assertEquals(listOf<Int?>(null, null, null, null), listOf("Mz. A Lt. 3", "Cdra. 9", "s/n", null).map(MapDoors::number))
    }
}
