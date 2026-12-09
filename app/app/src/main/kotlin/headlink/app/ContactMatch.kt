package headlink.app

/**
 * Elige contactos por el nombre dicho («llama a Ana»). Kotlin puro, sin Android, para probarlo en JVM: la lista de
 * contactos la da [Contacts].
 */
object ContactMatch {

    /** Número dicho en vez de un nombre («987 654 321», «+51 987…»): solo los dígitos (y el +), o `null`. */
    fun number(spoken: String): String? {
        val compact = spoken.replace(Regex("[\\s.\\-()]"), "")
        return compact.takeIf { it.matches(Regex("\\+?\\d{3,}")) }
    }

    /**
     * Los nombres de [names] que mejor encajan con [query], todos con el mismo puntaje (más de uno = hay que
     * preguntar). Vacío si ninguno encaja. Se prueba también sin «mi» («llama a mi mamá» → «Mamá»).
     */
    fun best(query: String, names: List<String>): List<String> {
        val q = VoiceCommand.normalize(query)
        val tries = listOf(q, q.removePrefix("mi ").removePrefix("mis ")).distinct().filter { it.isNotEmpty() }
        for (t in tries) {
            val scored = names.distinct().map { it to score(t, VoiceCommand.normalize(it)) }.filter { it.second > 0 }
            val top = scored.maxOfOrNull { it.second } ?: continue
            return scored.filter { it.second == top }.map { it.first }
        }
        return emptyList()
    }

    /** 100 igual · 90 empieza igual (palabras) · 80 todas las palabras están · 60 todas son inicio de alguna. */
    fun score(query: String, name: String): Int {
        if (query.isEmpty() || name.isEmpty()) return 0
        if (query == name) return 100
        val qw = query.split(' ')
        val nw = name.split(' ')
        if (nw.size > qw.size && nw.subList(0, qw.size) == qw) return 90
        if (qw.all { it in nw }) return 80
        if (qw.all { w -> nw.any { it.startsWith(w) } }) return 60
        return 0
    }

    private val ORDINALS = listOf(
        setOf("1", "uno", "una", "primero", "primera", "el primero", "la primera"),
        setOf("2", "dos", "segundo", "segunda", "el segundo", "la segunda"),
        setOf("3", "tres", "tercero", "tercera", "el tercero", "la tercera"),
    )

    /** Respuesta a «¿A cuál?»: por nombre («Ana López») o por orden («la segunda»); `null` si no queda claro. */
    fun pick(answer: String, options: List<String>): String? {
        val a = VoiceCommand.normalize(answer).removePrefix("a ").removePrefix("al ").removePrefix("a la ")
        ORDINALS.forEachIndexed { i, words -> if (a in words) return options.getOrNull(i) }
        return best(a, options).singleOrNull()
    }
}
