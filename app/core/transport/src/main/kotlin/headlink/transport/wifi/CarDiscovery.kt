package headlink.transport.wifi

import headlink.protocol.EcpCommand
import headlink.protocol.EcpPacket
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Interfaz local candidata (p. ej. `swlan0` del hotspot) con su IPv4 y prefijo. */
public data class LocalInterface(val name: String, val address: Inet4Address, val prefixLength: Int)

/**
 * Descubrimiento del autoradio en Wi‑Fi y saludo, como `MDNSClient` (`sdk_communication/C29110t`) de CarbitLink:
 *
 * 1. El auto anuncia `_EasyConn._tcp.local.` (nombre `EC_MIRROR_<id>`, puerto 10930).
 * 2. El teléfono se conecta a `<auto>:10930` y envía `WIFI_HELLO` (0x70000010) con
 *    `{"phoneType":"Android","packageName":…}`; el auto responde `{"status":"true"}`.
 * 3. El auto se conecta de vuelta al teléfono en 10922/10921/10920.
 */
public object CarDiscovery {
    public const val SERVICE_TYPE: String = "_EasyConn._tcp.local."
    public const val HELLO_PORT: Int = 10930

    /** Mismas exclusiones que CarbitLink (`C29110t.m55351E`): datos móviles, USB, túneles, loopback. */
    private val EXCLUDED = listOf("oem", "nm_", "qcom_", "dummy", "lo", "ifb", "sit", "usb", "tunl", "bond", "ccmni", "rmnet")

