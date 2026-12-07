package headlink.protocol

import headlink.protocol.TouchTracker.Companion.ACTION_DOWN
import headlink.protocol.TouchTracker.Companion.ACTION_MOVE
import headlink.protocol.TouchTracker.Companion.ACTION_POINTER_DOWN
import headlink.protocol.TouchTracker.Companion.ACTION_POINTER_UP
import headlink.protocol.TouchTracker.Companion.ACTION_UP
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TouchTrackerTest {
    private fun ev(type: TouchAction, x: Int, y: Int, slot: Int = 0) = ScreenEvent(type.value, x, y, slot)

    @Test fun toqueDeUnDedo() {
        val t = TouchTracker()
        assertEquals(ACTION_DOWN, t.onEvent(ev(TouchAction.DOWN, 10, 20))!!.action)
        assertEquals(ACTION_MOVE, t.onEvent(ev(TouchAction.MOVE, 12, 20))!!.action)
        val up = t.onEvent(ev(TouchAction.UP, 12, 20))!!
        assertEquals(ACTION_UP, up.action)
        assertEquals(listOf(TouchTracker.Pointer(0, 12f, 20f)), up.pointers)
        assertEquals(0, t.pointersDown)
    }

    /** Secuencia real del auto con dos dedos (registro de sesión 2026-12-05 13:27:47), con movimientos agregados. */
    @Test fun pellizcoComoLoMandaElAuto() {
        val t = TouchTracker()
        val down0 = t.onEvent(ev(TouchAction.DOWN, 751, 556, 0))!!
        assertEquals(ACTION_DOWN, down0.action)
        assertNull(t.onEvent(ev(TouchAction.DOWN, 751, 556, 0)), "DOWN repetido del dedo 0")
        val down1 = t.onEvent(ev(TouchAction.DOWN, 1092, 511, 1))!!
        assertEquals(ACTION_POINTER_DOWN, down1.actionMasked)
        assertEquals(1, down1.actionIndex)
        assertEquals(2, down1.pointers.size)

        val move = t.onEvent(ev(TouchAction.MOVE, 600, 540, 0))!!
        assertEquals(ACTION_MOVE, move.action)
        assertEquals(listOf(TouchTracker.Pointer(0, 600f, 540f), TouchTracker.Pointer(1, 1092f, 511f)), move.pointers)
        t.onEvent(ev(TouchAction.MOVE, 1300, 515, 1))

        val up0 = t.onEvent(ev(TouchAction.UP, 466, 521, 0))!!
        assertEquals(ACTION_POINTER_UP, up0.actionMasked)
        assertEquals(0, up0.actionIndex)
        assertEquals(2, up0.pointers.size)
        val up1 = t.onEvent(ev(TouchAction.UP, 1535, 521, 1))!!
        assertEquals(ACTION_UP, up1.action)
        assertEquals(listOf(TouchTracker.Pointer(1, 1535f, 521f)), up1.pointers)
        assertNull(t.onEvent(ev(TouchAction.UP, 1535, 521, 0)), "UP final del dedo 0, ya levantado")
        assertEquals(0, t.pointersDown)
    }

    @Test fun levantaPrimeroElSegundoDedo() {
        val t = TouchTracker()
        t.onEvent(ev(TouchAction.DOWN, 100, 100, 0))
        t.onEvent(ev(TouchAction.DOWN, 300, 100, 1))
        val up1 = t.onEvent(ev(TouchAction.UP, 320, 100, 1))!!
        assertEquals(ACTION_POINTER_UP or (1 shl 8), up1.action)
        assertEquals(ACTION_MOVE, t.onEvent(ev(TouchAction.MOVE, 110, 100, 0))!!.action)
        assertEquals(listOf(TouchTracker.Pointer(0, 110f, 100f)), t.onEvent(ev(TouchAction.UP, 110, 100, 0))!!.pointers)
    }

    @Test fun ignoraTeclasYTercerDedo() {
        val t = TouchTracker()
        assertNull(t.onEvent(ScreenEvent(TouchAction.KEY.value, 0, 0, keyValue = KeyCode.HOME)))
        assertNull(t.onEvent(ev(TouchAction.DOWN, 1, 1, 2)))
        assertNull(t.onEvent(ev(TouchAction.MOVE, 1, 1, 0)), "MOVE sin DOWN")
    }
}
