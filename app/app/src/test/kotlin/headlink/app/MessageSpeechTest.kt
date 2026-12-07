package headlink.app

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MessageSpeechTest {

    @Test
    fun chat() {
        assertEquals(
            "Mensaje de Ana por WhatsApp. Hola.",
            MessageSpeech.read(listOf("Ana" to "Hola"), "Ana", group = false, app = "WhatsApp"),
        )
        assertEquals(
            "2 mensajes de Ana por WhatsApp. Hola. ¿Llegas a las ocho?",
            MessageSpeech.read(listOf("Ana" to "Hola", "Ana" to "¿Llegas a las ocho?"), "Ana", group = false, app = "WhatsApp"),
        )
    }

    @Test
    fun grupoJuntaMensajesSeguidos() {
        assertEquals(
            "3 mensajes en Familia por WhatsApp. Ana dice: hola. ya llegué. Luis dice: voy!",
            MessageSpeech.read(listOf("Ana" to "hola", "Ana" to "ya llegué", "Luis" to "voy!"), "Familia", group = true, app = "WhatsApp"),
        )
    }

    @Test
    fun recortaLargosYMuchos() {
        val many = (1..8).map { "Ana" to "mensaje $it" }
        val text = MessageSpeech.read(many, "Ana", group = false, app = "SMS")
        assertTrue(text.startsWith("8 mensajes de Ana por SMS. Los últimos: mensaje 4."), text)
        val long = MessageSpeech.read(listOf("Ana" to "palabra ".repeat(100)), "Ana", group = false, app = "SMS")
        assertTrue(long.length < MessageSpeech.MAX_CHARS + 60, long)
        assertTrue(long.endsWith("…"), long)
    }
}
