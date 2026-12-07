package headlink.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MessagesTest {

    /** Construye un cuerpo ConfigCapture tal como lo enviaría el autoradio. */
    private fun configBody(extended: Boolean = true, huid: String = ""): ByteArray {
        val b = ByteBuffer.allocate(32 + huid.length).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1280).putShort(480)      // tamaño
            .putInt(30)                        // fps
            .putInt(2)                         // wantEncoder = H264
            .putInt(1 or 2)                    // supportCodec = JPEG | H264
            .putShort(50).putShort(90)         // calidad mín / máx
            .putInt(4_000_000)                 // bitrate
        if (extended) {
            b.put(0).put(1).put(3).put(0).put(1).put(1) // modo, touch, orientación, display, videoType, ext
            b.put(0).put(0)                              // reservado
            b.put(huid.toByteArray())
        }
        return b.array().copyOf(if (extended) 32 + huid.length else 24)
    }

    @Test
    fun `ConfigCapture base de 24 bytes`() {
        val cfg = ConfigCaptureRequest.decode(configBody(extended = false))
        assertEquals(1280, cfg.width)
        assertEquals(480, cfg.height)
        assertEquals(30, cfg.fps)
        assertEquals(2, cfg.wantEncoder)
        assertEquals(setOf(VideoCodec.JPEG, VideoCodec.H264), cfg.supportedCodecs)
        assertEquals(50, cfg.minQuality)
        assertEquals(90, cfg.maxQuality)
        assertEquals(4_000_000, cfg.bitRate)
        assertNull(cfg.extended)
        assertEquals("", cfg.encryptedHeadUnitId)
    }

    @Test
    fun `ConfigCapture extendida con identidad del autoradio`() {
        val cfg = ConfigCaptureRequest.decode(configBody(huid = "abc123=="))
        val ext = assertNotNull(cfg.extended)
        assertEquals(1, ext.touchMode)
        assertEquals(ScreenOrientation.HORIZONTAL_ROUND, ScreenOrientation.fromValue(ext.orientation))
        assertEquals(1, ext.supportExtendProtocol)
        assertEquals("abc123==", cfg.encryptedHeadUnitId)
    }

    @Test
    fun `respuesta ConfigCapture mide 8 o 9 bytes segun protocolo extendido`() {
        val basic = ConfigCaptureReply(encoder = VideoCodec.H264.bit, width = 1280, height = 480).encode()
        assertContentEquals(byteArrayOf(2, 0, 0, 0, 0x00, 0x05, 0xE0.toByte(), 0x01), basic)

        val ext = ConfigCaptureReply(encoder = 2, width = 1280, height = 480, supportExtendProtocol = 1).encode()
        assertEquals(9, ext.size)
        assertEquals(1, ext[8].toInt())
    }

    @Test
    fun `ScreenEvent ida y vuelta, con y sin timestamp`() {
        val short = ScreenEvent(type = TouchAction.MOVE.value, x = 640, y = 240, slot = 1)
        assertEquals(10, short.encode().size)
        assertEquals(short, ScreenEvent.decode(short.encode()))

        val long = short.copy(timeSpan = 123_456_789L)
        assertEquals(18, long.encode().size)
        assertEquals(long, ScreenEvent.decode(long.encode()))
    }

    @Test
    fun `ScreenEvent de tecla HOME`() {
        val ev = ScreenEvent.decode(ScreenEvent(type = 4, x = 0, y = 0, keyValue = KeyCode.HOME).encode())
        assertEquals(TouchAction.KEY, ev.action)
        assertEquals(KeyCode.HOME, ev.keyValue)
    }

    @Test
    fun `CarMessage interpreta cada comando`() {
        assertIs<CarMessage.Heartbeat>(CarMessage.parse(Packet(Command.REQ_HEARTBEAT)))
        assertIs<CarMessage.GetVersion>(CarMessage.parse(Packet(Command.REQ_GET_VERSION)))

        val cfg = CarMessage.parse(Packet(Command.REQ_RV_CONFIG_CAPTURE, configBody()))
        assertEquals(1280, assertIs<CarMessage.ConfigCapture>(cfg).config.width)

        val touch = CarMessage.parse(Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(2, 10, 20).encode()))
        assertEquals(TouchAction.DOWN, assertIs<CarMessage.Screen>(touch).event.action)

        assertIs<CarMessage.Unknown>(CarMessage.parse(Packet(0x0999)))
        assertIs<CarMessage.Malformed>(CarMessage.parse(Packet(Command.REQ_SCREEN_EVENT, ByteArray(3))))
    }
}
