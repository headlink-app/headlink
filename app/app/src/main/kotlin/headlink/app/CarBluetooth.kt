package headlink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build

/**
 * Arranque automático al encender el auto (ADR 0008): la app se asocia una vez con el Bluetooth del autoradio usando
 * [CompanionDeviceManager] (API pública; el usuario elige el auto en un diálogo del sistema) y le pide a Android que
 * le avise cuando ese Bluetooth se conecte o desconecte. El aviso llega a [CarPresenceService] aunque la app esté
 * cerrada, y la asociación le permite iniciar [MirrorService] desde segundo plano.
 *
 * La observación de presencia existe desde Android 12 (API 31); en versiones anteriores solo se informa.
 */
object CarBluetooth {

    const val REQUEST_ASSOCIATE = 77

    val supported get() = Build.VERSION.SDK_INT >= 31

    private fun cdm(context: Context): CompanionDeviceManager? =
        context.getSystemService(CompanionDeviceManager::class.java)

    /** Un dispositivo Bluetooth emparejado: [label] es el nombre que se ve en Ajustes (el que le puso el usuario). */
    data class Paired(val label: String, val address: String)

    /** Permiso para leer los emparejados (desde Android 12 hace falta pedirlo). */
    fun canListPaired(context: Context) = Build.VERSION.SDK_INT < 31 ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /**
     * Dispositivos emparejados con el nombre que muestra Ajustes (alias del usuario, si lo puso). Primero los de audio
     * (autoradios, parlantes), que es donde está el auto.
     *
     * El diálogo del sistema de [CompanionDeviceManager] lista lo que detecta cerca con el nombre técnico de cada
     * equipo (p. ej. un rastreador GPS «FMB920_…»), sin los alias y mezclado con todo lo del alrededor: por eso se
     * elige aquí y el sistema solo pide confirmar ese dispositivo.
     */
    @SuppressLint("MissingPermission") // comprobado con canListPaired
    fun paired(context: Context): List<Paired> {
        if (!canListPaired(context)) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        return runCatching {
            adapter.bondedDevices.orEmpty()
                .sortedWith(compareBy({ it.bluetoothClass?.majorDeviceClass != BluetoothClass.Device.Major.AUDIO_VIDEO }, { label(it) }))
                .map { Paired(label(it), it.address) }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    private fun label(device: android.bluetooth.BluetoothDevice): String =
        (if (Build.VERSION.SDK_INT >= 30) device.alias else null) ?: device.name ?: device.address

    /** Pide al sistema asociar la app con el dispositivo emparejado [address]: el diálogo solo pide confirmarlo. */
    fun associate(activity: Activity, address: String) {
        val cdm = cdm(activity) ?: return SessionLog.log("Este teléfono no ofrece CompanionDeviceManager")
        // Sin perfil de dispositivo: los perfiles de proyección para autos son solo para apps del sistema.
        val request = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address).build())
            .setSingleDevice(true)
            .build()
        val callback = object : CompanionDeviceManager.Callback() {
            @Deprecated("Desde API 33 el sistema llama a onAssociationPending, que por defecto delega aquí")
            override fun onDeviceFound(chooserLauncher: IntentSender) {
                activity.startIntentSenderForResult(chooserLauncher, REQUEST_ASSOCIATE, null, 0, 0, 0)
            }

            override fun onFailure(error: CharSequence?) {
                SessionLog.log("Vinculación con el auto cancelada o fallida: $error")
            }
        }
        if (Build.VERSION.SDK_INT >= 33) cdm.associate(request, activity.mainExecutor, callback)
        else @Suppress("DEPRECATION") cdm.associate(request, callback, null)
    }

    /** Pide los avisos de presencia de cada asociación (idempotente; se repite en cada arranque por si acaso). */
    fun observeAll(context: Context) {
        if (!supported) return
        val cdm = cdm(context) ?: return
        quietly {
            if (Build.VERSION.SDK_INT >= 36) {
                cdm.myAssociations.forEach { info ->
                    cdm.startObservingDevicePresence(
                        ObservingDevicePresenceRequest.Builder().setAssociationId(info.id).build(),
                    )
                }
            } else {
                @Suppress("DEPRECATION")
                addresses(cdm).forEach { cdm.startObservingDevicePresence(it) }
            }
        }
    }

    /** Nombre del auto asociado (el de Ajustes si se puede leer; si no, el que guardó el sistema o la MAC), o null. */
    fun associated(context: Context): String? {
        val cdm = cdm(context) ?: return null
        val address = addresses(cdm).firstOrNull() ?: return null
        paired(context).firstOrNull { it.address.equals(address, ignoreCase = true) }?.let { return it.label }
        return if (Build.VERSION.SDK_INT >= 33) cdm.myAssociations.firstOrNull()?.displayName?.toString() ?: address else address
    }

    /** Dirección del auto asociado, o null si no se vinculó ninguno. */
    fun carAddress(context: Context): String? = cdm(context)?.let(::addresses)?.firstOrNull()?.uppercase()

    /** Quita la asociación: deja de arrancar sola. */
    fun forget(context: Context) {
        val cdm = cdm(context) ?: return
        quietly {
            if (Build.VERSION.SDK_INT >= 33) cdm.myAssociations.forEach { cdm.disassociate(it.id) }
            else addresses(cdm).forEach { @Suppress("DEPRECATION") cdm.disassociate(it) }
        }
        SessionLog.log("Auto desvinculado: la app ya no arranca sola")
    }

    @Suppress("DEPRECATION")
    private fun addresses(cdm: CompanionDeviceManager): List<String> =
        if (Build.VERSION.SDK_INT >= 33) cdm.myAssociations.mapNotNull { it.deviceMacAddress?.toString() }
        else cdm.associations
}
