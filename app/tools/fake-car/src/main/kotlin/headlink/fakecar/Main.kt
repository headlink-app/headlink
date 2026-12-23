package headlink.fakecar

import headlink.protocol.Command
import headlink.protocol.ConfigCaptureRequest
import headlink.protocol.EcpCommand
import headlink.protocol.EcpPacket
import headlink.protocol.Packet
import headlink.protocol.PacketReader
import headlink.protocol.PacketWriter
import headlink.protocol.ScreenEvent
import headlink.protocol.TouchAction
import java.io.DataInputStream
import java.io.File
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Autoradio falso: reproduce la secuencia observada en los logs reales de CarbitLink.
 *
 * Uso: `./gradlew :tools:fake-car:run --args="--frames 150 --out /tmp/out.h264"`
 * con `adb forward tcp:10922 tcp:10922 && adb forward tcp:10921 tcp:10921 && adb forward tcp:10920 tcp:10920` hecho antes.
 * `--pxc 0` omite el canal PXC (10922). `--view 1 --frames 0` abre una ventana con el video y envía los clics como toques.
 * `--times archivo` anota la hora (ms) y los bytes de cada frame; `--stdin 1` recibe órdenes en vivo, una por línea:
 * `tap x y`, `key código`, `pinch cx cy d1 d2` y `end` (terminar). Los usa `tools/probar.sh`.
 */
