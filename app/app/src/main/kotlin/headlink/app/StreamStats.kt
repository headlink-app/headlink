package headlink.app

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Estadísticas del envío al auto, para encontrar dónde se acumula el retraso (sobre todo por Wi‑Fi):
 *
 * - **enc**: frames que saca el encoder por segundo, Mbps reales y tamaño del último keyframe; «codif» = desde que se
 *   dibujó el frame hasta que salió del encoder.
 * - **cola**: frames esperando a que el auto los pida y cuánto llevaba esperando el frame enviado («retraso»). Si
 *   crece, el auto pide más lento de lo que producimos y todo llega tarde. «reinicios» = la cola se llenó y se tiró.
 * - **auto**: pedidos por segundo (con frame / vacíos); «ciclo» = desde que terminamos de responder hasta el pedido
 *   siguiente (red de ida y vuelta + lo que tarda el auto); «escribir» = lo que tarda el socket en aceptar el frame.
 * - **red**: ping al auto (solo Wi‑Fi), interfaz y frecuencia.
 * - **toques**: eventos por segundo y mayor hueco entre MOVE seguidos (si los toques llegan a ráfagas, la red los
 *   retiene).
 * - **uso**: CPU de todo el teléfono (vía Shizuku: `/proc/stat` no se deja leer por apps) y de nuestro proceso, RAM
 *   libre del teléfono y memoria de la app (PSS). «al auto» = frames con imagen que recibió el auto por segundo.
 *
 * Dos ventanas: la de la pantalla (1 s) y la del registro (5 s); cada evento se suma a ambas. Seguro entre hilos.
 */
object StreamStats {

    private class Window {
        var start = System.nanoTime()
        var encoded = 0; var encodedBytes = 0L; var encodeMaxUs = 0L; var encodeSumUs = 0L; var encodeN = 0
        var queueMax = 0; var latencySumUs = 0L; var latencyMaxUs = 0L; var resets = 0
        var requests = 0; var empty = 0; var sentBytes = 0L
        var cycleSumUs = 0L; var cycleMaxUs = 0L; var cycleN = 0
        var writeSumUs = 0L; var writeMaxUs = 0L
        var touches = 0; var moveGapMaxMs = 0L
    }

    private val screen = Window()
    private val log = Window()
    private val lock = Any()

    @Volatile private var queueNow = 0
    @Volatile private var lastKeyFrameBytes = 0
    @Volatile private var lastMoveAt = 0L
    @Volatile var transport: String = "—"
        private set
    @Volatile private var carAddress: InetAddress? = null
    @Volatile private var ping: String = ""
    @Volatile private var running = false
    @Volatile private var appContext: android.content.Context? = null
    /** Línea de uso para la pantalla, calculada cada ~1 s en el hilo de estadísticas (no en el hilo principal). */
    @Volatile private var usageScreen = ""

    /** Contadores anteriores de CPU para calcular el uso entre dos lecturas (una por ventana). */
    private class Usage { var phoneTotal = 0L; var phoneIdle = 0L; var appTicks = 0L; var atMs = 0L }
    private val screenUsage = Usage()
    private val logUsage = Usage()
    private var pinger: Thread? = null

    private inline fun both(block: Window.() -> Unit) = synchronized(lock) { screen.block(); log.block() }

    // --- Eventos ---

    /** Frame saliendo del encoder; [encodeUs] = tiempo dentro del encoder (negativo si no se pudo medir). */
    fun onEncoded(bytes: Int, keyFrame: Boolean, encodeUs: Long) {
        if (keyFrame) lastKeyFrameBytes = bytes
        both {
            encoded++
            encodedBytes += bytes
            if (encodeUs in 0..MAX_SANE_US) { encodeSumUs += encodeUs; encodeN++; encodeMaxUs = max(encodeMaxUs, encodeUs) }
        }
    }

    fun onQueue(depth: Int) {
        queueNow = depth
        both { queueMax = max(queueMax, depth) }
    }

