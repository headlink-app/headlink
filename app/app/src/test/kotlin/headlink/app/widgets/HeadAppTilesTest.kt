package headlink.app.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadAppTilesTest {
    /** Interior de un widget de `c`×`r` celdas, sin su margen. */
    private fun fit(c: Int, r: Int, count: Int = 3) = HeadAppTiles.fit(c * 204 - 14 - 20, r * 114 - 14 - 20, count)

    @Test fun segunLaForma() {
        fit(1, 1).let { assertTrue("$it", !it.list && !it.name) } // solo íconos
        fit(2, 1).let { assertTrue("$it", !it.list && !it.beside && it.name && !it.detail) }
        fit(3, 1).let { assertTrue("$it", !it.list && it.beside && it.detail) }
        fit(1, 2).let { assertTrue("$it", it.list && it.detail) }
        HeadAppTiles.fit(146, 150, 3).let { assertTrue("$it", it.list && it.icon <= 50) } // 1×2 en la Jetour con el riel
        fit(5, 1).let { assertTrue("$it", !it.list && it.beside) }
    }

    @Test fun elIconoSiempreEntra() {
        WidgetGrid.Kind.HEADAPPS.sizes.forEach { s ->
            for (count in 1..3) {
                val w = s.w * 204 - 34
                val h = s.h * 114 - 34
                val l = HeadAppTiles.fit(w, h, count)
                assertTrue("$s × $count: $l", l.icon <= (if (l.list) w else w / count) && l.icon <= (if (l.list) h / count else h))
            }
        }
        assertEquals(false, HeadAppTiles.fit(100, 60, 0).list)
    }
}
