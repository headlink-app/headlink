package headlink.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.view.Surface
import headlink.protocol.VideoFrame
import headlink.protocol.VideoFrameSource
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Encoder H.264 con superficie de entrada: lo que se dibuje en [inputSurface] (p. ej. una `VirtualDisplay`)
 * sale como frames Annex‑B para el canal de datos. Si la imagen no cambia, el codec repite el último frame
 * ([REPEAT_FRAME_US]) para que el auto siempre reciba video.
 */
class VideoEncoder(
    val width: Int,
    val height: Int,
    private val fps: Int = 30,
    bitRate: Int = 4_000_000,
) : VideoFrameSource, AutoCloseable {

    private class Encoded(val data: ByteArray, val keyFrame: Boolean, val queuedAt: Long = System.nanoTime())

    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val inputSurface: Surface
    private val running = AtomicBoolean(true)
    private val queue = LinkedBlockingQueue<Encoded>(QUEUE_CAPACITY)

    @Volatile private var codecConfig: ByteArray? = null
    @Volatile private var waitForKeyFrame = false
    /** false mientras no hay canal de datos: los frames se descartan en vez de llenar la cola. */
    @Volatile private var streaming = true
    @Volatile var deliveredFrames = 0L
        private set
    /** Frames que salen del codec (con o sin auto pidiendo): sirve para saber si hay un productor conectado. */
    @Volatile var encodedFrames = 0L
        private set

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_S)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_FRAME_US)
            // KEY_FRAME_RATE es solo orientativo: el encoder sacaba ~40 fps, lo mismo que pide el auto, y una cola
            // que se formaba no se vaciaba nunca (retraso medido de 230-680 ms). Con tope en [fps] el auto pide
            // más rápido de lo que producimos y la cola queda en 0.
            if (android.os.Build.VERSION.SDK_INT >= 29) setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
        codec.start()
        Thread(::drainLoop, "encoder-drain").apply { isDaemon = true; start() }
        SessionLog.log("Encoder ${codec.name} ${width}x$height@$fps ${bitRate / 1000} kbps")
    }

    /** Entrega frames en orden (los P-frames dependen de los anteriores); SPS/PPS antes de cada keyframe. */
    override fun nextFrame(): VideoFrame? {
        val frame = queue.poll(FRAME_WAIT_MS, TimeUnit.MILLISECONDS) ?: return null
        deliveredFrames++
        StreamStats.onDequeued((System.nanoTime() - frame.queuedAt) / 1000)
        StreamStats.onQueue(queue.size)
        return VideoFrame(frame.data, codecConfig.takeIf { frame.keyFrame })
    }

    /** Sin auto pidiendo frames (p. ej. la cámara de giro tapó la proyección): se deja de encolar. */
    fun pauseStream() {
        streaming = false
        queue.clear()
    }

    /**
     * Nueva conexión del auto con el mismo encoder: el decodificador del auto empieza de cero, así que se arranca
     * por un keyframe nuevo (con SPS/PPS, ver [nextFrame]).
     */
    fun restartStream() {
        queue.clear()
        waitForKeyFrame = true
        streaming = true
        quietly { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    override fun close() {
        if (!running.getAndSet(false)) return
        quietly { codec.stop() }
        quietly { codec.release() }
        quietly { inputSurface.release() }
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            val index = try {
                codec.dequeueOutputBuffer(info, 10_000)
            } catch (e: IllegalStateException) {
                break
            }
            if (index < 0) continue
            // close() puede detener el códec entre dequeue y getOutputBuffer (al reconectar con otro tamaño): la
            // excepción tiraba la app entera (2026-12-14).
            val bytes = try {
                val buffer = codec.getOutputBuffer(index)
                ByteArray(info.size).also { bytes ->
                    buffer?.position(info.offset)
                    buffer?.get(bytes)
                    codec.releaseOutputBuffer(index, false)
                }
            } catch (e: IllegalStateException) {
                break
            }

            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                val level = spsLevel(bytes)
                codecConfig = capLevel(bytes, MAX_LEVEL_IDC)
                SessionLog.log("SPS/PPS: ${bytes.size} B" + (level?.let { l ->
                    " · nivel ${l / 10}.${l % 10}" + if (l > MAX_LEVEL_IDC) " → se anuncia 4.0 (el auto no muestra más)" else ""
                } ?: ""))
                continue
            }
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            encodedFrames++
            if (!streaming) continue
            // Con superficie de entrada el presentationTime viene del reloj monótono (= System.nanoTime()).
            StreamStats.onEncoded(bytes.size, key, System.nanoTime() / 1000 - info.presentationTimeUs)
            if (waitForKeyFrame && !key) continue
            waitForKeyFrame = false
            if (queue.offer(Encoded(bytes, key))) {
                StreamStats.onQueue(queue.size)
            } else {
                // El auto no está pidiendo frames: se descarta todo y se espera un keyframe nuevo.
                StreamStats.onQueueReset()
                queue.clear()
                waitForKeyFrame = true
                quietly { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
            }
        }
    }

    companion object {
        /** ~250 ms: si el auto se atrasa más que eso, conviene tirar todo y empezar en un keyframe nuevo. */
        private const val QUEUE_CAPACITY = 8

        /**
         * Keyframes de ~220 KB (dashboard) a ~490 KB (apps): con uno por segundo eran la mitad del caudal y una
         * ráfaga por segundo. Por TCP no se pierden frames; al reiniciar la cola se pide uno de todos modos.
         */
        private const val I_FRAME_INTERVAL_S = 3
        private const val FRAME_WAIT_MS = 50L
        /**
         * Nivel H.264 que se anuncia en el SPS, como máximo 4.0: es el que manda CarbitLink siempre (`levelIdc: 40`
         * en sus logs de una sesión real). A 60 fps el encoder marcaba 4.2 (1920x720 pasa
         * los 245 760 macrobloques/s de 4.0/4.1) y el auto real mostró pantalla negra aunque recibía ~40 fps. A [FPS]
         * el encoder ya marca 4.0 o menos; el tope queda por si acaso.
         */
        const val MAX_LEVEL_IDC = 40

        /** `level_idc` del primer SPS de un bloque Annex-B (byte 3 tras la cabecera NAL 0x67), o `null`. */
        fun spsLevel(config: ByteArray): Int? = spsLevelOffset(config)?.let { config[it].toInt() and 0xFF }

        /**
         * Copia de [config] con el `level_idc` del SPS rebajado a [max] si es mayor. Es un campo fijo de 8 bits
         * (no cambia el resto del bitstream); el auto pide frames uno a uno (*pull*), así que si decodifica más lento
         * simplemente pide menos.
         */
        fun capLevel(config: ByteArray, max: Int): ByteArray {
            val i = spsLevelOffset(config) ?: return config
            if ((config[i].toInt() and 0xFF) <= max) return config
            return config.copyOf().also { it[i] = max.toByte() }
        }

        private fun spsLevelOffset(b: ByteArray): Int? {
            var i = 0
            while (i + 3 < b.size) {
                val start = when {
                    b[i] == 0.toByte() && b[i + 1] == 0.toByte() && b[i + 2] == 1.toByte() -> i + 3
                    else -> -1
                }
                if (start >= 0) {
                    // profile_idc, constraint flags, level_idc tras la cabecera NAL
                    if ((b[start].toInt() and 0x1F) == 7 && start + 3 < b.size) return start + 3
                    i = start
                } else i++
            }
            return null
        }

        private const val REPEAT_FRAME_US = 100_000L // mínimo ~10 fps aunque la pantalla esté quieta

        /**
         * Ritmo fijo del video. El auto pide un frame tras otro (*pull*) y alcanza a mostrar entre ~32 y ~40 por segundo
         * según la imagen: a 60 y a 40 fps la cola se llenaba (retraso 40-150 ms y reinicios) ✅ en el auto
         * (2026-12-06, ver docs/protocol/video.md). A 30 siempre pide algo más de lo que producimos y
         * el retraso queda en 0.
         */
        const val FPS = 30
    }
}
