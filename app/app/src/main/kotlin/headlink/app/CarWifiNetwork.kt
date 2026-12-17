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

    /**
     * Banda de la red (se elige en el teléfono). 5 GHz por defecto: menos interferencia y es la que usa el radio de
     * referencia; 2,4 GHz para radios viejos que no ven redes de 5 GHz; Automática la deja a Android.
     */
    enum class Band(val key: String, val value: Int, val log: String) {
        GHZ_5("5ghz", WifiP2pConfig.GROUP_OWNER_BAND_5GHZ, "5 GHz"),
        GHZ_2_4("2ghz", WifiP2pConfig.GROUP_OWNER_BAND_2GHZ, "2,4 GHz"),
        AUTO("auto", WifiP2pConfig.GROUP_OWNER_BAND_AUTO, "banda automática"),
    }

    private val manager = context.getSystemService(WifiP2pManager::class.java)
    private val channel = manager?.initialize(context, Looper.getMainLooper(), null)
    private val handler = android.os.Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var failures = 0
    private var band = Band.GHZ_5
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
        band = band(context)
        val config = WifiP2pConfig.Builder()
            .setNetworkName(creds.ssid)
            .setPassphrase(creds.passphrase)
            .setGroupOperatingBand(band.value)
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
                SessionLog.log("[p2p] Red para el radio activa: \"${credentials.ssid}\" clave \"${credentials.passphrase}\" (${band.log})")
                logGroup(retries = 3)
                watchClients()
            }

            override fun onFailure(reason: Int) {
                val why = when {
                    reason == WifiP2pManager.P2P_UNSUPPORTED -> "no soportado"
                    // Con el Wi‑Fi apagado Android responde BUSY: en los informes de la issue #10 la red se creaba justo
                    // al encender el Wi‑Fi (2026-12-17). No hace falta estar conectado a ninguna red.
                    !wifiEnabled() -> "el Wi‑Fi del teléfono está apagado (hay que encenderlo, sin conectarse a ninguna red)"
                    reason == WifiP2pManager.BUSY -> "ocupado (¿hotspot del teléfono u otra conexión Wi‑Fi Direct activa?)"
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

    private fun wifiEnabled() =
        runCatching { context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled }
            .getOrNull() != false

    /**
     * Cuántos equipos están unidos a la red: si el radio no aparece nunca, no llegó a unirse (clave, banda o el radio
     * no acepta la red); si aparece pero no hay saludo, el problema está después (issue #10).
     */
    private val clientWatcher = object : android.content.BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, intent: android.content.Intent) {
            val m = manager ?: return
            m.requestGroupInfo(channel) { group ->
                val n = group?.clientList?.size ?: return@requestGroupInfo
                if (n == clients) return@requestGroupInfo
                SessionLog.log(if (n > clients) "[p2p] Se unió un equipo a la red ($n conectado${if (n == 1) "" else "s"})"
                    else "[p2p] Un equipo dejó la red ($n conectado${if (n == 1) "" else "s"})")
                clients = n
            }
        }
    }
    private var clients = 0
    private var watching = false

    private fun watchClients() {
        if (watching) return
        watching = true
        val filter = android.content.IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(clientWatcher, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(clientWatcher, filter)
    }

    /** Interfaz y frecuencia reales de la red (la banda pedida no siempre es la que queda); el grupo tarda un poco. */
    @SuppressLint("MissingPermission")
    private fun logGroup(retries: Int) {
        val m = manager ?: return
        m.requestGroupInfo(channel) { group ->
            if (group == null || group.frequency == 0) {
                if (retries > 0 && !closed) handler.postDelayed({ logGroup(retries - 1) }, GROUP_INFO_RETRY_MS)
                return@requestGroupInfo
            }
            val mhz = group.frequency
            val real = if (mhz in 2400..2500) "2,4 GHz" else if (mhz >= 4900) "5 GHz" else "?"
            SessionLog.log("[p2p] interfaz ${group.`interface`}, frecuencia $mhz MHz ($real)")
        }
    }

    override fun close() {
        closed = true
        handler.removeCallbacks(retry)
        if (watching) runCatching { context.unregisterReceiver(clientWatcher) }
        watching = false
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

        fun band(context: Context): Band =
            prefs(context).getString(KEY_BAND, null).let { v -> Band.entries.firstOrNull { it.key == v } } ?: Band.GHZ_5

        fun setBand(context: Context, band: Band) = prefs(context).edit().putString(KEY_BAND, band.key).apply()

        fun bandLabel(context: Context, band: Band) = context.tr(when (band) {
            Band.GHZ_5 -> R.string.phone_wifi_band_5
            Band.GHZ_2_4 -> R.string.phone_wifi_band_2_4
            Band.AUTO -> R.string.phone_wifi_band_auto
        })

        private fun prefs(context: Context) = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)
        private const val KEY_BAND = "p2pBand"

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
        private const val GROUP_INFO_RETRY_MS = 1_000L
        private const val LOG_EVERY_FAILURES = 6
        private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        private const val LOWER = "abcdefghijkmnpqrstuvwxyz"
        private const val DIGITS = "23456789"
        private val random = SecureRandom()
        private fun randomString(n: Int, alphabet: String) = String(CharArray(n) { alphabet[random.nextInt(alphabet.length)] })
    }
}