fun main(args: Array<String>) {
    val opts = args.toList().windowed(2, 2).associate { (k, v) -> k.removePrefix("--") to v }
    // --hello 1: como un radio por Wi‑Fi, espera el saludo del teléfono en :10930 (WIFI_HELLO), responde
    // {"status":"true"} y se conecta de vuelta a la IP que saludó. Sirve para probar el modo «red del radio» con la
    // Mac en la misma red que el teléfono.
    val host = if (opts["hello"] == "1") waitHello() else opts["host"] ?: "127.0.0.1"
    val frames = opts["frames"]?.toInt() ?: 150 // 0 = sin límite
    val outName = opts["out"] ?: "fake-car.h264" // "-" = salida estándar (para ffplay)
    val view = opts["view"] == "1" // ventana en la Mac con clics → toques
    // Toques programados: --tap "1676,433@60;960,360@120" (x,y en píxeles del auto @ nº de frame).
    val taps = opts["tap"]?.split(';')?.filter { it.isNotBlank() }?.map { t ->
        val (xy, at) = t.split('@'); val (x, y) = xy.split(',')
        at.trim().toInt() to (x.trim().toInt() to y.trim().toInt())
    }?.toMap().orEmpty()
    // --drag "x1,y1>x2,y2@frame;...": arrastre (DOWN, 10 MOVE, UP) que empieza en ese frame.
    val drags = opts["drag"]?.split(';')?.filter { it.isNotBlank() }?.associate { d ->
        val (path, at) = d.split('@'); val (a, b) = path.split('>')
        val (x1, y1) = a.split(',').map { it.trim().toInt() }; val (x2, y2) = b.split(',').map { it.trim().toInt() }
        at.trim().toInt() to listOf(x1, y1, x2, y2)
    }.orEmpty()
    // --hold "x,y,ms@frame;...": mantener presionado (DOWN, quieto ms milisegundos, UP) desde ese frame.
    val holds = opts["hold"]?.split(';')?.filter { it.isNotBlank() }?.associate { h ->
        val (spec, at) = h.split('@'); val (x, y, ms) = spec.split(',').map { it.trim().toInt() }
        at.trim().toInt() to listOf(x, y, ms)
    }.orEmpty()
    // --pinch "cx,cy,d1>d2@frame;...": pellizco horizontal con dos dedos centrado en (cx,cy), de separación d1 a d2
    // (d2 > d1 = acercar/zoom in). Imita la secuencia real del auto (ver TouchTracker): DOWN s0, DOWN s0, DOWN s1,
    // movimientos de los dos dedos, UP s0, UP s1, UP s0.
    val pinches = opts["pinch"]?.split(';')?.filter { it.isNotBlank() }?.associate { p ->
        val (spec, at) = p.split('@'); val (center, dist) = spec.split(',', limit = 3).let { it.take(2).joinToString(",") to it[2] }
        val (cx, cy) = center.split(',').map { it.trim().toInt() }; val (d1, d2) = dist.split('>').map { it.trim().toInt() }
        at.trim().toInt() to listOf(cx, cy, d1, d2)
    }.orEmpty()
    // --key "1044@300;1042@500": tecla del auto (KeyCode: 1042 HOME, 1043 MENU, 1044 BACK) en ese frame.
    val keys = opts["key"]?.split(';')?.filter { it.isNotBlank() }?.associate { k ->
        val (code, at) = k.split('@')
        at.trim().toInt() to code.trim().toInt()
    }.orEmpty()
    val sendTouches = opts["touches"] != "0" && !view
    val width = opts["width"]?.toInt() ?: 1920
    val height = opts["height"]?.toInt() ?: 720

    // 0) Canal PXC (10922), como el auto real: C2P (CLIENT_INFO) y P2C (estado de la app ~1/s).
    if (opts["pxc"] != "0") {
        val c2p = Socket(host, 10922).apply { soTimeout = 5_000 }
        EcpPacket.write(c2p.getOutputStream(), EcpPacket(EcpCommand.CONN_C2P))
        System.err.println("PXC C2P ← ${EcpPacket.read(c2p.getInputStream())}")
        EcpPacket.write(c2p.getOutputStream(), EcpPacket.json(EcpCommand.C2P_CLIENT_INFO, "{\"HUName\":\"fake-car\",\"pxcVersion\":\"1.0.2\"}"))
        System.err.println("PXC CLIENT_INFO ← ${EcpPacket.read(c2p.getInputStream())}")
        val p2c = Socket(host, 10922).apply { soTimeout = 5_000 }
        EcpPacket.write(p2c.getOutputStream(), EcpPacket(EcpCommand.CONN_P2C))
        System.err.println("PXC P2C ← ${EcpPacket.read(p2c.getInputStream())}")
        thread(isDaemon = true) {
            var last = -1
            runCatching {
                while (true) {
                    val st = EcpPacket.read(p2c.getInputStream()) ?: break
                    if (st.cmd != last) { System.err.println("PXC estado ← $st"); last = st.cmd }
                    EcpPacket.write(p2c.getOutputStream(), EcpPacket(st.cmd + 1))
                }
            }
        }
    }

    val control = Socket(host, opts["control"]?.toInt() ?: 10921).apply { tcpNoDelay = true; soTimeout = 5_000 }
    val ctrlOut = PacketWriter(control.getOutputStream())
    val ctrlIn = PacketReader(control.getInputStream())

    // 1) Configuración de captura (como el auto real: 1920x720, H.264, 4 Mbps, fps libre).
    val config = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(width.toShort()).putShort(height.toShort()).putInt(0).putInt(2).putInt(2)
        .putShort(0).putShort(0).putInt(4_194_304)
        .put(0).put(0).put(1).put(0).put(0).put(0).put(0).put(0)
        .array()
    check(ConfigCaptureRequest.decode(config).width == width)
    ctrlOut.write(Packet(Command.REQ_RV_CONFIG_CAPTURE, config))
    System.err.println("← ${ctrlIn.read()}")
    ctrlOut.write(Packet(Command.REQ_RV_DATA_START))
    System.err.println("← ${ctrlIn.read()}")

    // 2) Heartbeat cada segundo, como el auto.
    val running = java.util.concurrent.atomic.AtomicBoolean(true)
    thread(isDaemon = true) {
        while (running.get()) {
            Thread.sleep(1_000)
            synchronized(ctrlOut) { ctrlOut.write(Packet(Command.REQ_HEARTBEAT)) }
            runCatching { ctrlIn.read() }.onFailure { running.set(false) }
        }
    }

    fun pinch(cx: Int, cy: Int, d1: Int, d2: Int) {
        Thread {
            val ts = System.currentTimeMillis()
            fun send(type: TouchAction, x: Int, y: Int, slot: Int, dt: Long) = synchronized(ctrlOut) {
                ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(type.value, x, y, slot, timeSpan = ts + dt).encode()))
            }
            send(TouchAction.DOWN, cx - d1 / 2, cy, 0, 0)
            Thread.sleep(40)
            send(TouchAction.DOWN, cx - d1 / 2, cy, 0, 40)
            send(TouchAction.DOWN, cx + d1 / 2, cy, 1, 45)
            var d = d1
            for (i in 1..15) {
                Thread.sleep(30)
                d = d1 + (d2 - d1) * i / 15
                send(TouchAction.MOVE, cx - d / 2, cy, 0, 45 + i * 30L)
                send(TouchAction.MOVE, cx + d / 2, cy, 1, 46 + i * 30L)
            }
            Thread.sleep(30)
            send(TouchAction.UP, cx - d / 2, cy, 0, 520)
            send(TouchAction.UP, cx + d / 2, cy, 1, 521)
            send(TouchAction.UP, cx + d / 2, cy, 0, 525)
        }.start()
    }
    if (opts["stdin"] == "1") thread(isDaemon = true) {
        fun send(ev: ScreenEvent) = synchronized(ctrlOut) { ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ev.encode())) }
        generateSequence(::readLine).forEach { line ->
            val w = line.trim().split(' ')
            val now = System.currentTimeMillis()
            when (w[0]) {
                "tap" -> {
                    val (x, y) = w.drop(1).map { it.toInt() }
                    send(ScreenEvent(TouchAction.DOWN.value, x, y, timeSpan = now))
                    Thread.sleep(80)
                    send(ScreenEvent(TouchAction.UP.value, x, y, timeSpan = now + 80))
                }
                "drag" -> {
                    val (x1, y1, x2, y2) = w.drop(1).map { it.toInt() }
                    send(ScreenEvent(TouchAction.DOWN.value, x1, y1, timeSpan = now))
                    for (i in 1..20) {
                        Thread.sleep(25)
                        send(ScreenEvent(TouchAction.MOVE.value, x1 + (x2 - x1) * i / 20, y1 + (y2 - y1) * i / 20, timeSpan = now + i * 25))
                    }
                    send(ScreenEvent(TouchAction.UP.value, x2, y2, timeSpan = now + 520))
                }
                "key" -> send(ScreenEvent(TouchAction.KEY.value, 0, 0, keyValue = w[1].toInt()))
                "pinch" -> w.drop(1).map { it.toInt() }.let { (cx, cy, d1, d2) -> pinch(cx, cy, d1, d2) }
                "end" -> running.set(false)
            }
        }
        running.set(false) // quien daba las órdenes ya no está
    }
    val times = opts["times"]?.let { File(it).printWriter() }

    // 3) Canal de datos: pedir frames uno a uno y guardarlos (Annex-B) en el archivo.
    val data = Socket(host, opts["data"]?.toInt() ?: 10920).apply { tcpNoDelay = true; soTimeout = 5_000 }
    val dataOut = PacketWriter(data.getOutputStream())
    val dataIn = DataInputStream(data.getInputStream())
    var received = 0
    var empty = 0
    var bytes = 0L
    val start = System.nanoTime()
    val viewer = if (view) Viewer(width, height) { ev ->
        synchronized(ctrlOut) { ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ev.encode())) }
    } else null
    val streaming = viewer != null || outName == "-"
    val sink = viewer?.input ?: if (outName == "-") System.out else File(outName).outputStream()
    sink.use { file ->
        while ((frames == 0 || received < frames) && (opts["stdin"] != "1" || running.get())) {
            dataOut.write(Packet(Command.REQ_RV_DATA_NEXT))
            val len = Integer.reverseBytes(dataIn.readInt())
            if (len == 0) { empty++; continue }
            val frame = ByteArray(len).also { dataIn.readFully(it) }
            file.write(frame)
            if (streaming) file.flush()
            bytes += len
            // Si es SPS/PPS (NAL 7/8) viene seguido del frame real en la misma respuesta.
            if (frame.size > 4 && (frame[4].toInt() and 0x1F) in 7..8) continue
            received++
            times?.run { println("${System.currentTimeMillis()} $len"); flush() }
            drags[received]?.let { (x1, y1, x2, y2) ->
                System.err.println("Arrastre programado ($x1,$y1)→($x2,$y2) en el frame $received")
                Thread {
                    val ts = System.currentTimeMillis()
                    fun send(type: TouchAction, x: Int, y: Int, dt: Long) = synchronized(ctrlOut) {
                        ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(type.value, x, y, timeSpan = ts + dt).encode()))
                    }
                    send(TouchAction.DOWN, x1, y1, 0)
                    for (i in 1..10) {
                        Thread.sleep(30)
                        send(TouchAction.MOVE, x1 + (x2 - x1) * i / 10, y1 + (y2 - y1) * i / 10, i * 30L)
                    }
                    send(TouchAction.UP, x2, y2, 330)
                }.start()
            }
            holds[received]?.let { (x, y, ms) ->
                System.err.println("Mantener presionado en ($x,$y) $ms ms en el frame $received")
                Thread {
                    val ts = System.currentTimeMillis()
                    synchronized(ctrlOut) { ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(TouchAction.DOWN.value, x, y, timeSpan = ts).encode())) }
                    Thread.sleep(ms.toLong())
                    synchronized(ctrlOut) { ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(TouchAction.UP.value, x, y, timeSpan = ts + ms).encode())) }
                }.start()
            }
            pinches[received]?.let { (cx, cy, d1, d2) ->
                System.err.println("Pellizco programado en ($cx,$cy) de $d1 a $d2 px en el frame $received")
                pinch(cx, cy, d1, d2)
            }
            keys[received]?.let { code ->
                System.err.println("Tecla $code programada en el frame $received")
                synchronized(ctrlOut) {
                    ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(TouchAction.KEY.value, 0, 0, keyValue = code).encode()))
                }
            }
            taps[received]?.let { (x, y) ->
                System.err.println("Toque programado en ($x, $y) en el frame $received")
                val ts = System.currentTimeMillis()
                synchronized(ctrlOut) {
                    ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(TouchAction.DOWN.value, x, y, timeSpan = ts).encode()))
                    ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, ScreenEvent(TouchAction.UP.value, x, y, timeSpan = ts + 80).encode()))
                }
            }
            if (sendTouches && received % 30 == 0) {
                // Un toque de prueba por segundo, en distintas posiciones.
                val x = (received * 37) % width
                val touch = ScreenEvent(TouchAction.DOWN.value, x, height / 2, timeSpan = System.currentTimeMillis())
                synchronized(ctrlOut) {
                    ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, touch.encode()))
                    ctrlOut.write(Packet(Command.REQ_SCREEN_EVENT, touch.copy(type = TouchAction.UP.value).encode()))
                }
            }
        }
    }
    val secs = (System.nanoTime() - start) / 1e9
    running.set(false)
    System.err.println("Frames: $received (+$empty vacíos) en %.1f s = %.1f fps, %d KB → $outName".format(secs, received / secs, bytes / 1024))
    data.close()
    control.close()
}

/** Espera el saludo del teléfono en :10930, lo responde y devuelve la IP del teléfono. */
private fun waitHello(): String {
    java.net.ServerSocket(10930).use { server ->
        System.err.println("Esperando el saludo del teléfono en :10930…")
        while (true) {
            server.accept().use { s ->
                s.soTimeout = 3_000
                val hello = runCatching { EcpPacket.read(s.getInputStream()) }.getOrNull()
                System.err.println("Conexión de ${s.inetAddress.hostAddress}: $hello")
                if (hello?.cmd == EcpCommand.WIFI_HELLO) {
                    EcpPacket.write(s.getOutputStream(), EcpPacket.json(EcpCommand.WIFI_HELLO + 1, "{\"status\":\"true\"}"))
                    Thread.sleep(500)
                    return s.inetAddress.hostAddress
                }
            }
        }
    }
}
