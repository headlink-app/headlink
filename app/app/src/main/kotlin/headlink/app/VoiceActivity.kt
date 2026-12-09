package headlink.app

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * Actividad transparente y sin contenido que se abre **en el display del auto** mientras se escucha una orden de voz.
 * Android solo entrega audio del micrófono a apps en primer plano; la ventana del dashboard es una `Presentation`
 * y no cuenta como tal, así que el reconocedor recibía silencio. Con una actividad visible la app pasa a primer plano
 * de la forma normal (sin permisos especiales). El panel de voz lo sigue dibujando el dashboard, debajo.
 */
class VoiceActivity : Activity() {

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        current = this
    }

    override fun onResume() {
        super.onResume()
        pending?.let { it() }
        pending = null
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    companion object {
        private var current: VoiceActivity? = null
        private var pending: (() -> Unit)? = null

        /** Abre la actividad en `displayId` y llama a `onReady` cuando ya está en primer plano. */
        fun open(context: Context, displayId: Int, onReady: () -> Unit) {
            current?.let { if (!it.isFinishing) return onReady() }
            pending = onReady
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            context.startActivity(
                Intent(context, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                options.toBundle(),
            )
            // Si Android no la abre (p. ej. restricción de inicio en segundo plano), se escucha igual tras un momento.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (pending === onReady) {
                    SessionLog.log("Voz: la actividad de voz no llegó a primer plano")
                    pending = null
                    onReady()
                }
            }, READY_TIMEOUT_MS)
        }

        private const val READY_TIMEOUT_MS = 1_200L

        fun close() {
            pending = null
            current?.finish()
            current = null
        }
    }
}
