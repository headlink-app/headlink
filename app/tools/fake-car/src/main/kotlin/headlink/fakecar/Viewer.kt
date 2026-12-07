package headlink.fakecar

import headlink.protocol.KeyCode
import headlink.protocol.ScreenEvent
import headlink.protocol.TouchAction
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Pantalla del auto en la Mac: decodifica el H.264 con `ffmpeg` (proceso aparte) y lo muestra en una ventana.
 * Clic/arrastre → toques del auto (DOWN/MOVE/UP); teclas H = HOME, B = BACK.
 * Dos dedos, como los manda el auto (ver `TouchTracker`):
 * - pellizco del touchpad de la Mac, centrado en el puntero;
 * - ⌥ + arrastrar: el segundo dedo es el reflejo del primero respecto al centro (como el simulador de iOS).
 */
class Viewer(
    private val carWidth: Int,
    private val carHeight: Int,
    private val onEvent: (ScreenEvent) -> Unit,
) {
    // Se decodifica a 2/3 del tamaño real: suficiente para ver y liviano para el pipe.
    private val w = carWidth * 2 / 3
    private val h = carHeight * 2 / 3
    private val image = BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR)
    private val pixels = (image.raster.dataBuffer as DataBufferByte).data
    private val ffmpeg: Process = ProcessBuilder(
        // Sin análisis inicial ni búfer: por defecto ffmpeg junta ~5 MB antes de mostrar (segundos de retraso).
        ffmpegPath(), "-loglevel", "error", "-fflags", "nobuffer", "-flags", "low_delay",
        // -threads 1: sin hilos por cuadro (retienen N cuadros); passthrough: no esperar timestamps (el stream no trae).
        "-probesize", "32", "-analyzeduration", "0", "-threads", "1", "-f", "h264", "-i", "-",
        "-fps_mode", "passthrough", "-vf", "scale=$w:$h", "-f", "rawvideo", "-pix_fmt", "bgr24", "-",
    ).redirectError(ProcessBuilder.Redirect.INHERIT).start()

    /** Aquí se escribe el H.264 Annex‑B recibido del teléfono. */
    val input: OutputStream = ffmpeg.outputStream

    private val panel = object : JPanel() {
        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            (g as Graphics2D).setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            synchronized(image) { g.drawImage(image, 0, 0, width, height, null) }
        }
    }

    init {
        panel.background = Color.BLACK
        panel.preferredSize = Dimension(w, h)
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                mirrored = e.isAltDown
                if (!mirrored) return send(TouchAction.DOWN, e)
                val (x, y) = carPoint(e)
                touch(TouchAction.DOWN, x, y, 0)
                touch(TouchAction.DOWN, x, y, 0) // el auto repite el DOWN del dedo 0 al apoyar el segundo
                touch(TouchAction.DOWN, carWidth - 1 - x, carHeight - 1 - y, 1)
            }
            override fun mouseDragged(e: MouseEvent) {
                if (!mirrored) return send(TouchAction.MOVE, e)
                val (x, y) = carPoint(e)
                touch(TouchAction.MOVE, x, y, 0)
                touch(TouchAction.MOVE, carWidth - 1 - x, carHeight - 1 - y, 1)
            }
            override fun mouseReleased(e: MouseEvent) {
                if (!mirrored) return send(TouchAction.UP, e)
                val (x, y) = carPoint(e)
                touch(TouchAction.UP, x, y, 0)
                touch(TouchAction.UP, carWidth - 1 - x, carHeight - 1 - y, 1)
                touch(TouchAction.UP, carWidth - 1 - x, carHeight - 1 - y, 0) // «todos arriba», como el auto
                mirrored = false
            }
            override fun mouseMoved(e: MouseEvent) {
                pointer = carPoint(e)
            }
        }
        panel.addMouseListener(mouse)
        panel.addMouseMotionListener(mouse)
        trackpadPinch()

        SwingUtilities.invokeLater {
            JFrame("headlink — pantalla del auto (clic = toque, pellizco o ⌥+arrastrar = dos dedos, H = inicio, B = atrás)").apply {
                defaultCloseOperation = JFrame.DISPOSE_ON_CLOSE
                contentPane.add(panel)
                addKeyListener(object : KeyAdapter() {
                    override fun keyPressed(e: KeyEvent) {
                        val key = when (e.keyCode) {
                            KeyEvent.VK_H -> KeyCode.HOME
                            KeyEvent.VK_B -> KeyCode.BACK
                            else -> return
                        }
                        onEvent(ScreenEvent(TouchAction.KEY.value, 0, 0, keyValue = key, timeSpan = System.currentTimeMillis()))
                    }
                })
                addWindowListener(object : WindowAdapter() {
                    override fun windowClosed(e: WindowEvent) {
                        ffmpeg.destroy()
                        exitProcess(0)
                    }
                })
                pack()
                setLocationRelativeTo(null)
                isVisible = true
            }
        }

        thread(isDaemon = true, name = "viewer-decode") {
            val frame = ByteArray(w * h * 3)
            val decoded = DataInputStream(ffmpeg.inputStream)
            try {
                while (true) {
                    decoded.readFully(frame)
                    synchronized(image) { System.arraycopy(frame, 0, pixels, 0, frame.size) }
                    panel.repaint()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun send(action: TouchAction, e: MouseEvent) {
        val (x, y) = carPoint(e)
        touch(action, x, y, 0)
    }

    private fun carPoint(e: MouseEvent): Pair<Int, Int> =
        (e.x * carWidth / panel.width.coerceAtLeast(1)).coerceIn(0, carWidth - 1) to
            (e.y * carHeight / panel.height.coerceAtLeast(1)).coerceIn(0, carHeight - 1)

    private fun touch(action: TouchAction, x: Int, y: Int, slot: Int) =
        onEvent(ScreenEvent(action.value, x, y, slot, timeSpan = System.currentTimeMillis()))

    /** ⌥ + arrastrar en curso (dos dedos en espejo). */
    private var mirrored = false
    /** Última posición del puntero sobre la ventana (en píxeles del auto): centro del pellizco del touchpad. */
    @Volatile private var pointer = carWidth / 2 to carHeight / 2

    /** Pellizco del touchpad en curso: centro y separación actual de los dos dedos (px del auto). */
    private var pinchCenter: Pair<Int, Int>? = null
    private var pinchDistance = 0.0

    /**
     * Pellizco del touchpad → dos dedos que se separan o se juntan alrededor del puntero. Usa la API de gestos de
     * Apple (`com.apple.eawt.event`, interna del JDK: `--add-exports` en build.gradle.kts) por reflexión; si no está
     * (otro sistema u otro JDK), queda ⌥ + arrastrar.
     */
    private fun trackpadPinch() {
        try {
            val pkg = "com.apple.eawt.event"
            val magnification = Class.forName("$pkg.MagnificationListener")
            val phase = Class.forName("$pkg.GesturePhaseListener")
            val listener = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(magnification, phase)) { _, method, args ->
                when (method.name) {
                    "magnify" -> {
                        val amount = args!![0].javaClass.getMethod("getMagnification").invoke(args[0]) as Double
                        SwingUtilities.invokeLater { pinchBy(amount) }
                    }
                    "gestureEnded" -> SwingUtilities.invokeLater { pinchEnd() }
                    "hashCode" -> return@newProxyInstance System.identityHashCode(this)
                    "equals" -> return@newProxyInstance args?.get(0) === this
                    "toString" -> return@newProxyInstance "pinch-listener"
                }
                null
            }
            val listenerType = Class.forName("$pkg.GestureListener")
            Class.forName("$pkg.GestureUtilities")
                .getMethod("addGestureListenerTo", javax.swing.JComponent::class.java, listenerType)
                .invoke(null, panel, listener)
        } catch (e: Throwable) {
            System.err.println("Pellizco del touchpad no disponible ($e): usa ⌥ + arrastrar")
        }
    }

    private fun pinchBy(amount: Double) {
        val center = pinchCenter ?: pointer.also { c ->
            pinchCenter = c
            pinchDistance = PINCH_START
            val (x0, x1) = pinchFingers(c)
            touch(TouchAction.DOWN, x0, c.second, 0)
            touch(TouchAction.DOWN, x0, c.second, 0) // el auto repite el DOWN del dedo 0 al apoyar el segundo
            touch(TouchAction.DOWN, x1, c.second, 1)
        }
        pinchDistance = (pinchDistance * (1 + amount)).coerceIn(PINCH_MIN, carWidth.toDouble())
        val (x0, x1) = pinchFingers(center)
        touch(TouchAction.MOVE, x0, center.second, 0)
        touch(TouchAction.MOVE, x1, center.second, 1)
    }

    private fun pinchEnd() {
        val center = pinchCenter ?: return
        val (x0, x1) = pinchFingers(center)
        touch(TouchAction.UP, x0, center.second, 0)
        touch(TouchAction.UP, x1, center.second, 1)
        touch(TouchAction.UP, x1, center.second, 0) // «todos arriba», como el auto
        pinchCenter = null
    }

    /** x de los dos dedos, uno a cada lado del centro (dentro de la pantalla). */
    private fun pinchFingers(center: Pair<Int, Int>): Pair<Int, Int> {
        val half = (pinchDistance / 2).toInt()
        return (center.first - half).coerceIn(0, carWidth - 1) to (center.first + half).coerceIn(0, carWidth - 1)
    }

    private companion object {
        /** Separación inicial y mínima de los dedos del pellizco (px del auto). */
        const val PINCH_START = 300.0
        const val PINCH_MIN = 60.0

        fun ffmpegPath(): String =
            listOf("/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg").firstOrNull { File(it).canExecute() } ?: "ffmpeg"
    }
}
