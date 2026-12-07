package headlink.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun le(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

/** Códecs de video, usados como máscara de bits en `supportCodec` y como valor en `encoder`. */
public enum class VideoCodec(public val bit: Int) {
    JPEG(1),
    H264(2),
    MP4(4),
    JPEG_YUV422(8);

    public companion object {
        public fun fromMask(mask: Int): Set<VideoCodec> = entries.filterTo(LinkedHashSet()) { mask and it.bit != 0 }
        public fun fromValue(value: Int): VideoCodec? = entries.firstOrNull { it.bit == value }
    }
}

/** Orientación declarada por el autoradio (`3`/`4` = pantalla redonda). */
public enum class ScreenOrientation(public val value: Int) {
    DEFAULT(0), HORIZONTAL(1), VERTICAL(2), HORIZONTAL_ROUND(3), VERTICAL_ROUND(4);

    public companion object {
        public fun fromValue(value: Int): ScreenOrientation? = entries.firstOrNull { it.value == value }
    }
}

/**
 * Configuración de captura que envía el autoradio (`REQ_RV_CONFIG_CAPTURE`).
 *
 * Cuerpo LE: 24 bytes base + 8 bytes opcionales + identidad cifrada del autoradio (resto, UTF-8).
 * Se guardan los valores **crudos**; la app original reescala el tamaño y mapea `wantEncoder 0 → 1`.
 * Fuente: `Protocol.ReqConfigCapture.byteArrayToFields`. Certeza: 🔎 inferido.
 */
public data class ConfigCaptureRequest(
    val width: Int,
    val height: Int,
    val fps: Int,
    val wantEncoder: Int,
    val supportCodecMask: Int,
    val minQuality: Int,
    val maxQuality: Int,
    val bitRate: Int,
    val extended: Extended?,
    /** Identidad cifrada del autoradio; la usaba la app original para su control de licencias. */
    val encryptedHeadUnitId: String,
) {
    public data class Extended(
        val captureScreenMode: Int,
        val touchMode: Int,
        val orientation: Int,
        val displayId: Int,
        val videoType: Int,
        val supportExtendProtocol: Int,
    )

    val supportedCodecs: Set<VideoCodec> get() = VideoCodec.fromMask(supportCodecMask)

    public companion object {
        public const val BASE_SIZE: Int = 24
        public const val FULL_SIZE: Int = 32

        public fun decode(body: ByteArray): ConfigCaptureRequest {
            require(body.size >= BASE_SIZE) { "ConfigCapture necesita ≥ $BASE_SIZE B, llegaron ${body.size}" }
            val b = le(body)
            val width = b.short.toInt() and 0xFFFF
            val height = b.short.toInt() and 0xFFFF
            val fps = b.int
            val wantEncoder = b.int
            val supportCodec = b.int
            val minQ = b.short.toInt() and 0xFFFF
            val maxQ = b.short.toInt() and 0xFFFF
            val bitRate = b.int
            val extended = if (b.remaining() >= 8) {
                Extended(
                    captureScreenMode = b.get().toInt() and 0xFF,
                    touchMode = b.get().toInt() and 0xFF,
                    orientation = b.get().toInt() and 0xFF,
                    displayId = b.get().toInt() and 0xFF,
                    videoType = b.get().toInt() and 0xFF,
                    supportExtendProtocol = b.get().toInt() and 0xFF,
                ).also { b.position(b.position() + 2) } // 2 bytes reservados
            } else null
            val huid = if (body.size > FULL_SIZE) String(body, FULL_SIZE, body.size - FULL_SIZE, Charsets.UTF_8) else ""
            return ConfigCaptureRequest(width, height, fps, wantEncoder, supportCodec, minQ, maxQ, bitRate, extended, huid)
        }
    }
}

/**
 * Respuesta del teléfono a la configuración (`RLY_RV_CONFIG_CAPTURE`).
 * Cuerpo LE: `i32 encoder`, `u16 width`, `u16 height` y `u8 extendProtocol` solo si ≠ 0 (8 ó 9 bytes).
 * Fuente: `Protocol.RlyConfigCapture.toByteArray`. Certeza: 🔎 inferido.
 */
public data class ConfigCaptureReply(
    val encoder: Int,
    val width: Int,
    val height: Int,
    val supportExtendProtocol: Int = 0,
) {
    public fun encode(): ByteArray {
        val size = if (supportExtendProtocol != 0) 9 else 8
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(encoder)
            .putShort(width.toShort())
            .putShort(height.toShort())
        if (supportExtendProtocol != 0) b.put(supportExtendProtocol.toByte())
        return b.array()
    }

    public fun toPacket(): Packet = Packet(Command.RLY_RV_CONFIG_CAPTURE, encode())
}

/** Tipo de evento táctil (`Protocol.EIPT`). */
public enum class TouchAction(public val value: Int) {
    UP(1), DOWN(2), MOVE(3), KEY(4);

    public companion object {
        public fun fromValue(value: Int): TouchAction? = entries.firstOrNull { it.value == value }
    }
}

/** Teclas conocidas para eventos [TouchAction.KEY]. */
public object KeyCode {
    public const val HOME: Int = 1042
    public const val MENU: Int = 1043
    public const val BACK: Int = 1044
}

/**
 * Evento de pantalla del autoradio (`REQ_SCREEN_EVENT`).
 * Cuerpo LE: `type, x, y, slot, keyValue` (5 × i16) + `timeSpan` i64 opcional.
 * `slot` identifica el dedo en multitouch. Fuente: `Protocol.ReqScreenEvent`. Certeza: 🔎 inferido.
 */
public data class ScreenEvent(
    val type: Int,
    val x: Int,
    val y: Int,
    val slot: Int = 0,
    val keyValue: Int = 0,
    val timeSpan: Long? = null,
) {
    val action: TouchAction? get() = TouchAction.fromValue(type)

    public fun encode(): ByteArray {
        val b = ByteBuffer.allocate(if (timeSpan != null) FULL_SIZE else BASE_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(type.toShort())
            .putShort(x.toShort())
            .putShort(y.toShort())
            .putShort(slot.toShort())
            .putShort(keyValue.toShort())
        timeSpan?.let { b.putLong(it) }
        return b.array()
    }

    public companion object {
        public const val BASE_SIZE: Int = 10
        public const val FULL_SIZE: Int = 18

        public fun decode(body: ByteArray): ScreenEvent {
            require(body.size >= BASE_SIZE) { "ScreenEvent necesita ≥ $BASE_SIZE B, llegaron ${body.size}" }
            val b = le(body)
            return ScreenEvent(
                type = b.short.toInt(),
                x = b.short.toInt(),
                y = b.short.toInt(),
                slot = b.short.toInt(),
                keyValue = b.short.toInt() and 0xFFFF,
                timeSpan = if (b.remaining() >= 8) b.long else null,
            )
        }
    }
}
