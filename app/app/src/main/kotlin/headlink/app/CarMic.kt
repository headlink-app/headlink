package headlink.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Anota en el registro, con la marca `[micrófono]`, qué micrófono usa cualquier app (llamadas, asistentes, voz): el del
 * teléfono o el del auto (por el Bluetooth de llamadas). Solo se guarda por dónde va; nunca se graba nada.
 */
class CarMic(context: Context, private val onRoute: (mode: Int) -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var last = ""
    private var modeListener: Any? = null
    private var deviceListener: Any? = null

    private val recordings = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) = note(configs)
    }

    fun start() {
        audio.registerAudioRecordingCallback(recordings, handler)
        if (Build.VERSION.SDK_INT >= 31) {
            modeListener = AudioManager.OnModeChangedListener { note(); onRoute(it) }.also { audio.addOnModeChangedListener(handler::post, it) }
            deviceListener = AudioManager.OnCommunicationDeviceChangedListener { note(); onRoute(audio.mode) }
                .also { audio.addOnCommunicationDeviceChangedListener(handler::post, it) }
        }
    }

    fun stop() {
        audio.unregisterAudioRecordingCallback(recordings)
        if (Build.VERSION.SDK_INT >= 31) {
            (modeListener as? AudioManager.OnModeChangedListener)?.let(audio::removeOnModeChangedListener)
            (deviceListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let(audio::removeOnCommunicationDeviceChangedListener)
        }
    }

    private fun note(configs: List<AudioRecordingConfiguration> = audio.activeRecordingConfigurations) {
        // En una llamada del operador la voz no pasa por una grabación: ahí solo se sabe por dónde va la llamada.
        val using = configs.map { "${source(it.clientAudioSource)} por ${name(it.audioDevice)}" }.distinct().joinToString(", ").ifEmpty { "sin grabar" }
        val route = if (Build.VERSION.SDK_INT >= 31) " · voz por ${name(audio.communicationDevice)}" else ""
        val line = "$TAG $using · ${mode(audio.mode)}$route"
        if (line != last) SessionLog.log(line)
        last = line
    }

    private fun source(source: Int) = when (source) {
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "conversación"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "reconocimiento de voz"
        MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.DEFAULT -> "grabación"
        else -> "fuente $source"
    }

    private fun mode(mode: Int) = when (mode) {
        AudioManager.MODE_NORMAL -> "sin llamada"
        AudioManager.MODE_RINGTONE -> "timbrando"
        AudioManager.MODE_IN_CALL -> "en llamada"
        AudioManager.MODE_IN_COMMUNICATION -> "en llamada por internet"
        else -> "modo $mode"
    }

    private companion object {
        const val TAG = "[micrófono]"

        fun name(device: AudioDeviceInfo?): String = when (device?.type) {
            null -> "—"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth «${device.productName}»"
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "micrófono del teléfono"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "teléfono"
            else -> "dispositivo ${device.type}"
        }
    }
}
