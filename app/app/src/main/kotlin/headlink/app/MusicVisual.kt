package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Vistas dinámicas de «Música»: reaccionan a lo que suena ([AudioPulse]) con los colores del tema. Diseño propio, en
 * homenaje a los ecualizadores y las visualizaciones de los reproductores de los 2000.
 *
 * Espiral y Caleidoscopio se dibujan sobre su propio cuadro anterior, un poco más grande, girado y apagado: de ahí la
 * estela. Van en una imagen chica que se estira. En pausa se apagan y dejan de dibujar: el video al auto queda quieto.
 */
@SuppressLint("ViewConstructor")
class MusicVisual(context: Context, private val theme: HomeTheme, private val playing: () -> Boolean) : View(context) {

    enum class Kind(val label: Int) {
        COVER(R.string.car_music_view_cover), BARS(R.string.car_music_view_bars),
        SPIRAL(R.string.car_music_view_spiral), KALEIDO(R.string.car_music_view_kaleido),
    }

    var kind = Kind.COVER
        set(value) {
            field = value
            front?.eraseColor(Color.BLACK)
            visibility = if (value == Kind.COVER) GONE else VISIBLE
            wake()
        }

    private val pulse = AudioPulse(context)
    fun allowed() = pulse.allowed()

    private val main = theme.glow ?: theme.clockGlow ?: if (theme.mono) theme.fg else theme.accent
    private val hue = FloatArray(3).also { Color.colorToHSV(main, it) }[0]
    private val peaks = FloatArray(AudioPulse.BANDS)
    private val peakHold = IntArray(AudioPulse.BANDS)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val trail = Paint(Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val matrix2 = Matrix()
    private val rect = RectF()
    private val hsv = FloatArray(3)
    private var front: Bitmap? = null
    private var back: Bitmap? = null
    private var time = 0f
    private var stillSince = 0L
    private var running = false

    private val frame = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            pulse.update(now)
            time += (1f + pulse.level * 1.5f) / FPS
            if (playing()) stillSince = now
            // Tras la pausa, el tiempo justo para que todo se apague.
            if (now - stillSince > FADE_MS) { running = false; pulse.release(); return }
            if (kind != Kind.BARS) feedback()
            invalidate()
            postDelayed(this, (1000L / FPS - (SystemClock.uptimeMillis() - now)).coerceAtLeast(1))
        }
    }

    init {
        // LCD de bolsillo: también a sus cuatro tonos.
        theme.monochrome?.let { (dark, light) ->
            setLayerType(LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = LcdBackground.monochrome(dark, light) })
        }
    }

    /** Empieza a dibujar si hace falta (al elegir una vista, al reproducir o al aparecer). */
    fun wake() {
        val wanted = kind != Kind.COVER && isAttachedToWindow
        if (!wanted) { sleep(); return }
        if (running) return
        running = true
        stillSince = SystemClock.uptimeMillis()
        removeCallbacks(frame)
        post(frame)
    }

    private fun sleep() {
        running = false
        removeCallbacks(frame)
        pulse.release()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); wake() }
    override fun onDetachedFromWindow() { sleep(); super.onDetachedFromWindow() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        val scale = BUFFER_PX.toFloat() / maxOf(w, h)
        val bw = (w * scale).toInt().coerceAtLeast(2)
        val bh = (h * scale).toInt().coerceAtLeast(2)
        front = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        back = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    }

    override fun onDraw(canvas: Canvas) {
        if (kind == Kind.BARS) return bars(canvas)
        val image = front ?: return
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawBitmap(image, null, rect, trail.apply { alpha = 255 })
    }

    // ---- Ecualizador ----

    private fun bars(canvas: Canvas) {
        canvas.drawColor(BACK)
        val pad = width * 0.05f
        val cell = (width - 2 * pad) / AudioPulse.BANDS
        val barW = cell * 0.74f
        val led = minOf(cell, 18 * resources.displayMetrics.density) * 0.62f
        val rows = (height * 0.86f / led).toInt().coerceIn(10, 26)
        val step = height * 0.86f / rows
        val bottom = height * 0.93f
        for (b in 0 until AudioPulse.BANDS) {
            val value = pulse.bands[b]
            if (value >= peaks[b]) { peaks[b] = value; peakHold[b] = PEAK_HOLD } else if (peakHold[b] > 0) peakHold[b]-- else peaks[b] = (peaks[b] - 0.018f).coerceAtLeast(0f)
            val x = pad + b * cell + (cell - barW) / 2
            val lit = (value * rows + 0.5f).toInt()
            for (r in 0 until rows) {
                val y = bottom - r * step
                paint.color = if (r < lit) ledColor(r / (rows - 1f)) else UNLIT
                canvas.drawRect(x, y - step * 0.72f, x + barW, y, paint)
            }
            val top = (peaks[b] * rows + 0.5f).toInt().coerceAtMost(rows)
            if (top > 0) {
                val y = bottom - (top - 1) * step
                paint.color = Color.WHITE
                canvas.drawRect(x, y - step * 0.72f, x + barW, y - step * 0.36f, paint)
            }
        }
    }

    /** Del color del tema abajo a uno más claro y corrido de tono arriba. */
    private fun ledColor(t: Float): Int = color(hue + 70f * t * t, 0.9f - 0.35f * t, 1f, 255)

    private fun color(h: Float, s: Float, v: Float, alpha: Int): Int {
        hsv[0] = ((h % 360f) + 360f) % 360f; hsv[1] = s; hsv[2] = v
        return Color.HSVToColor(alpha, hsv)
    }

    // ---- Espiral y Caleidoscopio ----

    private fun feedback() {
        val old = front ?: return
        val new = back ?: return
        val w = new.width.toFloat()
        val h = new.height.toFloat()
        val spiral = kind == Kind.SPIRAL
        val zoom = if (spiral) 1.035f + 0.05f * pulse.beat else 1.02f + 0.035f * pulse.beat
        val turn = if (spiral) 2.6f * sin(time * 0.31f) else -1.4f * cos(time * 0.21f)
        val c = Canvas(new)
        c.drawColor(Color.BLACK)
        matrix2.setTranslate(-w / 2, -h / 2)
        matrix2.postScale(zoom, zoom)
        matrix2.postRotate(turn)
        matrix2.postTranslate(w / 2 + (if (spiral) 2.2f * sin(time * 0.5f) else 0f), h / 2 + (if (spiral) 1.6f * cos(time * 0.4f) else 0f))
        c.drawBitmap(old, matrix2, trail.apply { alpha = if (playing()) 238 else 214 })
        c.translate(w / 2, h / 2)
        if (spiral) ring(c, minOf(w, h)) else petals(c, minOf(w, h))
        front = new
        back = old
    }

    /** La forma de onda cerrada en un anillo que late con los graves. */
    private fun ring(c: Canvas, size: Float) {
        val n = AudioPulse.WAVE
        for (k in 0..1) {
            path.rewind()
            for (i in 0..n) {
                // Se mezclan las puntas para que el anillo cierre sin salto.
                val j = i % n
                val mix = (j / (n * 0.15f)).coerceAtMost(1f)
                val v = pulse.wave[j] * mix + pulse.wave[n - 1 - j] * (1 - mix) * 0.5f
                val r = size * ((if (k == 0) 0.17f else 0.08f) + 0.07f * pulse.beat + 0.16f * v)
                val a = 2 * PI.toFloat() * i / n + time * (if (k == 0) 0.5f else -0.9f)
                if (i == 0) path.moveTo(r * cos(a), r * sin(a)) else path.lineTo(r * cos(a), r * sin(a))
            }
            stroke(c, size, hue + 80f * sin(time * 0.37f + k * 2f))
        }
    }

    /** Las bandas en un arco, repetidas en espejo alrededor del centro. */
    private fun petals(c: Canvas, size: Float) {
        path.rewind()
        val n = AudioPulse.BANDS
        for (i in 0 until n) {
            val a = PI.toFloat() / PETALS * i / (n - 1)
            val r = size * (0.05f + 0.36f * pulse.bands[i] * (0.55f + 0.45f * sin(time * 0.7f + i * 0.35f)))
            if (i == 0) path.moveTo(r * cos(a), r * sin(a)) else path.lineTo(r * cos(a), r * sin(a))
        }
        for (p in 0 until PETALS) for (mirror in 0..1) {
            c.save()
            c.rotate(360f * p / PETALS + time * 9f)
            if (mirror == 1) c.scale(1f, -1f)
            stroke(c, size, hue + 90f * sin(time * 0.29f) + p % 2 * 55f)
            c.restore()
        }
    }

    private fun stroke(c: Canvas, size: Float, h: Float) {
        line.strokeWidth = size * 0.028f
        line.color = color(h, 0.95f, 1f, 70)
        c.drawPath(path, line)
        line.strokeWidth = size * (0.007f + 0.006f * pulse.beat)
        line.color = color(h, 0.55f, 1f, 255)
        c.drawPath(path, line)
    }

    private companion object {
        /** Lo mismo que el video: el auto no muestra más de 30. */
        const val FPS = 30
        const val BUFFER_PX = 420
        const val FADE_MS = 3_500L
        const val PEAK_HOLD = 14
        const val PETALS = 6
        val BACK = Color.rgb(0x05, 0x06, 0x08)
        val UNLIT = Color.argb(0x12, 0xFF, 0xFF, 0xFF)
    }
}
