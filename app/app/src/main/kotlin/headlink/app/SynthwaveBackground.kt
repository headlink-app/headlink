package headlink.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.pow
import kotlin.random.Random

/**
 * Fondo del tema Synthwave (estética retro de los 80, diseño propio): cielo violeta con estrellas, un sol a franjas
 * asomando en el horizonte y una cuadrícula neón que avanza hacia el conductor, como si se fuera manejando por ella.
 * Con [Palette.HEADLINK], el del tema Headlink: negro verdoso, estrellas verdes, sin sol y cuadrícula verde cian.
 *
 * Solo la cuadrícula se mueve; el resto se arma una vez por tamaño. 20 fps: va como video al auto.
 */
class SynthwaveBackground(context: Context, private val palette: Palette = Palette.SYNTHWAVE) : View(context) {

    /** Colores del cielo (arriba → horizonte), del suelo, de la cuadrícula y del resplandor del horizonte. */
    class Palette(
        val sky: IntArray,
        val groundTop: Int,
        val groundBottom: Int,
        val gridCore: Int,
        val gridHalo: Int,
        val horizonGlow: Int,
        val star: Int,
        /** Sol a franjas sobre el horizonte. */
        val sun: Boolean,
    ) {
        companion object {
            val SYNTHWAVE = Palette(
                sky = intArrayOf(Color.rgb(0x0B, 0x05, 0x24), Color.rgb(0x2A, 0x0A, 0x4A), Color.rgb(0x7A, 0x1C, 0x6E)),
                groundTop = Color.rgb(0x1E, 0x06, 0x36), groundBottom = Color.rgb(0x06, 0x01, 0x0E),
                gridCore = Color.rgb(0xFF, 0x5C, 0xD6), gridHalo = Color.argb(0x50, 0xFF, 0x2E, 0xC8),
                horizonGlow = Color.argb(0xC0, 0xFF, 0x6A, 0xD5), star = Color.WHITE, sun = true,
            )
            val HEADLINK = Palette(
                sky = intArrayOf(Color.rgb(0x00, 0x02, 0x01), Color.rgb(0x01, 0x07, 0x04), Color.rgb(0x04, 0x1C, 0x12)),
                groundTop = Color.rgb(0x02, 0x0E, 0x09), groundBottom = Color.rgb(0x00, 0x02, 0x01),
                gridCore = Color.rgb(0x2E, 0xF5, 0xC0), gridHalo = Color.argb(0x48, 0x1E, 0xF0, 0xB0),
                horizonGlow = Color.argb(0x90, 0x3C, 0xFF, 0x7A), star = Color.rgb(0x9C, 0xFF, 0xB8), sun = false,
            )
        }
    }

    private val sky = Paint()
    private val ground = Paint()
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sunGlow = Paint()
    private val horizonGlow = Paint()
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.star }
    private val gridHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = palette.gridHalo }
    private val gridCore = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = palette.gridCore }
    private var sun = Path()
    private var stars = FloatArray(0)
    private var horizon = 0f
    private val start = SystemClock.uptimeMillis()

    private val frame = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 1000L / FPS)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(frame) }
    override fun onDetachedFromWindow() { removeCallbacks(frame); super.onDetachedFromWindow() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        horizon = h * HORIZON
        sky.shader = LinearGradient(0f, 0f, 0f, horizon, palette.sky, floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        ground.shader = LinearGradient(0f, horizon, 0f, h.toFloat(), palette.groundTop, palette.groundBottom, Shader.TileMode.CLAMP)

        // Sol: medio círculo sobre el horizonte, amarillo arriba y rosa abajo, con franjas cada vez más gruesas.
        val r = h * 0.34f
        val cx = w / 2f
        sunPaint.shader = LinearGradient(0f, horizon - r, 0f, horizon, Color.rgb(0xFF, 0xE0, 0x4D), Color.rgb(0xFF, 0x2E, 0x88), Shader.TileMode.CLAMP)
        sunGlow.shader = RadialGradient(cx, horizon, r * 1.9f, Color.argb(0x70, 0xFF, 0x3E, 0x9A), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        sun = Path().apply { addCircle(cx, horizon, r, Path.Direction.CW) }
        sun.op(Path().apply { addRect(0f, horizon, w.toFloat(), h.toFloat(), Path.Direction.CW) }, Path.Op.DIFFERENCE)
        val stripes = Path()
        for (i in 0 until 6) {
            val y = horizon - r * (0.52f - i * 0.09f)
            val gap = r * (0.012f + i * 0.012f)
            stripes.addRect(0f, y, w.toFloat(), y + gap, Path.Direction.CW)
        }
        sun.op(stripes, Path.Op.DIFFERENCE)

        horizonGlow.shader = LinearGradient(0f, horizon - h * 0.02f, 0f, horizon + h * 0.03f,
            intArrayOf(Color.TRANSPARENT, palette.horizonGlow, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)

        val rnd = Random(84)
        stars = FloatArray(STARS * 3) { i ->
            when (i % 3) {
                0 -> rnd.nextFloat() * w
                1 -> rnd.nextFloat().pow(1.6f) * horizon * 0.85f // más estrellas arriba
                else -> 0.6f + rnd.nextFloat() * 1.4f
            }
        }
        gridCore.strokeWidth = h / 450f
        gridHalo.strokeWidth = h / 120f
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, horizon, sky)
        for (i in stars.indices step 3) {
            star.alpha = (0x60 + (stars[i + 2] - 0.6f) * 0x70).toInt()
            canvas.drawCircle(stars[i], stars[i + 1], stars[i + 2] * h / 480f, star)
        }
        if (palette.sun) {
            canvas.drawRect(0f, 0f, w, horizon, sunGlow)
            canvas.drawPath(sun, sunPaint)
        }
        canvas.drawRect(0f, horizon, w, h, ground)

        // Cuadrícula: líneas horizontales que se acercan (más juntas cerca del horizonte) y líneas que fugan al centro.
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val phase = (t * SPEED) % 1f
        val depth = h - horizon
        for (i in 0 until ROWS) {
            val f = (i + phase) / ROWS
            val y = horizon + depth * f.pow(2.4f)
            line(canvas, 0f, y, w, y)
        }
        val cx = w / 2f
        val spreadBottom = w / 7f
        val spreadTop = w / 70f
        for (j in -COLUMNS..COLUMNS) {
            line(canvas, cx + j * spreadTop, horizon, cx + j * spreadBottom, h)
        }
        canvas.drawRect(0f, horizon - h * 0.02f, w, horizon + h * 0.03f, horizonGlow)
    }

    private fun line(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
        canvas.drawLine(x1, y1, x2, y2, gridHalo)
        canvas.drawLine(x1, y1, x2, y2, gridCore)
    }

    private companion object {
        const val FPS = 20
        const val HORIZON = 0.60f
        const val ROWS = 9
        const val COLUMNS = 12
        const val SPEED = 0.35f // filas por segundo
        const val STARS = 60
    }
}
