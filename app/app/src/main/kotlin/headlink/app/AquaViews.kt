package headlink.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View

/**
 * Piezas del tema Gel (estética «Aqua» de 2001; diseño propio) que también usa Aero: el fondo a rayas finas y el botón
 * de gel translúcido.
 */

/** Fondo gris claro con rayas horizontales finas y un resplandor azul suave abajo a la derecha. Estático. */
class PinstripeBackground(context: Context) : View(context) {
    private val stripe = Paint().apply { color = Color.rgb(0xF6, 0xF6, 0xF6) }
    private val glow = Paint()
    private val shade = Paint()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        glow.shader = RadialGradient(w * 0.88f, h * 1.05f, h * 0.9f, Color.argb(0x38, 0x3E, 0x92, 0xF0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        shade.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.argb(0x50, 0xFF, 0xFF, 0xFF), Color.argb(0x14, 0x00, 0x00, 0x00), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(Color.rgb(0xE8, 0xE8, 0xE8))
        val t = (h / 240f).coerceAtLeast(1f) // grosor de cada raya
        var y = 0f
        while (y < h) {
            canvas.drawRect(0f, y, w, y + t, stripe)
            y += t * 2
        }
        canvas.drawRect(0f, 0f, w, h, shade)
        canvas.drawRect(0f, 0f, w, h, glow)
    }
}

/**
 * Botón de gel: degradado vertical (más oscuro arriba, luz que sube desde abajo), un reflejo blanco en la mitad de
 * arriba y un borde opcional. [oval] = círculo (micrófono); si no, rectángulo con esquinas de [radius] px.
 */
class GelDrawable(
    private val color: Int,
    private val oval: Boolean = false,
    private val radius: Float = 0f,
    private val stroke: Int? = null,
    private val strokeWidth: Float = 0f,
) : Drawable() {

    private val base = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val hi = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        rect.set(b)
        base.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
            intArrayOf(mix(color, Color.BLACK, 0.18f), color, mix(color, Color.WHITE, 0.40f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        val r = if (oval) h / 2 else radius
        if (oval) canvas.drawOval(rect, base) else canvas.drawRoundRect(rect, r, r, base)

        // Reflejo: arriba, más angosto que el botón, de blanco a transparente.
        val side = if (oval) w * 0.22f else (w * 0.04f).coerceAtLeast(r * 0.5f)
        hi.set(b.left + side, b.top + h * 0.05f, b.right - side, b.top + h * (if (oval) 0.44f else 0.50f))
        shine.shader = LinearGradient(0f, hi.top, 0f, hi.bottom, Color.argb(0xB4, 0xFF, 0xFF, 0xFF), Color.argb(0x0C, 0xFF, 0xFF, 0xFF), Shader.TileMode.CLAMP)
        if (oval) canvas.drawOval(hi, shine) else {
            val hr = (r * 0.8f).coerceAtMost(hi.height() / 2)
            canvas.drawRoundRect(hi, hr, hr, shine)
        }
        stroke?.let {
            border.color = it
            border.strokeWidth = strokeWidth
            rect.inset(strokeWidth / 2, strokeWidth / 2)
            if (oval) canvas.drawOval(rect, border) else canvas.drawRoundRect(rect, r, r, border)
        }
    }

    override fun setAlpha(alpha: Int) { base.alpha = alpha; shine.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { base.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )
}
