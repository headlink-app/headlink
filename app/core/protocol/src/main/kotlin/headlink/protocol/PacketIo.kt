package headlink.protocol

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Lee paquetes completos de un stream (socket TCP o túnel ADB), tolerando lecturas parciales.
 */
public class PacketReader(private val input: InputStream) {

    /**
     * Devuelve el siguiente paquete, o `null` si el stream terminó limpiamente entre paquetes.
     * @throws EOFException si el stream se corta a mitad de un paquete.
     */
    public fun read(): Packet? {
        val headerBytes = ByteArray(PacketHeader.SIZE)
        val first = readFully(headerBytes)
        if (first == 0) return null
        if (first < PacketHeader.SIZE) throw EOFException("Cabecera incompleta: $first/${PacketHeader.SIZE} B")

        val header = PacketHeader.decode(headerBytes)
        val body = ByteArray(header.bodyLength)
        val got = readFully(body)
        if (got < body.size) throw EOFException("Cuerpo incompleto: $got/${body.size} B (${Command.describe(header.command)})")
        return Packet(header.command, body, header.token)
    }

    /** Lee hasta llenar [buffer] o hasta EOF; devuelve los bytes leídos. */
    private fun readFully(buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }
}

/** Escribe paquetes en un stream. Cabecera y cuerpo van en una sola escritura. */
public class PacketWriter(private val output: OutputStream) {
    public fun write(packet: Packet) {
        output.write(packet.encode())
        output.flush()
    }
}
