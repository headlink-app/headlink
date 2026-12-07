package headlink.protocol

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Datos del teléfono para responder `C2P_CLIENT_INFO` (sin claves ni identificadores cifrados). */
public data class PxcPhoneInfo(
    val phoneUuid: String,
    val brand: String,
    val model: String,
    val osVersion: Int,
    val packageName: String,
    val versionCode: Int,
) {
    /**
     * Mismos campos "normales" que CarbitLink (`ECP_C2P_CLIENT_INFO.m54953h0`). No se envían `pubkey`,
     * `encryptedHUID` ni `appVersionFingerPrint`: son material criptográfico de CarbitLink.
     */
    public fun toJson(): String = buildString {
        append('{')
        append("\"pxcVersion\":\"1.0.2\",")
        append("\"phoneUUID\":").append(jsonString(phoneUuid)).append(',')
        append("\"phoneBrand\":").append(jsonString(brand)).append(',')
        append("\"phoneModel\":").append(jsonString(model)).append(',')
        append("\"phoneOsVersion\":\"").append(osVersion).append("\",")
        append("\"phoneOs\":\"Android\",")
        append("\"package\":").append(jsonString(packageName)).append(',')
        append("\"versionCode\":").append(versionCode).append(',')
        append("\"token\":0,")
        append("\"supportH264IFrame\":true,")
        append("\"supportFunction\":0")
        append('}')
    }
}

/** Estado que se reporta al auto por `P2C_APPSTATUS_*` (JSON observado en CarbitLink). */
public data class PxcAppStatus(
    val foreground: Boolean = true,
    val width: Int = 1080,
    val height: Int = 2340,
    val displayRotation: Int = 0,
    val mode: Int = 2,
) {
    public fun toJson(): String =
        "{\"displayRotation\":$displayRotation,\"width\":$width,\"height\":$height," +
            "\"enableAccessibility\":false,\"enableAOAHid\":true,\"mode\":$mode}"
}

public interface PxcListener {
    public fun phoneInfo(): PxcPhoneInfo
    public fun onCarMessage(packet: EcpPacket) {}
    public fun onLog(message: String) {}
    public fun onDisconnected(kind: String) {}
}

/**
 * Servidor PXC (`:10922`), equivalente mínimo a `PXCService` (`C29099n0`) de CarbitLink.
 *
 * El auto abre dos sockets y anuncia el tipo con una cabecera ECP sin cuerpo:
 * - `0x10000` C2P: el auto pregunta (`CLIENT_INFO`, info del auto, latidos) y el teléfono responde `cmd+1`.
 * - `0x20000` P2C: el teléfono envía estado (`APPSTATUS_*` ~1/s, latidos) y el auto responde `cmd+1`.
 *
 * Por PXC el auto decide si muestra el espejo: si recibe `APPSTATUS_BACKGROUND` cierra el canal de video
 * (✅ visto en el auto, 2026-12-03).
 */
