package headlink.app

import android.app.Notification
import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.service.notification.StatusBarNotification

/**
 * Giro a giro para la tarjeta del dashboard, leído de la notificación de navegación de Google Maps o Waze (la que
 * muestran mientras guían: distancia, maniobra con su flecha y hora de llegada). Así se ve la próxima indicación
 * aunque la app de navegación no esté en pantalla (dashboard, música…). Sin Shizuku: mismo acceso a notificaciones.
 *
 * Los campos se toman tal cual de la notificación (título, texto, subtexto e ícono), sin suponer el formato de cada
 * app. La primera vez que aparece en la sesión se anota en el registro para conocer su formato real.
 */
object CarNavigation {

    data class Turn(
        val pkg: String,
        /** Normalmente la distancia a la maniobra («300 m») o la maniobra. */
        val title: String,
        /** Normalmente la maniobra y la calle («Gira a la derecha hacia Av. Arequipa»). */
        val text: String,
        /** Normalmente tiempo, distancia y hora de llegada. */
        val sub: String,
        /** Flecha de la maniobra: el ícono grande (en color) o, si no hay, el pequeño (monocromo, [iconTint]). */
        val icon: Icon?,
        val iconTint: Boolean,
        val intent: PendingIntent?,
        /** Distancia a la maniobra («80 m»), si la app la da aparte (`shortCriticalText`); si no, vacía. */
        val distance: String = "",
        /** La maniobra sin la distancia («Gira a la derecha con dirección a Av. A»). */
        val maneuver: String = "",
        /** Avance en la ruta (0..1), de la notificación de progreso de Maps (Android 16); `null` si no hay. */
        val progress: Float? = null,
        /** Acción «Salir de la navegación» de la notificación, para terminarla desde el auto. */
        val exit: PendingIntent? = null,
        /**
         * `false`: se sabe que la app navega pero no publica las indicaciones (Waze): la barra muestra «Navegando con
         * Waze» y el destino.
         */
        val hasTurns: Boolean = true,
        /** Destino pedido desde el auto («Trabajo», «aeropuerto»), si la ruta se abrió desde aquí. */
        val destination: String = "",
    ) {
        /** Para leerla en voz alta: «En 80 m, gira a la derecha… Llegada: 10:22 p.m.». */
        val spoken: String get() = spokenOf(distance, maneuver.ifEmpty { title }, sub)
    }

    /** Ruta abierta desde el auto (Casa, Trabajo, «Ir a…», voz): app, destino y cuándo. */
    data class Started(val pkg: String, val destination: String, val at: Long)

    @Volatile private var notified: Turn? = null
    @Volatile private var started: Started? = null
    /** Ya se vio la notificación de navegación de la ruta abierta: cuando se vaya, la ruta terminó. */
    @Volatile private var startedSeen = false

    /**
     * La navegación en curso, de la notificación (Maps con indicaciones; Waze sin ellas), con el destino si la ruta se
     * abrió desde el auto.
     */
    val current: Turn?
        get() {
            val s = started
            val n = notified ?: return null
            return if (s != null && s.pkg == n.pkg) n.copy(destination = s.destination) else n
        }

    fun start(pkg: String, destination: String) {
        started = Started(pkg, destination, System.currentTimeMillis())
        startedSeen = notified?.pkg == pkg
    }

    /** «Salir»: se olvida el destino de la ruta abierta desde el auto. */
    fun forgetStarted() {
        started = null
    }

    /** Guía de voz de la app de navegación silenciada desde el auto (solo esta sesión; ver CarDisplay.toggleNavVoice). */
    @Volatile var voiceMuted = false

    /** Apps de navegación a las que se les silencia la voz. */
    val VOICE_APPS get() = NAV_APPS

    private val logged = HashSet<String>()

    fun update(active: Array<StatusBarNotification>?) {
        val sbn = active.orEmpty()
            .filter { isNavigation(it) }
            .maxByOrNull { it.postTime }
        val turn = sbn?.let(::turnOf)?.also(::logOnce)
        notified = turn
        val s = started
        if (s != null) {
            if (turn?.pkg == s.pkg) startedSeen = true
            else if (startedSeen) started = null // terminó (llegada, «Detener» en la app o se cerró)
        }
    }

