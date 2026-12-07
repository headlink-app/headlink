package headlink.protocol

/** Mensajes que el autoradio envía al teléfono por el canal de control, ya interpretados. */
public sealed interface CarMessage {
    public val packet: Packet

    public data class GetVersion(override val packet: Packet) : CarMessage
    public data class Heartbeat(override val packet: Packet) : CarMessage
    public data class ConfigCapture(override val packet: Packet, val config: ConfigCaptureRequest) : CarMessage
    public data class Screen(override val packet: Packet, val event: ScreenEvent) : CarMessage

    /** Comando aún no modelado; se conserva crudo para análisis. */
    public data class Unknown(override val packet: Packet) : CarMessage

    /** Comando conocido pero con cuerpo que no se pudo interpretar. */
    public data class Malformed(override val packet: Packet, val reason: String) : CarMessage

    public companion object {
        public fun parse(packet: Packet): CarMessage = try {
            when (packet.command) {
                Command.REQ_GET_VERSION -> GetVersion(packet)
                Command.REQ_HEARTBEAT -> Heartbeat(packet)
                Command.REQ_RV_CONFIG_CAPTURE -> ConfigCapture(packet, ConfigCaptureRequest.decode(packet.body))
                Command.REQ_SCREEN_EVENT -> Screen(packet, ScreenEvent.decode(packet.body))
                else -> Unknown(packet)
            }
        } catch (e: IllegalArgumentException) {
            Malformed(packet, e.message ?: "cuerpo inválido")
        }
    }
}
