package headlink.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Códigos del protocolo ECP/PXC (puerto 10922 y saludo Wi‑Fi en el 10930 del auto).
 * Las respuestas usan `cmd + 1`. Fuente: `sdk_communication/` (ver `docs/protocol/pxc.md`).
 */
public object EcpCommand {
    /** Tipo de conexión que el auto anuncia al abrir un socket al 10922 (el teléfono responde `+1`). */
    public const val CONN_C2P: Int = 0x00010000
    public const val CONN_P2C: Int = 0x00020000
    public const val CONN_TYPE_3: Int = 0x00030000
    public const val CONN_TYPE_33: Int = 0x00033000

    /** C2P (auto → teléfono). */
    public const val C2P_CLIENT_INFO: Int = 0x00010010

    /** P2C (teléfono → auto). Nombres de las clases de CarbitLink. */
    public const val P2C_APPSTATUS_FOREGROUND: Int = 0x00020020 // ❓ nombre inferido (subclase de BACKGROUND)
    public const val P2C_APPSTATUS_BACKGROUND: Int = 0x00020030

    /** Ambos sentidos: latido sin cuerpo. */
    public const val HEARTBEAT: Int = 0x70000000

    /** Saludo Wi‑Fi del teléfono al `:10930` del auto: `{"phoneType":"Android","packageName":…}`. */
    public const val WIFI_HELLO: Int = 0x70000010

    /** Respuesta genérica de CarbitLink a comandos que no implementa (`C27286k0`). */
    public const val UNSUPPORTED: Int = 0x80000010.toInt()

    /** Comandos que no llevan respuesta (`AbstractC29070d1.m55192f`). */
    public fun expectsReply(cmd: Int): Boolean =
        cmd != 0x00040010 && cmd != 0x00030030 && cmd != 0x00030020 && cmd != 0x00030040 &&
            cmd != 0x000102B0 && (cmd and 0xFF000000.toInt()) != 0x60000000

    public fun name(cmd: Int): String = when (cmd) {
        CONN_C2P -> "CONN_C2P"
        CONN_P2C -> "CONN_P2C"
        C2P_CLIENT_INFO -> "C2P_CLIENT_INFO"
        P2C_APPSTATUS_FOREGROUND -> "P2C_APPSTATUS_FOREGROUND"
        P2C_APPSTATUS_BACKGROUND -> "P2C_APPSTATUS_BACKGROUND"
        HEARTBEAT -> "HEARTBEAT"
        WIFI_HELLO -> "WIFI_HELLO"
        UNSUPPORTED -> "UNSUPPORTED"
        else -> "0x%08X".format(cmd)
    }
}

/**
 * Paquete ECP. Cabecera de 16 B little-endian (`CmdBaseHead`, `C29083i`):
 * `i32 cmd`, `i32 longitudTotal` (incluye la cabecera), `i32 cmd xor longitudTotal`, `i32` reservado (0).
 */
public class EcpPacket(public val cmd: Int, public val body: ByteArray = ByteArray(0)) {

    public val bodyText: String get() = body.toString(Charsets.UTF_8)

    public fun encode(): ByteArray {
        val total = HEADER_SIZE + body.size
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(cmd).putInt(total).putInt(cmd xor total).putInt(0)
            .put(body)
            .array()
    }

    override fun toString(): String =
        "Ecp(${EcpCommand.name(cmd)}, ${body.size} B${if (body.isNotEmpty()) ": " + bodyText.take(200) else ""})"

    public companion object {
        public const val HEADER_SIZE: Int = 16
        private const val MAX_BODY = 1 shl 20

        public fun json(cmd: Int, json: String): EcpPacket = EcpPacket(cmd, json.toByteArray(Charsets.UTF_8))

        /** Lee un paquete; `null` si el stream terminó limpio antes de la cabecera. */
        public fun read(input: InputStream): EcpPacket? {
            val header = ByteArray(HEADER_SIZE)
            if (!readFully(input, header, allowEof = true)) return null
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = buf.getInt(0)
            val total = buf.getInt(4)
            if ((cmd xor total) != buf.getInt(8)) throw IOException("ECP: magic inválido en cabecera de 0x%08X".format(cmd))
            val len = total - HEADER_SIZE
            if (len < 0 || len > MAX_BODY) throw IOException("ECP: longitud inválida $total")
            val body = ByteArray(len)
            readFully(input, body, allowEof = false)
            return EcpPacket(cmd, body)
        }

        public fun write(output: OutputStream, packet: EcpPacket) {
            output.write(packet.encode())
            output.flush()
        }

        private fun readFully(input: InputStream, dst: ByteArray, allowEof: Boolean): Boolean {
            var off = 0
            while (off < dst.size) {
                val n = input.read(dst, off, dst.size - off)
                if (n < 0) {
                    if (off == 0 && allowEof) return false
                    throw EOFException("ECP: stream cortado ($off/${dst.size})")
                }
                off += n
            }
            return true
        }
    }
}
