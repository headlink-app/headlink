package headlink.app

import java.text.Normalizer

/**
 * Órdenes por voz del dashboard (botón 🎤). Kotlin puro, sin Android, para probarlo en JVM.
 * Entiende frases habituales en español; lo demás vuelve como [Unknown].
 */
sealed interface VoiceCommand {
    /** Ruta a Casa o Trabajo ([Places.HOME]/[Places.WORK]). */
    data class GoPlace(val which: String) : VoiceCommand
    /** Ruta a un destino libre ("llévame al aeropuerto"). */
    data class Navigate(val destination: String) : VoiceCommand
    /** Abrir una app por su nombre ("abre YouTube"). */
    data class OpenApp(val name: String) : VoiceCommand
    /** Buscar y reproducir el resultado más relevante ("pon Soda Stereo en Spotify"); [app] = nombre dicho, si lo hubo. */
    data class Play(val query: String, val app: String?) : VoiceCommand
    /** Solo mostrar los resultados ("busca el rey león en YouTube"). */
    data class Search(val query: String, val app: String?) : VoiceCommand
    data class Media(val action: MediaAction) : VoiceCommand
    data object Home : VoiceCommand
    data object Split : VoiceCommand
    /** Leer en voz alta los mensajes sin leer («lee mis mensajes»). */
    data object ReadMessages : VoiceCommand
    /** Responder el último mensaje leído; con [text], ya dictado («dile que llego en diez»). */
    data class Reply(val text: String?) : VoiceCommand
    /** Activar o desactivar la lectura automática de los mensajes que llegan («no leas mis mensajes»). */
    data class AutoRead(val on: Boolean) : VoiceCommand
    /** Llamar a un contacto o a un número («llama a Ana», «llama al 987 654 321»); [who] tal como se dijo. */
    data class Call(val who: String) : VoiceCommand
    data class Unknown(val text: String) : VoiceCommand

    enum class MediaAction { PLAY, PAUSE, NEXT, PREVIOUS }

    /** Respuesta a una pregunta de sí o no («¿Quieres responder?», «¿Lo envío?»). */
    enum class Answer { YES, NO, OTHER }

