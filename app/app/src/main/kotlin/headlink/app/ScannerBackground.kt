package headlink.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Fondo del tema Escáner rojo (homenaje al auto fantástico de los 80; diseño propio): negro con un leve resplandor
 * rojo y una barra de luces que barre de lado a lado dejando una estela, en la franja libre entre las tarjetas y el
 * dock ([scanFraction]), donde nada la tapa.
 *
 * 20 fps: va como video al auto.
 */
class ScannerBackground(
    context: Context,
    private val red: Int,
    /** Centro de la barra, como fracción del alto (por defecto, la franja entre tarjetas y dock del dashboard). */
    private val scanFraction: Float = 385f / 480f,
    /** Alto de cada luz, como fracción del alto. */
    private val ledFraction: Float = 10f / 480f,
) : View(context) {

    private val bg = Paint()
    private val glow = Paint()
    private val led = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rail = Paint()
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
        bg.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.rgb(0x0E, 0x02, 0x02), Color.rgb(0x00, 0x00, 0x00), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bg)
        val y = h * scanFraction

        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val angle = t * 2f * PI.toFloat() / PERIOD_S
        val head = 0.5f - 0.5f * cos(angle) // 0..1, más lento en los extremos (como el original)
        val movingRight = sin(angle) > 0

        // Resplandor que acompaña a la cabeza.
        glow.shader = RadialGradient(w * head, y, h * 0.55f,
            Color.argb(0x46, Color.red(red), Color.green(red), Color.blue(red)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, glow)

        val segH = h * ledFraction
        val cell = w / SEGMENTS
        val segW = cell * 0.78f
        rail.color = Color.argb(0x30, Color.red(red), Color.green(red), Color.blue(red))
        canvas.drawRect(0f, y - segH * 0.7f, w, y + segH * 0.7f, rail)
        for (i in 0 until SEGMENTS) {
            val pos = (i + 0.5f) / SEGMENTS
            val d = (pos - head) * SEGMENTS // distancia en segmentos (con signo)
            val behind = if (movingRight) d < 0 else d > 0
            val level = if (behind) exp(-abs(d) / TRAIL) else exp(-abs(d) / 0.5f)
            val x = i * cell + (cell - segW) / 2
            led.color = Color.argb((0x22 + 0xDD * level).toInt().coerceAtMost(0xFF), Color.red(red), Color.green(red), Color.blue(red))
            canvas.drawRoundRect(x, y - segH / 2, x + segW, y + segH / 2, segH * 0.2f, segH * 0.2f, led)
            if (level > 0.15f) {
                halo.color = Color.argb((0x78 * level).toInt(), Color.red(red), Color.green(red), Color.blue(red))
                canvas.drawRoundRect(x - segW * 0.25f, y - segH * 1.4f, x + segW * 1.25f, y + segH * 1.4f, segH, segH, halo)
            }
        }
    }

    private companion object {
        const val FPS = 20
        const val SEGMENTS = 24
        const val TRAIL = 3.5f // largo de la estela, en segmentos
        const val PERIOD_S = 2.6f // ida y vuelta
    }
}
