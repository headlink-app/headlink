package headlink.protocol

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Eventos de la sesión que la app debe atender. */
public interface MirrorListener {
    /** El auto pidió una configuración de captura; se debe devolver la respuesta a enviar. */
    public fun onConfigCapture(request: ConfigCaptureRequest): ConfigCaptureReply

    public fun onDataStart() {}
    public fun onScreenEvent(event: ScreenEvent) {}
    public fun onUnhandled(packet: Packet) {}
    public fun onLog(message: String) {}
    /**
     * Se cerró el último canal de control abierto. El auto a veces abre un segundo control antes de cerrar el
     * primero (visto en la Jetour por Wi‑Fi, 2026-12-05): cerrar el viejo no significa que el auto se fue.
     */
    public fun onControlDisconnected() {}

    /** Se conectó el canal de datos (para saber si el auto llega por USB o por Wi‑Fi). */
    public fun onDataConnected(remote: InetAddress) {}

    /** Se cerró el canal de datos (el auto se fue o dejó de mostrar la proyección, p. ej. por la cámara). */
    public fun onDataDisconnected() {}

    /**
     * Se respondió un pedido de frame (`0x72`), para medir el canal: [cycleNanos] = desde que terminó la respuesta
     * anterior hasta que llegó este pedido (lo que tarda el auto en pedir otro: red + su decodificación);
     * [sourceNanos] = espera por un frame del encoder; [writeNanos] = escribir la respuesta en el socket (crece si
     * la red no da abasto); [bytes] = 0 si se respondió «sin frame».
     */
    public fun onFrameServed(cycleNanos: Long, sourceNanos: Long, writeNanos: Long, bytes: Int) {}
}

/**
 * Servidores de espejo del teléfono, como en CarbitLink (`C28004u0.m51621I0`):
 * control en [controlPort] (10921) y datos en [dataPort] (10920).
 *
 * - USB: [bindAddress] = 127.0.0.1 (el auto llega por el túnel ADB; en Android `getLoopbackAddress()` da `::1`).
 * - Wi‑Fi: [bindAddress] = `null` (todas las interfaces).
 */
