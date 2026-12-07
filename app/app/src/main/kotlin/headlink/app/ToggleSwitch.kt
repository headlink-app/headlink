package headlink.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Interruptor tipo *toggle* (pista redondeada con un círculo que se desliza), con los colores del tema. Solo dibuja:
 * quien lo usa decide qué pasa al tocar y llama a [setOn].
 */
class ToggleSwitch(context: Context, private val onColor: Int, private val offColor: Int) : View(context) {

    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val rect = RectF()
    /** 0 = apagado, 1 = encendido (animado). */
    private var position = 0f
    private var animator: ValueAnimator? = null

    var isOn = false
        private set

    fun setOn(on: Boolean, animate: Boolean = true) {
        if (on == isOn && animator == null && position == (if (on) 1f else 0f)) return
        isOn = on
        animator?.cancel()
        val target = if (on) 1f else 0f
        if (!animate || !isAttachedToWindow) {
            position = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(position, target).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { position = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { animator = null }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val w = width.toFloat()
        val r = h / 2
        track.color = blend(offColor, onColor, position)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, track)
        val inset = h * 0.12f
        val thumbR = r - inset
        val cx = r + (w - 2 * r) * position
        canvas.drawCircle(cx, r, thumbR, thumb)
    }

    private fun blend(a: Int, b: Int, t: Float): Int = Color.argb(
        (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(),
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )
}
