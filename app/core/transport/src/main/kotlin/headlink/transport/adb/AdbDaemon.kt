package headlink.transport.adb

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Conexión hacia un servicio local abierto por el autoradio (p. ej. `tcp:10921`). */
public interface ServiceConnection : Closeable {
    public val input: InputStream
    public val output: OutputStream
}

/** Resuelve un nombre de servicio ADB (`tcp:10921`) a una conexión local, o `null` si no se permite. */
public fun interface ServiceOpener {
    public fun open(service: String): ServiceConnection?
}

/**
 * Abre servicios `tcp:<puerto>` contra [host], como hace `jadbd` (`SockStream::createTcpSock`).
 * Si [allowedPorts] no es `null`, solo esos puertos se aceptan.
 */
public class TcpServiceOpener(
    private val host: String = "127.0.0.1",
    private val allowedPorts: Set<Int>? = null,
    private val connectTimeoutMs: Int = 3_000,
) : ServiceOpener {
    override fun open(service: String): ServiceConnection? {
        val port = service.removePrefix("tcp:").takeIf { service.startsWith("tcp:") }?.toIntOrNull() ?: return null
        if (allowedPorts != null && port !in allowedPorts) return null
        val socket = Socket()
        return try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            object : ServiceConnection {
                override val input: InputStream = socket.getInputStream()
                override val output: OutputStream = socket.getOutputStream()
                override fun close() = socket.close()
            }
        } catch (e: IOException) {
            socket.close()
            null
        }
    }
}

/**
 * Daemon ADB mínimo, equivalente a `libjadbd.so` de CarbitLink: el autoradio (cliente ADB) se conecta
 * por el accesorio USB, abre streams `tcp:<puerto>` y este daemon los reenvía a servidores locales.
 *
 * Implementa `CNXN`, `OPEN`, `OKAY`, `WRTE` y `CLSE`. No implementa `AUTH` (jadbd tampoco).
 * Fuente: `TransportBase::handleConn`, `AOATransport::buildConnection` (ver `docs/protocol/transport-usb.md`).
 *
 * [run] bloquea hasta que el transporte se cierre.
 */