    /** Frame tomado de la cola para enviarlo; [waitedUs] = cuánto esperó en ella. */
    fun onDequeued(waitedUs: Long) = both { latencySumUs += waitedUs; latencyMaxUs = max(latencyMaxUs, waitedUs) }

    fun onQueueReset() = both { resets++ }

    fun onFrameServed(cycleNanos: Long, writeNanos: Long, bytes: Int) {
        val cycleUs = cycleNanos / 1000
        val writeUs = writeNanos / 1000
        both {
            requests++
            if (bytes == 0) empty++
            sentBytes += bytes
            if (cycleNanos > 0) { cycleSumUs += cycleUs; cycleN++; cycleMaxUs = max(cycleMaxUs, cycleUs) }
            writeSumUs += writeUs
            writeMaxUs = max(writeMaxUs, writeUs)
        }
    }

    fun onTouch(move: Boolean) {
        val now = System.nanoTime()
        val gapMs = if (move && lastMoveAt != 0L) (now - lastMoveAt) / 1_000_000 else 0L
        lastMoveAt = if (move) now else 0L
        both { touches++; if (gapMs < MAX_MOVE_GAP_MS) moveGapMaxMs = max(moveGapMaxMs, gapMs) }
    }

    fun onDataConnected(remote: InetAddress) {
        carAddress = remote
        transport = if (remote.isLoopbackAddress) "USB" else "Wi‑Fi ${interfaceOf(remote) ?: ""}".trim()
        ping = ""
        SessionLog.log("[stats] canal de datos por $transport (${remote.hostAddress})")
    }

    // --- Ciclo de vida ---

    /** Arranca el registro periódico y el ping (mientras haya auto por Wi‑Fi). */
    fun start(context: android.content.Context) {
        appContext = context.applicationContext
        if (running) return
        running = true
        pinger = Thread(::loop, "stream-stats").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        pinger?.interrupt()
        pinger = null
    }

    /** La última ventana del registro no tuvo tráfico (ya se anotó la pausa). */
    private var idle = false

    /** ¿La ventana no tuvo nada (sin pedidos, frames ni toques)? Si es así, la reinicia para que no se acumule. */
    private fun idleAndReset(w: Window): Boolean = synchronized(lock) {
        (w.requests == 0 && w.encoded == 0 && w.touches == 0).also { if (it) reset(w) }
    }

