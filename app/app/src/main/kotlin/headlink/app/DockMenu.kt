package headlink.app

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Ventana de «mantener presionado» sobre una app en el auto (barra del dashboard o pantalla «Apps»): fijarla en la
 * barra o desfijarla ([DockApps]). Botones grandes y separados, como la de «Cerrar apps»; tocar fuera, «Cancelar» o
 * esperar unos segundos la cierra sin cambiar nada.
 */
object DockMenu {
    private const val TIMEOUT_MS = 8_000L

    /** Muestra la ventana sobre [parent]; [onChanged] se llama si se fijó o desfijó. */
    fun show(parent: FrameLayout, pkg: String, onChanged: () -> Unit = {}) {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val style = BallStyle(context, density)
        val theme = style.theme
        val pinned = DockApps.isPinned(context, pkg)
        val full = !pinned && DockApps.isFull(context)
        val label = runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }
            .getOrDefault(pkg)

        lateinit var scrim: FrameLayout
        val close = Runnable { parent.removeView(scrim) }
        val action = when {
            pinned -> BallStyle.Item(R.drawable.ic_keep_off, context.tr(R.string.car_unpin), accent = true) {
                DockApps.unpin(context, pkg); onChanged()
            }
            full -> null
            else -> BallStyle.Item(R.drawable.ic_keep, context.tr(R.string.car_pin), accent = true) {
                DockApps.pin(context, pkg); onChanged()
            }
        }
        // Hueco entre los dos botones: que un toque desviado no cambie nada.
        val row = if (action != null) listOf(BallStyle.Item(R.drawable.ic_close, context.tr(R.string.car_cancel)) {}, null, action)
            else listOf(BallStyle.Item(R.drawable.ic_close, context.tr(R.string.car_close)) {})
        val panel = style.menu(listOf(row)) { item ->
            parent.removeCallbacks(close)
            close.run()
            item.action()
        }
        val monoFilter = theme.monochrome?.let { (dark, light) -> LcdBackground.monochrome(dark, light) }
        fun text(size: Float, bold: Boolean) = TextView(context).apply {
            textSize = size
            setTextColor(theme.dockIcon)
            gravity = Gravity.CENTER
            typeface = when {
                theme.font != null -> theme.typeface(context)
                theme.mono -> Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
        }
        val wrap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        panel.addView(ImageView(context).apply {
            colorFilter = monoFilter
            setImageDrawable(runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull())
        }, 0, LinearLayout.LayoutParams(dp(56), dp(56)).apply { bottomMargin = dp(8) })
        panel.addView(text(20f, true).apply { text = label }, 1, LinearLayout.LayoutParams(wrap).apply { bottomMargin = dp(4) })
        panel.addView(text(14f, false).apply {
            alpha = 0.75f
            text = when {
                pinned -> context.tr(R.string.car_pinned_info)
                full -> context.tr(R.string.car_bar_full)
                else -> context.tr(R.string.car_pin_hint)
            }
        }, 2, LinearLayout.LayoutParams(wrap).apply { bottomMargin = dp(14) })
        panel.setPadding(dp(28), dp(22), dp(28), dp(22))
        panel.isClickable = true // tocar la ventana (fuera de los botones) no la cierra

        scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(0x88, 0, 0, 0))
            isClickable = true
            setOnClickListener { parent.removeCallbacks(close); close.run() }
            addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            alpha = 0f
        }
        parent.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        scrim.animate().alpha(1f).setDuration(BallStyle.ANIM_MS).start()
        panel.scaleX = 0.85f
        panel.scaleY = 0.85f
        panel.animate().scaleX(1f).scaleY(1f).setDuration(BallStyle.ANIM_MS)
            .setInterpolator(android.view.animation.OvershootInterpolator(0.9f)).start()
        parent.postDelayed(close, TIMEOUT_MS)
        SessionLog.log("Barra: menú de $pkg (${if (pinned) "fijada" else "no fijada"})")
    }

}
