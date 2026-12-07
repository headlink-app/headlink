package headlink.transport.wifi

import headlink.protocol.EcpCommand
import headlink.protocol.EcpPacket
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CarDiscoveryTest {

    @Test
    fun `consulta PTR mDNS con bit QU`() {
        val q = CarDiscovery.buildPtrQuery("_EasyConn._tcp.local.")
        assertContentEquals(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0), q.copyOfRange(0, 12))
        assertEquals(9, q[12].toInt()) // "_EasyConn"
        assertContentEquals(byteArrayOf(0, 12, 0x80.toByte(), 1), q.copyOfRange(q.size - 4, q.size))
    }

    @Test
    fun `saludo WIFI_HELLO al puerto del auto`() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        // hello() siempre usa el puerto 10930; si está ocupado en esta máquina, el test se omite.
        val server = runCatching { ServerSocket(CarDiscovery.HELLO_PORT, 1, loopback) }.getOrNull() ?: return
        var received: EcpPacket? = null
        val car = thread {
            server.accept().use { s ->
                received = EcpPacket.read(s.getInputStream())
                EcpPacket.write(s.getOutputStream(), EcpPacket.json(EcpCommand.WIFI_HELLO + 1, "{\"status\":\"true\"}"))
            }
        }
        val ok = CarDiscovery.hello(loopback, "headlink.app")
        car.join(); server.close()
        assertTrue(ok)
        assertEquals(EcpCommand.WIFI_HELLO, received!!.cmd)
        assertEquals("{\"phoneType\":\"Android\",\"packageName\":\"headlink.app\"}", received!!.bodyText)
    }
}
