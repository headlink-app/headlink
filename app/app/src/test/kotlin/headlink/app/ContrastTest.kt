package headlink.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContrastTest {
    private fun c(rgb: Int) = rgb or 0xFF000000.toInt()

    @Test fun extremos() {
        assertEquals(21f, Contrast.ratio(c(0x000000), c(0xFFFFFF)), 0.01f)
        assertEquals(1f, Contrast.ratio(c(0x123456), c(0x123456)), 0.001f)
    }

    /** acento, tinta, barra (opaca) de los temas: la raya de la app principal siempre se nota más que la otra. */
    @Test fun laPrincipalSiempreSeNotaMas() {
        val themes = mapOf(
            "headlink" to Triple(0x0B6E34, 0x3CFF7A, 0x000402), "oscuro" to Triple(0x1A73E8, 0xFFFFFF, 0x070809),
            "claro" to Triple(0x1A73E8, 0xFFFFFF, 0x1C1D21), "escáner" to Triple(0xB00E0A, 0xFFFFFF, 0x030000),
            "vfd" to Triple(0x0B7A66, 0xFFFFFF, 0x010303), "synthwave" to Triple(0xFF2E88, 0xFFFFFF, 0x080218),
            "gel" to Triple(0x2C7BE0, 0x1C1C1E, 0xF3F5F7), "lcd" to Triple(0x1F2A17, 0xC3D09A, 0x4E5E3A),
        )
        for ((name, t) in themes) {
            val (accent, ink, bar) = t.toList().map(::c)
            val main = Contrast.ratio(Contrast.mark(accent, ink, bar), bar)
            val other = Contrast.ratio(Contrast.quietMark(ink, bar), bar)
            assertTrue("$name: $main contra $other", main >= other * 1.4f)
            assertTrue("$name: la otra se ve ($other)", other >= 2.4f)
        }
    }

    @Test fun unColorQueYaSeDistingueNoCambia() = assertEquals(c(0xFFEE00), Contrast.toward(c(0xFFEE00), c(0xFFFFFF), c(0x000000), 6f))
}
