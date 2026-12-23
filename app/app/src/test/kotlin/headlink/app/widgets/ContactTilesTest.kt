package headlink.app.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactTilesTest {
    @Test fun entranTodosConLasCarasMasGrandes() {
        // 2×2 en la Jetour (~380×180 dp útiles): con dos favoritos, una fila de caras grandes; con ocho, dos filas.
        val two = ContactTiles.fit(380, 180, 2)
        assertEquals(1, two.rows)
        assertEquals(ContactTiles.MAX_FACE_DP, two.face)
        val eight = ContactTiles.fit(380, 180, 8)
        assertEquals(2, eight.rows)
        assertTrue(eight.capacity >= 8)
    }

    @Test fun siNoEntranMuestraLosQuePuede() {
        val t = ContactTiles.fit(174, 73, 10) // 1×1 con el riel
        assertEquals(2, t.capacity)
        assertTrue(t.face >= 48)
    }

    @Test fun cadaCaraCabeEnSuLugar() {
        for (w in 120..1000 step 40) for (h in 64..500 step 20) for (n in 1..10) {
            val t = ContactTiles.fit(w, h, n)
            assertTrue("$w×$h, $n → $t", t.cols * t.face <= w && t.rows * (t.face + ContactTiles.NAME_DP) <= h)
        }
    }

    @Test fun nombresCortosSinConfundir() {
        assertEquals(listOf("Rosa", "Luis"), ContactTiles.shortNames(listOf("Rosa Díaz", "Luis Soto")))
        assertEquals(listOf("Rosa Díaz", "Rosa Paz"), ContactTiles.shortNames(listOf("Rosa Díaz", "Rosa Paz")))
        assertEquals(listOf("Dr. Soto", "妈妈"), ContactTiles.shortNames(listOf("Dr. Soto", "妈妈")))
    }

    @Test fun iniciales() {
        assertEquals("Á", ContactTiles.initial("ángela"))
        assertEquals("P", ContactTiles.initial("★ Papá"))
        assertEquals("", ContactTiles.initial("★"))
    }
}
