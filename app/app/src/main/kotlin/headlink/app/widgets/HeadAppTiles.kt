package headlink.app.widgets

/** Reparto del widget «Headapps» (Kotlin puro, probado en JVM): de lado a lado o en lista, según su forma. */
object HeadAppTiles {
    /** Alto mínimo de una fila de la lista y ancho mínimo para el nombre bajo el ícono, en dp. */
    private const val ROW_H_DP = 46
    private const val NAME_W_DP = 72
    /** Desde este ancho, el nombre y lo último usado van al lado del ícono. */
    private const val BESIDE_W_DP = 170
    private const val MAX_ICON_DP = 84

    /**
     * @property list una debajo de otra (si no, de lado a lado)
     * @property beside los textos van al lado del ícono (si no, debajo)
     * @property detail se muestra lo último usado
     */
    data class Layout(val list: Boolean, val beside: Boolean, val name: Boolean, val detail: Boolean, val icon: Int)

    /** Para `count` Headapps en `w`×`h` dp. */
    fun fit(w: Int, h: Int, count: Int): Layout {
        val n = count.coerceAtLeast(1)
        val list = w / n < BESIDE_W_DP && w >= 130 && h / n >= ROW_H_DP && h >= w * 0.6f
        val cellW = if (list) w else w / n
        val cellH = if (list) h / n else h
        val beside = list || cellW >= BESIDE_W_DP && cellH < 170
        if (beside) return Layout(list, beside = true, name = true, detail = true, icon = minOf(cellH - 12, cellW / 3, MAX_ICON_DP).coerceAtLeast(36))
        val name = cellW >= NAME_W_DP && cellH >= 64
        val detail = name && cellW >= 110 && cellH >= 130
        val texts = (if (name) 26 else 0) + (if (detail) 22 else 0)
        return Layout(list = false, beside = false, name = name, detail = detail, icon = minOf(cellW - 10, cellH - texts - 4, MAX_ICON_DP).coerceAtLeast(32))
    }
}
