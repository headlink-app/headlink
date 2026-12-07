package headlink.app

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Registro de la sesión: logcat (tag `Headlink`) + archivo en
 * `/sdcard/Android/data/app.headlink/files/logs/` + líneas en memoria para la UI.
 */
object SessionLog {
    private const val TAG = "Headlink"
    private const val MAX_LINES = 400

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val lines = ArrayDeque<String>()
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()
    private var writer: FileWriter? = null

    var file: File? = null
        private set

    @Synchronized
    fun init(context: Context) {
        if (writer != null) return
        val dir = File(context.getExternalFilesDir(null), "logs").apply { mkdirs() }
        val name = "session_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".log"
        file = File(dir, name)
        writer = FileWriter(file, true)
        log("Log en ${file?.absolutePath}")
    }

    fun log(message: String) {
        val line = "${timeFormat.format(Date())} $message"
        Log.i(TAG, message)
        synchronized(this) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
            writer?.apply {
                write(line)
                write("\n")
                flush()
            }
        }
        listeners.forEach { it(line) }
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    fun addListener(listener: (String) -> Unit) { listeners += listener }
    fun removeListener(listener: (String) -> Unit) { listeners -= listener }
}
