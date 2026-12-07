package headlink.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Voz del sistema (TextToSpeech) para leer mensajes en el auto: sale por donde sale el audio del teléfono (el
 * Bluetooth del auto). Mientras habla baja el volumen de la música (foco de audio con *ducking*).
 *
 * Debe usarse en el hilo principal; [speak] llama a `onDone` también en el hilo principal (también si falla).
 */
class Speaker(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()
    private var ready: Boolean? = null // null = iniciando
    private var pending: Pair<String, () -> Unit>? = null
    private var onDone: (() -> Unit)? = null
    private var utterance = 0

    private val tts = TextToSpeech(context.applicationContext) { status ->
        main.post { onInit(status == TextToSpeech.SUCCESS) }
    }

    private fun onInit(ok: Boolean) {
        ready = ok
        if (ok) {
            tts.setAudioAttributes(attributes)
            val lang = tts.setLanguage(Locale.getDefault())
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) tts.setLanguage(Locale("es"))
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { finished(utteranceId) }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { finished(utteranceId) }
                override fun onError(utteranceId: String?, errorCode: Int) { finished(utteranceId) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {}
            })
        } else {
            SessionLog.log("Voz: no hay motor de texto a voz")
        }
        pending?.let { (text, done) -> pending = null; speak(text, done) }
    }

    /** Dice [text] (corta lo que estuviera diciendo) y luego llama a [onDone]. */
    fun speak(text: String, onDone: () -> Unit) {
        when (ready) {
            null -> { pending = text to onDone; return }
            false -> { main.post(onDone); return }
            true -> {}
        }
        val id = "u${++utterance}"
        this.onDone = onDone
        audio.requestAudioFocus(focus)
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) finished(id)
    }

    private fun finished(id: String?) = main.post {
        if (id != "u$utterance") return@post // ya se pidió otra frase o se calló
        audio.abandonAudioFocusRequest(focus)
        onDone?.also { onDone = null }?.invoke()
    }

    /** Se calla sin llamar a `onDone`. */
    fun stop() {
        pending = null
        onDone = null
        utterance++
        if (ready == true) tts.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    fun shutdown() {
        stop()
        tts.shutdown()
    }
}