    private fun loop() {
        var lastLog = System.nanoTime()
        while (running) {
            try {
                val addr = carAddress
                if (addr != null && !addr.isLoopbackAddress) ping = measurePing(addr) else Thread.sleep(PING_EVERY_MS)
                if (carAddress != null) usageScreen = usage(screenUsage)
                if (System.nanoTime() - lastLog >= TimeUnit.MILLISECONDS.toNanos(LOG_EVERY_MS)) {
                    lastLog = System.nanoTime()
                    if (carAddress != null) {
                        // Sin auto (se desconectó) no hay nada que medir: una línea al quedar quieto y ninguna más
                        // hasta que vuelva el tráfico (antes llenaba el registro y el informe con «0 fps» cada 6 s).
                        if (idleAndReset(log)) {
                            if (!idle) SessionLog.log("[stats] sin tráfico con el auto: se pausan las estadísticas")
                            idle = true
                        } else {
                            idle = false
                            SessionLog.log("[stats] " + format(log, oneLine = true, usageLine = usage(logUsage)))
                        }
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                ping = "ping error"
            }
        }
    }

    // --- Lectura ---

    /** Texto para la pantalla (varias líneas); reinicia la ventana de 1 s. */
    fun screenText(): String = format(screen, oneLine = false, usageLine = usageScreen)

    private fun format(w: Window, oneLine: Boolean, usageLine: String): String {
        val s: Snapshot
        synchronized(lock) {
            s = Snapshot(w, System.nanoTime() - w.start, queueNow, lastKeyFrameBytes)
            reset(w)
        }
        val lines = listOf(
            "$transport${if (ping.isNotEmpty()) " · $ping" else ""}",
            "enc ${s.rate(s.encoded)} fps ${s.mbps(s.encodedBytes)} Mbps · I ${s.keyKb} KB · codif ${s.encodeAvg}/${s.encodeMax} ms",
            "cola ${s.queueNow} (máx ${s.queueMax}) · retraso ${s.latencyAvg}/${s.latencyMax} ms · reinicios ${s.resets}",
            "auto pide ${s.rate(s.requests)}/s (vacíos ${s.rate(s.empty)}) · al auto ${s.rate(s.requests - s.empty)} fps · ${s.mbps(s.sentBytes)} Mbps",
            "ciclo ${s.cycleAvg}/${s.cycleMax} ms · escribir ${s.writeAvg}/${s.writeMax} ms",
            "toques ${s.rate(s.touches)}/s · hueco máx ${s.moveGapMax} ms",
            usageLine,
        ).filter { it.isNotEmpty() }
        return if (oneLine) lines.joinToString(" | ") else lines.joinToString("\n")
    }

    /** Copia inmutable de una ventana con los promedios ya calculados (ms con «prom/máx»). */
    private class Snapshot(w: Window, val elapsedNs: Long, val queueNow: Int, keyBytes: Int) {
        private val served = w.requests - w.empty
        val encoded = w.encoded; val encodedBytes = w.encodedBytes
        val encodeAvg = ms(if (w.encodeN > 0) w.encodeSumUs / w.encodeN else -1); val encodeMax = ms(if (w.encodeN > 0) w.encodeMaxUs else -1)
        val queueMax = w.queueMax; val resets = w.resets
        val latencyAvg = ms(if (served > 0) w.latencySumUs / served else -1); val latencyMax = ms(if (served > 0) w.latencyMaxUs else -1)
        val requests = w.requests; val empty = w.empty; val sentBytes = w.sentBytes
        val cycleAvg = ms(if (w.cycleN > 0) w.cycleSumUs / w.cycleN else -1); val cycleMax = ms(if (w.cycleN > 0) w.cycleMaxUs else -1)
        val writeAvg = ms(if (w.requests > 0) w.writeSumUs / w.requests else -1); val writeMax = ms(if (w.requests > 0) w.writeMaxUs else -1)
        val touches = w.touches; val moveGapMax = w.moveGapMaxMs
        val keyKb = keyBytes / 1024

        private val seconds = elapsedNs / 1e9
        fun rate(n: Int) = if (seconds > 0) "%.0f".format(n / seconds) else "?"
        fun mbps(bytes: Long) = if (seconds > 0) "%.1f".format(bytes * 8 / seconds / 1e6) else "?"
        private fun ms(us: Long) = if (us < 0) "–" else (us / 1000).toString()
    }

    private fun reset(w: Window) {
        w.start = System.nanoTime()
        w.encoded = 0; w.encodedBytes = 0; w.encodeMaxUs = 0; w.encodeSumUs = 0; w.encodeN = 0
        w.queueMax = queueNow; w.latencySumUs = 0; w.latencyMaxUs = 0; w.resets = 0
        w.requests = 0; w.empty = 0; w.sentBytes = 0
        w.cycleSumUs = 0; w.cycleMaxUs = 0; w.cycleN = 0
        w.writeSumUs = 0; w.writeMaxUs = 0
        w.touches = 0; w.moveGapMaxMs = 0
    }

    /**
     * «CPU teléfono X% · app Y% · RAM libre a/b GB · app N MB» desde la lectura anterior de [u]. CPU del teléfono solo
     * con Shizuku; la de la app es la de nuestro proceso (el encoder corre en otro proceso del sistema).
     */
    private fun usage(u: Usage): String {
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val appTicks = selfCpuTicks()
        val phone = phoneCpu()
        val parts = mutableListOf<String>()
        if (u.atMs > 0) {
            val elapsedMs = nowMs - u.atMs
            if (phone != null && u.phoneTotal > 0) {
                val dTotal = phone.first - u.phoneTotal
                val dIdle = phone.second - u.phoneIdle
                if (dTotal > 0) parts += "CPU teléfono ${(100 * (dTotal - dIdle) / dTotal)}%"
            }
            if (appTicks != null && elapsedMs > 0) {
                val cores = Runtime.getRuntime().availableProcessors()
                val pct = (appTicks - u.appTicks) * MS_PER_TICK * 100 / (elapsedMs * cores)
                parts += (if (parts.isEmpty()) "CPU app" else "app") + " $pct%"
            }
        }
        u.atMs = nowMs
        appTicks?.let { u.appTicks = it }
        phone?.let { u.phoneTotal = it.first; u.phoneIdle = it.second }
        appContext?.getSystemService(android.app.ActivityManager::class.java)?.let { am ->
            val mem = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            parts += "RAM libre %.1f/%.1f GB".format(mem.availMem / GB, mem.totalMem / GB)
        }
        parts += "app ${android.os.Debug.getPss() / 1024} MB"
        return parts.joinToString(" · ")
    }

    /** utime + stime de nuestro proceso, en ticks (campos 14 y 15 de /proc/self/stat). */
    private fun selfCpuTicks(): Long? = try {
        val stat = java.io.File("/proc/self/stat").readText()
        val fields = stat.substringAfterLast(')').trim().split(' ')
        fields[11].toLong() + fields[12].toLong() // tras «(nombre)»: el campo 14 es el índice 11
    } catch (_: Exception) {
        null
    }

    /** (total, ocioso) de la línea `cpu` de /proc/stat, leída por el servicio de Shizuku; `null` sin Shizuku. */
    private fun phoneCpu(): Pair<Long, Long>? {
        val line = try { ShizukuBridge.service?.cpuStat() } catch (_: Exception) { null } ?: return null
        val v = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (v.size < 5) return null
        return v.sum() to (v[3] + v[4]) // idle + iowait
    }

    /** `ping` del sistema (funciona sin permisos especiales): 5 paquetes cada 0,2 s → «ping prom/máx ms, pérdida». */
    private fun measurePing(addr: InetAddress): String {
        val p = ProcessBuilder("ping", "-c", "5", "-i", "0.2", "-W", "1", addr.hostAddress!!).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        val rtt = Regex("= ([\\d.]+)/([\\d.]+)/([\\d.]+)").find(out)
        val loss = Regex("(\\d+)% packet loss").find(out)?.groupValues?.get(1)
        return when {
            rtt != null -> "ping ${rtt.groupValues[2].toFloat().toInt()}/${rtt.groupValues[3].toFloat().toInt()} ms" +
                if (loss != null && loss != "0") " pérdida $loss%" else ""
            else -> "ping sin respuesta"
        }
    }

    /** Interfaz por la que llega el auto (p. ej. `p2p-wlan0-0` = Wi‑Fi Direct, `swlan0` = hotspot). */
    private fun interfaceOf(remote: InetAddress): String? {
        if (remote !is Inet4Address) return null
        val r = remote.address
        return NetworkInterface.getNetworkInterfaces()?.toList()?.firstOrNull { ni ->
            ni.interfaceAddresses.any { ia ->
                val a = ia.address as? Inet4Address ?: return@any false
                val bits = ia.networkPrefixLength.toInt()
                val mask = if (bits == 0) 0 else -1 shl (32 - bits)
                (toInt(a.address) and mask) == (toInt(r) and mask)
            }
        }?.name
    }

    private fun toInt(b: ByteArray) =
        (b[0].toInt() and 0xFF shl 24) or (b[1].toInt() and 0xFF shl 16) or (b[2].toInt() and 0xFF shl 8) or (b[3].toInt() and 0xFF)

    private const val MAX_SANE_US = 5_000_000L
    private const val MAX_MOVE_GAP_MS = 2_000L
    private const val PING_EVERY_MS = 1_000L
    private const val LOG_EVERY_MS = 5_000L
    private const val MS_PER_TICK = 10L // CLK_TCK = 100 en Android
    private const val GB = 1024.0 * 1024 * 1024
}
