package headlink.app.widgets

/** Reparto de las caras del widget «Contactos favoritos» (Kotlin puro, probado en JVM). */
object ContactTiles {
    /** Lo mínimo para tocar una cara sin apuntar: ancho y alto de cada lugar, en dp. */
    const val MIN_W_DP = 76
    const val MIN_H_DP = 64
    /** Alto del nombre bajo la cara. */
    const val NAME_DP = 22
    const val MAX_FACE_DP = 112

    data class Tiles(val cols: Int, val rows: Int, val face: Int) {
        val capacity get() = cols * rows
    }

    /**
     * Columnas y filas para `count` contactos en `w`×`h` dp: la combinación con las caras más grandes en la que entran
     * todos; si no entran, la que muestra más.
     */
    fun fit(w: Int, h: Int, count: Int): Tiles {
        val maxCols = (w / MIN_W_DP).coerceAtLeast(1)
        val maxRows = (h / MIN_H_DP).coerceAtLeast(1)
        val all = (1..maxRows).flatMap { r -> (1..maxCols).map { c -> Tiles(c, r, face(w / c, h / r)) } }
        val enough = all.filter { it.capacity >= count }
        if (enough.isEmpty()) return all.maxBy { it.capacity }
        // Con caras iguales, la que deja menos lugares vacíos.
        return enough.maxWith(compareBy({ it.face }, { -it.capacity }))
    }

    private fun face(w: Int, h: Int) = minOf(w - 12, h - NAME_DP, MAX_FACE_DP).coerceAtLeast(24)

    /**
     * Nombres cortos para debajo de las caras: el primer nombre, o el completo si se repite entre los mostrados o si la
     * primera palabra no dice quién es («Dr. Pérez», «A Juan»).
     */
    fun shortNames(names: List<String>): List<String> {
        val first = names.map { n -> n.trim().substringBefore(' ').takeIf { it.length > 2 && !it.endsWith('.') } ?: n.trim() }
        return first.mapIndexed { i, s -> if (first.count { it.equals(s, ignoreCase = true) } > 1) names[i].trim() else s }
    }

    /** Inicial para quien no tiene foto; vacío si el nombre no tiene letras ni números. */
    fun initial(name: String): String {
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) return String(Character.toChars(cp)).uppercase()
            i += Character.charCount(cp)
        }
        return ""
    }
}
