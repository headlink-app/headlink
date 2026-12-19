package headlink.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import headlink.transport.wifi.CarDiscovery
import headlink.transport.wifi.LocalInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Enlace Wi‑Fi (hotspot del teléfono con el auto ya conectado): busca el auto en las interfaces locales,
 * lo saluda en `:10930` y espera a que se conecte de vuelta a 10922/10921/10920. Reintenta cada pocos
 * segundos mientras [isCarConnected] sea `false` (como `MDNSClient` de CarbitLink, que reintenta cada 2 s).
 *
 * Con [hotspotMode] ([WifiMode.HOTSPOT]) solo busca en el hotspot del teléfono, reconocido sin depender del nombre de
 * la interfaz ([CarDiscovery.hotspotsAmong]; en Xiaomi es `wlan2`): ahí barre la subred y acepta al radio. Fuera de
 * ese modo se comporta igual que siempre.
 */
class WifiCarLinker(
    private val context: Context,
    private val hotspotMode: Boolean = false,
    private val isCarConnected: () -> Boolean,
) : AutoCloseable {

    private val running = AtomicBoolean(true)
    private val multicastLock = context.applicationContext.getSystemService(WifiManager::class.java)
        ?.createMulticastLock("headlink-mdns")?.apply { setReferenceCounted(false) }

    private val thread = Thread(::loop, "wifi-linker").apply { isDaemon = true }
    private var lastLogged = ""

    fun start() = thread.start()

    override fun close() {
        running.set(false)
        if (hotspotMode) {
            CarDiscovery.phoneHotspots = emptyList()
            hotspot = HotspotState.Idle
        }
        thread.interrupt()
        quietly { multicastLock?.release() }
    }

    private fun loop() {
        while (running.get()) {
            try {
                if (!isCarConnected()) attempt()
                Thread.sleep(RETRY_MS)
            } catch (_: InterruptedException) {
                return
            } catch (e: Exception) {
                SessionLog.log("[wifi] error: ${e.message}")
            }
        }
    }

    /** Un intento de descubrimiento + saludo. */
    private fun attempt() {
        if (hotspotMode) return attemptHotspot()
        val ifaces = CarDiscovery.candidateInterfaces()
        val desc = ifaces.joinToString { "${it.name}=${it.address.hostAddress}/${it.prefixLength}" }
        if (ifaces.isEmpty()) return
        if (desc != lastLogged) {
            SessionLog.log("[wifi] buscando auto en: $desc")
            lastLogged = desc
        }
        multicastLock?.acquire()
        try {
            for (iface in ifaces) {
                if (!running.get() || isCarConnected()) return
                val car = CarDiscovery.find(iface, log = { SessionLog.log("[wifi] $it") }) ?: continue
                val ok = try {
                    CarDiscovery.hello(car, context.packageName, iface.address, log = { SessionLog.log("[wifi] $it") })
                } catch (e: Exception) {
                    SessionLog.log("[wifi] saludo a ${car.hostAddress} falló: ${e.message}")
                    false
                }
                if (ok) {
                    SessionLog.log("[wifi] auto ${car.hostAddress} aceptó; esperando que se conecte a 10922/10921/10920")
                    // Damos tiempo a que el auto se conecte antes de reintentar.
                    Thread.sleep(WAIT_AFTER_HELLO_MS)
                    return
                }
            }
        } finally {
            quietly { multicastLock?.release() }
        }
    }

    // --- Modo hotspot del teléfono ------------------------------------------------------------------

    /** Mensajes ya escritos en este estado del hotspot: el barrido se repite cada pocos segundos sin llenar el registro. */
    private val logged = HashSet<String>()

    private fun logOnce(message: String) {
        if (logged.add(message)) SessionLog.log("[hotspot] $message")
    }

    private fun attemptHotspot() {
        val found = CarDiscovery.hotspotsAmong(CarDiscovery.candidateInterfaces(), joinedInterfaces(context))
        CarDiscovery.phoneHotspots = found
        val desc = found.joinToString { "${it.name}=${it.address.hostAddress}/${it.prefixLength}" }
        if (desc != lastHotspot) {
            logged.clear()
            lastHotspot = desc
            SessionLog.log(
                if (found.isEmpty()) "[hotspot] hotspot del teléfono apagado: hay que encenderlo y conectar el radio a él"
                else "[hotspot] hotspot del teléfono encendido en $desc; buscando el radio"
            )
        }
        if (found.isEmpty()) {
            hotspot = HotspotState.Off
            return
        }
        if (hotspot !is HotspotState.Searching && hotspot !is HotspotState.Found) hotspot = HotspotState.Searching(found.first(), null)
        multicastLock?.acquire()
        try {
            for (iface in found) {
                if (!running.get() || isCarConnected()) return
                val car = CarDiscovery.find(iface, sweep = true, log = ::logOnce, onSweep = { devices ->
                    hotspot = HotspotState.Searching(iface, devices)
                    if (devices == 0) logOnce("barrido en ${iface.name}: ningún equipo conectado al hotspot")
                    else logOnce("barrido en ${iface.name}: $devices equipo(s) en el hotspot; ninguno escucha en :${CarDiscovery.HELLO_PORT}")
                }) ?: continue
                hotspot = HotspotState.Found(iface, car.hostAddress.orEmpty())
                val ok = try {
                    CarDiscovery.hello(car, context.packageName, iface.address, log = { SessionLog.log("[hotspot] $it") })
                } catch (e: Exception) {
                    SessionLog.log("[hotspot] saludo a ${car.hostAddress} falló: ${e.message}")
                    false
                }
                if (ok) {
                    SessionLog.log("[hotspot] radio ${car.hostAddress} aceptó; esperando que se conecte a 10922/10921/10920")
                    Thread.sleep(WAIT_AFTER_HELLO_MS)
                    return
                }
            }
        } finally {
            quietly { multicastLock?.release() }
        }
    }

    /** Último hotspot escrito en el registro (`null` = todavía ninguno, para que «apagado» también se escriba). */
    private var lastHotspot: String? = null

    /** Estado del modo hotspot, para la pantalla «Wi‑Fi con el auto». */
    sealed interface HotspotState {
        data object Idle : HotspotState
        data object Off : HotspotState
        /** Encendido; [devices] = equipos que contestaron en el último barrido (`null` antes del primero). */
        data class Searching(val iface: LocalInterface, val devices: Int?) : HotspotState
        data class Found(val iface: LocalInterface, val ip: String) : HotspotState
    }

    companion object {
        private const val RETRY_MS = 3_000L
        private const val WAIT_AFTER_HELLO_MS = 10_000L

        @Volatile var hotspot: HotspotState = HotspotState.Idle
            private set

        /**
         * Interfaces de las redes a las que **se unió** el teléfono (Wi‑Fi de casa, la red de otro equipo): tienen ruta por
         * defecto. Desde Android 15 el hotspot propio también figura como red (`swlan0` en Samsung), pero con la capacidad
         * `LOCAL_NETWORK` y sin ruta por defecto: esas no cuentan, así que el hotspot queda fuera de esta lista.
         */
        fun joinedInterfaces(context: Context): Set<String> {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptySet()
            @Suppress("DEPRECATION")
            return runCatching {
                cm.allNetworks.mapNotNull { n ->
                    val lp = cm.getLinkProperties(n) ?: return@mapNotNull null
                    val local = android.os.Build.VERSION.SDK_INT >= 35 &&
                        cm.getNetworkCapabilities(n)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK) == true
                    lp.interfaceName.takeIf { !local && lp.routes.any { it.isDefaultRoute } }
                }.toSet()
            }.getOrDefault(emptySet())
        }
    }
}