public class MirrorServer(
    private val listener: MirrorListener,
    private val frames: VideoFrameSource,
    private val bindAddress: InetAddress? = IPV4_LOOPBACK,
    public val controlPort: Int = CONTROL_PORT,
    public val dataPort: Int = DATA_PORT,
    /** Filtro de origen: conexiones de otras direcciones se cierran sin responder. */
    private val acceptFrom: (InetAddress) -> Boolean = { true },
) : Closeable {

    private val running = AtomicBoolean(false)
    private val sockets = CopyOnWriteArrayList<Closeable>()
    /** Control abierto → cuándo se conectó (el control de una sesión llega antes que su canal de datos). */
    private val controlSockets = java.util.concurrent.ConcurrentHashMap<Socket, Long>()
    private var controlServer: ServerSocket? = null
    private var dataServer: ServerSocket? = null

    /** Puertos efectivos (útil si se pidió 0 para que el sistema asigne uno). */
    public val boundControlPort: Int get() = controlServer?.localPort ?: -1
    public val boundDataPort: Int get() = dataServer?.localPort ?: -1

    public fun start() {
        check(running.compareAndSet(false, true)) { "Ya iniciado" }
        controlServer = ServerSocket(controlPort, BACKLOG, bindAddress).also { sockets += it }
        dataServer = ServerSocket(dataPort, BACKLOG, bindAddress).also { sockets += it }
        acceptLoop(controlServer!!, "mirror-ctrl-accept", ::serveControl)
        acceptLoop(dataServer!!, "mirror-data-accept", ::serveData)
        listener.onLog("Escuchando control :$boundControlPort y datos :$boundDataPort en ${bindAddress ?: "todas las interfaces"}")
    }

    override fun close() {
        if (!running.getAndSet(false)) return
        sockets.forEach {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
        sockets.clear()
    }

    private fun acceptLoop(server: ServerSocket, name: String, handler: (Socket) -> Unit) {
        Thread({
            while (running.get()) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                if (!acceptFrom(socket.inetAddress)) {
                    listener.onLog("Rechazada conexión de ${socket.remoteSocketAddress} (no es USB ni hotspot)")
                    socket.close()
                    continue
                }
                socket.tcpNoDelay = true
                sockets += socket
                Thread({ handler(socket) }, "$name-client").apply { isDaemon = true; start() }
            }
        }, name).apply { isDaemon = true; start() }
    }

    /** Canal de control: un paquete del auto ⇒ (como mucho) una respuesta. */
    private fun serveControl(socket: Socket) {
        listener.onLog("Control conectado desde ${socket.remoteSocketAddress}")
        controlSockets[socket] = System.nanoTime()
        val reader = PacketReader(socket.getInputStream())
        val writer = PacketWriter(socket.getOutputStream())
        try {
            while (running.get()) {
                val packet = reader.read() ?: break
                when (val msg = CarMessage.parse(packet)) {
                    is CarMessage.Heartbeat -> writer.write(Packet(Command.RLY_HEARTBEAT))
                    is CarMessage.ConfigCapture -> {
                        listener.onLog("Config del auto: ${msg.config.copy(encryptedHeadUnitId = "<${msg.config.encryptedHeadUnitId.length} chars>")}")
                        writer.write(listener.onConfigCapture(msg.config).toPacket())
                    }
                    is CarMessage.Screen -> listener.onScreenEvent(msg.event)
                    is CarMessage.GetVersion -> writer.write(Packet(Command.RLY_GET_VERSION, versionBody()))
                    else -> when (packet.command) {
                        Command.REQ_RV_DATA_START -> {
                            writer.write(Packet(Command.RLY_RV_DATA_START))
                            listener.onDataStart()
                        }
                        else -> {
                            listener.onLog("Control sin manejar: $msg")
                            listener.onUnhandled(packet)
                        }
                    }
                }
            }
        } catch (e: IOException) {
            listener.onLog("Control terminó: ${e.message}")
        } finally {
            controlSockets.remove(socket)
            socket.close()
            if (controlSockets.isEmpty()) listener.onControlDisconnected()
            else listener.onLog("Control viejo cerrado; sigue abierto otro (${controlSockets.size})")
        }
    }

    /**
     * Canal de datos (modelo *pull*): el auto envía una cabecera `REQ_RV_DATA_NEXT` (0x72) por cada
     * frame que quiere; respondemos con un frame o con longitud 0.
     */
    private fun serveData(socket: Socket) {
        listener.onLog("Datos conectado desde ${socket.remoteSocketAddress}")
        listener.onDataConnected(socket.inetAddress)
        // El auto pide frames sin parar (~30/s): si pasa [DATA_TIMEOUT_MS] sin un pedido, se fue (p. ej. se apagó sin
        // cerrar la conexión; por Wi‑Fi el reset llegó 6 min después y mientras tanto no se lo volvía a buscar).
        socket.soTimeout = DATA_TIMEOUT_MS
        val connectedAt = System.nanoTime()
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        val reader = PacketReader(input)
        var requests = 0L
        var lastDone = 0L
        try {
            while (running.get()) {
                val packet = reader.read() ?: break
                if (packet.command == Command.REQ_RV_DATA_NEXT) {
                    val received = System.nanoTime()
                    val frame = frames.nextFrame()
                    val ready = System.nanoTime()
                    VideoFrameWriter.write(output, frame)
                    val done = System.nanoTime()
                    val bytes = frame?.let { it.data.size + (it.codecConfig?.size ?: 0) } ?: 0
                    listener.onFrameServed(if (lastDone == 0L) 0 else received - lastDone, ready - received, done - ready, bytes)
                    lastDone = done
                    requests++
                } else {
                    listener.onLog("Datos sin manejar: $packet")
                    listener.onUnhandled(packet)
                }
            }
        } catch (e: IOException) {
            listener.onLog("Datos terminó tras $requests frames: ${e.message}")
        } finally {
            socket.close()
            listener.onDataDisconnected()
            // Sin video no hay sesión: se cierra también el control, así la app sabe que el auto ya no está.
            // Solo los controles anteriores a este canal: uno más nuevo es de una sesión que ya se reconectó.
            controlSockets.filterValues { it <= connectedAt }.keys.forEach { quietlyClose(it) }
        }
    }

    private fun quietlyClose(c: Closeable) {
        try {
            c.close()
        } catch (_: IOException) {
        }
    }

    /** ❓ Hipótesis: `Protocol.Version` lee un int LE; se responde con `Protocol.VERSION` (2017). */
    private fun versionBody(): ByteArray = byteArrayOf(
        (PROTOCOL_VERSION and 0xFF).toByte(), (PROTOCOL_VERSION shr 8).toByte(), 0, 0,
    )

    public companion object {
        public const val CONTROL_PORT: Int = 10921
        public const val DATA_PORT: Int = 10920
        public const val PROTOCOL_VERSION: Int = 2017
        private const val BACKLOG = 16
        private const val DATA_TIMEOUT_MS = 5_000
        private val IPV4_LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }
}
