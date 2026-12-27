package headlink.transport.adb

import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Simula al autoradio como cliente ADB: se conecta al daemon por un socket (en el auto sería el USB AOA)
 * y abre `tcp:<puerto>` hacia un servidor eco que hace de servicio del teléfono.
 */
class AdbDaemonTest {

    private lateinit var echoServer: ServerSocket
    private lateinit var transportServer: ServerSocket
    private lateinit var car: Socket
    private lateinit var carIn: InputStream
    private lateinit var carOut: OutputStream
    private lateinit var daemon: AdbDaemon
    private val logs = CopyOnWriteArrayList<String>()
    private val uuids = CopyOnWriteArrayList<String>()

    @BeforeTest
    fun setUp() {
        echoServer = ServerSocket(0)
        thread(isDaemon = true, name = "echo") {
            while (!echoServer.isClosed) {
                val client = runCatching { echoServer.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    client.use {
                        val buf = ByteArray(1024)
                        while (true) {
                            val n = it.getInputStream().read(buf)
                            if (n < 0) break
                            if (String(buf, 0, n) == "bye") break // el servicio cierra la conexión
                            it.getOutputStream().write(buf, 0, n)
                        }
                    }
                }
            }
        }

        transportServer = ServerSocket(0)
        thread(isDaemon = true, name = "transport") {
            val phoneSide = transportServer.accept()
            daemon = AdbDaemon(
                phoneSide.getInputStream(), phoneSide.getOutputStream(),
                TcpServiceOpener(allowedPorts = setOf(echoServer.localPort)),
                log = { logs += it },
                onHostUuid = { uuids += it },
            )
            daemon.run()
            phoneSide.close()
        }
        car = Socket("127.0.0.1", transportServer.localPort).apply { soTimeout = 5_000 }
        carIn = car.getInputStream()
        carOut = car.getOutputStream()
    }

    @AfterTest
    fun tearDown() {
        car.close()
        echoServer.close()
        transportServer.close()
    }

    private fun carSend(msg: AdbMessage) {
        carOut.write(msg.encode())
        carOut.flush()
    }

    private fun carReceive(): AdbMessage = checkNotNull(AdbMessage.read(carIn)) { "EOF inesperado" }

    /**
     * La confirmación (`OKAY`) de lo escrito y el mensaje `command`, que devuelve. Salen de hilos distintos: si el servicio
     * responde muy rápido, la confirmación llega después.
     */
    private fun carReceiveWithAck(command: Int): AdbMessage {
        val both = listOf(carReceive(), carReceive())
        assertEquals(setOf(AdbMessage.A_OKAY, command), both.map { it.command }.toSet())
        return both.first { it.command == command }
    }

    private fun connect(version: Int = AdbMessage.VERSION_SKIP_CHECKSUM, maxData: Int = 256 * 1024): AdbMessage {
        carSend(AdbMessage(AdbMessage.A_CNXN, version, maxData, "host::CAR-UUID-1\u0000".toByteArray()))
        return carReceive()
    }

    private fun open(remoteId: Int, service: String): AdbMessage {
        carSend(AdbMessage(AdbMessage.A_OPEN, remoteId, 0, "$service\u0000".toByteArray()))
        return carReceive()
    }

    @Test
    fun `handshake CNXN con version nueva responde igual que jadbd`() {
        val reply = connect()
        assertEquals(AdbMessage.A_CNXN, reply.command)
        assertEquals(AdbMessage.VERSION_SKIP_CHECKSUM, reply.arg0)
        assertEquals(256 * 1024, reply.arg1)
        assertEquals("device::ro.product.name=jadbd", reply.payloadAsString())
        assertEquals(listOf("CAR-UUID-1"), uuids)
    }

    @Test
    fun `handshake CNXN antiguo usa 4096 y version legacy`() {
        val reply = connect(version = AdbMessage.VERSION_LEGACY, maxData = 4096)
        assertEquals(AdbMessage.VERSION_LEGACY, reply.arg0)
        assertEquals(4096, reply.arg1)
    }

    @Test
    fun `OPEN tcp reenvia datos en ambos sentidos con control de flujo`() {
        connect()
        val okay = open(remoteId = 7, service = "tcp:${echoServer.localPort}")
        assertEquals(AdbMessage.A_OKAY, okay.command)
        assertEquals(7, okay.arg1)
        val localId = okay.arg0

        carSend(AdbMessage(AdbMessage.A_WRTE, 7, localId, "hola".toByteArray()))
        // El daemon confirma la escritura y reenvía el eco del servicio.
        val echo = carReceiveWithAck(AdbMessage.A_WRTE)
        assertEquals(localId, echo.arg0)
        assertEquals(7, echo.arg1)
        assertContentEquals("hola".toByteArray(), echo.payload)

        // Sin OKAY del auto, el daemon no debe enviar otro WRTE (un mensaje en vuelo por stream).
        carSend(AdbMessage(AdbMessage.A_WRTE, 7, localId, "x".toByteArray()))
        assertEquals(AdbMessage.A_OKAY, carReceive().command)
        car.soTimeout = 300
        assertTrue(runCatching { carReceive() }.isFailure, "no debería llegar WRTE sin OKAY previo")
        car.soTimeout = 5_000
        carSend(AdbMessage(AdbMessage.A_OKAY, 7, localId))
        assertContentEquals("x".toByteArray(), carReceive().payload)
        carSend(AdbMessage(AdbMessage.A_OKAY, 7, localId))
    }

    @Test
    fun `OPEN a un servicio no permitido se rechaza con CLSE`() {
        connect()
        val reply = open(remoteId = 9, service = "shell:ls")
        assertEquals(AdbMessage.A_CLSE, reply.command)
        assertEquals(9, reply.arg1)
        assertEquals(AdbMessage.A_CLSE, open(remoteId = 10, service = "tcp:1").command)
    }

    @Test
    fun `si el servicio cierra la conexion el daemon envia CLSE`() {
        connect()
        val localId = open(remoteId = 3, service = "tcp:${echoServer.localPort}").arg0
        carSend(AdbMessage(AdbMessage.A_WRTE, 3, localId, "bye".toByteArray()))
        val close = carReceiveWithAck(AdbMessage.A_CLSE)
        assertEquals(localId, close.arg0)
        assertEquals(3, close.arg1)
    }

    @Test
    fun `al cerrarse el transporte se cierran todos los streams`() {
        connect()
        open(remoteId = 1, service = "tcp:${echoServer.localPort}")
        car.close()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline && !logs.contains("Daemon detenido")) Thread.sleep(20)
        assertTrue(logs.contains("Daemon detenido"))
        assertEquals(0, daemon.openStreamCount)
    }

    @Test
    fun `mensaje ADB se codifica con magic y checksum`() {
        val bytes = AdbMessage(AdbMessage.A_OKAY, 1, 2, byteArrayOf(1, 2, 3)).encode()
        val decoded = checkNotNull(AdbMessage.read(bytes.inputStream()))
        assertEquals(AdbMessage.A_OKAY, decoded.command)
        assertEquals(6, AdbMessage.checksum(byteArrayOf(1, 2, 3)))
        // magic = command ^ 0xFFFFFFFF en el offset 20
        val magic = (bytes[20].toInt() and 0xFF) or ((bytes[21].toInt() and 0xFF) shl 8) or
            ((bytes[22].toInt() and 0xFF) shl 16) or ((bytes[23].toInt() and 0xFF) shl 24)
        assertEquals(AdbMessage.A_OKAY xor -1, magic)
    }
}
