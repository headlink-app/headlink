package headlink.app

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SleepJudgeTest {
    private val long = 600_000L
    private val short = 10_000L

    @Test fun `el boton y el doble toque siempre se atienden`() {
        val j = SleepJudge()
        repeat(4) {
            assertTrue(j.shouldWake(SleepJudge.POWER_BUTTON, short))
            assertTrue(j.shouldWake(SleepJudge.DOUBLE_TAP, short))
        }
        assertFalse(j.systemSleeps)
    }

    @Test fun `con el tiempo de espera no se pelea, pero el boton se sigue atendiendo`() {
        val j = SleepJudge()
        assertFalse(j.shouldWake(SleepJudge.TIMEOUT, long))
        assertFalse(j.shouldWake(SleepJudge.TIMEOUT, long))
        assertTrue(j.shouldWake(SleepJudge.POWER_BUTTON, long))
        assertTrue(j.shouldWake(SleepJudge.DOUBLE_TAP, long))
    }

    @Test fun `sin motivo solo se deja si se apaga dos veces seguidas`() {
        val j = SleepJudge()
        assertTrue(j.shouldWake(null, long))
        assertTrue(j.shouldWake(null, short))
        assertFalse(j.shouldWake(null, short))
        assertFalse(j.shouldWake(null, long))
    }

    @Test fun `un motivo desconocido aislado se atiende`() {
        val j = SleepJudge()
        assertTrue(j.shouldWake(0, short))
        assertTrue(j.shouldWake(0, long))
        assertFalse(j.systemSleeps)
    }
}
