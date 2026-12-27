package headlink.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import java.util.Calendar

/**
 * Tema de la pantalla de inicio: colores y estilo. Se elige desde el botón ◐ del dashboard ([Choice]).
 *
 * - **Moderno** (claro / oscuro / automático): el tema de todos los días (antes «Base»), con líneas finas que se
 *   dibujan de lado a lado en el fondo y dejan una estela que se difumina ([LinesBackground]); en automático, oscuro
 *   de noche para no deslumbrar.
 * - **Headlink**: el de la marca: negro con letra Audiowide (Google Fonts, OFL) y todo en verde fósforo con brillo de
 *   neón, como el logo; de fondo, la cuadrícula que avanza del Synthwave pero en verde cian, sin sol
 *   ([SynthwaveBackground.Palette.HEADLINK]).
 * - **Onda**: homenaje a los menús de consola de los 2000: fondo degradado que cambia de color según la hora del día,
 *   cintas de luz ondulando lento ([WaveBackground]), tarjetas de vidrio translúcido y tipografía fina. Diseño
 *   propio: no usa logos, sonidos ni gráficos de ninguna consola.
 * - **Portátil**: homenaje a las consolas portátiles de la misma época: un color vivo distinto cada mes, una banda de
 *   luz ancha y suave cruzando la pantalla ([WaveBackground.Style.BAND]) y tarjetas negro piano con brillo arriba.
 *   También diseño propio.
 * - **Eléctrico**: homenaje a los menús de consola de mediados de los 2000 con hojas inclinadas: fondo grafito, hojas
 *   de luz que se deslizan ([BladeBackground]), un anillo de luz verde lima girando alrededor del micrófono
 *   ([EnergyRing]) y tarjetas negras con borde verde. Diseño propio.
 * - **Synthwave**: estética retro de los 80: cielo violeta, sol a franjas en el horizonte y cuadrícula neón que avanza
 *   ([SynthwaveBackground]); tarjetas violeta oscuro con borde cian, rosa neón de acento y hora con brillo. Diseño propio.
 * - **Tablero 80**: homenaje a los tableros digitales de fósforo de los autos de los 80: negro con rejilla de puntos,
 *   todo en verde azulado, hora en 7 segmentos ([SegmentClock]), letra monoespaciada y esquinas casi rectas. Sin
 *   animación: el más liviano para el video. Diseño propio.
 * - **Escáner rojo**: homenaje al auto fantástico de los 80: negro, barra de luces rojas barriendo de lado a lado a la
 *   altura del micrófono ([ScannerBackground]) y el 🎤 latiendo en rojo. Diseño propio.
 * - **Aero**: estética «Frutiger Aero» (2006–2010): cielo azul con sol y destello, colinas verdes y burbujas de vidrio
 *   ([AeroBackground]); tarjetas blancas de vidrio brillante y micrófono como una esfera de gel. El único tema claro
 *   además de Moderno · claro. Diseño propio.
 * - **Gel**: estética «Aqua» (2001): fondo gris a rayas finas ([PinstripeBackground]), tarjetas blancas con sombra,
 *   botones de gel azul translúcido ([GelDrawable]) y el micrófono latiendo despacio como el botón por defecto de
 *   entonces; dock de vidrio claro. Diseño propio.
 * - **LCD de bolsillo**: pantalla de cristal líquido verdosa de los 90: cuatro tonos de verde, cuadrícula de píxeles
 *   ([LcdBackground]), hora en letra de píxeles ([PixelClock]), esquinas rectas y hasta las carátulas e íconos de las
 *   apps pasados a la paleta. Sin animación. Diseño y paleta propios.
 */
