package headlink.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Solo debug: una frase como si se hubiera dicho al micrófono (también las respuestas «sí»/«no» de los diálogos).
 * Las llamadas quedan en modo prueba ([Contacts.dryRun]): se anotan en el registro y no se llama a nadie, salvo
 * con `real` (la frase que dispara la llamada).
 * Requiere el permiso DUMP (lo tiene `adb shell`):
 *
 * ```
 * adb shell am broadcast -a headlink.app.DEBUG_VOICE -p app.headlink --es text "'llama a Ana'"
 * adb shell am broadcast -a headlink.app.DEBUG_VOICE -p app.headlink --es text "sí"
 * adb shell am broadcast -a headlink.app.DEBUG_VOICE -p app.headlink --es text "sí" --ez real true   # llama de verdad
 * ```
 *
 * `favorites`: contactos inventados para el widget «Contactos favoritos» (`nombre` o `nombre=URI de la foto`, separados
 * por `;`), sin tocar los del teléfono; se ven al volver a leerlos (hasta 1 min) o en la próxima conexión.
 *
 * ```
 * adb shell am broadcast -a headlink.app.DEBUG_VOICE -p app.headlink --es favorites "'Rosa Díaz;Luis Soto'"
 * ```
 */
class DebugVoiceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Contacts.dryRun = !intent.getBooleanExtra("real", false)
        intent.getStringExtra("favorites")?.let { list ->
            Contacts.fakeFavorites = list.split(';').filter { it.isNotBlank() }.mapIndexed { i, f ->
                Contacts.Favorite(i.toLong(), f.substringBefore('='), "000$i", f.substringAfter('=', "").ifEmpty { null })
            }
        }
        val text = intent.getStringExtra("text") ?: return
        CarDisplay.debugVoice?.invoke(text) ?: SessionLog.log("Voz (prueba): no hay sesión con el auto")
    }
}
