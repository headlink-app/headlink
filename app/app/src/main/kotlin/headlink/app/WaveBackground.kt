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
import kotlin.math.PI
import kotlin.math.sin

/**
 * Fondo animado de los temas: degradado de [top] a [bottom], un resplandor suave arriba a la izquierda y, según
 * [style], varias cintas de luz finas (Onda) o una banda ancha y difusa con un hilo brillante (Portátil), ondulando
 * despacio a lo ancho de la pantalla.
 *
 * Se redibuja a [FPS] cuadros por segundo (no a 60): el dashboard se codifica en video para el auto y una animación
 * lenta no necesita más; así el encoder y el Wi‑Fi trabajan poco.
 */
class WaveBackground(
    context: Context,
    private val top: Int,
    private val bottom: Int,
    private val style: Style = Style.RIBBONS,
) : View(context) {

    enum class Style { RIBBONS, BAND }

    /** Una cinta: borde superior `base + amp·sin(k·x + fase)`, grosor que respira a lo largo de x. */
    private class Ribbon(
        val base: Float, val amp: Float, val waves: Float, val speed: Float,
        val thick: Float, val thickWaves: Float, val alpha: Int, val offset: Float,
    )

    private val ribbons = if (style == Style.BAND) listOf(
        // Banda ancha: el relleno lleva un degradado vertical (ver onSizeChanged), más claro cerca del hilo de arriba.
        Ribbon(base = 0.52f, amp = 0.06f, waves = 0.9f, speed = 0.03f, thick = 0.30f, thickWaves = 0.6f, alpha = 0xFF, offset = 0f),
        Ribbon(base = 0.60f, amp = 0.05f, waves = 1.2f, speed = -0.02f, thick = 0.18f, thickWaves = 0.8f, alpha = 0x90, offset = 2.3f),
    ) else listOf(
        Ribbon(base = 0.58f, amp = 0.07f, waves = 1.1f, speed = 0.05f, thick = 0.10f, thickWaves = 0.7f, alpha = 0x1A, offset = 0f),
        Ribbon(base = 0.62f, amp = 0.09f, waves = 0.8f, speed = -0.035f, thick = 0.06f, thickWaves = 1.3f, alpha = 0x14, offset = 1.7f),
        Ribbon(base = 0.55f, amp = 0.05f, waves = 1.5f, speed = 0.028f, thick = 0.035f, thickWaves = 0.9f, alpha = 0x22, offset = 3.1f),
        Ribbon(base = 0.66f, amp = 0.06f, waves = 1.2f, speed = -0.022f, thick = 0.14f, thickWaves = 0.5f, alpha = 0x0E, offset = 4.4f),
    )

    private val bgPaint = Paint()
    private val glowPaint = Paint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val start = SystemClock.uptimeMillis()

    private val frame = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 1000L / FPS)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bgPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        glowPaint.shader = RadialGradient(w * 0.15f, h * 0.05f, w * 0.6f,
            Color.argb(0x30, 0xFF, 0xFF, 0xFF), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        edge.strokeWidth = h / 400f
        if (style == Style.BAND) {
            fill.shader = LinearGradient(0f, h * 0.42f, 0f, h * 0.95f,
                intArrayOf(Color.argb(0x58, 0xFF, 0xFF, 0xFF), Color.argb(0x1A, 0xFF, 0xFF, 0xFF), Color.TRANSPARENT),
                floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(frame)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frame)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        canvas.drawRect(0f, 0f, w, h, glowPaint)
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val step = w / SEGMENTS
        for (r in ribbons) {
            val phase = r.offset + t * r.speed * 2f * PI.toFloat()
            fun upper(x: Float) = h * (r.base + r.amp * sin(x / w * r.waves * 2f * PI.toFloat() + phase))
            fun lower(x: Float) = upper(x) + h * r.thick * (0.35f + 0.65f * (0.5f + 0.5f *
                sin(x / w * r.thickWaves * 2f * PI.toFloat() - phase * 0.7f)))
            path.reset()
            path.moveTo(0f, upper(0f))
            for (i in 1..SEGMENTS) path.lineTo(i * step, upper(i * step))
            for (i in SEGMENTS downTo 0) path.lineTo(i * step, lower(i * step))
            path.close()
            // Con degradado (banda) el color solo regula la opacidad de toda la cinta.
            fill.color = if (style == Style.BAND) Color.argb(r.alpha, 0, 0, 0) else Color.argb(r.alpha, 0xFF, 0xFF, 0xFF)
            canvas.drawPath(path, fill)
            // Borde superior más brillante: el «hilo» de luz de la cinta.
            path.reset()
            path.moveTo(0f, upper(0f))
            for (i in 1..SEGMENTS) path.lineTo(i * step, upper(i * step))
            edge.color = if (style == Style.BAND) Color.argb(r.alpha * 0x80 / 0xFF, 0xFF, 0xFF, 0xFF)
                else Color.argb((r.alpha * 3).coerceAtMost(0x70), 0xFF, 0xFF, 0xFF)
            canvas.drawPath(path, edge)
        }
    }

    private companion object {
        const val FPS = 20
        const val SEGMENTS = 96
    }
}
