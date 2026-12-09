package headlink.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.AnimatedVectorDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * Pantalla de arranque en el auto, al conectarse: el casco se dibuja trazo a trazo con brillo neón, a los 1,9 s
 * aparece «Headlink» (con el golpe del [Leitmotiv]) y a los 2,9 s todo se desvanece y queda el dashboard mientras la
 * música termina. Tocarla la salta. Empieza tras [BEGIN_MS] en negro: el radio tarda en pasar de su pantalla de
 * carga al video y en el auto se perdía el dibujo del casco (2026-12-09). Los dibujos se generan con `mockups/marca/splash/generar.py`.
 */
class CarSplash(
    context: Context,
    private val onBegin: () -> Unit,
    private val onDone: () -> Unit,
) : FrameLayout(context) {

    private val helmet = ImageView(context).apply { setImageResource(R.drawable.splash_casco) }
    private val word = ImageView(context).apply {
        setImageResource(R.drawable.splash_palabra)
        alpha = 0f
        translationY = dp(18f)
    }
    private var finished = false

    init {
        setBackgroundColor(Color.rgb(0x02, 0x08, 0x05))
        isClickable = true
        setOnClickListener { finish(fast = true) }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(helmet, LinearLayout.LayoutParams(dp(300f).toInt(), dp(240f).toInt()))
            addView(word, LinearLayout.LayoutParams(dp(420f).toInt(), dp(72f).toInt()).apply { topMargin = dp(14f).toInt() })
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun start() {
        helmet.visibility = View.INVISIBLE
        postDelayed({
            if (finished) return@postDelayed
            helmet.visibility = View.VISIBLE
            (helmet.drawable as? AnimatedVectorDrawable)?.start()
            word.animate().alpha(1f).translationY(0f).setStartDelay(WORD_MS).setDuration(600).start()
            onBegin() // música: su golpe cae con la palabra
        }, BEGIN_MS)
        postDelayed({ finish(fast = false) }, BEGIN_MS + FADE_MS)
    }

    private fun finish(fast: Boolean) {
        if (finished) return
        finished = true
        animate().alpha(0f).setStartDelay(0).setDuration(if (fast) 200 else 550).withEndAction {
            visibility = View.GONE
            (parent as? android.view.ViewGroup)?.removeView(this)
            onDone()
        }.start()
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private companion object {
        const val BEGIN_MS = 1000L
        const val WORD_MS = 1900L
        const val FADE_MS = 2900L
    }
}