public class PxcServer(
    private val listener: PxcListener,
    private val bindAddress: InetAddress? = null,
    public val port: Int = PORT,
    private val statusPeriodMs: Long = 1_000,
    /** Filtro de origen: conexiones de otras direcciones se cierran sin responder. */
    private val acceptFrom: (InetAddress) -> Boolean = { true },
) : Closeable {

    private val running = AtomicBoolean(false)
    private val sockets = CopyOnWriteArrayList<Closeable>()
    private var server: ServerSocket? = null

    @Volatile public var status: PxcAppStatus = PxcAppStatus()

    public val boundPort: Int get() = server?.localPort ?: -1

    public fun start() {
        check(running.compareAndSet(false, true)) { "Ya iniciado" }
        val s = ServerSocket(port, 16, bindAddress).also { server = it; sockets += it }
        Thread({
            while (running.get()) {
                val socket = try {
                    s.accept()
                } catch (e: IOException) {
                    break
                }
                if (!acceptFrom(socket.inetAddress)) {
                    listener.onLog("PXC rechazada conexión de ${socket.remoteSocketAddress}")
                    socket.close()
                    continue
                }
                socket.tcpNoDelay = true
                sockets += socket
                Thread({ serve(socket) }, "pxc-client").apply { isDaemon = true; start() }
            }
        }, "pxc-accept").apply { isDaemon = true; start() }
        listener.onLog("PXC escuchando :$boundPort en ${bindAddress ?: "todas las interfaces"}")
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

    private fun serve(socket: Socket) {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        var kind = "?"
        try {
            val hello = EcpPacket.read(input) ?: return
            kind = EcpCommand.name(hello.cmd)
            listener.onLog("PXC conexión $kind desde ${socket.remoteSocketAddress}")
            when (hello.cmd) {
                EcpCommand.CONN_C2P, EcpCommand.CONN_TYPE_3, EcpCommand.CONN_TYPE_33 -> {
                    EcpPacket.write(output, EcpPacket(hello.cmd + 1))
                    serveRequests(socket)
                }
                EcpCommand.CONN_P2C -> {
                    EcpPacket.write(output, EcpPacket(hello.cmd + 1))
                    pushStatus(socket)
                }
                else -> listener.onLog("PXC tipo de conexión desconocido: $hello")
            }
        } catch (e: IOException) {
            if (running.get()) listener.onLog("PXC $kind terminó: ${e.message}")
        } catch (_: InterruptedException) {
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
            }
            sockets -= socket
            listener.onDisconnected(kind)
        }
    }

    /** C2P: el auto pregunta, nosotros respondemos. */
    private fun serveRequests(socket: Socket) {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        while (running.get()) {
            val req = EcpPacket.read(input) ?: break
            if (req.cmd % 2 != 0) {
                listener.onLog("PXC C2P descartado (impar): $req")
                continue
            }
            listener.onCarMessage(req)
            val reply = when (req.cmd) {
                EcpCommand.C2P_CLIENT_INFO -> {
                    listener.onLog("PXC CLIENT_INFO del auto (${req.body.size} B)")
                    EcpPacket.json(req.cmd + 1, listener.phoneInfo().toJson())
                }
                EcpCommand.HEARTBEAT -> EcpPacket(req.cmd + 1)
                else -> {
                    listener.onLog("PXC C2P sin implementar: $req")
                    if (EcpCommand.expectsReply(req.cmd)) EcpPacket(EcpCommand.UNSUPPORTED) else null
                }
            }
            if (reply != null) EcpPacket.write(output, reply)
        }
    }

    /** P2C: enviamos estado y latidos; el auto responde `cmd+1` a cada uno. */
    private fun pushStatus(socket: Socket) {
        socket.soTimeout = REPLY_TIMEOUT_MS
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        var lastForeground: Boolean? = null
        while (running.get()) {
            val st = status
            val cmd = if (st.foreground) EcpCommand.P2C_APPSTATUS_FOREGROUND else EcpCommand.P2C_APPSTATUS_BACKGROUND
            if (st.foreground != lastForeground) {
                listener.onLog("PXC → ${EcpCommand.name(cmd)} ${st.toJson()}")
                lastForeground = st.foreground
            }
            // CarbitLink solo envía APPSTATUS ~1/s por P2C (sin latidos propios); sirve de keep-alive.
            exchange(input, output, EcpPacket.json(cmd, st.toJson()))
            Thread.sleep(statusPeriodMs)
        }
    }

    private fun exchange(input: java.io.InputStream, output: java.io.OutputStream, packet: EcpPacket) {
        EcpPacket.write(output, packet)
        val reply = EcpPacket.read(input) ?: throw IOException("auto cerró P2C")
        if (reply.cmd != packet.cmd + 1) listener.onLog("PXC P2C respuesta inesperada a ${EcpCommand.name(packet.cmd)}: $reply")
        else if (reply.body.isNotEmpty()) listener.onCarMessage(reply)
    }

    public companion object {
        public const val PORT: Int = 10922
        private const val REPLY_TIMEOUT_MS = 6_000 // igual que PXCForCar-P2C
    }
}

internal fun jsonString(s: String): String = buildString {
    append('"')
    for (c in s) when {
        c == '"' -> append("\\\"")
        c == '\\' -> append("\\\\")
        c < ' ' -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
    append('"')
}
