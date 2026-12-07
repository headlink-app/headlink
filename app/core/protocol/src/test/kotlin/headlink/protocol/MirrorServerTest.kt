package headlink.protocol

import java.io.DataInputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Simula al autoradio conectándose a los servidores de control y datos, como en los logs reales. */
class MirrorServerTest {

    private val events = ArrayBlockingQueue<Any>(32)
    private val frames = ConcurrentLinkedQueue<VideoFrame>()
    private lateinit var server: MirrorServer

    private val listener = object : MirrorListener {
        override fun onConfigCapture(request: ConfigCaptureRequest): ConfigCaptureReply {
            events += request
            return ConfigCaptureReply(encoder = VideoCodec.H264.bit, width = request.width, height = request.height)
        }
        override fun onDataStart() { events += "data-start" }
        override fun onScreenEvent(event: ScreenEvent) { events += event }
        override fun onControlDisconnected() { events += "control-closed" }
    }

    @BeforeTest
    fun setUp() {
        server = MirrorServer(listener, { frames.poll() }, InetAddress.getLoopbackAddress(), controlPort = 0, dataPort = 0)
        server.start()
    }

    @AfterTest
    fun tearDown() = server.close()

    private fun configBody(): ByteArray = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(1920).putShort(720).putInt(0).putInt(2).putInt(2)
        .putShort(0).putShort(0).putInt(4_194_304)
        .put(0).put(0).put(1).put(0).put(0).put(0).put(0).put(0)
        .array()

    private fun next(): Any = assertNotNull(events.poll(3, TimeUnit.SECONDS), "evento no recibido")

    @Test
    fun `secuencia de control como en la sesion real`() {
        Socket(InetAddress.getLoopbackAddress(), server.boundControlPort).use { car ->
            car.soTimeout = 3_000
            val out = PacketWriter(car.getOutputStream())
            val inp = PacketReader(car.getInputStream())

            out.write(Packet(Command.REQ_RV_CONFIG_CAPTURE, configBody()))
            val reply = assertNotNull(inp.read())
            assertEquals(Command.RLY_RV_CONFIG_CAPTURE, reply.command)
            assertContentEquals(ConfigCaptureReply(2, 1920, 720).encode(), reply.body)
            assertEquals(1920, (next() as ConfigCaptureRequest).width)

            out.write(Packet(Command.REQ_RV_DATA_START))
            assertEquals(Command.RLY_RV_DATA_START, assertNotNull(inp.read()).command)
            assertEquals("data-start", next())

            out.write(Packet(Command.REQ_HEARTBEAT))
            val hb = assertNotNull(inp.read())
            assertEquals(Command.RLY_HEARTBEAT, hb.command)
            assertEquals(0, hb.body.size)

            val touch = ScreenEvent(type = TouchAction.DOWN.value, x = 100, y = 200, timeSpan = 42)
            out.write(Packet(Command.REQ_SCREEN_EVENT, touch.encode()))
            assertEquals(touch, next())
        }
    }

    @Test
    fun `cerrar un control viejo con otro abierto no avisa desconexion`() {
        // Como en la Jetour por Wi‑Fi: abre un segundo control y recién después cierra el primero.
        val first = Socket(InetAddress.getLoopbackAddress(), server.boundControlPort)
        Socket(InetAddress.getLoopbackAddress(), server.boundControlPort).use { second ->
            second.soTimeout = 3_000
            PacketWriter(second.getOutputStream()).write(Packet(Command.REQ_HEARTBEAT))
            assertEquals(Command.RLY_HEARTBEAT, assertNotNull(PacketReader(second.getInputStream()).read()).command)
            first.close()
            Thread.sleep(300)
            assertEquals(null, events.poll(), "no debe avisar mientras siga abierto el segundo control")
        }
        assertEquals("control-closed", next())
    }

    @Test
    fun `canal de datos entrega un frame por cada pedido 0x72`() {
        frames += VideoFrame(byteArrayOf(9, 9, 9), codecConfig = byteArrayOf(1, 2))
        Socket(InetAddress.getLoopbackAddress(), server.boundDataPort).use { car ->
            car.soTimeout = 3_000
            val out = PacketWriter(car.getOutputStream())
            val inp = DataInputStream(car.getInputStream())
            fun readLengthPrefixed(): ByteArray {
                val len = Integer.reverseBytes(inp.readInt())
                return ByteArray(len).also { inp.readFully(it) }
            }

            out.write(Packet(Command.REQ_RV_DATA_NEXT))
            assertContentEquals(byteArrayOf(1, 2), readLengthPrefixed(), "SPS/PPS primero")
            assertContentEquals(byteArrayOf(9, 9, 9), readLengthPrefixed())

            out.write(Packet(Command.REQ_RV_DATA_NEXT))
            assertEquals(0, readLengthPrefixed().size, "sin frame ⇒ longitud 0")
        }
    }
}
