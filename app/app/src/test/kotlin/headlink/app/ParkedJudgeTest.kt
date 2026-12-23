package headlink.app

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParkedJudgeTest {
    private val judge = ParkedJudge()
    private fun speed(mps: Float, seconds: IntRange) = seconds.forEach { judge.speed(mps, it * 1000L) }
    private fun shake(v: Float, seconds: IntRange) = seconds.forEach { judge.shake(v, it * 1000L) }
    private fun parked(second: Int) = judge.parked(second * 1000L)

    @Test fun `sin ninguna senal no esta detenido`() = assertFalse(parked(100))

    @Test fun `detenido desde el principio`() {
        speed(0f, 0..3); assertFalse(parked(3))
        speed(0.3f, 4..5); assertTrue(parked(5))
    }

    @Test fun `en un semaforo no aparece y al arrancar se va enseguida`() {
        speed(12f, 0..60); speed(0f, 61..80); assertFalse(parked(80))
        speed(0f, 81..92); assertTrue(parked(92))
        judge.speed(3f, 93_000); assertFalse(parked(93))
    }

    @Test fun `con gps la vibracion no cuenta`() {
        speed(15f, 0..10); shake(0.01f, 11..19); assertFalse(parked(19))
    }

    @Test fun `sin gps hace falta que no vibre`() {
        shake(0.4f, 0..20); assertFalse(parked(20))
        shake(0.02f, 21..26); assertTrue(parked(26))
        judge.shake(0.4f, 27_000); assertFalse(parked(27))
    }

    @Test fun `en un tunel el gps se pierde pero el auto vibra`() {
        speed(20f, 0..10); shake(0.3f, 11..200); assertFalse(parked(200))
    }

    @Test fun `en marcha solo tras varios segundos seguidos`() {
        shake(0.02f, 0..5); judge.shake(0.4f, 6_000); assertFalse(judge.moving(6_000))
        judge.shake(0.02f, 7_000); assertFalse(judge.moving(20_000))
        speed(5f, 20..23); assertTrue(judge.moving(23_000))
    }
}
