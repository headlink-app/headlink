package headlink.protocol

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PxcServerTest {

    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val log = mutableListOf<String>()
    private val listener = object : PxcListener {
        override fun phoneInfo() = PxcPhoneInfo("uuid-test", "samsung", "SM-TEST", 37, "headlink.app", 1)
        override fun onLog(message: String) { synchronized(log) { log += message } }
    }
    private val server = PxcServer(listener, loopback, port = 0, statusPeriodMs = 50)

    @AfterTest fun tearDown() = server.close()

    @Test
    fun `cabecera ECP de 16 bytes con magic cmd xor longitud`() {
        val p = EcpPacket.json(EcpCommand.C2P_CLIENT_INFO, "{}")
        val bytes = p.encode()
        assertEquals(18, bytes.size)
        // cmd=0x00010010, total=18, magic=cmd^18, reservado=0 (little-endian)
        assertEquals(listOf(0x10, 0x00, 0x01, 0x00, 18, 0, 0, 0, 0x10 xor 18, 0x00, 0x01, 0x00, 0, 0, 0, 0),
            bytes.take(16).map { it.toInt() and 0xFF })
        val back = EcpPacket.read(ByteArrayInputStream(bytes))!!
        assertEquals(p.cmd, back.cmd)
        assertEquals("{}", back.bodyText)
    }

    @Test
    fun `magic invalido se rechaza`() {
        val bytes = EcpPacket(EcpCommand.HEARTBEAT).encode().also { it[8] = 0x55 }
        assertFailsWith<IOException> { EcpPacket.read(ByteArrayInputStream(bytes)) }
    }

    @Test
    fun `C2P responde handshake, CLIENT_INFO, latido y no soportado`() {
        server.start()
        Socket(loopback, server.boundPort).use { s ->
            val out = s.getOutputStream(); val inp = s.getInputStream()
            EcpPacket.write(out, EcpPacket(EcpCommand.CONN_C2P))
            assertEquals(EcpCommand.CONN_C2P + 1, EcpPacket.read(inp)!!.cmd)

            EcpPacket.write(out, EcpPacket.json(EcpCommand.C2P_CLIENT_INFO, "{\"HUName\":\"x\"}"))
            val info = EcpPacket.read(inp)!!
            assertEquals(EcpCommand.C2P_CLIENT_INFO + 1, info.cmd)
            assertTrue(info.bodyText.contains("\"pxcVersion\":\"1.0.2\""))
            assertTrue(info.bodyText.contains("\"package\":\"headlink.app\""))
            assertTrue(!info.bodyText.contains("pubkey") && !info.bodyText.contains("encryptedHUID"))

            EcpPacket.write(out, EcpPacket(EcpCommand.HEARTBEAT))
            assertEquals(EcpCommand.HEARTBEAT + 1, EcpPacket.read(inp)!!.cmd)

            EcpPacket.write(out, EcpPacket.json(0x00010460, "{}"))
            assertEquals(EcpCommand.UNSUPPORTED, EcpPacket.read(inp)!!.cmd)
        }
    }

    @Test
    fun `P2C envia APPSTATUS periodico y cambia a BACKGROUND`() {
        server.start()
        Socket(loopback, server.boundPort).use { s ->
            s.soTimeout = 3_000
            val out = s.getOutputStream(); val inp = s.getInputStream()
            EcpPacket.write(out, EcpPacket(EcpCommand.CONN_P2C))
            assertEquals(EcpCommand.CONN_P2C + 1, EcpPacket.read(inp)!!.cmd)

            repeat(2) {
                val st = EcpPacket.read(inp)!!
                assertEquals(EcpCommand.P2C_APPSTATUS_FOREGROUND, st.cmd)
                assertTrue(st.bodyText.contains("\"mode\":2"))
                EcpPacket.write(out, EcpPacket(st.cmd + 1))
            }
            server.status = server.status.copy(foreground = false)
            var cmd: Int
            do {
                val st = EcpPacket.read(inp)!!
                cmd = st.cmd
                EcpPacket.write(out, EcpPacket(st.cmd + 1))
            } while (cmd == EcpCommand.P2C_APPSTATUS_FOREGROUND)
            assertEquals(EcpCommand.P2C_APPSTATUS_BACKGROUND, cmd)
        }
    }
}
