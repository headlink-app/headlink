package headlink.app

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Fixtures sintéticos con la forma de `uiautomator dump --windows` (sin datos personales). */
class UiDumpTest {

    private fun node(bounds: String, desc: String = "", text: String = "", id: String = "", cls: String = "android.view.ViewGroup", clickable: Boolean = true) =
        """<node index="0" text="$text" resource-id="${if (id.isEmpty()) "" else "pkg:id/$id"}" class="$cls" package="pkg" content-desc="$desc" clickable="$clickable" bounds="$bounds" />"""

    private fun dump(vararg nodes: String, display: Int = 26) =
        """<?xml version='1.0'?><displays><display id="0"><window><hierarchy>${node("[0,0][10,10]", desc = "Reproducir")}</hierarchy></window></display>""" +
            """<display id="$display"><window><hierarchy>${nodes.joinToString("")}</hierarchy></window></display></displays>"""

    @Test
    fun soloElDisplayPedido() {
        assertEquals(1, UiDump.nodes(dump(node("[0,100][100,200]")), 26).size)
        assertEquals(emptyList(), UiDump.nodes(dump(node("[0,100][100,200]")), 99))
    }

    @Test
    fun primerDisplayDelVolcado() {
        val xml = """<display id="41"><window><hierarchy>${node("[0,100][100,200]", id = "row_root")}</hierarchy></window></display>"""
        assertEquals("row_root", UiDump.nodes(xml).single().id)
        assertEquals(emptyList(), UiDump.nodes(""))
    }

    @Test
    fun spotifyPrimeraFilaYBotonDePlaylistSinLaBarraDelReproductor() {
        val results = UiDump.nodes(dump(
            node("[10,0][68,58]", desc = "Cancelar", cls = "android.widget.ImageView"),
            node("[10,116][1910,194]", id = "row_root"),
            node("[10,194][1910,274]", id = "row_root"),
            node("[1842,633][1890,681]", desc = "Reproducir", id = "play_pause_button", cls = "android.widget.FrameLayout"),
        ), 26)
        assertEquals(116, UiDump.firstResult(results, UiDump.SPOTIFY)?.top)
        assertNull(UiDump.playButton(results))

        val page = UiDump.nodes(dump(
            node("[1269,407][1351,489]", desc = "Reproducir playlist", cls = "android.view.View", clickable = false),
            node("[1842,633][1890,681]", desc = "Reproducir", id = "play_pause_button"),
        ), 26)
        assertEquals("Reproducir playlist", UiDump.playButton(page)?.desc)
    }

    @Test
    fun youtubePrimeraTarjetaDeVideo() {
        val nodes = UiDump.nodes(dump(
            node("[0,0][67,58]", desc = "Navegar hacia arriba", cls = "android.widget.ImageButton"),
            node("[0,72][1920,720]", desc = "el rey león - 1 hora, 15 minutos"),
            node("[672,663][787,720]", desc = "Principal", cls = "android.widget.Button"),
        ), 26)
        assertEquals(72, UiDump.firstResult(nodes, "com.google.android.youtube")?.top)
    }

    @Test
    fun youtubeMusicResultadoDestacado() {
        val nodes = UiDump.nodes(dump(
            node("[58,144][941,467]"),
            node("[320,402][490,448]", desc = "Reproducir aleatoriamente"),
        ), 26)
        assertEquals("Reproducir aleatoriamente", UiDump.playButton(nodes)?.desc)
    }
}
