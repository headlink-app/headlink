package headlink.app

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Pastilla «🎤 Escuchando…» de las bolitas (apps a pantalla completa y pantalla dividida): muestra lo que se va
 * entendiendo y los avisos breves. Tocarla cancela la escucha (o cierra el aviso). Quien la usa decide dónde va y
 * cuándo se agrega o se quita ([onShow]/[onHide]).
 */
class VoicePanel(
    context: Context,
    /** Píxeles por dp: tamaño fijo aunque el display tenga otra densidad. */
    private val density: Float,
    maxWidthPx: Int,
    private val onCancel: () -> Unit,
    private val onShow: (VoicePanel) -> Unit,
    private val onHide: (VoicePanel) -> Unit,
) : LinearLayout(context) {

    private val label = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f * density)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = maxWidthPx
    }
    private val mic = TextView(context).apply {
        with(Icons) { setIcon(R.drawable.ic_mic, (28 * density).toInt()) }
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f * density)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.rgb(0x1A, 0x73, 0xE8))
        }
    }
    private val pulse = ObjectAnimator.ofPropertyValuesHolder(
        mic,
        PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.15f),
        PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.15f),
    ).apply {
        duration = 600
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
    }
    private val hideNotice = Runnable { hide() }
    private var shown = false
    private var listening = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.argb(0xEE, 0x10, 0x12, 0x16))
            cornerRadius = px(28).toFloat()
        }
        elevation = px(24).toFloat()
        setPadding(px(10), px(10), px(24), px(10))
        addView(mic, LayoutParams(px(48), px(48)).apply { marginEnd = px(16) })
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        setOnClickListener { if (listening) onCancel() else hide() }
    }

    /** Lo que se va entendiendo; `null` oculta la pastilla. */
    fun voice(text: String?) {
        if (text == null) return hide()
        listening = true
        removeCallbacks(hideNotice)
        show(text)
        if (!pulse.isRunning) pulse.start()
    }

    /** Aviso breve («No encontré la app…»). */
    fun notice(message: String) {
        listening = false
        stopPulse()
        show(message)
        removeCallbacks(hideNotice)
        postDelayed(hideNotice, NOTICE_MS)
    }

    fun hide() {
        listening = false
        stopPulse()
        removeCallbacks(hideNotice)
        if (shown) onHide(this)
        shown = false
    }

    private fun show(text: String) {
        label.text = text
        if (!shown) onShow(this)
        shown = true
    }

    private fun stopPulse() {
        pulse.cancel()
        mic.scaleX = 1f
        mic.scaleY = 1f
    }

    private fun px(dp: Int) = (dp * density).toInt()

    private companion object {
        const val NOTICE_MS = 2_500L
    }
}
