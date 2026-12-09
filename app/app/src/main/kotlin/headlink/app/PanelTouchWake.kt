package headlink.app

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Corre en el servicio `shell` (Shizuku). Con el panel apagado por nosotros el teléfono sigue despierto y
 * desbloqueado, así que el lector de huella no hace nada: no hay nada que desbloquear. Pero el táctil sigue leyendo
 * toques (visto en un Galaxy S25 Ultra: `getevent` registra los toques sobre el lector con el panel apagado).
 * Mantener el dedo quieto en la zona del lector [HOLD_MS] llama a [onWake], que enciende el panel.
 *
 * Lee el táctil con `getevent` (el usuario `shell` está en el grupo `input`); las coordenadas se normalizan con el
 * máximo que declara el dispositivo. La zona es amplia alrededor del lector porque su posición exacta no se publica.
 */
class PanelTouchWake(private val onWake: () -> Unit) : AutoCloseable {

    private var process: Process? = null
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private var pending: ScheduledFuture<*>? = null
    @Volatile private var closed = false

    // Estado del toque actual (solo desde el hilo lector y el temporizador, sincronizado en `this`).
    private var down = false
    private var startX = -1f
    private var startY = -1f
    private var x = -1f
    private var y = -1f
    private var fired = false

    fun start() {
        val device = findTouchscreen() ?: run {
            Log.w(TAG, "táctil no encontrado: el lector no encenderá el panel")
            return
        }
        Log.i(TAG, "vigilando el táctil ${device.path} (máx ${device.maxX}×${device.maxY}) para encender el panel")
        val p = try {
            ProcessBuilder("getevent", "-l", device.path).redirectErrorStream(true).start()
        } catch (e: Exception) {
            Log.w(TAG, "no se pudo leer el táctil", e)
            return
        }
        process = p
        Thread({
            try {
                p.inputStream.bufferedReader().forEachLine { line -> if (!closed) parse(line, device) }
            } catch (_: Exception) {
            }
        }, "panel-touch").start()
    }

    private fun parse(line: String, device: Device) {
        val parts = line.trim().split(Regex("\\s+"))
        if (parts.size < 3) return
        val (_, code, value) = parts.takeLast(3).let { Triple(it[0], it[1], it[2]) }
        synchronized(this) {
            when (code) {
                "BTN_TOUCH" -> if (value == "DOWN") {
                    down = true; fired = false; startX = -1f; startY = -1f; x = -1f; y = -1f
                    schedule()
                } else if (value == "UP") {
                    down = false
                    pending?.cancel(false)
                }
                "ABS_MT_POSITION_X" -> value.toLongOrNull(16)?.let {
                    x = it / device.maxX.toFloat()
                    if (startX < 0) startX = x
                }
                "ABS_MT_POSITION_Y" -> value.toLongOrNull(16)?.let {
                    y = it / device.maxY.toFloat()
                    if (startY < 0) startY = y
                }
            }
        }
    }

    private fun schedule() {
        pending?.cancel(false)
        pending = timer.schedule({ check() }, HOLD_MS, TimeUnit.MILLISECONDS)
    }

    private fun check() {
        val wake = synchronized(this) {
            val ok = down && !fired && inZone(startX, startY) && inZone(x, y) &&
                kotlin.math.abs(x - startX) < MAX_MOVE && kotlin.math.abs(y - startY) < MAX_MOVE
            if (ok) fired = true
            ok
        }
        if (wake && !closed) {
            Log.i(TAG, "dedo en el lector ${HOLD_MS} ms (x=${"%.2f".format(x)}, y=${"%.2f".format(y)}): se enciende el panel")
            onWake()
        }
    }

    private fun inZone(x: Float, y: Float) = x in ZONE_X && y in ZONE_Y

    override fun close() {
        closed = true
        pending?.cancel(false)
        timer.shutdownNow()
        process?.destroy()
        process = null
    }

    private data class Device(val path: String, val maxX: Int, val maxY: Int)

    /** El dispositivo táctil de la pantalla: con posiciones multitáctiles y «touchscreen» en el nombre si lo hay. */
    private fun findTouchscreen(): Device? {
        val out = try {
            ProcessBuilder("getevent", "-pl").redirectErrorStream(true).start().let { p ->
                p.inputStream.bufferedReader().readText().also { p.waitFor(3, TimeUnit.SECONDS) }
            }
        } catch (e: Exception) {
            return null
        }
        val devices = mutableListOf<Pair<String, Device>>()
        var path: String? = null
        var name = ""
        var maxX = 0
        var maxY = 0
        fun flush() {
            val p = path ?: return
            if (maxX > 0 && maxY > 0) devices += name to Device(p, maxX, maxY)
        }
        for (line in out.lineSequence()) {
            val t = line.trim()
            when {
                t.startsWith("add device") -> {
                    flush()
                    path = t.substringAfter(": ").trim(); name = ""; maxX = 0; maxY = 0
                }
                t.startsWith("name:") -> name = t.substringAfter("name:").trim().trim('"')
                t.startsWith("ABS_MT_POSITION_X") -> maxX = Regex("max (\\d+)").find(t)?.groupValues?.get(1)?.toInt() ?: 0
                t.startsWith("ABS_MT_POSITION_Y") -> maxY = Regex("max (\\d+)").find(t)?.groupValues?.get(1)?.toInt() ?: 0
            }
        }
        flush()
        return (devices.firstOrNull { it.first.contains("touchscreen", ignoreCase = true) } ?: devices.firstOrNull())?.second
    }

    private companion object {
        const val TAG = "headlink-apps"
        /** Lo bastante largo para no encender con un roce (p. ej. en el bolsillo), corto para no esperar. */
        const val HOLD_MS = 500L
        /** Zona del lector, en fracción de la pantalla vertical: centrada en lo medido (x≈0.48, y≈0.78–0.84). */
        val ZONE_X = 0.33f..0.67f
        val ZONE_Y = 0.70f..0.92f
        /** El dedo tiene que estar quieto: si se desliza (scroll) no cuenta. */
        const val MAX_MOVE = 0.06f
    }
}
