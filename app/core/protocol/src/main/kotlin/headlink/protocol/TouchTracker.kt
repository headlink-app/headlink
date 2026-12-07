package headlink.protocol

/**
 * Convierte los [ScreenEvent] del auto (un evento por dedo, con `slot`) en gestos de Android con todos los dedos que
 * están tocando, para que funcionen el pellizco (zoom en Maps, video de YouTube) y los gestos de dos dedos.
 *
 * Lo que manda el autoradio de la Jetour con dos dedos ✅ (registros de sesión del auto, 2026-12-05):
 * `DOWN s0` · `DOWN s0` (repetido, al apoyar el 2.º dedo) · `DOWN s1` · movimientos · `UP s0` · `UP s1` ·
 * `UP s0` (de nuevo, con la posición del dedo 1: «todos arriba»).
 *
 * Misma lógica que CarbitLink (🔎 `C28001t1.m51572n`, inyección «Split»): estado por dedo; se ignoran el DOWN de un
 * dedo que ya está abajo (solo actualiza su posición) y el MOVE/UP de uno que ya está arriba. Con otro dedo abajo,
 * el DOWN/UP es `POINTER_DOWN`/`POINTER_UP` con el índice del dedo. Diferencia: CarbitLink solo usa el `slot` si el
 * auto anuncia multitoque (`touchMode & 1`); este auto anuncia `touchMode=0` pero manda el `slot` igual, así que aquí
 * se usa siempre (con CarbitLink el pellizco tampoco funciona en este auto).
 *
 * Sin dependencias de Android: los valores de acción son los de `MotionEvent`.
 */
public class TouchTracker(private val maxPointers: Int = 2) {

    public data class Pointer(val id: Int, val x: Float, val y: Float)

    /**
     * Un gesto listo para `MotionEvent.obtain`: [action] ya incluye el índice del dedo (`acción | índice << 8`) y
     * [pointers] va ordenado por id.
     */
    public data class Gesture(val action: Int, val pointers: List<Pointer>) {
        val actionMasked: Int get() = action and 0xFF
        val actionIndex: Int get() = action shr 8
    }

    private class State(var x: Float, var y: Float, var down: Boolean)

    private val slots = sortedMapOf<Int, State>()

    /** Cuántos dedos están tocando ahora. */
    public val pointersDown: Int get() = slots.values.count { it.down }

    /** `null` si el evento no cambia nada (repetido, de un dedo ya levantado, tecla o `slot` fuera de rango). */
    public fun onEvent(event: ScreenEvent): Gesture? {
        val type = event.action ?: return null
        if (type == TouchAction.KEY || event.slot !in 0 until maxPointers) return null
        val x = event.x.toFloat()
        val y = event.y.toFloat()
        val state = slots[event.slot]
        val wasDown = state?.down == true
        when (type) {
            TouchAction.DOWN -> if (wasDown) {
                state!!.x = x
                state.y = y
                return null
            }
            TouchAction.MOVE, TouchAction.UP -> if (!wasDown) return null
            TouchAction.KEY -> return null
        }
        val others = slots.any { (id, s) -> id != event.slot && s.down }
        val current = state ?: State(x, y, false).also { slots[event.slot] = it }
        current.x = x
        current.y = y
        current.down = type != TouchAction.UP
        // El dedo que se levanta va en su propio evento UP/POINTER_UP; después ya no.
        val pointers = slots.filter { (id, s) -> s.down || id == event.slot }.map { (id, s) -> Pointer(id, s.x, s.y) }
        val index = pointers.indexOfFirst { it.id == event.slot }
        val masked = when (type) {
            TouchAction.DOWN -> if (others) ACTION_POINTER_DOWN else ACTION_DOWN
            TouchAction.UP -> if (others) ACTION_POINTER_UP else ACTION_UP
            else -> ACTION_MOVE
        }
        val action = if (masked == ACTION_POINTER_DOWN || masked == ACTION_POINTER_UP) masked or (index shl 8) else masked
        return Gesture(action, pointers)
    }

    /** Olvida los dedos (al reconectar el auto o cambiar de pantalla a mitad de un gesto). */
    public fun reset() {
        slots.clear()
    }

    public companion object {
        public const val ACTION_DOWN: Int = 0
        public const val ACTION_UP: Int = 1
        public const val ACTION_MOVE: Int = 2
        public const val ACTION_POINTER_DOWN: Int = 5
        public const val ACTION_POINTER_UP: Int = 6
    }
}
