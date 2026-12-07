package headlink.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View

/**
 * Vistas del tema Tablero 80 (homenaje a los tableros digitales de fósforo de los autos de los 80; diseño propio).
 * Son estáticas: no hay animación, así que el dashboard casi no genera video para el auto.
 */

/** Fondo negro con una rejilla de puntos tenue (como la matriz de un display fluorescente) y un viñeteado suave. */
class DotMatrixBackground(context: Context, private val color: Int) : View(context) {
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val vignette = Paint()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        vignette.shader = RadialGradient(w / 2f, h / 2f, w * 0.7f, Color.TRANSPARENT, Color.argb(0xB0, 0, 0, 0), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(Color.rgb(0x02, 0x05, 0x05))
        val step = h / 96f
        dot.color = Color.argb(0x1C, Color.red(color), Color.green(color), Color.blue(color))
        var y = step / 2
        while (y < h) {
            var x = step / 2
            while (x < w) {
                canvas.drawCircle(x, y, step * 0.16f, dot)
                x += step
            }
            y += step
        }
        canvas.drawRect(0f, 0f, w, h, vignette)
    }
}

/**
 * Hora en dígitos de 7 segmentos, inclinados, con los segmentos apagados apenas visibles («fantasma», como en un
 * display real) y los encendidos con brillo. [text] admite dígitos, ':' y espacios.
 */
class SegmentClock(context: Context, private val segmentColor: Int) : View(context), ClockFace {

    override var text: String = ""
        set(value) { if (field != value) { field = value; invalidate() } }

    private val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = segmentColor
        setShadowLayer(5f, 0f, 0f, segmentColor)
    }
    private val ghost = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x14, Color.red(segmentColor), Color.green(segmentColor), Color.blue(segmentColor))
    }
    private val path = Path()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // el brillo (shadowLayer) en figuras necesita capa por software
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val digitW = h * 0.52f
        val colonW = h * 0.26f
        val gap = h * 0.10f
        val total = text.sumOf { (if (it == ':') colonW else digitW).toDouble() }.toFloat() + gap * (text.length - 1).coerceAtLeast(0)
        var x = (width - total) / 2f
        val skew = h * 0.10f
        for (c in text) {
            when {
                c == ':' -> {
                    val r = h * 0.055f
                    canvas.drawCircle(x + colonW / 2 + skew * 0.3f, h * 0.33f, r, lit)
                    canvas.drawCircle(x + colonW / 2 - skew * 0.3f, h * 0.70f, r, lit)
                    x += colonW + gap
                }
                c.isDigit() -> {
                    digit(canvas, x, digitW, h, skew, SEGMENTS[c - '0'])
                    x += digitW + gap
                }
                else -> x += digitW + gap
            }
        }
    }

    /** Dibuja los 7 segmentos (a b c d e f g); [on] = bits encendidos. */
    private fun digit(canvas: Canvas, x: Float, w: Float, h: Float, skew: Float, on: Int) {
        val t = h * 0.11f // grosor
        val top = t / 2
        val mid = h / 2
        val bottom = h - t / 2
        // Inclinación: cada punto se corre a la derecha según lo alto que está.
        fun sx(px: Float, py: Float) = px + skew * (1f - py / h) - skew / 2
        fun horizontal(y: Float, bit: Int) = segment(canvas, on and bit != 0,
            floatArrayOf(x + t * 0.6f, y, x + t * 1.1f, y - t / 2, x + w - t * 1.1f, y - t / 2, x + w - t * 0.6f, y, x + w - t * 1.1f, y + t / 2, x + t * 1.1f, y + t / 2), ::sx)
        fun vertical(xx: Float, y0: Float, y1: Float, bit: Int) = segment(canvas, on and bit != 0,
            floatArrayOf(xx, y0 + t * 0.6f, xx + t / 2, y0 + t * 1.1f, xx + t / 2, y1 - t * 1.1f, xx, y1 - t * 0.6f, xx - t / 2, y1 - t * 1.1f, xx - t / 2, y0 + t * 1.1f), ::sx)
        horizontal(top, A)
        vertical(x + w - t / 2, top, mid, B)
        vertical(x + w - t / 2, mid, bottom, C)
        horizontal(bottom, D)
        vertical(x + t / 2, mid, bottom, E)
        vertical(x + t / 2, top, mid, F)
        horizontal(mid, G)
    }

    private fun segment(canvas: Canvas, on: Boolean, pts: FloatArray, sx: (Float, Float) -> Float) {
        path.reset()
        for (i in pts.indices step 2) {
            val px = sx(pts[i], pts[i + 1])
            if (i == 0) path.moveTo(px, pts[i + 1]) else path.lineTo(px, pts[i + 1])
        }
        path.close()
        canvas.drawPath(path, if (on) lit else ghost)
    }

    private companion object {
        const val A = 1; const val B = 2; const val C = 4; const val D = 8; const val E = 16; const val F = 32; const val G = 64
        val SEGMENTS = intArrayOf(
            A or B or C or D or E or F, B or C, A or B or G or E or D, A or B or G or C or D, F or G or B or C,
            A or F or G or C or D, A or F or G or E or D or C, A or B or C, A or B or C or D or E or F or G, A or B or C or D or F or G,
        )
    }
}
