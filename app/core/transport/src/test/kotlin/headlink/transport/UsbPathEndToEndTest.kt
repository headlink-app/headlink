package headlink.transport

import headlink.protocol.Command
import headlink.protocol.ConfigCaptureReply
import headlink.protocol.ConfigCaptureRequest
import headlink.protocol.MirrorListener
import headlink.protocol.MirrorServer
import headlink.protocol.Packet
import headlink.protocol.PacketHeader
import headlink.protocol.VideoFrame
import headlink.transport.adb.AdbDaemon
import headlink.transport.adb.AdbMessage
import headlink.transport.adb.TcpServiceOpener
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * Ruta USB completa en la JVM: autoradio (cliente ADB) → AdbDaemon → MirrorServer.
 * El "cable USB" se reemplaza por un socket local.
 */
class UsbPathEndToEndTest {

    @Test
    fun `el auto negocia la captura y recibe un frame a traves del tunel ADB`() {
        val listener = object : MirrorListener {
            override fun onConfigCapture(request: ConfigCaptureRequest) = ConfigCaptureReply(2, request.width, request.height)
        }
        val frame = VideoFrame(ByteArray(5000) { it.toByte() }) // más grande que un WRTE legacy (4096)
        MirrorServer(listener, { frame }, InetAddress.getLoopbackAddress(), controlPort = 0, dataPort = 0).use { mirror ->
            mirror.start()
            ServerSocket(0).use { usb ->
                thread(isDaemon = true) {
                    val phone = usb.accept()
                    AdbDaemon(phone.getInputStream(), phone.getOutputStream(), TcpServiceOpener()).run()
                }
                Socket("127.0.0.1", usb.localPort).use { cable ->
                    cable.soTimeout = 5_000
                    val car = FakeAdbHost(cable.getInputStream(), cable.getOutputStream())
                    car.connect(maxData = 4096)

                    val ctrl = car.open(1, "tcp:${mirror.boundControlPort}")
                    val config = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
                        .putShort(1920).putShort(720).putInt(0).putInt(2).putInt(2).putShort(0).putShort(0).putInt(4_194_304)
                        .array()
                    car.write(ctrl, Packet(Command.REQ_RV_CONFIG_CAPTURE, config).encode())
                    val reply = car.readExactly(ctrl, PacketHeader.SIZE + 8)
                    assertEquals(Command.RLY_RV_CONFIG_CAPTURE, PacketHeader.decode(reply).command)
                    assertContentEquals(ConfigCaptureReply(2, 1920, 720).encode(), reply.copyOfRange(8, 16))

                    val data = car.open(2, "tcp:${mirror.boundDataPort}")
                    car.write(data, Packet(Command.REQ_RV_DATA_NEXT).encode())
                    val framed = car.readExactly(data, 4 + frame.data.size)
                    assertEquals(frame.data.size, ByteBuffer.wrap(framed, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int)
                    assertContentEquals(frame.data, framed.copyOfRange(4, framed.size))
                }
            }
        }
    }

    /** Cliente ADB mínimo que se comporta como el autoradio. */
    private class FakeAdbHost(private val input: InputStream, private val output: OutputStream) {
        data class Stream(val localId: Int, var remoteId: Int = 0, val buffer: ByteArrayOutputStream = ByteArrayOutputStream())
        private val streams = mutableMapOf<Int, Stream>()

        private fun send(msg: AdbMessage) { output.write(msg.encode()); output.flush() }

        fun connect(maxData: Int) {
            send(AdbMessage(AdbMessage.A_CNXN, AdbMessage.VERSION_LEGACY, maxData, "host::test\u0000".toByteArray()))
            check(AdbMessage.read(input)!!.command == AdbMessage.A_CNXN)
        }

        fun open(localId: Int, service: String): Stream {
            val stream = Stream(localId).also { streams[localId] = it }
            send(AdbMessage(AdbMessage.A_OPEN, localId, 0, "$service\u0000".toByteArray()))
            pumpUntil { stream.remoteId != 0 }
            return stream
        }

        fun write(stream: Stream, data: ByteArray) {
            send(AdbMessage(AdbMessage.A_WRTE, stream.localId, stream.remoteId, data))
        }

        fun readExactly(stream: Stream, size: Int): ByteArray {
            pumpUntil { stream.buffer.size() >= size }
            val all = stream.buffer.toByteArray()
            stream.buffer.reset()
            stream.buffer.write(all, size, all.size - size)
            return all.copyOf(size)
        }

        private fun pumpUntil(done: () -> Boolean) {
            while (!done()) {
                val msg = checkNotNull(AdbMessage.read(input))
                val stream = streams[msg.arg1] ?: continue
                when (msg.command) {
                    AdbMessage.A_OKAY -> if (stream.remoteId == 0) stream.remoteId = msg.arg0
                    AdbMessage.A_WRTE -> {
                        stream.buffer.write(msg.payload)
                        send(AdbMessage(AdbMessage.A_OKAY, stream.localId, stream.remoteId))
                    }
                    AdbMessage.A_CLSE -> error("Stream ${stream.localId} cerrado por el teléfono")
                }
            }
        }
    }
}
