package headlink.app

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.service.notification.StatusBarNotification

/**
 * Mensajes (WhatsApp, Telegram, SMS…) para leerlos en voz alta y responderlos por voz desde el auto, con el mismo
 * mecanismo que Android Auto: se leen de las notificaciones ([MediaListenerService], acceso a notificaciones) y se
 * responden con la acción «Responder» de la notificación ([RemoteInput]). No hace falta Shizuku ni abrir la app.
 *
 * Solo cuenta mensajes de otros (en `MessagingStyle` los propios no tienen remitente), así una respuesta enviada
 * desde el auto no se vuelve a leer.
 */
object CarMessages {

    data class Message(val sender: String, val text: String, val time: Long)

    /** Una conversación (una notificación); [messages] = los de otros, del más viejo al más nuevo. */
    data class Conversation(
        val key: String, val pkg: String, val title: String, val group: Boolean,
        val messages: List<Message>, val reply: Notification.Action?,
    ) {
        val newest get() = messages.last().time
        /** Solo los mensajes posteriores a [time]. */
        fun after(time: Long) = copy(messages = messages.filter { it.time > time })
    }

    private const val PREFS = "messages"
    private const val KEY_AUTO_READ = "auto_read"

    /** Leer en voz alta los mensajes apenas llegan (si no, solo con «lee mis mensajes» o 🔊). */
    fun autoRead(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_READ, true)

    fun setAutoRead(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_READ, on).apply()
        SessionLog.log("Mensajes: lectura automática ${if (on) "activada" else "desactivada"}")
    }

    @Volatile private var conversations: Map<String, Conversation> = emptyMap()
    /** Hasta qué mensaje se leyó cada conversación en voz alta. */
    private val readUpTo = HashMap<String, Long>()
    /** Hasta qué mensaje se avisó (para no volver a avisar cuando la app vuelve a publicar la notificación). */
    private val announcedUpTo = HashMap<String, Long>()
    private var sessionStart = Long.MAX_VALUE
    private var onNew: ((Conversation) -> Unit)? = null

    /** Con el auto conectado: avisa ([onNew], en el hilo principal) de los mensajes que lleguen desde ahora. */
    @Synchronized
    fun startSession(onNew: (Conversation) -> Unit) {
        sessionStart = System.currentTimeMillis()
        this.onNew = onNew
    }

    @Synchronized
    fun endSession() {
        sessionStart = Long.MAX_VALUE
        onNew = null
    }

    /** Recalcula las conversaciones desde las notificaciones activas (en el hilo principal, como el listener). */
    fun update(active: Array<StatusBarNotification>?, ownPackage: String) {
        val list = active.orEmpty().filter { it.packageName != ownPackage }.mapNotNull(::conversationOf)
        val fresh = mutableListOf<Conversation>()
        val callback: ((Conversation) -> Unit)?
        synchronized(this) {
            conversations = list.associateBy { it.key }
            callback = onNew
            for (c in list) {
                val since = maxOf(sessionStart, announcedUpTo[c.key] ?: 0L, readUpTo[c.key] ?: 0L)
                val new = c.after(since)
                if (new.messages.isEmpty()) continue
                announcedUpTo[c.key] = new.newest
                if (callback != null) fresh += new
            }
        }
        if (callback != null) fresh.forEach(callback)
    }

    /** Conversaciones con mensajes sin leer en voz alta (solo esos mensajes), la más reciente primero. */
    @Synchronized
    fun unread(): List<Conversation> = conversations.values
        .map { it.after(readUpTo[it.key] ?: 0L) }
        .filter { it.messages.isNotEmpty() }
        .sortedByDescending { it.newest }

    fun find(key: String): Conversation? = conversations[key]

    /** Es una notificación de mensajes (para mostrar «🔊» en la tarjeta de notificaciones). */
    fun isMessage(key: String) = conversations.containsKey(key)

    @Synchronized
    fun markRead(c: Conversation) {
        readUpTo[c.key] = maxOf(readUpTo[c.key] ?: 0L, c.newest)
    }

    /**
     * Responde [c] con [text] por la acción «Responder» de su notificación más reciente (la app la recibe como si se
     * hubiera escrito en la cortina). `false` si no tiene acción de respuesta o la app la rechazó.
     */
    fun reply(context: Context, c: Conversation, text: String): Boolean {
        val action = conversations[c.key]?.reply ?: c.reply ?: return false
        val inputs = action.remoteInputs?.filter { it.allowFreeFormInput }.orEmpty()
        if (inputs.isEmpty()) return false
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs.toTypedArray(), intent, results)
        RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        return try {
            action.actionIntent.send(context, 0, intent)
            true
        } catch (e: Exception) {
            SessionLog.log("Mensajes: no se pudo responder en ${c.pkg}: $e")
            false
        }
    }

    private fun conversationOf(sbn: StatusBarNotification): Conversation? {
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val extras = n.extras
        val bundles = messageBundles(extras)
        val isMessaging = n.category == Notification.CATEGORY_MESSAGE || bundles != null
        if (!isMessaging) return null
        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val group = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        val messages = if (bundles != null) {
            bundles.mapNotNull { b ->
                val text = b.getCharSequence("text")?.toString()?.trim().orEmpty()
                val sender = senderOf(b) ?: return@mapNotNull null // propio
                if (text.isEmpty()) null else Message(sender, text, b.getLong("time"))
            }
        } else {
            val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString()?.trim().orEmpty()
            if (text.isEmpty() || title.isEmpty()) emptyList()
            else listOf(Message(title, text, n.`when`.takeIf { it > 0 } ?: sbn.postTime))
        }
        if (messages.isEmpty()) return null
        return Conversation(sbn.key, sbn.packageName, title, group, messages.sortedBy { it.time }, replyAction(n))
    }

    @Suppress("DEPRECATION")
    private fun messageBundles(extras: Bundle): List<Bundle>? {
        val array: Array<out Parcelable>? = if (Build.VERSION.SDK_INT >= 33) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable::class.java)
        } else {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        }
        return array?.filterIsInstance<Bundle>()?.takeIf { it.isNotEmpty() }
    }

    /** Remitente de un mensaje de `MessagingStyle`; `null` = el propio usuario. */
    @Suppress("DEPRECATION")
    private fun senderOf(b: Bundle): String? {
        if (Build.VERSION.SDK_INT >= 28) {
            val person = if (Build.VERSION.SDK_INT >= 33) b.getParcelable("sender_person", android.app.Person::class.java)
            else b.getParcelable<android.app.Person>("sender_person")
            person?.name?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return b.getCharSequence("sender")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** La acción «Responder» (con texto libre); primero la marcada como tal. */
    private fun replyAction(n: Notification): Notification.Action? {
        val actions = n.actions.orEmpty().filter { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        return actions.firstOrNull { Build.VERSION.SDK_INT >= 28 && it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            ?: actions.firstOrNull()
    }
}
