package headlink.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** Línea de avance (p. ej. lo recorrido de la ruta); [progress] `null` = no se dibuja. */
class ProgressLine(context: Context, private val fill: Int, private val track: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var progress: Float? = null
        set(value) { if (field != value) { field = value; invalidate() } }

    override fun onDraw(canvas: Canvas) {
        val p = progress ?: return
        paint.color = track
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.color = fill
        canvas.drawRect(0f, 0f, width * p, height.toFloat(), paint)
    }
}
