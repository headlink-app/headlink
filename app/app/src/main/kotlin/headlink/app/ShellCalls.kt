package headlink.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Manos libres del auto o del teléfono (ADR 0021), del lado de Shizuku: lo mismo que el interruptor «Llamadas» del
 * dispositivo en los ajustes de Bluetooth, más el altavoz del teléfono para la voz. Usa APIs ocultas con los permisos
 * del shell (`BLUETOOTH_PRIVILEGED`, `MODIFY_AUDIO_ROUTING`). El audio de la música (A2DP) no se toca.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "MissingPermission", "NewApi")
class ShellCalls(private val context: Context) {
    /** Auto al que se le quitaron las llamadas, para devolvérselas en [release]. */
    private var blocked: String? = null
    private var speaker = false

    private val adapter: BluetoothAdapter? by lazy {
        // En un proceso `app_process` nadie registra el servicio de Bluetooth; si ya estuviera, esto lanza y no importa.
        runCatching {
            val manager = Class.forName("android.os.BluetoothServiceManager")
            Class.forName("android.bluetooth.BluetoothFrameworkInitializer").getMethod("setBluetoothServiceManager", manager)
                .invoke(null, manager.getConstructor().newInstance())
        }
        BluetoothManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context).adapter
    }

    private var headset: BluetoothHeadset? = null

    private fun headset(): BluetoothHeadset? {
        headset?.let { return it }
        val ready = CountDownLatch(1)
        adapter?.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                headset = proxy as BluetoothHeadset
                ready.countDown()
            }
            override fun onServiceDisconnected(profile: Int) { headset = null }
        }, BluetoothProfile.HEADSET)
        ready.await(PROXY_WAIT_MS, TimeUnit.MILLISECONDS)
        return headset
    }

    private fun isConnected(device: BluetoothDevice) = BluetoothDevice::class.java.getMethod("isConnected").invoke(device) as Boolean

    /** El auto: [address] si se conoce; si no, el equipo conectado que se anuncia como manos libres o audio de auto. */
    private fun car(address: String): BluetoothDevice? =
        if (address.isNotEmpty()) adapter?.getRemoteDevice(address)
        else adapter?.bondedDevices.orEmpty().firstOrNull { it.bluetoothClass?.deviceClass in CAR_CLASSES && isConnected(it) }

    /**
     * Quita ([onCar] = false) o devuelve las llamadas al auto. Quitarlas solo se hace con el auto conectado. Devuelve su
     * dirección, "" si no está o null si falló.
     */
    @Synchronized
    fun setCarCalls(address: String, onCar: Boolean): String? = try {
        val device = car(address)
        when {
            device == null || (!onCar && !isConnected(device)) -> ""
            else -> {
                val done = BluetoothHeadset::class.java.getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.javaPrimitiveType)
                    .invoke(headset() ?: error("sin perfil de llamadas"), device, if (onCar) POLICY_ALLOWED else POLICY_FORBIDDEN) as Boolean
                if (done) blocked = device.address.takeIf { !onCar }
                device.address.takeIf { done }
            }
        }
    } catch (e: Throwable) {
        Log.w(TAG, "no se pudieron cambiar las llamadas del auto", e)
        null
    }

    /** Manda la voz de las llamadas al altavoz del teléfono, solo si el auto [address] sigue conectado; o lo deshace. */
    @Synchronized
    fun setSpeaker(address: String, on: Boolean): Boolean = try {
        if (on && car(address)?.let(::isConnected) != true) false
        else if (!on && !speaker) true
        else {
            val audio = AudioManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context)
            val voice = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
            val strategies = AudioManager::class.java.getMethod("getAudioProductStrategies").invoke(null) as List<*>
            val strategy = strategies.filterNotNull().first {
                it.javaClass.getMethod("supportsAudioAttributes", AudioAttributes::class.java).invoke(it, voice) as Boolean
            }
            val done = if (on) {
                val attributes = Class.forName("android.media.AudioDeviceAttributes")
                val out = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).first { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                AudioManager::class.java.getMethod("setPreferredDeviceForStrategy", strategy.javaClass, attributes)
                    .invoke(audio, strategy, attributes.getConstructor(AudioDeviceInfo::class.java).newInstance(out)) as Boolean
            } else {
                AudioManager::class.java.getMethod("removePreferredDeviceForStrategy", strategy.javaClass).invoke(audio, strategy) as Boolean
            }
            if (done) speaker = on
            done
        }
    } catch (e: Throwable) {
        Log.w(TAG, "no se pudo cambiar el altavoz de las llamadas", e)
        false
    }

    /** Al terminar el servicio (también si la app se cierra de golpe), todo queda como en los ajustes del teléfono. */
    fun release() {
        setSpeaker("", false)
        blocked?.let { setCarCalls(it, true) }
    }

    private companion object {
        const val TAG = "headlink-apps"
        const val PROXY_WAIT_MS = 3_000L
        /** `BluetoothProfile.CONNECTION_POLICY_*`. */
        const val POLICY_FORBIDDEN = 0
        const val POLICY_ALLOWED = 100
        /** `BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE` y `AUDIO_VIDEO_CAR_AUDIO`. */
        val CAR_CLASSES = setOf(0x0408, 0x0420)
    }
}
