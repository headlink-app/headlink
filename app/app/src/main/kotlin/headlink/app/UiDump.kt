package headlink.app

/**
 * Lectura del volcado de `uiautomator dump --windows` (herramienta estándar de Android, vía Shizuku) para tocar por el
 * usuario el resultado de una búsqueda por voz («pon X»). Kotlin puro para probarlo en JVM.
 */
data class UiNode(
    val text: String,
    val desc: String,
    val id: String,
    val cls: String,
    val clickable: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f
    val height get() = bottom - top
}

object UiDump {
    private val NODE = Regex("<node ([^>]*?)/?>")
    private val ATTR = Regex("([a-z-]+)=\"([^\"]*)\"")
    private val BOUNDS = Regex("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]")

    /** Botones «Reproducir …» de una página (playlist, artista, resultado destacado). */
    private val PLAY = Regex("^(reproducir|play)\\b.*", RegexOption.IGNORE_CASE)

    /** Nodos del primer display del volcado (el servicio devuelve solo el display pedido). */
    fun nodes(xml: String): List<UiNode> =
        Regex("<display id=\"(\\d+)\"").find(xml)?.groupValues?.get(1)?.toInt()?.let { nodes(xml, it) } ?: emptyList()

    /** Nodos del display `displayId`, en orden del documento (de arriba hacia abajo en cada ventana). */
    fun nodes(xml: String, displayId: Int): List<UiNode> {
        val start = xml.indexOf("<display id=\"$displayId\"")
        if (start < 0) return emptyList()
        val end = xml.indexOf("</display>", start).let { if (it < 0) xml.length else it }
        return NODE.findAll(xml.substring(start, end)).mapNotNull { m ->
            val a = ATTR.findAll(m.groupValues[1]).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
            val b = BOUNDS.find(a["bounds"].orEmpty()) ?: return@mapNotNull null
            UiNode(
                text = a["text"].orEmpty(),
                desc = a["content-desc"].orEmpty(),
                id = a["resource-id"].orEmpty().substringAfter('/'),
                cls = a["class"].orEmpty().substringAfterLast('.'),
                clickable = a["clickable"] == "true",
                left = b.groupValues[1].toInt(), top = b.groupValues[2].toInt(),
                right = b.groupValues[3].toInt(), bottom = b.groupValues[4].toInt(),
            )
        }.toList()
    }

    /**
     * Botón para reproducir lo que muestra la página. Se excluye el de la barra del reproductor
     * (`play_pause…`): ese solo reanudaría lo que ya sonaba.
     */
    fun playButton(nodes: List<UiNode>): UiNode? = nodes.firstOrNull {
        PLAY.matches(it.desc) && "play_pause" !in it.id && "now_playing" !in it.id && it.height > 0
    }

    /** Primer resultado de la búsqueda según la app. */
    fun firstResult(nodes: List<UiNode>, pkg: String): UiNode? = when (pkg) {
        // Spotify: filas `row_root`; la primera es el resultado principal.
        SPOTIFY -> nodes.firstOrNull { it.id == "row_root" && it.clickable }
        // YouTube: tarjeta de video (descripción con título y duración), debajo de la barra de búsqueda.
        in YOUTUBE -> nodes.firstOrNull { it.clickable && it.cls == "ViewGroup" && it.desc.isNotBlank() && it.top >= TOP_BAR && it.height > 100 }
        // YouTube Music y otras: primer elemento grande tocable debajo de los filtros.
        else -> nodes.firstOrNull { it.clickable && it.cls == "ViewGroup" && it.top >= TOP_BAR && it.height > 60 }
    }

    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&#10;", "\n").replace("&amp;", "&")

    const val SPOTIFY = "com.spotify.music"
    val YOUTUBE = setOf("com.google.android.youtube")
    private const val TOP_BAR = 60
}
