package headlink.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.random.Random

/**
 * Fondo del tema Moderno: el degradado de siempre y unas pocas líneas finas que se van dibujando de lado a lado, de un
 * tono apenas distinto al fondo ([line]); la estela se difumina detrás de la punta hasta desaparecer. Cada línea sale
 * a una altura y velocidad al azar y, cuando su estela termina de salir, vuelve a empezar en otro lugar.
 *
 * Sutil a propósito (es el tema de todos los días) y a 20 fps: va como video al auto.
 */
class LinesBackground(
    context: Context,
    private val top: Int,
    private val bottom: Int,
    /** Color de las líneas, con su transparencia (la punta usa este alfa; la estela baja hasta 0). */
    private val line: Int,
) : View(context) {

    private class Streak(
        var y: Float = 0f,
        /** Posición de la punta, como fracción del ancho (puede estar fuera de 0..1 al entrar o salir). */
        var head: Float = 0f,
        /** Fracciones del ancho por segundo; negativa = de derecha a izquierda. */
        var speed: Float = 0f,
        /** Largo de la estela, como fracción del ancho. */
        var trail: Float = 0f,
        var width: Float = 0f,
        /** Momento (s) en que empieza a dibujarse: las líneas no salen todas juntas. */
        var startAt: Float = 0f,
    )

    private val bg = Paint()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val random = Random(SystemClock.uptimeMillis())
    private val streaks = List(COUNT) { Streak() }
    private var trailShader: LinearGradient? = null
    private var lastT = 0f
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
        bg.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        // Estela de 0 a 1 px de largo, transparente → color de la línea; se estira y mueve con una matriz por línea.
        trailShader = LinearGradient(0f, 0f, 1f, 0f, Color.argb(0, Color.red(line), Color.green(line), Color.blue(line)), line,
            Shader.TileMode.CLAMP)
        val now = (SystemClock.uptimeMillis() - start) / 1000f
        streaks.forEachIndexed { i, s -> respawn(s, h, now + i * STAGGER_S * random.nextFloat()) }
    }

    /** Nueva altura, sentido, velocidad y largo; empieza en [at] con la estela entera fuera de la pantalla. */
    private fun respawn(s: Streak, h: Int, at: Float) {
        s.y = h * (MARGIN + (1 - 2 * MARGIN) * random.nextFloat())
        s.trail = TRAIL_MIN + (TRAIL_MAX - TRAIL_MIN) * random.nextFloat()
        val speed = SPEED_MIN + (SPEED_MAX - SPEED_MIN) * random.nextFloat()
        val rightward = random.nextBoolean()
        s.speed = if (rightward) speed else -speed
        s.head = if (rightward) 0f else 1f
        s.width = resources.displayMetrics.density * (1f + random.nextFloat())
        s.startAt = at
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bg)
        val shader = trailShader ?: return
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val dt = (t - lastT).coerceIn(0f, 0.2f) // tras una pausa (pantalla oculta) no saltan
        lastT = t
        for (s in streaks) {
            if (t < s.startAt) continue
            s.head += s.speed * dt
            val rightward = s.speed > 0
            val tail = if (rightward) s.head - s.trail else s.head + s.trail
            // La estela terminó de salir: otra línea, en otro lugar y después de una pausa.
            if ((rightward && tail > 1f) || (!rightward && tail < 0f)) {
                respawn(s, height, t + PAUSE_MIN_S + (PAUSE_MAX_S - PAUSE_MIN_S) * random.nextFloat())
                continue
            }
            val headX = s.head.coerceIn(0f, 1f) * w
            val tailX = tail * w
            // Gradiente de 0..1 px llevado a tailX..headX (también al revés si va hacia la izquierda).
            matrix.setScale(s.head * w - tailX, 1f)
            matrix.postTranslate(tailX, 0f)
            shader.setLocalMatrix(matrix)
            paint.shader = shader
            paint.strokeWidth = s.width
            canvas.drawLine(tailX.coerceIn(0f, w), s.y, headX, s.y, paint)
            // Punta un poco más marcada mientras se dibuja.
            if (s.head in 0f..1f) {
                dot.color = line
                canvas.drawCircle(headX, s.y, s.width * 1.2f, dot)
            }
        }
    }

    private companion object {
        const val FPS = 20
        const val COUNT = 6
        const val MARGIN = 0.06f // ni pegadas arriba ni abajo
        const val SPEED_MIN = 0.10f // fracciones del ancho por segundo (cruzan en 4 a 10 s)
        const val SPEED_MAX = 0.25f
        const val TRAIL_MIN = 0.25f
        const val TRAIL_MAX = 0.55f
        const val STAGGER_S = 8f
        const val PAUSE_MIN_S = 0.5f
        const val PAUSE_MAX_S = 4f
    }
}
