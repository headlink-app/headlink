package headlink.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatReportTest {

    @Test
    fun `limpia identificadores del radio y deja lo que describe el modelo`() {
        val json = """{"HUID":"0A1B2C3D4E5F6789","HUName":"Carbit-ab12","btAddress":"AA:BB:CC:11:22:33",""" +
            """"btName":"MI AUTO","carBrand":"test-car-brand","pxcVersion":"1.0.2","pubkey":"q8ZtR/+a1bcd2eF3=4gH=IjKlm",""" +
            """"width":1920,"supportFunction":15}"""
        val out = CompatReport.sanitizeJson(json)
        listOf("0A1B2C3D4E5F6789", "Carbit-ab12", "AA:BB:CC", "MI AUTO", "q8ZtR").forEach {
            assertFalse("no debe quedar $it en $out", out.contains(it))
        }
        assertTrue(out.contains("\"carBrand\":\"test-car-brand\""))
        assertTrue(out.contains("\"pxcVersion\":\"1.0.2\""))
        assertTrue(out.contains("\"width\":1920"))
        assertTrue(out.contains("\"supportFunction\":15"))
    }

    @Test
    fun `solo entran lineas tecnicas y sin cuerpos ni datos personales`() {
        val lines = listOf(
            "22:21:55.738 Bluetooth del auto conectado: arrancando",
            "22:22:02.289 [wifi] Barrido: 192.168.49.222 tiene :10930 abierto",
            "22:16:15.237 [p2p] Red para el radio activa: \"DIRECT-hl-Headlink-ABCD\" clave \"Xy7kQp3mWz9a\" (5 GHz)",
            "22:16:16.000 [pxc] ← Ecp(0x10011, 230 B: {",
            "   \"btName\" : \"MI_TELEFONO\",",
            "22:17:00.000 Toque: ScreenEvent(type=1, x=10, y=20)",
            "22:17:01.000 Mensajes: nuevo en com.whatsapp (1)",
            "22:17:02.000 Abriendo app en el auto: com.waze",
            "22:17:03.000 Control conectado desde /8.8.8.8:5000",
            "22:17:04.000 Algo con aa:bb:cc:11:22:33 falló",
            "22:17:05.000 [hotspot] hotspot del teléfono encendido en wlan2=10.198.73.1/24; buscando el radio",
            "22:17:06.000 [radio] Unido a la red del radio \"Radio\": wlan0 192.168.43.26",
            "22:17:07.000 Botón de encendido: se apaga solo el panel del teléfono (el auto sigue)",
            "22:17:08.000 Pantalla del teléfono apagada por el sistema (motivo 2) aunque Headlink pidió mantenerla encendida",
        )
        val out = CompatReport.filter(lines)
        assertEquals(10, out.size)
        val text = out.joinToString("\n")
        listOf("MI_TELEFONO", "Xy7kQp3mWz9a", "whatsapp", "waze", "ScreenEvent", "8.8.8.8", "aa:bb").forEach {
            assertFalse("no debe quedar $it", text.contains(it, ignoreCase = true))
        }
        assertTrue(text.contains("192.168.49.222"))
        assertTrue(text.contains("[pxc] ← Ecp(0x10011, 230 B)"))
        assertTrue(text.contains("[hotspot] hotspot del teléfono encendido en wlan2"))
        assertTrue(text.contains("[radio] Unido a la red del radio"))
    }
}
