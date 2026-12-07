package headlink.app

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.content.Intent
import android.annotation.TargetApi

/**
 * Android la enlaza cuando el Bluetooth del auto asociado ([CarBluetooth]) se conecta o se desconecta, aunque la app
 * esté cerrada (ADR 0008). Al conectarse arranca [MirrorService] en modo Wi‑Fi (levanta la red propia para el
 * radio); al desconectarse le avisa para que se detenga tras un margen, por si el Bluetooth solo parpadeó.
 *
 * Según la versión de Android llega uno u otro callback (o varios): por eso solo se actúa al cambiar de estado.
 */
@TargetApi(31)
class CarPresenceService : CompanionDeviceService() {

    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        when (event.event) {
            DevicePresenceEvent.EVENT_BT_CONNECTED, DevicePresenceEvent.EVENT_BLE_APPEARED -> present(true)
            DevicePresenceEvent.EVENT_BT_DISCONNECTED, DevicePresenceEvent.EVENT_BLE_DISAPPEARED -> present(false)
        }
    }

    override fun onDeviceAppeared(associationInfo: AssociationInfo) = present(true)
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) = present(false)

    @Deprecated("API 31-32")
    override fun onDeviceAppeared(address: String) = present(true)
    @Deprecated("API 31-32")
    override fun onDeviceDisappeared(address: String) = present(false)

    private fun present(now: Boolean) {
        SessionLog.init(this)
        if (now == lastPresent) return
        lastPresent = now
        if (now) {
            SessionLog.log("Bluetooth del auto conectado: arrancando")
            val running = MirrorService.instance
            if (running != null) running.onCarBluetooth(true)
            else startForegroundService(Intent(this, MirrorService::class.java))
        } else {
            SessionLog.log("Bluetooth del auto desconectado")
            MirrorService.instance?.onCarBluetooth(false)
        }
    }

    private companion object {
        @Volatile var lastPresent: Boolean? = null
    }
}
