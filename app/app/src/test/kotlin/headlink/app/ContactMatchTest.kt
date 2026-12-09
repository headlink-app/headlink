package headlink.app

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContactMatchTest {

    private val names = listOf("Ana García", "Ana López", "Mamá", "Carlos Ruiz", "Dr. Pérez", "Anabel")

    @Test
    fun ordenDeLlamar() {
        assertEquals(VoiceCommand.Call("Ana"), VoiceCommand.parse("Llama a Ana"))
        assertEquals(VoiceCommand.Call("mi mamá"), VoiceCommand.parse("llámale a mi mamá"))
        assertEquals(VoiceCommand.Call("Carlos Ruiz"), VoiceCommand.parse("haz una llamada a Carlos Ruiz"))
        assertEquals(VoiceCommand.Call("987 654 321"), VoiceCommand.parse("llama al 987 654 321"))
        assertEquals(VoiceCommand.Call("Ana"), VoiceCommand.parse("comunícame con Ana"))
        assertEquals(VoiceCommand.Call("Ana"), VoiceCommand.parse("por favor marca a Ana"))
    }

    @Test
    fun eligePorNombre() {
        assertEquals(listOf("Ana García", "Ana López"), ContactMatch.best("Ana", names))
        assertEquals(listOf("Ana López"), ContactMatch.best("ana lopez", names))
        assertEquals(listOf("Mamá"), ContactMatch.best("mi mamá", names))
        assertEquals(listOf("Carlos Ruiz"), ContactMatch.best("Ruiz", names))
        assertEquals(listOf("Dr. Pérez"), ContactMatch.best("doctor Pérez", names).ifEmpty { ContactMatch.best("Pérez", names) })
        assertEquals(emptyList(), ContactMatch.best("Roberto", names))
    }

    @Test
    fun numero() {
        assertEquals("987654321", ContactMatch.number("987 654 321"))
        assertEquals("+51987654321", ContactMatch.number("+51 987-654-321"))
        assertNull(ContactMatch.number("Ana"))
    }

    @Test
    fun respuestaACual() {
        val options = listOf("Ana García", "Ana López")
        assertEquals("Ana López", ContactMatch.pick("la segunda", options))
        assertEquals("Ana García", ContactMatch.pick("Ana García", options))
        assertEquals("Ana López", ContactMatch.pick("López", options))
        assertNull(ContactMatch.pick("Ana", options))
    }
}
