package headlink.app

/**
 * Texto que se lee en voz alta para una conversación ([CarMessages]). Kotlin puro, para probarlo en JVM.
 *
 * - Chat: «Mensaje de Ana por WhatsApp. Hola. ¿Llegas a las ocho?»
 * - Grupo: «Mensaje en Familia por WhatsApp. Ana dice: hola. Luis dice: ya voy.»
 *
 * Solo los últimos [MAX_MESSAGES] mensajes, y cada uno recortado, para que la lectura no se haga eterna.
 */
object MessageSpeech {
    const val MAX_MESSAGES = 5
    const val MAX_CHARS = 280

    /** [messages] = (remitente, texto), del más viejo al más nuevo. */
    fun read(messages: List<Pair<String, String>>, title: String, group: Boolean, app: String): String {
        if (messages.isEmpty()) return ""
        val count = messages.size
        val last = messages.takeLast(MAX_MESSAGES).map { (who, text) -> who to clip(text) }
        val header = when {
            group && count > 1 -> "$count mensajes en $title por $app."
            group -> "Mensaje en $title por $app."
            count > 1 -> "$count mensajes de ${messages.last().first} por $app."
            else -> "Mensaje de ${messages.last().first} por $app."
        }
        val older = if (count > MAX_MESSAGES) " Los últimos:" else ""
        val body = if (group) {
            // Mensajes seguidos del mismo remitente van juntos: «Ana dice: a. b.»
            val runs = mutableListOf<Pair<String, MutableList<String>>>()
            for ((who, text) in last) {
                if (runs.lastOrNull()?.first == who) runs.last().second += text else runs += who to mutableListOf(text)
            }
            runs.joinToString(" ") { (who, texts) -> "$who dice: ${sentences(texts)}" }
        } else {
            sentences(last.map { it.second })
        }
        return "$header$older $body"
    }

    private fun sentences(texts: List<String>) = texts.joinToString(" ") { t -> if (t.last() in ".!?…") t else "$t." }

    private fun clip(text: String): String {
        val t = text.replace(Regex("\\s+"), " ").trim()
        return if (t.length <= MAX_CHARS) t else t.take(MAX_CHARS).substringBeforeLast(' ') + "…"
    }
}
