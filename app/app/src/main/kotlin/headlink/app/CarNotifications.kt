package headlink.app

import android.app.Notification
import android.app.PendingIntent
import android.service.notification.StatusBarNotification

/**
 * Notificaciones recientes para la tarjeta del dashboard (mensajes, avisos de apps). Las alimenta
 * [MediaListenerService] con el mismo permiso de acceso a notificaciones que ya se usa para la música.
 *
 * Por seguridad al manejar se muestra poco: app, remitente/título y una línea; tocarla abre la app en el auto y
 * deslizarla a un lado la descarta ([dismiss]), también en el teléfono.
 */
object CarNotifications {

    /**
     * [keys] = todas las notificaciones de esa app que se descartan juntas (se muestra solo la más nueva).
     * [intent] = lo que abre la app al tocarla en el teléfono (p. ej. el chat de WhatsApp), si tiene.
     */
    data class Item(
        val key: String, val pkg: String, val title: String, val text: String, val time: Long,
        val keys: List<String> = listOf(key), val intent: PendingIntent? = null,
    )

    @Volatile private var real: List<Item> = emptyList()

    /** Solo para capturas de la versión debug (`DebugDemoReceiver`): reemplaza las notificaciones reales. */
    @Volatile var demo: List<Item>? = null

    val items: List<Item> get() = demo ?: real

    /** Recalcula la lista desde las notificaciones activas del teléfono. */
    fun update(active: Array<StatusBarNotification>?, ownPackage: String) {
        val shown = active.orEmpty().filter { useful(it, ownPackage) }
        val keysByPkg = shown.groupBy({ it.packageName }, { it.key })
        real = shown
            .mapNotNull { sbn ->
                val extras = sbn.notification.extras
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                val text = (extras.getCharSequence(Notification.EXTRA_TEXT) ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                    ?.toString()?.lineSequence()?.firstOrNull()?.trim().orEmpty()
                if (title.isEmpty() && text.isEmpty()) null
                else Item(sbn.key, sbn.packageName, title.ifEmpty { text }, if (title.isEmpty()) "" else text, sbn.notification.`when`.takeIf { it > 0 } ?: sbn.postTime, intent = sbn.notification.contentIntent)
            }
            .sortedByDescending { it.time }
            // Una por app (la más nueva): con WhatsApp lleno de chats no se tapa todo lo demás.
            .distinctBy { it.pkg }
            .map { it.copy(keys = keysByPkg[it.pkg] ?: listOf(it.key)) }
            .take(MAX)
    }

    /**
     * Descarta las notificaciones de [item] en el teléfono (como deslizarlas en la cortina). Se quita de la lista al
     * instante; [MediaListenerService] la recalcula cuando Android confirma.
     */
    fun find(key: String): Item? = items.firstOrNull { it.key == key }

    fun dismiss(item: Item) {
        real = real.filterNot { it.pkg == item.pkg }
        demo = demo?.filterNot { it.pkg == item.pkg }
        val service = MediaListenerService.instance ?: return
        try {
            service.cancelNotifications(item.keys.toTypedArray())
        } catch (e: Exception) {
            SessionLog.log("No se pudo descartar la notificación de ${item.pkg}: ${e.message}")
        }
    }

    private fun useful(sbn: StatusBarNotification, ownPackage: String): Boolean {
        val n = sbn.notification
        if (sbn.packageName == ownPackage || sbn.packageName == "android" || sbn.packageName == "com.android.systemui") return false
        // Solo las que el usuario puede quitar, para que deslizarlas siempre funcione.
        if (sbn.isOngoing || !sbn.isClearable || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        // Música, navegación, descargas, servicios: no son avisos para leer.
        if (n.category in IGNORED_CATEGORIES) return false
        if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return false
        return true
    }

    private val IGNORED_CATEGORIES = setOf(
        Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_SERVICE, Notification.CATEGORY_SYSTEM, Notification.CATEGORY_STATUS,
    )
    /** Las que entran en la tarjeta más alta (pantallas 4:3); en 1920×720 se ven 5 ([HomeView]). */
    const val MAX = 9
}