    private fun isNavigation(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (n.category == Notification.CATEGORY_NAVIGATION) return true
        // Waze no marca la categoría: su notificación fija solo existe mientras guía (ver turnOf). Maps tiene otras
        // notificaciones fijas que no son de navegación (p. ej. «Maps» al compartir ubicación): solo cuenta la categoría.
        return sbn.packageName == Places.WAZE && sbn.isOngoing && n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0
    }

    private fun turnOf(sbn: StatusBarNotification): Turn? {
        val n = sbn.notification
        val extras = n.extras
        fun field(key: String) = extras.getCharSequence(key)?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val title = field(Notification.EXTRA_TITLE)
        val text = field(Notification.EXTRA_TEXT).ifEmpty { field(Notification.EXTRA_BIG_TEXT) }
        val sub = field(Notification.EXTRA_SUB_TEXT).ifEmpty { field(Notification.EXTRA_INFO_TEXT) }
        if (title.isEmpty() && text.isEmpty()) return null
        val exit = n.actions.orEmpty().firstOrNull { EXIT.containsMatchIn(it.title ?: "") }?.actionIntent
        // Waze no publica las indicaciones, pero su notificación fija («En ejecución. Toca para abrir.», con «Apagar»)
        // solo existe mientras navega: en reposo no hay ninguna (2026-12-05). Así se sabe que guía, sin los giros.
        if (n.category != Notification.CATEGORY_NAVIGATION && !hasNumbers("$title $text $sub")) {
            return Turn(sbn.packageName, title, text, "", null, iconTint = false, intent = n.contentIntent, exit = exit, hasTurns = false)
        }
        val large = n.getLargeIcon()
        val (distance, maneuver) = split(title, text, field("android.shortCriticalText"))
        val max = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val progress = if (max > 0 && !extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
            (extras.getInt(Notification.EXTRA_PROGRESS, 0).toFloat() / max).coerceIn(0f, 1f) else null
        return Turn(sbn.packageName, title, text, sub, large ?: n.smallIcon, iconTint = large == null, intent = n.contentIntent,
            distance = distance, maneuver = maneuver, progress = progress, exit = exit)
    }

    @Synchronized
    private fun logOnce(t: Turn) {
        if (!logged.add(t.pkg)) return
        SessionLog.log("Navegación: notificación de ${t.pkg}: título «${t.title}», texto «${t.text}», sub «${t.sub}», " +
            "ícono ${if (t.icon == null) "no" else if (t.iconTint) "pequeño" else "grande"}")
    }

    /** Al empezar otra sesión con el auto se vuelve a anotar el formato. */
    @Synchronized
    fun resetLog() = logged.clear()

    private val NAV_APPS = setOf(Places.MAPS, Places.WAZE)

    /** Acción para terminar la guía («Salir de la navegación» en Maps, «Apagar» en Waze, que además la cierra). */
    private val EXIT = Regex("salir|detener|terminar|finalizar|apagar|exit|stop|end navigation", RegexOption.IGNORE_CASE)

    /**
     * Separa distancia y maniobra. Maps (2026-12) pone en el título «80 m · Gira a la derecha…» y la distancia sola
     * en `shortCriticalText`; si no viene así, la maniobra es el título (o el texto) completo.
     */
    fun split(title: String, text: String, short: String): Pair<String, String> {
        if (short.isNotEmpty() && title.startsWith(short)) {
            val rest = title.removePrefix(short).trimStart(' ', '·', '-', '–', ',').trim()
            return short to rest.ifEmpty { text }
        }
        return short to title.ifEmpty { text }
    }

    fun hasNumbers(text: String) = text.any { it.isDigit() }

    fun spokenOf(distance: String, maneuver: String, sub: String): String {
        val m = maneuver.trim().trimEnd('.')
        val first = if (distance.isEmpty()) m else "En ${distance.replace(" m", " metros").replace(" km", " kilómetros")}, " +
            m.replaceFirstChar { it.lowercase() }
        return listOf(first, sub.trim()).filter { it.isNotEmpty() }.joinToString(". ")
    }
}
