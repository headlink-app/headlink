package headlink.transport.adb

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Mensaje del protocolo ADB (formato público de AOSP `adb/protocol.txt`).
 *
 * Cabecera de 24 bytes LE: `command, arg0, arg1, dataLength, dataCrc32 (suma de bytes), magic = command ^ 0xFFFFFFFF`.
 */
public class AdbMessage(
    public val command: Int,
    public val arg0: Int,
    public val arg1: Int,
    public val payload: ByteArray = ByteArray(0),
) {
    public fun encode(): ByteArray =
        ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command)
            .putInt(arg0)
            .putInt(arg1)
            .putInt(payload.size)
            .putInt(checksum(payload))
            .putInt(command xor -1)
            .put(payload)
            .array()

    /** Payload como texto sin el `\0` final (para `OPEN` y `CNXN`). */
    public fun payloadAsString(): String = String(payload, Charsets.UTF_8).trimEnd('\u0000')

    override fun toString(): String =
        "AdbMessage(${commandName(command)}, arg0=0x%08x, arg1=0x%08x, len=${payload.size})".format(arg0, arg1)

    public companion object {
        public const val HEADER_SIZE: Int = 24

        public const val A_SYNC: Int = 0x434e5953
        public const val A_CNXN: Int = 0x4e584e43
        public const val A_AUTH: Int = 0x48545541
        public const val A_OPEN: Int = 0x4e45504f
        public const val A_OKAY: Int = 0x59414b4f
        public const val A_CLSE: Int = 0x45534c43
        public const val A_WRTE: Int = 0x45545257

        /** Versión "antigua" (exige checksum, payload máx. 4096) y "nueva" (checksum opcional). */
        public const val VERSION_LEGACY: Int = 0x01000000
        public const val VERSION_SKIP_CHECKSUM: Int = 0x01000001
        public const val LEGACY_MAX_PAYLOAD: Int = 4096

        public fun checksum(data: ByteArray): Int = data.fold(0) { acc, b -> acc + (b.toInt() and 0xFF) }

        public fun commandName(command: Int): String = when (command) {
            A_SYNC -> "SYNC"; A_CNXN -> "CNXN"; A_AUTH -> "AUTH"; A_OPEN -> "OPEN"
            A_OKAY -> "OKAY"; A_CLSE -> "CLSE"; A_WRTE -> "WRTE"
            else -> "0x%08x".format(command)
        }

        /**
         * Lee un mensaje completo. Devuelve `null` en EOF limpio antes de la cabecera.
         * @param maxPayload límite de seguridad para el tamaño del payload.
         */
        public fun read(input: InputStream, maxPayload: Int = 1 shl 20): AdbMessage? {
            val header = ByteArray(HEADER_SIZE)
            val got = readFully(input, header)
            if (got == 0) return null
            if (got < HEADER_SIZE) throw EOFException("Cabecera ADB incompleta: $got/$HEADER_SIZE B")
            val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = b.int
            val arg0 = b.int
            val arg1 = b.int
            val length = b.int
            b.int // checksum: no se valida (la versión nueva lo permite en 0)
            val magic = b.int
            if (command xor magic != -1) throw AdbProtocolException("Magic inválido para ${commandName(command)}")
            if (length < 0 || length > maxPayload) throw AdbProtocolException("Payload fuera de rango: $length")
            val payload = ByteArray(length)
            if (readFully(input, payload) < length) throw EOFException("Payload ADB incompleto (${commandName(command)})")
            return AdbMessage(command, arg0, arg1, payload)
        }

        private fun readFully(input: InputStream, buffer: ByteArray): Int {
            var total = 0
            while (total < buffer.size) {
                val n = input.read(buffer, total, buffer.size - total)
                if (n < 0) break
                total += n
            }
            return total
        }
    }
}

public class AdbProtocolException(message: String) : RuntimeException(message)
