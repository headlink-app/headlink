package headlink.app

import android.content.Context
import kotlin.math.roundToInt

/**
 * Densidad del panel del auto según la resolución que pide el radio (antes, 240 dpi fijos: solo 1920×720 se veía
 * bien). El panel está pensado para un lienzo de **480 dp de alto** y al menos [MIN_WIDTH_DP] de ancho (tres
 * columnas: música | voz | notificaciones), así que la densidad es la mayor que cumple las dos cosas:
 *
 * - 1920×720 → 240 dpi (1280×480 dp, igual que antes) · 1280×480 → 160 · 1920×1080 → 320
 * - 1024×600 → 171 (958×561 dp) · 800×480 → 133 · 800×600 → 133 (962×722 dp) · 1280×720 → 213
 *
 * [HomeView] reparte el lienzo que quede: angosta las tarjetas de los lados y usa el alto que sobra (ADR 0011).
 * Encima, el usuario puede achicar la interfaz desde el teléfono ([percent]); agrandarla no, porque el panel no cabe
 * en menos de 480 dp de alto.
 */
object CarScale {
    /** Alto del lienzo para el que está hecho el panel. */
    const val HEIGHT_DP = 480
    /** Ancho mínimo en el que el inicio entra sin encimarse. */
    const val MIN_WIDTH_DP = 960
    /** Tamaños que se ofrecen en el teléfono (porcentaje de la densidad automática). */
    val STEPS = listOf(100, 90, 80, 70)

    private const val MIN_DPI = 96
    private const val MAX_DPI = 480
    private const val PREFS = "headlink"
    private const val KEY = "carScale"

    /** Densidad del auto conectado (la usan las ventanas que no heredan la del panel: bolita, estadísticas). */
    @Volatile var current = 240
        private set

    fun percent(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, 100).takeIf { it in STEPS } ?: 100

    fun setPercent(context: Context, percent: Int) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, percent).apply()

    fun label(context: Context, percent: Int) =
        if (percent == 100) context.tr(R.string.phone_car_scale_auto) else context.tr(R.string.phone_car_scale_percent, percent)

    /** Densidad automática para `width`×`height` píxeles (sin el ajuste del usuario). */
    fun autoDpi(width: Int, height: Int): Int =
        minOf(height * 160f / HEIGHT_DP, width * 160f / MIN_WIDTH_DP).roundToInt().coerceIn(MIN_DPI, MAX_DPI)

    /** Densidad para el auto que pide `width`×`height`, con el ajuste del usuario; queda como [current]. */
    fun dpi(context: Context, width: Int, height: Int): Int =
        (autoDpi(width, height) * percent(context) / 100f).roundToInt().coerceIn(MIN_DPI, MAX_DPI).also { current = it }
}
