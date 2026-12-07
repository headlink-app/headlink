package headlink.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View

/**
 * Piezas del tema LCD de bolsillo (pantallas de cristal líquido verdosas de los celulares y portátiles de los 90;
 * diseño propio, paleta propia de cuatro tonos). Estáticas: no generan video de más.
 */

/** Hora o texto que dibuja una vista propia (7 segmentos, píxeles). */
interface ClockFace {
    var text: String
}

/** Fondo de LCD: verde claro con la cuadrícula de píxeles apenas visible y sombra en los bordes de arriba e izquierda. */
class LcdBackground(context: Context, private val light: Int, private val dark: Int) : View(context) {
    private val grid = Paint()
    private val topShade = Paint()
    private val leftShade = Paint()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        grid.color = Color.argb(0x14, Color.red(dark), Color.green(dark), Color.blue(dark))
        val shade = Color.argb(0x40, Color.red(dark), Color.green(dark), Color.blue(dark))
        topShade.shader = LinearGradient(0f, 0f, 0f, h * 0.05f, shade, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        leftShade.shader = LinearGradient(0f, 0f, w * 0.02f, 0f, shade, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(light)
        val step = (h / 160f).coerceAtLeast(2f) // tamaño de un «píxel» del LCD
        var x = 0f
        while (x < w) { canvas.drawRect(x, 0f, x + 1f, h, grid); x += step }
        var y = 0f
        while (y < h) { canvas.drawRect(0f, y, w, y + 1f, grid); y += step }
        canvas.drawRect(0f, 0f, w, h, topShade)
        canvas.drawRect(0f, 0f, w, h, leftShade)
    }

    companion object {
        /** Filtro que pasa una imagen a escala de grises y la lleva a la paleta (de [dark] a [light]). */
        fun monochrome(dark: Int, light: Int): ColorMatrixColorFilter {
            fun row(d: Int, l: Int): FloatArray {
                val k = (l - d) / 255f
                return floatArrayOf(0.299f * k, 0.587f * k, 0.114f * k, 0f, d.toFloat())
            }
            return ColorMatrixColorFilter(ColorMatrix(
                row(Color.red(dark), Color.red(light)) + row(Color.green(dark), Color.green(light)) +
                    row(Color.blue(dark), Color.blue(light)) + floatArrayOf(0f, 0f, 0f, 1f, 0f),
            ))
        }
    }
}

/** Hora en letra de píxeles (3×5) con los píxeles apagados apenas marcados, como el «fantasma» de un LCD. */
class PixelClock(context: Context, private val on: Int) : View(context), ClockFace {

    override var text: String = ""
        set(value) { if (field != value) { field = value; invalidate() } }

    private val lit = Paint().apply { color = on }
    private val ghost = Paint().apply { color = Color.argb(0x18, Color.red(on), Color.green(on), Color.blue(on)) }

    override fun onDraw(canvas: Canvas) {
        val cols = text.sumOf { if (it == ':') 2 else 4 }.coerceAtLeast(1) - 1
        val p = minOf(height / 5f, width / cols.toFloat())
        var x = (width - cols * p) / 2f
        val top = (height - 5 * p) / 2f
        val gap = p * 0.12f
        for (c in text) {
            val glyph = if (c == ':') COLON else FONT[c] ?: continue
            val w = if (c == ':') 1 else 3
            for (row in 0 until 5) for (col in 0 until w) {
                val bit = glyph[row] shr (w - 1 - col) and 1
                canvas.drawRect(x + col * p + gap, top + row * p + gap, x + (col + 1) * p - gap, top + (row + 1) * p - gap,
                    if (bit == 1) lit else ghost)
            }
            x += (w + 1) * p
        }
    }

    private companion object {
        val COLON = intArrayOf(0, 1, 0, 1, 0)
        /** Cada fila de 3 bits, de arriba abajo. */
        val FONT = mapOf(
            '0' to intArrayOf(7, 5, 5, 5, 7), '1' to intArrayOf(2, 6, 2, 2, 7), '2' to intArrayOf(7, 1, 7, 4, 7),
            '3' to intArrayOf(7, 1, 7, 1, 7), '4' to intArrayOf(5, 5, 7, 1, 1), '5' to intArrayOf(7, 4, 7, 1, 7),
            '6' to intArrayOf(7, 4, 7, 5, 7), '7' to intArrayOf(7, 1, 2, 2, 2), '8' to intArrayOf(7, 5, 7, 5, 7),
            '9' to intArrayOf(7, 5, 7, 1, 7), ' ' to intArrayOf(0, 0, 0, 0, 0),
        )
    }
}
