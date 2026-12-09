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

    /** Nombre y clave persistentes (ver [credentials]). Se leen en cada [start] para que un cambio rija al reiniciar. */
    val credentials: Credentials get() = credentials(context)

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

    companion object {
        /** Prefijo obligatorio en Wi‑Fi Direct (`DIRECT-xy-`); el resto del nombre lo elige el usuario. */
        const val SSID_PREFIX = "DIRECT-hl-"
        /** WPA2: la clave va de 8 a 63 caracteres ASCII imprimibles. */
        val PASS_LENGTH = 8..63
        /** Largo máximo de un SSID (32 bytes) menos el prefijo. */
        const val MAX_NAME = 32 - 10

        /** Nombre y clave de la red, generados la primera vez y guardados. */
        fun credentials(context: Context): Credentials {
            val prefs = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)
            val ssid = prefs.getString("p2pSsid", null) ?: (SSID_PREFIX + "Headlink-" + randomString(4, UPPER)).also {
                prefs.edit().putString("p2pSsid", it).apply()
            }
            val pass = prefs.getString("p2pPass", null) ?: randomString(12, UPPER + LOWER + DIGITS).also {
                prefs.edit().putString("p2pPass", it).apply()
            }
            return Credentials(ssid, pass)
        }

        /** Parte del nombre que elige el usuario (sin [SSID_PREFIX]). */
        fun nameOf(ssid: String) = ssid.removePrefix(SSID_PREFIX)

        /** Motivo por el que no sirve, o `null` si se puede usar. */
        fun validate(context: Context, name: String, pass: String): String? = when {
            name.isBlank() -> context.tr(R.string.phone_wifi_err_name_empty)
            name.toByteArray().size > MAX_NAME -> context.tr(R.string.phone_wifi_err_name_long, MAX_NAME)
            pass.length !in PASS_LENGTH -> context.tr(R.string.phone_wifi_err_pass_length, PASS_LENGTH.first, PASS_LENGTH.last)
            pass.any { it.code !in 0x20..0x7e } -> context.tr(R.string.phone_wifi_err_pass_chars)
            else -> null
        }

        fun setCredentials(context: Context, name: String, pass: String) {
            context.getSharedPreferences("headlink", Context.MODE_PRIVATE).edit()
                .putString("p2pSsid", SSID_PREFIX + name.trim())
                .putString("p2pPass", pass)
                .apply()
        }

        private const val RETRY_MS = 10_000L
        private const val LOG_EVERY_FAILURES = 6
        private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        private const val LOWER = "abcdefghijkmnpqrstuvwxyz"
        private const val DIGITS = "23456789"
        private val random = SecureRandom()
        private fun randomString(n: Int, alphabet: String) = String(CharArray(n) { alphabet[random.nextInt(alphabet.length)] })
    }
}