    companion object {
        /** Pregunta del botón «Ir a…»; el dashboard muestra ejemplos de destinos con ella. */
        const val DEST_PROMPT = "¿A dónde vamos?"

        private val NAV = Regex(
            "^(?:navega(?:r)?|llevame|llevarme|lleva(?:me)?|vamos|ir|ve|quiero ir|como llego|como se llega|ruta|indicaciones|direcciones)" +
                "(?: (?:a|al|hasta|hacia|para|por))? (.+)$",
        )
        private val OPEN = Regex("^(?:abre|abrir|abra|abreme|muestra|mostrar|muestrame|lanza|inicia|entra a|entrar a) (.+)$")
        private val PLAY = Regex("^(?:pon|ponme|pone|reproduce|reproducir|reproduceme|toca|tocame|escuchar|quiero escuchar|quiero ver) (.+)$")
        private val SEARCH = Regex("^(?:busca|buscar|buscame|encuentra|encuentrame) (.+)$")
        private val ON_APP = Regex("^(.+?) (?:en|con|desde) (spotify|youtube music|youtube|deezer|apple music|amazon music|tidal)$")

        private val PAUSE = setOf("pausa", "pausar", "pausa la musica", "para", "parar", "para la musica", "deten", "detener", "silencio", "stop")
        private val RESUME = setOf("reproduce", "reproducir", "continua", "continuar", "sigue", "seguir", "reanuda", "reanudar", "play", "dale play", "pon musica", "ponme musica", "musica")
        private val NEXT = setOf("siguiente", "siguiente cancion", "la siguiente", "proxima", "proxima cancion", "salta", "saltar", "pasa", "adelante", "otra")
        private val PREVIOUS = setOf("anterior", "cancion anterior", "la anterior", "atras", "regresa", "vuelve a la anterior")
        private val HOME = setOf("inicio", "pantalla de inicio", "ir al inicio", "volver al inicio", "volver", "menu", "dashboard", "salir")
        private val HOME_WORDS = setOf("casa", "mi casa", "la casa", "el hogar", "hogar", "mi hogar")
        private val WORK_WORDS = setOf("trabajo", "el trabajo", "mi trabajo", "oficina", "la oficina", "mi oficina", "chamba")
        private val FILLERS = Regex("^(?:(?:ok|oye|hey|por favor|porfa|puedes|podrias|quiero que|me)\\s+)+")

        private val READ_MESSAGES = Regex(
            "^(?:(?:lee|leer|leeme|lea|lees) (?:(?:mis|los|el|mi|el ultimo|los ultimos|los nuevos) )?(?:mensajes?|whatsapps?|chats?)(?: nuevos?)?" +
                "|(?:mensajes|mis mensajes|mensajes nuevos|tengo mensajes|que mensajes tengo|hay mensajes|tengo mensajes nuevos))$",
        )
        private val AUTO_READ_OFF = Regex(
            "^(?:no (?:leas|leer|me leas)|deja de leer|dejes de leer|desactiva (?:la )?lectura de|silencia|calla) (?:(?:mis|los) )?(?:mensajes|whatsapps?|chats)(?: (?:en voz alta|automaticamente|al llegar))?$",
        )
        private val AUTO_READ_ON = Regex(
            "^(?:activa (?:la )?lectura de (?:(?:mis|los) )?mensajes|(?:lee|leeme|leer) (?:(?:mis|los) )?mensajes (?:automaticamente|al llegar|cuando lleguen|siempre))$",
        )
        private val REPLY = Regex("^(?:responde|responder|respondele|contesta|contestar|contestale)(?: (?:el|al|ese) (?:mensaje|ultimo mensaje|chat))?$")
        private val REPLY_THAT = Regex("^(?:si )?(?:dile|decile|responde|respondele|responder|contesta|contestale|escribele|manda|mandale|envia|enviale)(?: (?:un mensaje|mensaje))? que (.+)$")
        private val CALL = Regex(
            "^(?:llama|llamar|llamale|llamalo|llamala|marca|marcar|marcale|telefonea|telefonear|" +
                "(?:haz|hacer|has|realiza|realizar) (?:una )?llamada|llamada|comunicame|comunicate|conectame)" +
                "(?: (?:a|al|a la|con|con el|con la|para))? (.+)$",
        )
        private val YES = setOf(
            "si", "si claro", "claro", "dale", "ok", "okay", "bueno", "va", "correcto", "por supuesto", "afirmativo", "yes",
            "responde", "responder", "respondele", "contesta", "contestar", "si responde", "si responder", "si quiero", "quiero responder",
            "llama", "llamalo", "llamala", "llamale", "si llama", "si llamalo", "si llamala",
            "envia", "envialo", "enviar", "enviarlo", "mandalo", "manda", "mandar", "si envialo", "si mandalo", "si envia", "si manda",
        )
        private val NO = setOf("no", "no gracias", "nada", "cancela", "cancelar", "no lo envies", "no envies", "no mandes", "deja", "dejalo", "olvidalo", "ahora no", "luego")

        /** «sí», «envíalo», «no», «cancela»… para las preguntas de la lectura de mensajes. */
        fun answer(spoken: String): Answer {
            val text = normalize(spoken)
            return when {
                text in YES -> Answer.YES
                text in NO || text.startsWith("no ") -> Answer.NO
                else -> Answer.OTHER
            }
        }

        /** «dile que llego en diez» → «llego en diez», con sus tildes y mayúsculas; `null` si no es un dictado así. */
        fun replyThat(spoken: String): String? =
            REPLY_THAT.find(normalize(spoken))?.let { original(spoken, it.groupValues[1].trim()) }

        private val DEST_PREFIX = Regex("^(?:(?:a|al|hasta|hacia|para|ir a|ir al|vamos a|vamos al)\\s+)")

        /**
         * Respuesta a «¿A dónde vamos?» (botón «Ir a…»): todo lo dicho es el destino. Si igual se dijo una orden de
         * navegación completa («llévame a casa»), vale esa.
         */
        fun destination(spoken: String): VoiceCommand {
            when (val c = parse(spoken)) {
                is GoPlace, is Navigate -> return c
                else -> {}
            }
            val text = normalize(spoken).replace(DEST_PREFIX, "").trim()
            return when {
                text.isEmpty() -> Unknown(spoken)
                text in HOME_WORDS -> GoPlace(Places.HOME)
                text in WORK_WORDS -> GoPlace(Places.WORK)
                else -> Navigate(original(spoken, text))
            }
        }

        fun parse(spoken: String): VoiceCommand {
            val text = normalize(spoken)
            if (text.isEmpty()) return Unknown(spoken)
            when (text) {
                in PAUSE -> return Media(MediaAction.PAUSE)
                in RESUME -> return Media(MediaAction.PLAY)
                in NEXT -> return Media(MediaAction.NEXT)
                in PREVIOUS -> return Media(MediaAction.PREVIOUS)
                in HOME -> return Home
            }
            if ("dividida" in text || text.startsWith("divid")) return Split
            if (AUTO_READ_OFF.matches(text)) return AutoRead(false)
            if (AUTO_READ_ON.matches(text)) return AutoRead(true)
            if (READ_MESSAGES.matches(text)) return ReadMessages
            if (REPLY.matches(text)) return Reply(null)
            replyThat(spoken)?.let { return Reply(it) }
            CALL.find(text)?.let { return Call(original(spoken, it.groupValues[1].trim())) }
            if (text in HOME_WORDS) return GoPlace(Places.HOME)
            if (text in WORK_WORDS) return GoPlace(Places.WORK)
            NAV.find(text)?.let { m ->
                val dest = m.groupValues[1].trim()
                return when (dest) {
                    in HOME_WORDS -> GoPlace(Places.HOME)
                    in WORK_WORDS -> GoPlace(Places.WORK)
                    else -> Navigate(original(spoken, dest))
                }
            }
            OPEN.find(text)?.let { return OpenApp(it.groupValues[1].trim()) }
            PLAY.find(text)?.let { m ->
                val rest = m.groupValues[1].trim()
                ON_APP.find(rest)?.let { return Play(original(spoken, it.groupValues[1]), it.groupValues[2]) }
                return Play(original(spoken, rest), null)
            }
            SEARCH.find(text)?.let { m ->
                val rest = m.groupValues[1].trim()
                ON_APP.find(rest)?.let { return Search(original(spoken, it.groupValues[1]), it.groupValues[2]) }
                return Search(original(spoken, rest), null)
            }
            return Unknown(spoken)
        }

        /** Minúsculas, sin tildes ni signos, sin muletillas al inicio. */
        fun normalize(s: String): String {
            val plain = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
            return plain.replace(Regex("[^a-z0-9ñ ]+"), " ").replace(Regex("\\s+"), " ").trim().replace(FILLERS, "").trim()
        }

        /**
         * Recupera el fragmento con sus tildes y mayúsculas tal como se dijo ("Miraflores", "Lima"), para buscarlo en
         * Maps o Spotify. Si no se encuentra, se usa el normalizado.
         */
        private fun original(spoken: String, normalizedPart: String): String {
            val words = spoken.trim().split(Regex("\\s+"))
            val target = normalizedPart.split(' ').size
            for (start in words.indices) {
                val end = start + target
                if (end > words.size) break
                val candidate = words.subList(start, end).joinToString(" ")
                if (normalize(candidate) == normalizedPart) return candidate.trim { !it.isLetterOrDigit() }
            }
            return normalizedPart
        }
    }
}
