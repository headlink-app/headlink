package headlink.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Cabecera de 8 bytes, little-endian:
 *
 * | offset | tipo | campo        |
 * |-------:|------|--------------|
 * | 0      | u16  | command      |
 * | 2      | u16  | bodyLength   |
 * | 4      | u32  | token        |
 *
 * Fuente: `Protocol.ReqBase`, `AbstractC29062b.m55031q` (el teléfono envía token = 0).
 * La app original usa `short` con signo para la longitud; aquí se trata como sin signo (0..65535).
 */
public data class PacketHeader(
    val command: Int,
    val bodyLength: Int,
    val token: Int = 0,
) {
    init {
        require(command in 0..0xFFFF) { "command fuera de rango u16: $command" }
        require(bodyLength in 0..MAX_BODY_LENGTH) { "bodyLength fuera de rango u16: $bodyLength" }
    }

    public fun encode(): ByteArray =
        ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(command.toShort())
            .putShort(bodyLength.toShort())
            .putInt(token)
            .array()

    public companion object {
        public const val SIZE: Int = 8
        public const val MAX_BODY_LENGTH: Int = 0xFFFF

        public fun decode(bytes: ByteArray, offset: Int = 0): PacketHeader {
            require(bytes.size - offset >= SIZE) { "Se necesitan $SIZE bytes de cabecera" }
            val buf = ByteBuffer.wrap(bytes, offset, SIZE).order(ByteOrder.LITTLE_ENDIAN)
            return PacketHeader(
                command = buf.short.toInt() and 0xFFFF,
                bodyLength = buf.short.toInt() and 0xFFFF,
                token = buf.int,
            )
        }
    }
}

/** Mensaje completo del canal de control: cabecera + cuerpo. */
public class Packet(
    public val command: Int,
    public val body: ByteArray = ByteArray(0),
    public val token: Int = 0,
) {
    public val header: PacketHeader get() = PacketHeader(command, body.size, token)

    public fun encode(): ByteArray = header.encode() + body

    override fun equals(other: Any?): Boolean =
        other is Packet && command == other.command && token == other.token && body.contentEquals(other.body)

    override fun hashCode(): Int = 31 * (31 * command + token) + body.contentHashCode()

    override fun toString(): String =
        "Packet(${Command.describe(command)}, body=${body.size} B, token=$token)"
}
