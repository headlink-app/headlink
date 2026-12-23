package headlink.app

import android.content.Context
import android.media.AudioManager
import java.util.concurrent.Executors

/**
 * Manos libres de las llamadas y asistentes de voz (ADR 0021): el del **auto** (de fábrica) o el del **teléfono**, que
 * además evita la pantalla de llamada del radio. Se aplica al momento, también en plena llamada, mientras
 * [MirrorService] está en marcha; al detenerse, las llamadas vuelven al auto.
 */
object CarCalls {
    private const val PREFS = "calls"
    private const val KEY_ON_CAR = "onCar"
    /** Auto que quedó sin llamadas por nosotros: se guarda por si el proceso muere antes de devolvérselas. */
    private const val KEY_BLOCKED = "blocked"

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var mode = AudioManager.MODE_NORMAL
    private var lastLog = ""

    fun isOnCar(context: Context) = prefs(context).getBoolean(KEY_ON_CAR, true)

    fun set(context: Context, onCar: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON_CAR, onCar).apply()
        log("elegido: ${if (onCar) "el auto" else "el teléfono"}")
        sync(context)
    }

    /** Cambió la llamada o por dónde va su voz: Android vuelve a elegir la salida, así que se aplica otra vez. */
    fun onRoute(context: Context, mode: Int) {
        val was = this.mode
        this.mode = mode
        if (inCall(mode) || inCall(was)) sync(context)
    }

    /** Deja las llamadas donde dice el ajuste; con el servicio detenido, siempre en el auto. */
    fun sync(context: Context) {
        val app = context.applicationContext
        worker.execute {
            val svc = ShizukuBridge.connectedService ?: return@execute
            val saved = prefs(app).getString(KEY_BLOCKED, "").orEmpty()
            quietly {
                if (isOnCar(app) || MirrorService.instance == null) {
                    svc.setCallSpeaker("", false)
                    if (saved.isEmpty()) return@quietly
                    val done = svc.setCarCalls(saved, true) != null
                    if (done) prefs(app).edit().remove(KEY_BLOCKED).apply()
                    log(if (done) "llamadas devueltas al auto" else "no se pudieron devolver las llamadas al auto")
                } else {
                    val car = svc.setCarCalls(saved.ifEmpty { CarBluetooth.carAddress(app).orEmpty() }, false)
                    if (!car.isNullOrEmpty()) prefs(app).edit().putString(KEY_BLOCKED, car).commit()
                    val speaker = !car.isNullOrEmpty() && inCall(mode) && svc.setCallSpeaker(car, true)
                    if (!inCall(mode)) svc.setCallSpeaker("", false)
                    log(when {
                        car == null -> "no se pudieron quitar las llamadas al auto"
                        car.isEmpty() -> "el Bluetooth del auto no está conectado"
                        speaker -> "llamada por el altavoz y el micrófono del teléfono"
                        inCall(mode) -> "llamada por el teléfono, sin poder pasar al altavoz"
                        else -> "el auto queda sin llamadas; la música sigue"
                    })
                }
            }
        }
    }

    private fun inCall(mode: Int) = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION

    @Synchronized
    private fun log(text: String) {
        if (text != lastLog) SessionLog.log("[manos libres] $text")
        lastLog = text
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
