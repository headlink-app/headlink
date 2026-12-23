package headlink.app

import org.json.JSONObject
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RadioStationsTest {
    private fun s(name: String) = Station(name, name, "https://x/$name", null, emptyList())
    private val list = listOf(s("Radio Oxígeno"), s("Radio RPP Noticias"), s("La Zona Retro"), s("Radio La Zona"), s("Z Rock & Pop"), s("Radio Mágica 88.3 FM"))
    private fun found(q: String) = RadioStations.search(list, q).map { it.name }

    @Test fun `busca sin tildes y sin la palabra radio`() {
        assertEquals(listOf("Radio Oxígeno"), found("oxigeno"))
        assertEquals(listOf("Radio RPP Noticias"), found("la radio RPP"))
        assertEquals("Radio RPP Noticias", found("r p p").first()) // la voz deletrea las siglas
        assertEquals(listOf("Radio Mágica 88.3 FM"), found("Mágica 88"))
    }

    @Test fun `una cancion no es una emisora`() {
        assertEquals(emptyList(), found("persiana americana"))
        assertEquals(emptyList(), found(""))
    }

    @Test fun `lee la lista y descarta lo que no es seguro`() {
        val ok = RadioStations.parse(JSONObject("""{"stations":[{"id":"1","name":"A","url":"https://a","genres":["rock"],"logo":"http://x"},{"id":"2","name":"B","url":"http://b"}]}"""))!!
        assertEquals(listOf("A"), ok.map { it.name })
        assertEquals(listOf("rock"), ok[0].genres)
        assertNull(ok[0].logo)
        assertNull(RadioStations.parse(JSONObject("{}")))
    }

    @Test fun `el pais propio va primero y el elegido segundo`() {
        val all = listOf("AR" to 5, "CL" to 3, "JP" to 9, "PE" to 7)
        fun order(home: String, chosen: String) = RadioStations.firstCountries(all, home, chosen).map { it.first }
        assertEquals(listOf("PE", "JP", "AR", "CL"), order("PE", "JP"))
        assertEquals(listOf("PE", "AR", "CL", "JP"), order("PE", "PE"))
        assertEquals(listOf("JP", "AR", "CL", "PE"), order("XX", "JP")) // el propio no tiene emisoras
    }

    @Test fun `canal no cuenta al buscar en la tele`() {
        val tv = listOf(s("TV Perú"), s("Canal IPe"), s("Willax TV"))
        assertEquals(listOf("TV Perú"), TvChannels.search(tv, "el canal TV Perú").map { it.name })
        assertEquals(listOf("Canal IPe"), TvChannels.search(tv, "canal ipe").map { it.name })
    }
}
