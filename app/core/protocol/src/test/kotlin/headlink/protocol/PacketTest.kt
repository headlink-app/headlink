package headlink.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PacketTest {

    @Test
    fun `cabecera se codifica en 8 bytes little-endian`() {
        val bytes = PacketHeader(command = 0x0041, bodyLength = 0x0102, token = 2015).encode()
        // 0x0041 | 0x0102 | 2015 = 0x000007DF
        assertContentEquals(byteArrayOf(0x41, 0x00, 0x02, 0x01, 0xDF.toByte(), 0x07, 0x00, 0x00), bytes)
    }

    @Test
    fun `cabecera ida y vuelta, incluidos valores u16 altos`() {
        val header = PacketHeader(command = Command.RLY_UN_AUTH, bodyLength = 0xFFFF, token = -1)
        assertEquals(header, PacketHeader.decode(header.encode()))
    }

    @Test
    fun `cabecera rechaza valores fuera de rango`() {
        assertFailsWith<IllegalArgumentException> { PacketHeader(command = 0x1_0000, bodyLength = 0) }
        assertFailsWith<IllegalArgumentException> { PacketHeader(command = 1, bodyLength = 0x1_0000) }
    }

    @Test
    fun `lector reconstruye paquetes aunque lleguen de a un byte`() {
        val p1 = Packet(Command.REQ_HEARTBEAT)
        val p2 = Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(type = 2, x = 100, y = 200).encode())
        val reader = PacketReader(OneByteAtATime(p1.encode() + p2.encode()))

        assertEquals(p1, reader.read())
        assertEquals(p2, reader.read())
        assertNull(reader.read(), "EOF limpio entre paquetes")
    }

    @Test
    fun `lector falla si el paquete viene cortado`() {
        val full = Packet(Command.REQ_SCREEN_EVENT, ByteArray(10)).encode()
        assertFailsWith<EOFException> { PacketReader(ByteArrayInputStream(full.copyOf(12))).read() }
        assertFailsWith<EOFException> { PacketReader(ByteArrayInputStream(full.copyOf(5))).read() }
    }

    @Test
    fun `escritor emite cabecera y cuerpo`() {
        val out = ByteArrayOutputStream()
        val packet = ConfigCaptureReply(encoder = 2, width = 1280, height = 480).toPacket()
        PacketWriter(out).write(packet)

        val bytes = out.toByteArray()
        assertEquals(PacketHeader.SIZE + 8, bytes.size)
        assertEquals(PacketHeader(Command.RLY_RV_CONFIG_CAPTURE, 8), PacketHeader.decode(bytes))
    }

    @Test
    fun `describe nombra comandos conocidos y desconocidos`() {
        assertEquals("REQ_HEARTBEAT(0x0040)", Command.describe(Command.REQ_HEARTBEAT))
        assertEquals("UNKNOWN(0x1234)", Command.describe(0x1234))
    }

    /** Simula un socket que entrega los datos de a un byte. */
    private class OneByteAtATime(private val data: ByteArray) : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            if (len == 0) return 0
            b[off] = data[pos++]
            return 1
        }
    }
}
