package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import java.security.SecureRandom

/**
 * Red Wi‑Fi dedicada al radio (ADR 0004): grupo Wi‑Fi Direct con nombre y clave fijos, donde el teléfono es el
 * punto de acceso. Para el radio es una red Wi‑Fi normal (`DIRECT-…`) que guarda una vez. No toca el hotspot
 * del sistema y el teléfono sigue con sus datos/Wi‑Fi normales.
 *
 * Requiere `NEARBY_WIFI_DEVICES` (Android 13+) o ubicación (12 o menos).
 */
class CarWifiNetwork(private val context: Context) : AutoCloseable {

    data class Credentials(val ssid: String, val passphrase: String)

    private val manager = context.getSystemService(WifiP2pManager::class.java)
    private val channel = manager?.initialize(context, Looper.getMainLooper(), null)
    private val handler = android.os.Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var failures = 0
    private val retry = Runnable { if (!closed) start() }

    /** Nombre y clave persistentes (generados la primera vez). `DIRECT-xy-` es obligatorio en Wi‑Fi Direct. */
    val credentials: Credentials by lazy {
        val prefs = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)
        val ssid = prefs.getString("p2pSsid", null) ?: ("DIRECT-hl-Headlink-" + randomString(4, UPPER)).also {
            prefs.edit().putString("p2pSsid", it).apply()
        }
        val pass = prefs.getString("p2pPass", null) ?: randomString(12, UPPER + LOWER + DIGITS).also {
            prefs.edit().putString("p2pPass", it).apply()
        }
        Credentials(ssid, pass)
    }

    @SuppressLint("MissingPermission") // se verifica en MainActivity antes de iniciar el servicio
    fun start() {
        if (manager == null || channel == null) {
            SessionLog.log("[p2p] Wi‑Fi Direct no disponible en este teléfono")
            return
        }
        if (Build.VERSION.SDK_INT < 29) {
            SessionLog.log("[p2p] Se requiere Android 10+ para una red con nombre fijo")
            return
        }
        val creds = credentials
        val config = WifiP2pConfig.Builder()
            .setNetworkName(creds.ssid)
            .setPassphrase(creds.passphrase)
            .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
            .build()
        // Si quedó un grupo de otra sesión, se elimina antes de crear el nuestro.
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = create(config)
            override fun onFailure(reason: Int) = create(config)
        })
    }

    @SuppressLint("MissingPermission")
    private fun create(config: WifiP2pConfig) {
        manager!!.createGroup(channel!!, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                failures = 0
                SessionLog.log("[p2p] Red para el radio activa: \"${credentials.ssid}\" clave \"${credentials.passphrase}\" (5 GHz)")
                manager.requestGroupInfo(channel) { group ->
                    if (group != null) SessionLog.log("[p2p] interfaz ${group.`interface`}, frecuencia ${if (Build.VERSION.SDK_INT >= 29) group.frequency else 0} MHz")
                }
            }

            override fun onFailure(reason: Int) {
                val why = when (reason) {
                    WifiP2pManager.P2P_UNSUPPORTED -> "no soportado"
                    WifiP2pManager.BUSY -> "ocupado (¿hotspot o otra conexión Wi‑Fi Direct activa?)"
                    else -> "error $reason"
                }
                // Pasa si el Wi‑Fi estaba apagado o con el hotspot encendido: se reintenta hasta lograrlo (antes se
                // intentaba una sola vez al arrancar y el auto ya no encontraba la red en toda la sesión).
                if (failures++ % LOG_EVERY_FAILURES == 0) {
                    SessionLog.log("[p2p] No se pudo crear la red para el radio: $why; reintento cada ${RETRY_MS / 1000} s")
                }
                if (!closed) handler.postDelayed(retry, RETRY_MS)
            }
        })
    }

    override fun close() {
        closed = true
        handler.removeCallbacks(retry)
        val m = manager ?: return
        val c = channel ?: return
        m.removeGroup(c, null)
        if (Build.VERSION.SDK_INT >= 27) c.close()
    }

    private companion object {
        const val RETRY_MS = 10_000L
        const val LOG_EVERY_FAILURES = 6
        const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        const val LOWER = "abcdefghijkmnpqrstuvwxyz"
        const val DIGITS = "23456789"
        val random = SecureRandom()
        fun randomString(n: Int, alphabet: String) = String(CharArray(n) { alphabet[random.nextInt(alphabet.length)] })
    }
}
