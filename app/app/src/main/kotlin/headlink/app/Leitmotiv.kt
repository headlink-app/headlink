package headlink.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream

/**
 * Música de inicio: ~5,8 s de sintetizadores al conectarse el auto, mientras [CarSplash] dibuja el casco y luego
 * sobre el dashboard. La pieza (`res/raw/leitmotiv.m4a`) se genera con `mockups/marca/leitmotiv/aurora.py`.
 *
 * Suena como música (por el Bluetooth del auto si está conectado), con foco de audio pasajero: si había música,
 * baja el volumen un momento y vuelve. Se apaga en el teléfono (fila «Música de inicio»); encendida por defecto.
 *
 * Se decodifica aquí y se toca con [AudioTrack] (en memoria, sin depender de mediaserver). Si no suena, mirar el app
 * op PLAY_AUDIO de Headlink: en modo «default» el sistema la silencia («muted: opPlayAudio», 2026-12-09).
 */
object Leitmotiv {
    private const val PREFS = "leitmotiv"
    private const val KEY = "enabled"

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    @Volatile private var track: AudioTrack? = null

    fun play(caller: Context) {
        val context = caller.applicationContext
        if (!enabled(context)) return
        stop()
        Thread({ playBlocking(context) }, "leitmotiv").start()
    }

    fun stop() {
        track?.let { quietly { it.pause(); it.flush() } }
    }

    private fun playBlocking(context: Context) {
        val (pcm, rate, channels) = try {
            decode(context)
        } catch (e: Exception) {
            SessionLog.log("Música de inicio: no se pudo decodificar ($e)")
            return
        }
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val audio = context.getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .build()
        val t = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size)
            .build()
        track = t
        try {
            t.write(pcm, 0, pcm.size)
            audio.requestAudioFocus(focus)
            t.play()
            val frames = pcm.size / (2 * channels)
            // Espera a que termine (o a que stop() la pause) para soltar el foco y el track.
            while (t.playState == AudioTrack.PLAYSTATE_PLAYING && t.playbackHeadPosition < frames) Thread.sleep(50)
        } catch (e: Exception) {
            SessionLog.log("Música de inicio: error al reproducir ($e)")
        } finally {
            audio.abandonAudioFocusRequest(focus)
            quietly { t.stop() }
            t.release()
            if (track === t) track = null
        }
    }

    /** Decodifica el AAC de `res/raw` a PCM de 16 bits: (bytes, frecuencia, canales). */
    private fun decode(context: Context): Triple<ByteArray, Int, Int> {
        val extractor = MediaExtractor()
        context.resources.openRawResourceFd(R.raw.leitmotiv).use {
            extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
        }
        extractor.selectTrack(0)
        val format = extractor.getTrackFormat(0)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        val out = ByteArrayOutputStream()
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!
                    val bytes = ByteArray(info.size)
                    buf.position(info.offset); buf.get(bytes)
                    out.write(bytes)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            codec.stop(); codec.release(); extractor.release()
        }
        return Triple(out.toByteArray(), rate, channels)
    }
}
