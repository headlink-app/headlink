package headlink.app

import headlink.app.HomeDock.Position.BOTTOM
import headlink.app.HomeDock.Position.LEFT
import headlink.app.HomeDock.Position.RIGHT
import org.junit.Test
import kotlin.test.assertEquals

class HomeDockTest {
    @Test fun `a un costado en las pantallas anchas y abajo en las demas`() {
        listOf(1920 to 720, 1280 to 480, 1920 to 1080, 1280 to 720, 1024 to 600, 1024 to 536, 800 to 480)
            .forEach { (w, h) -> assertEquals(false, HomeDock.isTall(w, h), "${w}x$h") }
        listOf(1024 to 768, 800 to 600, 1304 to 920, 768 to 1024, 600 to 1024).forEach { (w, h) -> assertEquals(true, HomeDock.isTall(w, h), "${w}x$h") }
    }

    @Test fun `se queda en el borde mas cercano`() {
        assertEquals(RIGHT, HomeDock.targetAt(0.96f, 0.78f, LEFT))
        assertEquals(BOTTOM, HomeDock.targetAt(0.4f, 0.95f, LEFT))
        assertEquals(LEFT, HomeDock.targetAt(0.05f, 0.5f, BOTTOM))
    }

    @Test fun `un tiron corto no la muda`() {
        assertEquals(BOTTOM, HomeDock.targetAt(0.03f, 0.9f, BOTTOM)) // desde Inicio, en la esquina
        assertEquals(LEFT, HomeDock.targetAt(0.08f, 0.93f, LEFT)) // desde Voz, en la esquina
        assertEquals(RIGHT, HomeDock.targetAt(0.5f, 0.5f, RIGHT))
    }
}
