package headlink.transport.wifi

import headlink.protocol.EcpCommand
import headlink.protocol.EcpPacket
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import java.net.Inet4Address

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

    private fun iface(name: String, ip: String, prefix: Int = 24) =
        LocalInterface(name, InetAddress.getByName(ip) as Inet4Address, prefix)

    @Test
    fun `hotspot del Xiaomi en wlan2 se reconoce y el Wi-Fi de casa no`() {
        val home = iface("wlan0", "192.168.1.14")
        val hotspot = iface("wlan2", "10.198.73.108")
        val p2p = iface("p2p0", "192.168.49.1")
        val samsung = iface("swlan0", "192.168.250.1")
        val found = CarDiscovery.hotspotsAmong(listOf(home, hotspot, p2p, samsung), networkInterfaces = setOf("wlan0"))
        assertEquals(listOf("wlan2", "swlan0"), found.map { it.name })
    }

    @Test
    fun `sin hotspots del modo nuevo la confianza no cambia`() {
        CarDiscovery.phoneHotspots = emptyList()
        assertFalse(CarDiscovery.isHotspot(iface("wlan2", "10.198.73.108")))
        assertFalse(CarDiscovery.isTrustedPeer(InetAddress.getByName("10.198.73.50")))
        assertTrue(CarDiscovery.isTrustedPeer(InetAddress.getByName("127.0.0.1")))
    }

    @Test
    fun `con el hotspot del modo nuevo se barre y se acepta solo su subred`() {
        val hotspot = iface("wlan2", "10.198.73.108")
        CarDiscovery.phoneHotspots = listOf(hotspot)
        try {
            assertTrue(CarDiscovery.isHotspot(hotspot))
            assertTrue(CarDiscovery.isTrustedPeer(InetAddress.getByName("10.198.73.50")))
            assertFalse(CarDiscovery.isTrustedPeer(InetAddress.getByName("10.198.74.50")))
            assertFalse(CarDiscovery.isTrustedPeer(InetAddress.getByName("192.168.1.20")))
        } finally {
            CarDiscovery.phoneHotspots = emptyList()
        }
    }
}
