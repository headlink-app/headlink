package headlink.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View

/**
 * Vistas del tema Eléctrico (homenaje a los menús de consola de mediados de los 2000 con «hojas» inclinadas y un
 * anillo de luz verde; diseño propio, sin logos ni gráficos de consolas). Ambas se redibujan a 20 fps: el dashboard
 * va como video al auto y una animación lenta no necesita más.
 */
private const val FPS = 20

/**
 * Fondo: degradado grafito, un resplandor de [glow] detrás del micrófono y varias «hojas» de luz inclinadas,
 * translúcidas, que se desplazan despacio de un lado a otro.
 */
class BladeBackground(context: Context, private val top: Int, private val bottom: Int, private val glow: Int) : View(context) {

    private class Blade(val x: Float, val width: Float, val speed: Float, val alpha: Int)

    private val blades = listOf(
        Blade(x = 0.10f, width = 0.16f, speed = 0.010f, alpha = 0x10),
        Blade(x = 0.38f, width = 0.07f, speed = 0.016f, alpha = 0x0C),
        Blade(x = 0.62f, width = 0.22f, speed = 0.007f, alpha = 0x0A),
        Blade(x = 0.86f, width = 0.05f, speed = 0.020f, alpha = 0x14),
    )
    private val bgPaint = Paint()
    private val glowPaint = Paint()
    private val bladePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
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
        bgPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        glowPaint.shader = RadialGradient(w / 2f, h * 0.40f, h * 0.75f,
            Color.argb(0x38, Color.red(glow), Color.green(glow), Color.blue(glow)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        bladePaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        edge.strokeWidth = h / 360f
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        canvas.drawRect(0f, 0f, w, h, glowPaint)
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val lean = h * 0.35f // inclinación: la base está corrida a la izquierda respecto de la parte de arriba
        val span = w + lean + w * 0.3f
        for (b in blades) {
            // Recorre la pantalla de izquierda a derecha y vuelve a entrar por la izquierda.
            val x = ((b.x + t * b.speed) % 1f) * span - w * 0.3f
            val bw = b.width * w
            path.reset()
            path.moveTo(x + lean, 0f)
            path.lineTo(x + lean + bw, 0f)
            path.lineTo(x + bw, h)
            path.lineTo(x, h)
            path.close()
            bladePaint.alpha = b.alpha
            canvas.drawPath(path, bladePaint)
            edge.color = Color.argb(b.alpha * 2, 0xFF, 0xFF, 0xFF)
            canvas.drawLine(x + lean, 0f, x, h, edge)
        }
    }
}

/**
 * Anillo de luz de [color] alrededor del micrófono: en cuatro segmentos girando y latiendo suavemente (Eléctrico) o,
 * con [pulse], un círculo entero que late como un corazón (Escáner rojo).
 */
class EnergyRing(context: Context, private val color: Int, private val pulse: Boolean = false) : View(context) {

    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()
    private val start = SystemClock.uptimeMillis()
    private val frame = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 1000L / FPS)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(frame) }
    override fun onDetachedFromWindow() { removeCallbacks(frame); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        val stroke = size * 0.045f
        val inset = stroke * 1.6f
        oval.set(width / 2f - size / 2 + inset, height / 2f - size / 2 + inset, width / 2f + size / 2 - inset, height / 2f + size / 2 - inset)
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val beat = if (pulse) {
            // Dos golpes y una pausa, cada 1,2 s.
            val p = (t % 1.2f) / 1.2f
            0.45f + 0.55f * maxOf(kotlin.math.exp(-((p - 0.08f) * 18f).let { it * it }), 0.7f * kotlin.math.exp(-((p - 0.3f) * 18f).let { it * it }))
        } else 0.75f + 0.25f * kotlin.math.sin(t * 2f) // latido lento
        val rotation = t * 18f
        halo.strokeWidth = stroke * 3f
        halo.color = Color.argb((0x30 * beat).toInt(), Color.red(color), Color.green(color), Color.blue(color))
        core.strokeWidth = stroke
        core.color = Color.argb((0xFF * beat).toInt(), Color.red(color), Color.green(color), Color.blue(color))
        if (pulse) {
            canvas.drawArc(oval, 0f, 360f, false, halo)
            canvas.drawArc(oval, 0f, 360f, false, core)
            return
        }
        for (i in 0 until 4) {
            val from = rotation + i * 90f + 8f
            canvas.drawArc(oval, from, 74f, false, halo)
            canvas.drawArc(oval, from, 74f, false, core)
        }
    }
}
