package headlink.app

import android.content.Context
import android.net.wifi.WifiManager
import headlink.transport.wifi.CarDiscovery
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Enlace Wi‑Fi (hotspot del teléfono con el auto ya conectado): busca el auto en las interfaces locales,
 * lo saluda en `:10930` y espera a que se conecte de vuelta a 10922/10921/10920. Reintenta cada pocos
 * segundos mientras [isCarConnected] sea `false` (como `MDNSClient` de CarbitLink, que reintenta cada 2 s).
 */
class WifiCarLinker(
    private val context: Context,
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

    private companion object {
        const val RETRY_MS = 3_000L
        const val WAIT_AFTER_HELLO_MS = 10_000L
    }
}
