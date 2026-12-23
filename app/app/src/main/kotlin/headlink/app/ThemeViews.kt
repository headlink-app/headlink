package headlink.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.widget.LinearLayout
import android.widget.TextView

/** Tarjeta y texto con el estilo del tema: los mismos en el inicio ([HomeView]) y en los paneles propios ([MusicPanel]). */
fun HomeTheme.cardView(context: Context) = LinearLayout(context).apply {
    val density = resources.displayMetrics.density
    fun dp(v: Int) = (v * density).toInt()
    val radius = 18f * cornerScale * density
    orientation = LinearLayout.VERTICAL
    val base = GradientDrawable().apply {
        setColor(card)
        cornerRadius = radius
        // Vidrio: borde fino claro y sin sombra (la sombra se vería a través de la tarjeta).
        if (glass) setStroke(dp(1), cardStroke ?: Color.argb(if (gloss) 0x30 else 0x50, 0xFF, 0xFF, 0xFF))
    }
    // Negro piano: un reflejo que se apaga hacia la mitad de la tarjeta.
    background = if (!gloss) base else LayerDrawable(arrayOf(base,
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(
            Color.argb(0x2A, 0xFF, 0xFF, 0xFF), Color.argb(0x0A, 0xFF, 0xFF, 0xFF), Color.TRANSPARENT, Color.TRANSPARENT,
        )).apply { cornerRadius = radius }))
    elevation = if (glass) 0f else dp(6).toFloat()
    setPadding(dp(18), dp(18), dp(18), dp(14))
}

fun HomeTheme.textView(context: Context, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
    textSize = sizeSp
    setTextColor(color)
    val font = typeface(context)
    if (font != null) typeface = font // Audiowide (Headlink): una sola variante, sin negrita
    else if (mono) typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
    else if (bold) typeface = if (thinFont) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT_BOLD
}