    public fun candidateInterfaces(): List<LocalInterface> {
        val result = mutableListOf<LocalInterface>()
        val all = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (e: IOException) {
            emptyList()
        }
        for (nif in all) {
            val name = nif.name ?: continue
            if (!nif.isUp || EXCLUDED.any { name.startsWith(it, ignoreCase = true) }) continue
            for (ia in nif.interfaceAddresses) {
                val addr = ia.address as? Inet4Address ?: continue
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress) continue
                result += LocalInterface(name, addr, ia.networkPrefixLength.toInt())
            }
        }
        // Primero la del hotspot (swlan/ap/softap), luego el resto (wlan, p2p…).
        return result.sortedBy { if (isHotspot(it)) 0 else 1 }
    }

    /**
     * Red creada por el radio a la que se unió el teléfono (modo «red del radio»): su subred se acepta igual que la
     * del hotspot propio. `null` si el teléfono no está unido a ninguna.
     */
    @Volatile public var carNetwork: LocalInterface? = null

    /**
     * Hotspot del propio teléfono encontrado por [hotspotsAmong] (modo «hotspot del teléfono»). Sirve cuando el
     * fabricante le pone a la interfaz un nombre que [isHotspot] no reconoce (en Xiaomi, `wlan2`). Vacío en los
     * demás modos, que siguen igual que antes.
     */
    @Volatile public var phoneHotspots: List<LocalInterface> = emptyList()

    /**
     * Interfaces de [ifaces] que son el hotspot del teléfono: Wi‑Fi (`wlan*`, `swlan*`, `ap*`, `*softap*`), con IPv4,
     * y que **no** son el enlace de una red a la que se unió el teléfono ([networkInterfaces]: redes de
     * `ConnectivityManager` con ruta por defecto y sin `LOCAL_NETWORK`). El Wi‑Fi de casa o la red del radio tienen
     * ruta por defecto; el hotspot propio no (desde Android 15 figura como red `LOCAL_NETWORK`).
     * Wi‑Fi Direct (`p2p*`) queda fuera: tiene su propio modo.
     */
    public fun hotspotsAmong(ifaces: List<LocalInterface>, networkInterfaces: Set<String>): List<LocalInterface> =
        ifaces.filter { iface ->
            val n = iface.name.lowercase()
            (n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("ap") || n.contains("softap")) &&
                iface.name !in networkInterfaces
        }

    /**
     * ¿[address] es loopback (túnel USB), está en la subred del hotspot del propio teléfono o en la de la red del
     * radio a la que se unió ([carNetwork])?
     */
    public fun isTrustedPeer(address: InetAddress): Boolean {
        if (address.isLoopbackAddress) return true
        val ip = (address as? Inet4Address)?.address?.toInt() ?: return false
        return (candidateInterfaces().filter(::isHotspot) + listOfNotNull(carNetwork) + phoneHotspots).any { iface ->
            val mask = if (iface.prefixLength == 0) 0 else -1 shl (32 - iface.prefixLength)
            (ip and mask) == (iface.address.address.toInt() and mask)
        }
    }

    private fun ByteArray.toInt(): Int = fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }

    /**
     * Red creada por el propio teléfono: hotspot (en Samsung `swlan0`) o grupo Wi‑Fi Direct donde somos el
     * punto de acceso (`p2p-wlan0-N`, `p2p0`). En estas redes se permite barrer y aceptar al auto.
     */
    public fun isHotspot(iface: LocalInterface): Boolean =
        iface.name.startsWith("swlan") || iface.name.startsWith("ap") || iface.name.contains("softap") ||
            iface.name.startsWith("p2p") || phoneHotspots.any { it.name == iface.name }

    /**
     * Busca el auto en [iface]: consulta mDNS (respuesta unicast) y, si nadie responde en [mdnsTimeoutMs],
     * barre el puerto [HELLO_PORT] en la subred. El barrido solo se hace en la red del hotspot del propio
     * teléfono o en la del radio ([sweep]; nunca en redes ajenas, p. ej. el Wi‑Fi de casa) y con prefijos /22 o
     * más chicos. [prepare] se aplica a cada socket antes de conectar (en Android, atarlo a la red del radio).
     */
    public fun find(
        iface: LocalInterface,
        mdnsTimeoutMs: Int = 3_000,
        sweep: Boolean = isHotspot(iface),
        prepare: (Socket) -> Unit = {},
        log: (String) -> Unit = {},
        onSweep: (devices: Int) -> Unit = {},
    ): InetAddress? {
        mdnsQuery(iface, mdnsTimeoutMs, log)?.let { return it }
        if (!sweep) return null
        log("mDNS sin respuesta en ${iface.name}; barriendo :$HELLO_PORT en ${iface.address.hostAddress}/${iface.prefixLength}")
        return scanSubnet(iface, prepare, log, onSweep)
    }

    /** ¿Responde algo en `[car]:10930`? Para probar una IP conocida (la del código QR o la puerta de enlace). */
    public fun listening(car: InetAddress, local: InetAddress? = null, timeoutMs: Int = 1_500, prepare: (Socket) -> Unit = {}): Boolean =
        try {
            Socket().use { s ->
                prepare(s)
                if (local != null) s.bind(InetSocketAddress(local, 0))
                s.connect(InetSocketAddress(car, HELLO_PORT), timeoutMs)
                true
            }
        } catch (_: IOException) {
            false
        }

    /**
     * Saluda al auto. Devuelve `true` si respondió `status=true`. [prepare] se aplica al socket antes de conectar
     * (en Android, atarlo a la red del radio cuando no es la red por defecto del teléfono).
     */
    public fun hello(
        car: InetAddress,
        packageName: String,
        local: InetAddress? = null,
        timeoutMs: Int = 3_000,
        prepare: (Socket) -> Unit = {},
        log: (String) -> Unit = {},
    ): Boolean {
        Socket().use { socket ->
            prepare(socket)
            if (local != null) socket.bind(InetSocketAddress(local, 0))
            socket.connect(InetSocketAddress(car, HELLO_PORT), timeoutMs)
            socket.soTimeout = timeoutMs
            val json = "{\"phoneType\":\"Android\",\"packageName\":\"$packageName\"}"
            EcpPacket.write(socket.getOutputStream(), EcpPacket.json(EcpCommand.WIFI_HELLO, json))
            val reply = EcpPacket.read(socket.getInputStream())
            log("Saludo a ${car.hostAddress}:$HELLO_PORT → $reply")
            return reply != null && reply.cmd == EcpCommand.WIFI_HELLO + 1 &&
                Regex("\"status\"\\s*:\\s*\"?true\"?", RegexOption.IGNORE_CASE).containsMatchIn(reply.bodyText)
        }
    }

    // --- mDNS mínimo -------------------------------------------------------------------------------

    private fun mdnsQuery(iface: LocalInterface, timeoutMs: Int, log: (String) -> Unit): InetAddress? {
        val nif = NetworkInterface.getByInetAddress(iface.address) ?: return null
        return try {
            MulticastSocket(InetSocketAddress(iface.address, 0)).use { socket ->
                socket.networkInterface = nif
                socket.timeToLive = 255
                socket.soTimeout = 500
                val query = buildPtrQuery(SERVICE_TYPE)
                val group = InetAddress.getByName("224.0.0.251")
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(9000)
                var nextSend = 0L
                while (System.currentTimeMillis() < deadline) {
                    if (System.currentTimeMillis() >= nextSend) {
                        socket.send(DatagramPacket(query, query.size, group, 5353))
                        nextSend = System.currentTimeMillis() + 1_000
                    }
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val text = String(packet.data, 0, packet.length, Charsets.ISO_8859_1)
                    if (text.contains("_EasyConn", ignoreCase = true) && packet.address != iface.address) {
                        log("mDNS: respuesta de ${packet.address.hostAddress} en ${iface.name}")
                        return packet.address
                    }
                }
                null
            }
        } catch (e: IOException) {
            log("mDNS falló en ${iface.name}: ${e.message}")
            null
        }
    }

    /** Consulta DNS con una pregunta PTR y el bit QU (respuesta unicast a nuestro puerto). */
    internal fun buildPtrQuery(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0)) // id=0, flags=0, 1 pregunta
        name.trimEnd('.').split('.').forEach { label ->
            val bytes = label.toByteArray(Charsets.UTF_8)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.write(byteArrayOf(0, 12, 0x80.toByte(), 1)) // tipo PTR, clase IN con bit QU
        return out.toByteArray()
    }

    // --- Barrido de subred -------------------------------------------------------------------------

    /**
     * Barre `:`[HELLO_PORT] en la subred de [iface]. Si nadie escucha, [onSweep] recibe cuántos equipos contestaron
     * algo (conexión rechazada): así se distingue «no hay nadie en la red» de «hay equipos pero ninguno escucha en 10930».
     */
    private fun scanSubnet(
        iface: LocalInterface,
        prepare: (Socket) -> Unit,
        log: (String) -> Unit,
        onSweep: (devices: Int) -> Unit,
    ): InetAddress? {
        if (iface.prefixLength < 22 || iface.prefixLength > 30) {
            log("Subred /${iface.prefixLength} fuera de rango para barrer")
            return null
        }
        val base = iface.address.address.toInt()
        val mask = -1 shl (32 - iface.prefixLength)
        val network = base and mask
        val hosts = (1 until (1 shl (32 - iface.prefixLength)) - 1).map { network or it }.filter { it != base }
        val found = AtomicReference<InetAddress?>(null)
        val devices = java.util.concurrent.atomic.AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(64)
        hosts.forEach { ip ->
            pool.execute {
                if (found.get() != null) return@execute
                val addr = InetAddress.getByAddress(byteArrayOf((ip ushr 24).toByte(), (ip ushr 16).toByte(), (ip ushr 8).toByte(), ip.toByte()))
                try {
                    Socket().use { s ->
                        prepare(s)
                        s.bind(InetSocketAddress(iface.address, 0))
                        s.connect(InetSocketAddress(addr, HELLO_PORT), 400)
                        found.compareAndSet(null, addr)
                        devices.incrementAndGet()
                    }
                } catch (e: java.net.ConnectException) {
                    // Rechazada al momento: hay un equipo en esa IP, pero no escucha en 10930.
                    if (e.message?.contains("refused", ignoreCase = true) == true) devices.incrementAndGet()
                } catch (_: IOException) {
                }
            }
        }
        pool.shutdown()
        pool.awaitTermination(30, TimeUnit.SECONDS)
        found.get()?.let { log("Barrido: ${it.hostAddress} tiene :$HELLO_PORT abierto") } ?: onSweep(devices.get())
        return found.get()
    }
}
