package headlink.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

/**
 * Lo que suena en el teléfono, medido para las vistas dinámicas ([MusicVisual]): nivel por banda, forma de onda y golpe
 * de los graves. Usa `Visualizer` sobre la mezcla de salida (API pública): da mediciones de baja calidad, no una
 * grabación, y pide el permiso del micrófono aunque no lo use. Nada se guarda ni sale del teléfono.
 */
class AudioPulse(private val context: Context) {

    /** 0..1 por banda, de graves a agudos; sube al instante y baja suave. */
    val bands = FloatArray(BANDS)
    /** Forma de onda, -1..1. */
    val wave = FloatArray(WAVE)
    /** 0..1: graves por encima de su promedio reciente. */
    var beat = 0f
        private set
    var level = 0f
        private set

    private var visualizer: Visualizer? = null
    private var fft = ByteArray(0)
    private var raw = ByteArray(0)
    private var bassAverage = 0f
    private var logged = false
    private var retryAt = 0L

    fun allowed() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Se puede llamar en cada cuadro: si falló, espera un poco antes de volver a intentar. */
    private fun ensure(now: Long): Visualizer? {
        visualizer?.let { return it }
        if (now < retryAt || !allowed()) return null
        retryAt = now + RETRY_MS
        return runCatching {
            Visualizer(0).apply {
                enabled = false
                captureSize = CAPTURE.coerceIn(Visualizer.getCaptureSizeRange()[0], Visualizer.getCaptureSizeRange()[1])
                scalingMode = Visualizer.SCALING_MODE_NORMALIZED // no depende del volumen
                enabled = true
                fft = ByteArray(captureSize)
                raw = ByteArray(captureSize)
            }
        }.onSuccess {
            visualizer = it
            SessionLog.log("Música: vista dinámica escuchando la salida (${it.captureSize} muestras)")
        }.onFailure { SessionLog.log("Música: Android no deja medir el audio (${it.javaClass.simpleName}: ${it.message})") }.getOrNull()
    }

    fun update(now: Long) {
        val v = ensure(now)
        val ok = v != null && runCatching {
            v.getFft(fft) == Visualizer.SUCCESS && v.getWaveForm(raw) == Visualizer.SUCCESS
        }.getOrDefault(false)
        val rate = (v?.samplingRate ?: 0) / 1000f
        var sum = 0f
        for (b in 0 until BANDS) {
            val now01 = if (ok) band(b, rate) else 0f
            bands[b] = if (now01 > bands[b]) bands[b] + (now01 - bands[b]) * RISE else (bands[b] - FALL).coerceAtLeast(now01)
            sum += bands[b]
        }
        level = sum / BANDS
        for (i in 0 until WAVE) {
            val target = if (ok) ((raw[i * raw.size / WAVE].toInt() and 0xFF) - 128) / 128f else 0f
            wave[i] += (target - wave[i]) * 0.6f
        }
        val bass = (bands[0] + bands[1] + bands[2] + bands[3]) / 4
        beat = maxOf(beat * 0.85f, ((bass - bassAverage) * 3f).coerceIn(0f, 1f))
        bassAverage += (bass - bassAverage) * 0.08f
        if (!logged && level > 0.05f) {
            logged = true
            SessionLog.log("Música: la vista dinámica recibe audio (nivel ${"%.2f".format(level)})")
        }
    }

    /** Pico de la banda [b] en decibelios, llevado a 0..1; los agudos, más débiles, reciben un empujón. */
    private fun band(b: Int, rate: Float): Float {
        val bins = fft.size / 2
        val hzPerBin = rate / fft.size
        if (hzPerBin <= 0) return 0f
        val from = (edge(b) / hzPerBin).toInt().coerceIn(1, bins - 1)
        val to = (edge(b + 1) / hzPerBin).toInt().coerceIn(from + 1, bins)
        var peak = 0f
        for (k in from until to) peak = maxOf(peak, hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat()))
        val db = 20 * log10(peak + 0.01f) + TILT_DB * b / BANDS
        return ((db - FLOOR_DB) / (TOP_DB - FLOOR_DB)).coerceIn(0f, 1f)
    }

    private fun edge(b: Int) = (LOW_HZ * Math.E.pow(ln(HIGH_HZ / LOW_HZ) * b / BANDS)).toFloat()

    fun release() {
        runCatching { visualizer?.enabled = false }
        runCatching { visualizer?.release() }
        visualizer = null
        retryAt = 0
    }

    companion object {
        const val BANDS = 24
        const val WAVE = 128
        private const val CAPTURE = 1024
        private const val LOW_HZ = 45.0
        private const val HIGH_HZ = 15_000.0
        private const val FLOOR_DB = 16f
        private const val TOP_DB = 47f
        private const val TILT_DB = 12f
        private const val RISE = 0.7f
        private const val FALL = 0.05f
        private const val RETRY_MS = 3_000L
    }
}
