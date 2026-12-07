package headlink.app

import android.content.Context
import android.graphics.Bitmap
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
import kotlin.math.sin
import kotlin.random.Random

/**
 * Fondo del tema Aero (estética «Frutiger Aero» de 2006–2010; diseño propio): cielo azul luminoso con el sol y un
 * destello de lente arriba a la izquierda, dos colinas de pasto verde y burbujas de vidrio que suben despacio.
 *
 * La burbuja se dibuja una vez en un bitmap y se reutiliza escalada; 20 fps: va como video al auto.
 */
class AeroBackground(context: Context) : View(context) {

    private class Bubble(val x: Float, val size: Float, val speed: Float, val sway: Float, val offset: Float)

    private val rnd = Random(2007)
    private val bubbles = List(BUBBLES) {
        Bubble(x = rnd.nextFloat(), size = 0.04f + rnd.nextFloat() * 0.10f, speed = 0.015f + rnd.nextFloat() * 0.025f,
            sway = 0.01f + rnd.nextFloat() * 0.02f, offset = rnd.nextFloat())
    }
    private val sky = Paint()
    private val sun = Paint()
    private val flare = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backHill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frontHill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(0x70, 0xFF, 0xFF, 0xFF) }
    private val bubblePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var backPath = Path()
    private var frontPath = Path()
    private var frontEdge = Path()
    private var bubble: Bitmap? = null
    private val dst = RectF()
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
        val wf = w.toFloat()
        val hf = h.toFloat()
        sky.shader = LinearGradient(0f, 0f, 0f, hf * 0.8f,
            intArrayOf(Color.rgb(0x1F, 0x7F, 0xE0), Color.rgb(0x5C, 0xB8, 0xF5), Color.rgb(0xC8, 0xEE, 0xFF)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        sun.shader = RadialGradient(wf * 0.10f, hf * 0.02f, hf * 0.65f,
            intArrayOf(Color.argb(0xE0, 0xFF, 0xFF, 0xFF), Color.argb(0x50, 0xFF, 0xFF, 0xF0), Color.TRANSPARENT),
            floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
        backHill.shader = LinearGradient(0f, hf * 0.70f, 0f, hf, Color.rgb(0xA8, 0xE6, 0x6A), Color.rgb(0x4E, 0xB4, 0x3C), Shader.TileMode.CLAMP)
        frontHill.shader = LinearGradient(0f, hf * 0.78f, 0f, hf, Color.rgb(0x6C, 0xD0, 0x3E), Color.rgb(0x1E, 0x84, 0x2C), Shader.TileMode.CLAMP)
        backPath = Path().apply {
            moveTo(0f, hf * 0.80f)
            quadTo(wf * 0.30f, hf * 0.66f, wf * 0.62f, hf * 0.76f)
            quadTo(wf * 0.85f, hf * 0.83f, wf, hf * 0.74f)
            lineTo(wf, hf); lineTo(0f, hf); close()
        }
        frontEdge = Path().apply {
            moveTo(0f, hf * 0.90f)
            quadTo(wf * 0.40f, hf * 0.76f, wf, hf * 0.86f)
        }
        frontPath = Path(frontEdge).apply { lineTo(wf, hf); lineTo(0f, hf); close() }
        shine.strokeWidth = hf / 240f
        bubble = makeBubble((hf * 0.3f).toInt().coerceIn(16, 256))
    }

    /** Burbuja de vidrio: casi transparente al centro, borde más blanco y un brillo arriba a la izquierda. */
    private fun makeBubble(size: Int): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val r = size / 2f
        c.drawCircle(r, r, r * 0.96f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(r, r, r, intArrayOf(Color.argb(0x10, 0xFF, 0xFF, 0xFF), Color.argb(0x26, 0xE8, 0xF8, 0xFF), Color.argb(0x80, 0xFF, 0xFF, 0xFF)),
                floatArrayOf(0f, 0.75f, 1f), Shader.TileMode.CLAMP)
        })
        c.drawCircle(r, r, r * 0.95f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = size / 40f; color = Color.argb(0x90, 0xFF, 0xFF, 0xFF)
        })
        c.drawOval(r * 0.45f, r * 0.30f, r * 0.95f, r * 0.62f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, r * 0.30f, 0f, r * 0.62f, Color.argb(0xC0, 0xFF, 0xFF, 0xFF), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        })
        return b
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, sky)
        canvas.drawRect(0f, 0f, w, h, sun)
        // Destello de lente: círculos tenues en diagonal desde el sol.
        for ((i, f) in floatArrayOf(0.22f, 0.34f, 0.52f).withIndex()) {
            flare.color = Color.argb(0x22 - i * 6, 0xFF, 0xFF, 0xFF)
            canvas.drawCircle(w * (0.10f + f * 0.9f), h * (0.02f + f * 0.55f), h * (0.05f + i * 0.03f), flare)
        }
        canvas.drawPath(backPath, backHill)
        canvas.drawPath(frontPath, frontHill)
        canvas.drawPath(frontEdge, shine)

        val bmp = bubble ?: return
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        for (b in bubbles) {
            val travel = (b.offset + t * b.speed) % 1f // 0 = abajo, 1 = arriba
            val size = b.size * h
            val cx = w * b.x + sin((t * 0.6f + b.offset * 6f).toDouble()).toFloat() * b.sway * w
            val cy = h * 1.1f - travel * h * 1.3f
            bubblePaint.alpha = (0xFF * (1f - travel * 0.6f)).toInt()
            dst.set(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2)
            canvas.drawBitmap(bmp, null, dst, bubblePaint)
        }
    }

    private companion object {
        const val FPS = 20
        const val BUBBLES = 14
    }
}
