package headlink.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import headlink.transport.wifi.CarDiscovery
import headlink.transport.wifi.LocalInterface
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder

/**
 * Modo «red del radio»: algunos radios crean su propia red Wi‑Fi y es el **teléfono** el que se une (al revés que la
 * red propia de [CarWifiNetwork], donde el radio se une al teléfono). Es lo que hace CarbitLink cuando el radio
 * muestra un código QR con la red: el teléfono se une con `WifiNetworkSpecifier` (sin internet, así los datos
 * móviles siguen), saluda al radio en `:10930` y el radio se conecta de vuelta a 10922/10921/10920 como siempre.
 *
 * La IP del radio sale del código QR, de la puerta de enlace de la red (el radio es el punto de acceso) o, si nada
 * responde, de mDNS y un barrido de la subred. Los sockets se atan a esta red con [Network.bindSocket]: no es la red
 * por defecto del teléfono. La primera vez Android pide permiso en el teléfono para unirse; después lo recuerda.
 */
class CarApLink(
    private val context: Context,
    private val isCarConnected: () -> Boolean,
) : AutoCloseable {

    data class CarAp(val ssid: String, val passphrase: String, val ip: String? = null)

    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    @Volatile private var network: Network? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var thread: Thread? = null
    private var retryMs = FIRST_RETRY_MS
    private val retry = Runnable { if (!closed) request() }

    fun start() {
        val ap = saved(context)
        when {
            ap == null -> SessionLog.log("[radio] Modo red del radio sin red configurada: falta el nombre y la clave en el teléfono")
            Build.VERSION.SDK_INT < 29 -> SessionLog.log("[radio] Unirse a la red del radio requiere Android 10+")
            else -> request()
        }
    }

    private fun request() {
        if (Build.VERSION.SDK_INT < 29) return
        val ap = saved(context) ?: return
        if (!wifiEnabled()) {
            SessionLog.log("[radio] El Wi‑Fi del teléfono está apagado: hay que encenderlo para unirse a \"${ap.ssid}\"")
            schedule()
            return
        }
        val spec = WifiNetworkSpecifier.Builder().setSsid(ap.ssid).apply {
            if (ap.passphrase.isNotEmpty()) setWpa2Passphrase(ap.passphrase)
        }.build()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                if (callback !== this) return
                retryMs = FIRST_RETRY_MS
                network = n
                failed = null
                setApproved(context, ap.ssid)
                joined(n, ap)
            }

            override fun onLost(n: Network) {
                if (callback !== this) return
                SessionLog.log("[radio] Se perdió la red \"${ap.ssid}\"; se vuelve a buscar")
                left()
                release()
                schedule()
            }

            override fun onUnavailable() {
                if (callback !== this) return
                callback = null
                // Sin aprobación previa, cada pedido abre el diálogo «buscando dispositivos» del sistema: no se
                // reintenta solo (volvía cada 15 s con una red de prueba que no existía, 2026-12-17). Con la red ya
                // aprobada, Android se une sin preguntar y se reintenta en segundo plano.
                if (approved(context) != ap.ssid) {
                    failed = ap.ssid
                    SessionLog.log("[radio] No se pudo unir a \"${ap.ssid}\" (¿radio apagado o lejos, clave incorrecta o " +
                        "permiso rechazado?); no se reintenta hasta tocar «Guardar y conectar» o volver a abrir Headlink")
                    return
                }
                SessionLog.log("[radio] No se encontró \"${ap.ssid}\" (¿radio apagado o lejos?); reintento en ${retryMs / 1000} s")
                schedule()
            }
        }
        release()
        callback = cb
        failed = null
        SessionLog.log("[radio] Buscando la red del radio \"${ap.ssid}\"")
        try {
            cm.requestNetwork(req, cb)
        } catch (e: Exception) {
            SessionLog.log("[radio] No se pudo pedir la red: ${e.message}")
            callback = null
            schedule()
        }
    }

    /** Reintento con espera creciente: si el usuario rechazó el permiso, no se le pregunta a cada rato. */
    private fun schedule() {
        if (closed) return
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, retryMs)
        retryMs = (retryMs * 2).coerceAtMost(MAX_RETRY_MS)
    }

    private fun joined(n: Network, ap: CarAp) {
        val lp = cm.getLinkProperties(n)
        val local = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }
        val gateway = lp?.let(::gatewayOf)
        val iface = if (lp?.interfaceName != null && local != null)
            LocalInterface(lp.interfaceName!!, local.address as Inet4Address, local.prefixLength) else null
        CarDiscovery.carNetwork = iface
        SessionLog.log("[radio] Unido a la red del radio \"${ap.ssid}\": ${iface?.name ?: "?"} " +
            "${iface?.address?.hostAddress ?: "sin IPv4"}/${iface?.prefixLength ?: 0}, puerta de enlace ${gateway?.hostAddress ?: "?"}")
        if (iface == null) return
        thread?.interrupt()
        thread = Thread({ helloLoop(n, iface, ap, gateway) }, "car-ap-link").apply { isDaemon = true; start() }
    }

    private fun left() {
        network = null
        CarDiscovery.carNetwork = null
        thread?.interrupt()
        thread = null
    }

    /** Mientras la red siga y el auto no esté conectado: busca la IP del radio y lo saluda. */
    private fun helloLoop(n: Network, iface: LocalInterface, ap: CarAp, gateway: InetAddress?) {
        val bind: (java.net.Socket) -> Unit = { n.bindSocket(it) }
        val known = listOfNotNull(ap.ip?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }, gateway).distinct()
        var lastSweep = 0L
        while (!closed && network == n) {
            try {
                if (!isCarConnected()) {
                    var car = known.firstOrNull { CarDiscovery.listening(it, iface.address, prepare = bind) }
                    if (car == null && System.currentTimeMillis() - lastSweep > SWEEP_EVERY_MS) {
                        lastSweep = System.currentTimeMillis()
                        car = CarDiscovery.find(iface, sweep = true, prepare = bind, log = { SessionLog.log("[radio] $it") })
                    }
                    if (car != null) {
                        val ok = CarDiscovery.hello(car, context.packageName, iface.address, prepare = bind,
                            log = { SessionLog.log("[radio] $it") })
                        if (ok) {
                            SessionLog.log("[radio] El radio ${car.hostAddress} aceptó; esperando que se conecte a 10922/10921/10920")
                            Thread.sleep(WAIT_AFTER_HELLO_MS)
                            continue
                        }
                    }
                }
                Thread.sleep(RETRY_HELLO_MS)
            } catch (_: InterruptedException) {
                return
            } catch (e: Exception) {
                SessionLog.log("[radio] error: ${e.message}")
                runCatching { Thread.sleep(RETRY_HELLO_MS) }.onFailure { return }
            }
        }
    }

    private fun gatewayOf(lp: LinkProperties): InetAddress? =
        lp.routes.mapNotNull { it.gateway }.firstOrNull { it is Inet4Address && !it.isAnyLocalAddress }
            ?: if (Build.VERSION.SDK_INT >= 30) (lp.dhcpServerAddress as? Inet4Address) else null

    private fun wifiEnabled() =
        runCatching { context.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled }.getOrNull() != false

    private fun release() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
    }

    override fun close() {
        closed = true
        failed = null
        handler.removeCallbacks(retry)
        left()
        release()
    }

    companion object {
        private const val FIRST_RETRY_MS = 15_000L
        private const val MAX_RETRY_MS = 120_000L
        private const val RETRY_HELLO_MS = 3_000L
        private const val WAIT_AFTER_HELLO_MS = 10_000L
        private const val SWEEP_EVERY_MS = 30_000L

        /** Red que no se pudo unir y no se reintenta sola (ver `onUnavailable`), para mostrarlo en el teléfono. */
        @Volatile var failed: String? = null
            private set

        /** Última red a la que Android dejó unirse: con ella los reintentos no abren el diálogo del sistema. */
        fun approved(context: Context): String? = prefs(context).getString(KEY_APPROVED, null)

        private fun setApproved(context: Context, ssid: String) = prefs(context).edit().putString(KEY_APPROVED, ssid).apply()

        /** Largo máximo de un SSID en bytes. */
        const val MAX_SSID = 32

        private fun prefs(context: Context) = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)

        /** ¿Quién crea la red? `true` = el radio (el teléfono se une); `false` = el teléfono ([CarWifiNetwork]). */
        fun enabled(context: Context) = prefs(context).getString(KEY_MODE, null) == MODE_CAR

        fun setEnabled(context: Context, on: Boolean) =
            prefs(context).edit().putString(KEY_MODE, if (on) MODE_CAR else MODE_PHONE).apply()

        fun saved(context: Context): CarAp? {
            val p = prefs(context)
            val ssid = p.getString(KEY_SSID, null)?.takeIf { it.isNotEmpty() } ?: return null
            return CarAp(ssid, p.getString(KEY_PASS, "").orEmpty(), p.getString(KEY_IP, null)?.takeIf { it.isNotEmpty() })
        }

        fun save(context: Context, ap: CarAp) = prefs(context).edit()
            .putString(KEY_SSID, ap.ssid)
            .putString(KEY_PASS, ap.passphrase)
            .putString(KEY_IP, ap.ip.orEmpty())
            .apply()

        /** Motivo por el que no sirve, o `null` si se puede usar. Clave vacía = red abierta. */
        fun validate(context: Context, ap: CarAp): String? = when {
            ap.ssid.isBlank() -> context.tr(R.string.phone_wifi_err_name_empty)
            ap.ssid.toByteArray().size > MAX_SSID -> context.tr(R.string.phone_wifi_err_name_long, MAX_SSID)
            ap.passphrase.isNotEmpty() && ap.passphrase.length !in CarWifiNetwork.PASS_LENGTH ->
                context.tr(R.string.phone_wifi_err_pass_length, CarWifiNetwork.PASS_LENGTH.first, CarWifiNetwork.PASS_LENGTH.last)
            ap.passphrase.any { it.code !in 0x20..0x7e } -> context.tr(R.string.phone_wifi_err_pass_chars)
            else -> null
        }

        /**
         * Lee el texto de un código QR con la red del radio, o `null` si no trae un nombre de red. Acepta el formato
         * estándar de Wi‑Fi (`WIFI:T:WPA;S:nombre;P:clave;;`) y un enlace con `ssid`, `pwd` e `ip` en la consulta
         * (como el que muestran los radios CarbitLink).
         */
        fun parseQr(text: String): CarAp? {
            val t = text.trim()
            if (t.startsWith("WIFI:", ignoreCase = true)) {
                val fields = splitWifiQr(t.substring(5))
                val ssid = fields["S"]?.takeIf { it.isNotEmpty() } ?: return null
                return CarAp(ssid, fields["P"].orEmpty())
            }
            val query = runCatching { URI(t).rawQuery }.getOrNull() ?: return null
            val params = query.split('&').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i) to runCatching { URLDecoder.decode(part.substring(i + 1), "UTF-8") }.getOrNull()
            }.filter { it.second != null }.associate { it.first to it.second!! }
            val ssid = params["ssid"]?.takeIf { it.isNotEmpty() } ?: return null
            return CarAp(ssid, params["pwd"].orEmpty(), params["ip"]?.takeIf { it.isNotEmpty() })
        }

        /** Campos `K:valor;` del QR de Wi‑Fi, con los escapes `\;` `\,` `\:` `\\`. */
        private fun splitWifiQr(body: String): Map<String, String> {
            val out = mutableMapOf<String, String>()
            val cur = StringBuilder()
            var i = 0
            fun flush() {
                val f = cur.toString()
                val c = f.indexOf(':')
                if (c > 0) out.putIfAbsent(f.substring(0, c).uppercase(), f.substring(c + 1))
                cur.clear()
            }
            while (i < body.length) {
                val ch = body[i]
                when {
                    ch == '\\' && i + 1 < body.length -> { cur.append(body[i + 1]); i++ }
                    ch == ';' -> flush()
                    else -> cur.append(ch)
                }
                i++
            }
            flush()
            return out
        }

        private const val KEY_MODE = "wifiMode"
        private const val KEY_SSID = "carApSsid"
        private const val KEY_PASS = "carApPass"
        private const val KEY_IP = "carApIp"
        private const val KEY_APPROVED = "carApApproved"
        private const val MODE_CAR = "car"
        private const val MODE_PHONE = "phone"
    }
}
