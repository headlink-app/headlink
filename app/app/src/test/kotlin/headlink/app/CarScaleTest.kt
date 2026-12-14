package headlink.app

import org.junit.Assert.assertEquals
import org.junit.Test

class CarScaleTest {
    @Test
    fun referenceStaysAt240() = assertEquals(240, CarScale.autoDpi(1920, 720))

    @Test
    fun knownResolutions() {
        // Ancho 8:3: limita el alto (480 dp).
        assertEquals(160, CarScale.autoDpi(1280, 480))
        // Más angostas: limita el ancho (960 dp), el panel entra sin encimarse.
        assertEquals(171, CarScale.autoDpi(1024, 600))
        assertEquals(133, CarScale.autoDpi(800, 480))
        assertEquals(133, CarScale.autoDpi(800, 600))
        assertEquals(213, CarScale.autoDpi(1280, 720))
        assertEquals(320, CarScale.autoDpi(1920, 1080))
    }

    /** Con el redondeo de la densidad puede faltar menos de 1 %. */
    @Test
    fun canvasIsAtLeast480By960Dp() {
        for ((w, h) in listOf(1920 to 720, 1280 to 480, 1024 to 600, 1024 to 536, 800 to 480, 1024 to 768, 1304 to 920, 1920 to 1080, 800 to 600, 1280 to 720, 768 to 1024)) {
            val dpi = CarScale.autoDpi(w, h)
            assert(h * 160f / dpi >= 475f) { "$w×$h: alto ${h * 160f / dpi} dp" }
            assert(w * 160f / dpi >= 950f) { "$w×$h: ancho ${w * 160f / dpi} dp" }
        }
    }
}
