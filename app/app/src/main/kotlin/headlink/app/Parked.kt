package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * ¿Está detenido el auto? Para lo que el conductor no debe ver en marcha (el video, [SafeDriving], ADR 0019). Al revés que
 * [CarMotion], ante la duda responde que no: hace falta una señal de que está quieto.
 *
 * Con GPS manda la velocidad. Sin GPS (una cochera, sin permiso) hace falta que el teléfono no vibre nada.
 */
class ParkedJudge(private var movedAt: Long? = null) {
    private var fixAt: Long? = null
    /** Lo último medido, para el registro. */
    var seen = ""
        private set
    private var stillSince: Long? = null
    private var movingSince: Long? = null

    /** Uno nuevo, tras un rato sin medir: solo recuerda cuándo se movió. */
    fun renewed() = ParkedJudge(movedAt)

    fun speed(mps: Float, now: Long) {
        seen = "%.1f m/s".format(mps)
        fixAt = now
        if (mps > MOVING_MPS) movedAt = now
        still(mps <= MOVING_MPS, now)
    }

    /** `shake`: cuánto varió la aceleración en el último rato, en m/s². */
    fun shake(shake: Float, now: Long) {
        if (fixAt?.let { now - it < FIX_FRESH_MS } == true) return
        seen = "sin GPS, vibración %.3f".format(shake)
        still(shake < STILL_SHAKE, now)
    }

    private fun still(on: Boolean, now: Long) {
        if (on) { movingSince = null; if (stillSince == null) stillSince = now }
        else { stillSince = null; if (movingSince == null) movingSince = now }
    }

    /** Sin señal de movimiento, aunque falte esperar para darlo por detenido. */
    val calm get() = movingSince == null

    /** En marcha con seguridad (varios segundos seguidos): un golpe a la puerta no cierra nada. */
    fun moving(now: Long) = movingSince?.let { now - it >= MOVING_MS } == true

    fun parked(now: Long): Boolean {
        val since = stillSince ?: return false
        // Recién venía andando: que no aparezca en cada semáforo.
        val wait = if (movedAt?.let { now - it < DRIVE_MS } == true) AFTER_DRIVE_MS else AT_START_MS
        return now - since >= wait
    }

    companion object {
        /** 5 km/h en m/s. */
        const val MOVING_MPS = 1.4f
        const val FIX_FRESH_MS = 10_000L
        /** Un teléfono apoyado y quieto varía unas centésimas; en un auto andando, varias décimas. */
        const val STILL_SHAKE = 0.06f
        const val MOVING_MS = 3_000L
        const val AT_START_MS = 4_000L
        const val AFTER_DRIVE_MS = 30_000L
        const val DRIVE_MS = 10 * 60_000L
    }
}

/**
 * `onMoving` se llama cada medio segundo mientras el auto va en marcha.
 * [ParkedJudge] con el GPS y el acelerómetro del teléfono, solo mientras hace falta. Avisa en el hilo principal.
 */
class Parked(private val context: Context, private val onMoving: () -> Unit = {}, private val onChange: (Boolean) -> Unit) : SensorEventListener, LocationListener {
    private val handler = Handler(Looper.getMainLooper())
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val locations = context.getSystemService(LocationManager::class.java)
    private var last = false
    private var count = 0
    private var sum = 0.0
    private var squares = 0.0
    private var windowAt = 0L
    private var logged = false

    private val check = object : Runnable {
        override fun run() {
            demo?.let { judge.speed(it, SystemClock.elapsedRealtime()) }
            // Apagada no se mide nada (no gasta batería); al encenderla se oculta hasta comprobar que está detenido.
            val safe = SafeDriving.isOn(context)
            sense(safe)
            val now = !safe || judge.parked(SystemClock.elapsedRealtime())
            if (now != last) {
                last = now
                SessionLog.log("Conducción segura: ${if (!safe) "apagada, con imagen" else if (now) "auto detenido, con imagen" else "auto en movimiento, solo audio"}${if (safe) " (${judge.seen})" else ""}")
                onChange(now)
            }
            handler.postDelayed(this, 500)
            if (safe && judge.moving(SystemClock.elapsedRealtime())) onMoving()
        }
    }

    fun start() {
        handler.removeCallbacks(check)
        handler.post(check)
    }

    val calm get() = judge.calm

    private var sensing = false

    @SuppressLint("MissingPermission")
    private fun sense(on: Boolean) {
        if (on == sensing) return
        sensing = on
        if (!on) {
            sensors?.unregisterListener(this)
            runCatching { locations?.removeUpdates(this) }
            if (--users == 0) stoppedAt = SystemClock.elapsedRealtime()
            count = 0; sum = 0.0; squares = 0.0
            logged = false
            return
        }
        // Un cambio de tamaño quita la vista y la pone de nuevo: sigue donde estaba. Lo mismo si otra vista ya mide.
        if (users++ == 0 && SystemClock.elapsedRealtime() - stoppedAt > KEEP_MS) judge = judge.renewed()
        sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, SAMPLE_US, handler) }
        if (CarMotion.allowed(context)) runCatching {
            locations?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, this, Looper.getMainLooper())
        }.onFailure { SessionLog.log("Conducción segura: sin velocidad por GPS (${it.javaClass.simpleName})") }
    }

    fun stop() {
        handler.removeCallbacks(check)
        sense(false)
        last = false
    }

    override fun onLocationChanged(fix: Location) {
        // Bajo techo el GPS inventa velocidades y lo dice en la precisión: entonces decide el acelerómetro.
        if (!fix.hasSpeed() || demo != null || fix.speedAccuracyMetersPerSecond > MAX_SPEED_ERROR) return
        if (!logged) { logged = true; SessionLog.log("Conducción segura: velocidad por GPS disponible") }
        judge.speed(fix.speed, SystemClock.elapsedRealtime())
    }

    override fun onSensorChanged(e: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        if (count == 0) windowAt = now
        val g = sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
        count++; sum += g; squares += g * g
        if (now - windowAt < WINDOW_MS || count < MIN_SAMPLES) return
        val mean = sum / count
        judge.shake(sqrt((squares / count - mean * mean).coerceAtLeast(0.0)).toFloat(), now)
        count = 0; sum = 0.0; squares = 0.0
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Android 9 y anteriores lo llaman igual")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    companion object {
        /** Solo para pruebas (`DebugNavReceiver`): velocidad inventada en m/s, en lugar del GPS. */
        @Volatile var demo: Float? = null

        private var judge = ParkedJudge()
        private var stoppedAt = 0L
        /** Cuántas vistas están midiendo (comparten [judge]). */
        private var users = 0
        private const val MAX_SPEED_ERROR = 2f
        private const val KEEP_MS = 2_000L
        private const val SAMPLE_US = 20_000
        private const val WINDOW_MS = 1_000L
        private const val MIN_SAMPLES = 20
    }
}