public class AdbDaemon(
    private val input: InputStream,
    private val output: OutputStream,
    private val opener: ServiceOpener,
    private val banner: String = DEFAULT_BANNER,
    private val log: (String) -> Unit = {},
    private val onHostUuid: (String) -> Unit = {},
) : Closeable {

    private class Stream(
        val localId: Int,
        val remoteId: Int,
        val connection: ServiceConnection,
    ) {
        /** Control de flujo ADB: un solo `WRTE` pendiente de `OKAY` por stream. */
        val window = Semaphore(1)
        val closed = AtomicBoolean(false)
        var pump: Thread? = null
    }

    private val streams = ConcurrentHashMap<Int, Stream>()
    private val nextLocalId = AtomicInteger(1)
    private val running = AtomicBoolean(true)
    private val writeLock = Any()

    @Volatile private var connected = false
    @Volatile private var maxPayload = AdbMessage.LEGACY_MAX_PAYLOAD

    public val isConnected: Boolean get() = connected
    public val openStreamCount: Int get() = streams.size

    public fun run() {
        try {
            while (running.get()) {
                val msg = AdbMessage.read(input, maxPayload = MAX_ACCEPTED_PAYLOAD) ?: break
                handle(msg)
            }
        } catch (e: IOException) {
            if (running.get()) log("Transporte cerrado: ${e.message}")
        } finally {
            close()
        }
    }

    override fun close() {
        if (!running.getAndSet(false)) return
        streams.values.toList().forEach { closeStream(it, notifyPeer = false) }
        connected = false
        log("Daemon detenido")
    }

    private fun handle(msg: AdbMessage) {
        when (msg.command) {
            AdbMessage.A_CNXN -> handleConnect(msg)
            AdbMessage.A_OPEN -> handleOpen(msg)
            AdbMessage.A_WRTE -> handleWrite(msg)
            AdbMessage.A_OKAY -> streams[msg.arg1]?.window?.release()
            AdbMessage.A_CLSE -> streams[msg.arg1]?.let { closeStream(it, notifyPeer = false) }
            else -> log("Ignorado: $msg")
        }
    }

    private fun handleConnect(msg: AdbMessage) {
        // Misma regla que jadbd: maxdata 4096 ⇒ versión antigua; si no, se adopta la del host.
        val legacy = msg.arg1 == AdbMessage.LEGACY_MAX_PAYLOAD ||
            (msg.arg0 != AdbMessage.VERSION_LEGACY && msg.arg0 != AdbMessage.VERSION_SKIP_CHECKSUM)
        val version = if (legacy) AdbMessage.VERSION_LEGACY else AdbMessage.VERSION_SKIP_CHECKSUM
        maxPayload = if (legacy) AdbMessage.LEGACY_MAX_PAYLOAD else msg.arg1.coerceIn(1, MAX_ACCEPTED_PAYLOAD)

        val identity = msg.payloadAsString()
        log("CNXN del host: version=0x%08x maxdata=%d identidad=\"%s\"".format(msg.arg0, msg.arg1, identity))
        identity.substringAfter("host::", "").takeIf { identity.startsWith("host::") && it.isNotEmpty() }
            ?.let(onHostUuid)

        send(AdbMessage(AdbMessage.A_CNXN, version, maxPayload, banner.toByteArray(Charsets.UTF_8)))
        connected = true
    }

    private fun handleOpen(msg: AdbMessage) {
        val service = msg.payloadAsString()
        val remoteId = msg.arg0
        val connection = runCatching { opener.open(service) }.getOrNull()
        if (connection == null) {
            log("OPEN rechazado: \"$service\"")
            send(AdbMessage(AdbMessage.A_CLSE, 0, remoteId))
            return
        }
        val stream = Stream(nextLocalId.getAndIncrement(), remoteId, connection)
        streams[stream.localId] = stream
        log("OPEN \"$service\" → stream ${stream.localId}/${stream.remoteId}")
        send(AdbMessage(AdbMessage.A_OKAY, stream.localId, remoteId))
        stream.pump = Thread({ pump(stream) }, "adb-pump-${stream.localId}-$service").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleWrite(msg: AdbMessage) {
        val stream = streams[msg.arg1]
        if (stream == null) {
            send(AdbMessage(AdbMessage.A_CLSE, 0, msg.arg0))
            return
        }
        try {
            stream.connection.output.write(msg.payload)
            stream.connection.output.flush()
            send(AdbMessage(AdbMessage.A_OKAY, stream.localId, stream.remoteId))
        } catch (e: IOException) {
            log("Error escribiendo en stream ${stream.localId}: ${e.message}")
            closeStream(stream, notifyPeer = true)
        }
    }

    /** Copia lo que responde el servicio local hacia el autoradio en mensajes `WRTE`. */
    private fun pump(stream: Stream) {
        val buffer = ByteArray(maxPayload)
        try {
            while (!stream.closed.get()) {
                val n = stream.connection.input.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                stream.window.acquire()
                if (stream.closed.get()) break
                send(AdbMessage(AdbMessage.A_WRTE, stream.localId, stream.remoteId, buffer.copyOf(n)))
            }
        } catch (_: InterruptedException) {
        } catch (e: IOException) {
            if (!stream.closed.get()) log("Stream ${stream.localId} terminó: ${e.message}")
        }
        closeStream(stream, notifyPeer = true)
    }

    private fun closeStream(stream: Stream, notifyPeer: Boolean) {
        if (!stream.closed.compareAndSet(false, true)) return
        streams.remove(stream.localId)
        try {
            stream.connection.close()
        } catch (_: IOException) {
        }
        stream.window.release() // desbloquea el pump si estaba esperando OKAY
        if (notifyPeer && running.get()) {
            try {
                send(AdbMessage(AdbMessage.A_CLSE, stream.localId, stream.remoteId))
            } catch (_: IOException) {
            }
        }
        log("Stream ${stream.localId} cerrado")
    }

    /**
     * Cabecera y payload van en escrituras separadas: sobre AOA cada `write` es una transferencia USB,
     * y el lado host (como `jadbd`/adb estándar) lee primero exactamente 24 bytes de cabecera.
     */
    private fun send(msg: AdbMessage) {
        val bytes = msg.encode()
        synchronized(writeLock) {
            output.write(bytes, 0, AdbMessage.HEADER_SIZE)
            if (bytes.size > AdbMessage.HEADER_SIZE) {
                output.write(bytes, AdbMessage.HEADER_SIZE, bytes.size - AdbMessage.HEADER_SIZE)
            }
            output.flush()
        }
    }

    public companion object {
        /** Banner idéntico al de `libjadbd.so` (`FUN_00137a0c`). */
        public const val DEFAULT_BANNER: String = "device::ro.product.name=jadbd"
        private const val MAX_ACCEPTED_PAYLOAD: Int = 1 shl 20
    }
}
