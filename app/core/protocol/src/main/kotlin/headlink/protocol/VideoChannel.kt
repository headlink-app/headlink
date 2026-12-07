package headlink.protocol

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Frame de video listo para enviar. [codecConfig] (SPS/PPS de H.264) se envía antes del frame como
 * un frame independiente, igual que la app original (`ServerDataExecute`, campo `D0`).
 */
public class VideoFrame(
    public val data: ByteArray,
    public val codecConfig: ByteArray? = null,
)

/** Fuente de frames para el canal de datos (p. ej. salida de `MediaCodec`). */
public fun interface VideoFrameSource {
    /** Devuelve el siguiente frame o `null` si aún no hay uno (se envía "sin frame"). */
    public fun nextFrame(): VideoFrame?
}

/**
 * Escritura de frames en el puerto de datos (`:10920`), modo normal (sin "movie mode"):
 * `u32 LE longitud` + bytes del frame. Longitud 0 = no hay frame disponible.
 *
 * Fuente: `ServerDataExecute` (`C27992r0`), rama por defecto; confirmado en logs (`write: N` por cada `0x72`).
 */
public object VideoFrameWriter {
    public fun write(output: OutputStream, frame: VideoFrame?) {
        if (frame == null) {
            output.write(lengthPrefix(0))
        } else {
            frame.codecConfig?.let {
                output.write(lengthPrefix(it.size))
                output.write(it)
            }
            output.write(lengthPrefix(frame.data.size))
            output.write(frame.data)
        }
        output.flush()
    }

    private fun lengthPrefix(length: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(length).array()
}