data class HomeTheme(
    val dark: Boolean,
    val bgTop: Int,
    val bgBottom: Int,
    val card: Int,
    val cardDim: Int,
    val fg: Int,
    val muted: Int,
    val dock: Int,
    val dockButton: Int,
    /** Micrófono, «Ir a…» y otros botones principales. */
    val accent: Int = BLUE,
    /** Fondo animado sobre el degradado (null = solo el degradado). */
    val backdrop: Backdrop? = null,
    /** Tarjetas translúcidas con borde fino y sin sombra. */
    val glass: Boolean = false,
    /** Hora y títulos con letra fina en vez de negrita. */
    val thinFont: Boolean = false,
    /** Tarjetas negro piano con un brillo en la mitad de arriba (tema Portátil). */
    val gloss: Boolean = false,
    /** Anillo de luz alrededor del micrófono y resplandor del fondo (tema Eléctrico). */
    val glow: Int? = null,
    /** Borde de las tarjetas (null = el del vidrio, blanco tenue). */
    val cardStroke: Int? = null,
    /** Brillo de neón alrededor de la hora. */
    val clockGlow: Int? = null,
    /** Borde del micrófono grande (para separarlo de un fondo del mismo color). */
    val micStroke: Int? = null,
    /** Escala de las esquinas redondeadas (1 = normal, menos = más rectas). */
    val cornerScale: Float = 1f,
    /** Letra monoespaciada en todo el dashboard. */
    val mono: Boolean = false,
    /** Hora dibujada por una vista propia en vez de texto. */
    val clockStyle: ClockStyle = ClockStyle.TEXT,
    /** El anillo de [glow] late entero en vez de girar en segmentos. */
    val pulseRing: Boolean = false,
    /** Micrófono e «Ir a…» como botones de gel ([GelDrawable]). */
    val gel: Boolean = false,
    /** El halo del micrófono late despacio (como el botón por defecto de Aqua). */
    val throb: Boolean = false,
    /** Íconos y texto sobre el acento (micrófono, «Ir a…», ▶). */
    val onAccent: Int = Color.WHITE,
    /** Íconos de las acciones del dock. */
    val dockIcon: Int = Color.WHITE,
    /** Pasa carátulas e íconos de apps a la paleta: (oscuro, claro), o null para dejarlos en color. */
    val monochrome: Pair<Int, Int>? = null,
    /** Letra propia del tema (`res/font`), o null para la del sistema. */
    val font: Int? = null,
) {
    /** La letra de [font] (se carga una vez), o null si el tema usa la del sistema. */
    fun typeface(context: Context): Typeface? = font?.let { id -> FONTS.getOrPut(id) { context.resources.getFont(id) } }

    /** Fondo animado de este tema para un dashboard o una miniatura (null = solo el degradado). */
    fun backdropView(context: Context): android.view.View? = when (backdrop) {
        Backdrop.RIBBONS -> WaveBackground(context, bgTop, bgBottom, WaveBackground.Style.RIBBONS)
        Backdrop.BAND -> WaveBackground(context, bgTop, bgBottom, WaveBackground.Style.BAND)
        Backdrop.BLADES -> BladeBackground(context, bgTop, bgBottom, glow ?: accent)
        Backdrop.GRID -> SynthwaveBackground(context)
        Backdrop.NEON_GRID -> SynthwaveBackground(context, SynthwaveBackground.Palette.HEADLINK)
        Backdrop.DOTS -> DotMatrixBackground(context, fg)
        Backdrop.SCANNER -> ScannerBackground(context, glow ?: accent)
        Backdrop.AERO -> AeroBackground(context)
        Backdrop.PINSTRIPES -> PinstripeBackground(context)
        Backdrop.LCD -> LcdBackground(context, bgTop, fg)
        // Un tono apenas distinto al fondo: más oscuro en el claro, más claro en el oscuro.
        Backdrop.LINES -> LinesBackground(context, bgTop, bgBottom,
            if (dark) Color.argb(0x38, 0xC8, 0xD0, 0xDC) else Color.argb(0x40, 0x5A, 0x60, 0x6A))
        null -> null
    }

    enum class Backdrop { RIBBONS, BAND, BLADES, GRID, NEON_GRID, DOTS, SCANNER, AERO, PINSTRIPES, LCD, LINES }

    enum class ClockStyle { TEXT, SEGMENT, PIXEL }

    /** Fondo de un menú que tapa lo de abajo: la tarjeta del tema, sin transparencia. */
    val menu: Int get() = over(cardDim, over(card, bgBottom))
    /** Botones con ícono claro ([dockIcon]) dentro de ese menú, también sin transparencia. */
    val menuButton: Int get() = over(dockButton, over(dock, bgBottom))

    private val bar get() = over(dock, bgBottom)
    /** Lo que se lee directamente sobre la barra: en las claras, [dockIcon] solo sirve dentro de los botones. */
    private val barInk get() = if (Contrast.ratio(dockIcon, bar) >= 2f) dockIcon else fg
    /** Raya de la app principal en la barra: el color del tema, aclarado hasta que resalte ([accent] es para fondos). */
    val barMark by lazy { Contrast.mark(accent, barInk, bar) }
    /** Raya de la otra app en pantalla. */
    val barMarkQuiet by lazy { Contrast.quietMark(barInk, bar) }
    /** Raya de las apps abiertas detrás del inicio (se dibuja tenue). */
    val barMarkKept get() = barInk

    /** `top` pintado sobre `bottom` (que se toma como opaco). */
    private fun over(top: Int, bottom: Int): Int {
        val a = Color.alpha(top)
        fun mix(t: Int, b: Int) = (t * a + b * (255 - a)) / 255
        return Color.rgb(mix(Color.red(top), Color.red(bottom)), mix(Color.green(top), Color.green(bottom)), mix(Color.blue(top), Color.blue(bottom)))
    }

    /** Temas elegibles; [labelRes] es su nombre en la interfaz (se pide con `context.tr`). */
    enum class Choice(val labelRes: Int) {
        AUTO(R.string.car_theme_auto), LIGHT(R.string.car_theme_light), DARK(R.string.car_theme_dark), HEADLINK(R.string.car_theme_headlink),
        WAVE(R.string.car_theme_wave), POCKET(R.string.car_theme_pocket), ELECTRIC(R.string.car_theme_electric), SYNTHWAVE(R.string.car_theme_synthwave),
        VFD(R.string.car_theme_vfd), SCANNER(R.string.car_theme_scanner), AERO(R.string.car_theme_aero), GEL(R.string.car_theme_gel), LCD(R.string.car_theme_lcd),
    }

    companion object {
        private val FONTS = HashMap<Int, Typeface>()

        val BLUE = Color.rgb(0x1A, 0x73, 0xE8)

        val LIGHT = HomeTheme(
            dark = false,
            bgTop = Color.rgb(0xF7, 0xF8, 0xFA), bgBottom = Color.rgb(0xDD, 0xE0, 0xE5),
            card = Color.rgb(0xFB, 0xFB, 0xFC), cardDim = Color.rgb(0xEC, 0xEE, 0xF1),
            fg = Color.rgb(0x1C, 0x1E, 0x22), muted = Color.rgb(0x6B, 0x70, 0x78),
            dock = Color.rgb(0x1C, 0x1D, 0x21), dockButton = Color.rgb(0x2E, 0x30, 0x35),
            backdrop = Backdrop.LINES,
        )
        val DARK = HomeTheme(
            dark = true,
            bgTop = Color.rgb(0x1E, 0x21, 0x26), bgBottom = Color.rgb(0x0A, 0x0B, 0x0D),
            card = Color.rgb(0x22, 0x25, 0x2B), cardDim = Color.rgb(0x2E, 0x32, 0x39),
            fg = Color.rgb(0xEC, 0xEE, 0xF1), muted = Color.rgb(0x95, 0x9B, 0xA5),
            dock = Color.rgb(0x07, 0x08, 0x09), dockButton = Color.rgb(0x22, 0x25, 0x2A),
            backdrop = Backdrop.LINES,
        )

        /** Onda con el degradado de la hora: amanecer, día, atardecer, noche. */
        fun wave(top: Int, bottom: Int, accent: Int) = HomeTheme(
            dark = true,
            bgTop = top, bgBottom = bottom,
            card = Color.argb(0x2E, 0xFF, 0xFF, 0xFF), cardDim = Color.argb(0x24, 0xFF, 0xFF, 0xFF),
            fg = Color.WHITE, muted = Color.argb(0xB8, 0xFF, 0xFF, 0xFF),
            dock = Color.argb(0x66, 0x00, 0x00, 0x00), dockButton = Color.argb(0x26, 0xFF, 0xFF, 0xFF),
            accent = accent, backdrop = Backdrop.RIBBONS, glass = true, thinFont = true,
        )

        /** Portátil: color del mes (claro arriba, oscuro abajo); el acento, más oscuro que el fondo, para que el micrófono resalte. */
        fun pocket(top: Int, bottom: Int) = HomeTheme(
            dark = true,
            bgTop = top, bgBottom = bottom,
            card = Color.argb(0x8C, 0x05, 0x06, 0x08), cardDim = Color.argb(0x2A, 0xFF, 0xFF, 0xFF),
            fg = Color.WHITE, muted = Color.argb(0xB0, 0xFF, 0xFF, 0xFF),
            dock = Color.argb(0xB3, 0x02, 0x02, 0x03), dockButton = Color.argb(0x24, 0xFF, 0xFF, 0xFF),
            accent = mix(top, bottom, 0.7f), backdrop = Backdrop.BAND, glass = true, thinFont = true,
            gloss = true,
        )

        private val LIME = Color.rgb(0x9B, 0xE0, 0x3C)
        val ELECTRIC = HomeTheme(
            dark = true,
            bgTop = Color.rgb(0x2A, 0x2E, 0x31), bgBottom = Color.rgb(0x06, 0x07, 0x08),
            card = Color.argb(0xA6, 0x0C, 0x0E, 0x10), cardDim = Color.argb(0x26, 0xFF, 0xFF, 0xFF),
            fg = Color.WHITE, muted = Color.argb(0xB0, 0xE6, 0xEE, 0xE0),
            dock = Color.argb(0xCC, 0x03, 0x04, 0x04), dockButton = Color.argb(0x22, 0xFF, 0xFF, 0xFF),
            accent = Color.rgb(0x3E, 0x8E, 0x1C), backdrop = Backdrop.BLADES, glass = true, gloss = true,
            glow = LIME, cardStroke = Color.argb(0x80, Color.red(LIME), Color.green(LIME), Color.blue(LIME)),
        )

        /** Verde fósforo de la marca. */
        private val HL_GREEN = Color.rgb(0x3C, 0xFF, 0x7A)
        val HEADLINK = HomeTheme(
            dark = true,
            // bgTop/bgBottom para la muestra del selector: el fondo lo dibuja SynthwaveBackground (Palette.HEADLINK).
            bgTop = Color.rgb(0x04, 0x1C, 0x12), bgBottom = Color.rgb(0x00, 0x02, 0x01),
            card = Color.argb(0xC0, 0x01, 0x08, 0x04), cardDim = Color.argb(0x24, 0x3C, 0xFF, 0x7A),
            fg = Color.rgb(0xC4, 0xFF, 0xD2), muted = Color.rgb(0x4C, 0xC8, 0x78),
            dock = Color.argb(0xE6, 0x00, 0x04, 0x02), dockButton = Color.argb(0x22, 0x3C, 0xFF, 0x7A), dockIcon = HL_GREEN,
            accent = Color.rgb(0x0B, 0x6E, 0x34), onAccent = Color.rgb(0xD8, 0xFF, 0xE2),
            backdrop = Backdrop.NEON_GRID, glass = true, glow = HL_GREEN,
            cardStroke = Color.argb(0x90, 0x3C, 0xFF, 0x7A), clockGlow = HL_GREEN, micStroke = HL_GREEN,
            font = R.font.audiowide,
        )

        private val NEON_PINK = Color.rgb(0xFF, 0x2E, 0x88)
        private val NEON_CYAN = Color.rgb(0x2E, 0xE6, 0xFF)
        val SYNTHWAVE = HomeTheme(
            dark = true,
            // bgTop/bgBottom solo para la muestra del selector: el fondo lo dibuja SynthwaveBackground.
            bgTop = Color.rgb(0x7A, 0x1C, 0x6E), bgBottom = Color.rgb(0x0B, 0x05, 0x24),
            card = Color.argb(0xB0, 0x14, 0x06, 0x2A), cardDim = Color.argb(0x2C, 0xFF, 0xFF, 0xFF),
            fg = Color.WHITE, muted = Color.argb(0xC0, 0xE4, 0xD2, 0xFF),
            dock = Color.argb(0xD9, 0x08, 0x02, 0x16), dockButton = Color.argb(0x26, 0xFF, 0xFF, 0xFF),
            accent = NEON_PINK, backdrop = Backdrop.GRID, glass = true,
            cardStroke = Color.argb(0xA0, Color.red(NEON_CYAN), Color.green(NEON_CYAN), Color.blue(NEON_CYAN)),
            clockGlow = NEON_PINK, micStroke = NEON_CYAN,
        )

        private val PHOSPHOR = Color.rgb(0x5C, 0xF2, 0xD0)
        val VFD = HomeTheme(
            dark = true,
            // bgTop/bgBottom para la muestra del selector: el fondo lo dibuja DotMatrixBackground.
            bgTop = PHOSPHOR, bgBottom = Color.rgb(0x02, 0x05, 0x05),
            card = Color.argb(0xD0, 0x00, 0x03, 0x03), cardDim = Color.argb(0x1C, 0x5C, 0xF2, 0xD0),
            fg = PHOSPHOR, muted = Color.rgb(0x2A, 0x9C, 0x86),
            dock = Color.rgb(0x01, 0x03, 0x03), dockButton = Color.argb(0x1C, 0x5C, 0xF2, 0xD0),
            accent = Color.rgb(0x0B, 0x7A, 0x66), backdrop = Backdrop.DOTS, glass = true,
            cardStroke = Color.argb(0x70, 0x5C, 0xF2, 0xD0), micStroke = PHOSPHOR,
            cornerScale = 0.25f, mono = true, clockStyle = ClockStyle.SEGMENT,
        )

        private val SCAN_RED = Color.rgb(0xFF, 0x1E, 0x14)
        val SCANNER = HomeTheme(
            dark = true,
            bgTop = SCAN_RED, bgBottom = Color.rgb(0x00, 0x00, 0x00),
            card = Color.argb(0xC8, 0x08, 0x02, 0x02), cardDim = Color.argb(0x22, 0xFF, 0x50, 0x48),
            fg = Color.rgb(0xFF, 0xEC, 0xEA), muted = Color.rgb(0xB4, 0x80, 0x7C),
            dock = Color.rgb(0x03, 0x00, 0x00), dockButton = Color.argb(0x22, 0xFF, 0x50, 0x48),
            accent = Color.rgb(0xB0, 0x0E, 0x0A), backdrop = Backdrop.SCANNER, glass = true,
            glow = SCAN_RED, pulseRing = true, clockGlow = Color.argb(0xC0, 0xFF, 0x1E, 0x14),
            cardStroke = Color.argb(0x60, 0xFF, 0x1E, 0x14),
        )

        val AERO = HomeTheme(
            dark = false,
            bgTop = Color.rgb(0x2F, 0x8F, 0xE8), bgBottom = Color.rgb(0x4C, 0xB8, 0x48),
            card = Color.argb(0xB8, 0xFF, 0xFF, 0xFF), cardDim = Color.argb(0x2A, 0x0B, 0x5A, 0xA8),
            fg = Color.rgb(0x0B, 0x25, 0x40), muted = Color.rgb(0x3A, 0x5A, 0x7A),
            dock = Color.argb(0xA0, 0x0A, 0x2A, 0x4A), dockButton = Color.argb(0x38, 0xFF, 0xFF, 0xFF),
            accent = Color.rgb(0x18, 0x8C, 0xF0), backdrop = Backdrop.AERO, glass = true, gloss = true,
            cardStroke = Color.argb(0xE0, 0xFF, 0xFF, 0xFF), micStroke = Color.argb(0xD0, 0xFF, 0xFF, 0xFF), gel = true,
        )

        val GEL = HomeTheme(
            dark = false,
            // bgTop/bgBottom para la muestra: el fondo lo dibuja PinstripeBackground.
            bgTop = Color.rgb(0xF4, 0xF4, 0xF4), bgBottom = Color.rgb(0xCF, 0xD6, 0xE0),
            card = Color.rgb(0xFC, 0xFC, 0xFC), cardDim = Color.rgb(0xE3, 0xE9, 0xF1),
            fg = Color.rgb(0x1C, 0x1C, 0x1E), muted = Color.rgb(0x6B, 0x6E, 0x74),
            dock = Color.argb(0xC0, 0xFF, 0xFF, 0xFF), dockButton = Color.rgb(0x3A, 0x86, 0xDC),
            accent = Color.rgb(0x2C, 0x7B, 0xE0), backdrop = Backdrop.PINSTRIPES,
            micStroke = Color.rgb(0x1E, 0x5C, 0xB0), gel = true, throb = true,
        )

        private val LCD0 = Color.rgb(0xC3, 0xD0, 0x9A) // el más claro (fondo)
        private val LCD1 = Color.rgb(0x8C, 0x9E, 0x68)
        private val LCD2 = Color.rgb(0x4E, 0x5E, 0x3A)
        private val LCD3 = Color.rgb(0x1F, 0x2A, 0x17) // el más oscuro (texto)
        val LCD = HomeTheme(
            dark = false,
            bgTop = LCD0, bgBottom = LCD1,
            card = Color.argb(0x26, 0x4E, 0x5E, 0x3A), cardDim = Color.argb(0x40, 0x4E, 0x5E, 0x3A),
            fg = LCD3, muted = LCD2,
            dock = LCD2, dockButton = LCD3, dockIcon = LCD0,
            accent = LCD3, onAccent = LCD0, backdrop = Backdrop.LCD, glass = true,
            cardStroke = LCD3, cornerScale = 0f, mono = true, clockStyle = ClockStyle.PIXEL, monochrome = LCD3 to LCD0,
        )

        /** Un color por mes, como las portátiles de entonces (paleta propia). Enero = 0. */
        private val MONTHS = listOf(
            0x9AA3AE to 0x3A414B, // plata
            0xC9A227 to 0x54400E, // dorado
            0x7DBA3A to 0x27460F, // lima
            0xE07AA8 to 0x641C42, // rosa
            0x2FA35A to 0x0D3A20, // verde
            0x8E6BD6 to 0x2C195A, // violeta
            0x38B6E0 to 0x0D415C, // celeste
            0x2F6FE0 to 0x0A215E, // azul
            0x9B3FB8 to 0x370F45, // morado
            0xE08A2F to 0x5A2C07, // ámbar
            0xA0703F to 0x3B220F, // café
            0xD0383F to 0x4C0B11, // rojo
        ).map { (top, bottom) -> pocket(top or 0xFF000000.toInt(), bottom or 0xFF000000.toInt()) }

        private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
        )

        private fun waveFor(minutes: Int): HomeTheme = when (minutes) {
            in 5 * 60 until 8 * 60 -> wave(Color.rgb(0x3A, 0x5F, 0x8F), Color.rgb(0xC9, 0x7B, 0x63), Color.rgb(0xE0, 0x7A, 0x4F))
            in 8 * 60 until 17 * 60 -> wave(Color.rgb(0x2D, 0x7F, 0xE0), Color.rgb(0x0B, 0x2E, 0x72), Color.rgb(0x1E, 0x88, 0xFF))
            in 17 * 60 until 20 * 60 -> wave(Color.rgb(0x7A, 0x3E, 0xA8), Color.rgb(0x1E, 0x12, 0x45), Color.rgb(0xB0, 0x5C, 0xE8))
            else -> wave(Color.rgb(0x10, 0x24, 0x52), Color.rgb(0x02, 0x05, 0x10), Color.rgb(0x2F, 0x6B, 0xD8))
        }

        private const val PREF = "homeThemeMode"

        fun choice(context: Context): Choice =
            runCatching { Choice.valueOf(prefs(context).getString(PREF, null) ?: "AUTO") }.getOrDefault(Choice.AUTO)

        fun setChoice(context: Context, choice: Choice) = prefs(context).edit().putString(PREF, choice.name).apply()

        /** Tema que corresponde ahora (los automáticos dependen de la hora). */
        fun current(context: Context): HomeTheme = of(choice(context))

        fun of(choice: Choice): HomeTheme {
            val c = Calendar.getInstance()
            val minutes = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
            return when (choice) {
                Choice.LIGHT -> LIGHT
                Choice.DARK -> DARK
                Choice.HEADLINK -> HEADLINK
                Choice.WAVE -> waveFor(minutes)
                Choice.POCKET -> MONTHS[c.get(Calendar.MONTH)]
                Choice.ELECTRIC -> ELECTRIC
                Choice.SYNTHWAVE -> SYNTHWAVE
                Choice.VFD -> VFD
                Choice.SCANNER -> SCANNER
                Choice.AERO -> AERO
                Choice.GEL -> GEL
                Choice.LCD -> LCD
                Choice.AUTO -> if (minutes >= 18 * 60 + 30 || minutes < 6 * 60 + 30) DARK else LIGHT
            }
        }

        private fun prefs(context: Context) = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)
    }
}
