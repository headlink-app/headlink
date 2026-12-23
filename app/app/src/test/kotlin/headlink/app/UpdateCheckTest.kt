package headlink.app

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateCheckTest {
    private val base = "https://github.com/headlink-app/headlink/releases"
    private fun json(version: String = "0.6.0", apk: String = "$base/download/v0.6.0/headlink-0.6.0.apk", page: String = "$base/tag/v0.6.0") =
        """{"version":"$version","apk":"$apk","page":"$page"}"""

    @Test fun `compara por numeros y no por texto`() {
        assertTrue(UpdateCheck.isNewer("0.10.0", "0.9.9"))
        assertTrue(UpdateCheck.isNewer("1.0.0", "0.10.0"))
        assertTrue(UpdateCheck.isNewer("0.5.1", "0.5.0"))
        assertFalse(UpdateCheck.isNewer("0.5.0", "0.5.0"))
        assertFalse(UpdateCheck.isNewer("0.5.0", "0.6.0"))
    }

    @Test fun `la final es mas nueva que su candidata`() {
        assertTrue(UpdateCheck.isNewer("0.6.0", "0.6.0-rc2"))
        assertTrue(UpdateCheck.isNewer("0.6.0-rc2", "0.6.0-rc1"))
        assertFalse(UpdateCheck.isNewer("0.6.0-rc1", "0.6.0"))
    }

    @Test fun `una version que no se entiende no avisa`() {
        assertFalse(UpdateCheck.isNewer("nueva", "0.5.0"))
        assertFalse(UpdateCheck.isNewer("0.6.0", ""))
        assertFalse(UpdateCheck.isNewer("99999999999.0.0", "0.5.0"))
    }

    @Test fun `lee version json`() {
        assertEquals(UpdateCheck.Release("0.6.0", "$base/download/v0.6.0/headlink-0.6.0.apk", "$base/tag/v0.6.0"), UpdateCheck.parse(json()))
    }

    @Test fun `rechaza respuestas incompletas o enlaces de otro sitio`() {
        assertNull(UpdateCheck.parse("<html>404</html>"))
        assertNull(UpdateCheck.parse("""{"version":"0.6.0"}"""))
        assertNull(UpdateCheck.parse(json(version = "ultima")))
        assertNull(UpdateCheck.parse(json(apk = "https://example.com/headlink.apk")))
        assertNull(UpdateCheck.parse(json(page = "http://github.com/headlink-app/headlink/releases/tag/v0.6.0")))
    }

    @Test fun `busca cuando toca y no se traba si el reloj estaba mal`() {
        val hour = 3_600_000L
        val now = 1_000 * hour
        assertTrue(UpdateCheck.isDue(0, now))
        assertFalse(UpdateCheck.isDue(now + 5 * hour, now))
        assertTrue(UpdateCheck.isDue(now + 25 * hour, now))
    }
}
