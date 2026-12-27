package headlink.app

import kotlin.math.pow

/** Contraste entre colores (fórmula de WCAG: 1 = iguales, 21 = negro sobre blanco). Colores ARGB opacos. */
object Contrast {
    fun ratio(a: Int, b: Int): Float {
        val x = luminance(a); val y = luminance(b)
        return ((maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)).toFloat()
    }

    /** `from` acercado a `ink` solo lo necesario para que se distinga de `background`; si no alcanza, `ink`. */
    fun toward(from: Int, ink: Int, background: Int, min: Float): Int =
        (0..STEPS).firstNotNullOfOrNull { i -> mix(from, ink, i).takeIf { ratio(it, background) >= min } } ?: opaque(ink)

    /** Raya de la app principal sobre la barra: el color del tema, que resalte. */
    fun mark(accent: Int, ink: Int, bar: Int) = toward(accent, ink, bar, MARK)
    /** Raya de la otra app: visible, pero siempre menos. */
    fun quietMark(ink: Int, bar: Int) = toward(bar, ink, bar, MARK_QUIET)

    private fun mix(a: Int, b: Int, step: Int): Int {
        fun channel(shift: Int): Int {
            val x = a shr shift and 0xFF; val y = b shr shift and 0xFF
            return (x + (y - x) * step / STEPS) shl shift
        }
        return opaque(channel(16) or channel(8) or channel(0))
    }

    private fun opaque(c: Int) = c or 0xFF000000.toInt()

    private fun luminance(c: Int): Double {
        fun linear(shift: Int): Double {
            val v = (c shr shift and 0xFF) / 255.0
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }

    private const val MARK = 6f
    private const val MARK_QUIET = 2.5f
    private const val STEPS = 20
}
