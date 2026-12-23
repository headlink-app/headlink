package headlink.app

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract

/**
 * Próximas citas del calendario del teléfono para el widget «Próxima cita» del inicio (ADR 0012). Permiso normal de
 * calendario, que se da una vez en el teléfono (fila «Próxima cita en el auto»); sin Shizuku.
 *
 * Se leen las de las próximas [AHEAD_HOURS] horas que no terminaron, sin las de todo el día ni las rechazadas.
 */
object CarEvents {
    const val PERMISSION = Manifest.permission.READ_CALENDAR
    private const val AHEAD_HOURS = 24L
    /** Cuántas trae [upcoming] si no se pide otra cantidad. */
    const val DEFAULT_MAX = 3

    data class Event(val title: String, val begin: Long, val end: Long, val location: String)

    /** Solo para capturas (`DebugDemoReceiver`): citas de ejemplo en lugar de las del calendario. */
    @Volatile var demo: List<Event>? = null

    fun allowed(context: Context) = demo != null || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Hasta [max] citas, de la más próxima a la más lejana; vacío sin permiso o sin citas. */
    fun upcoming(context: Context, max: Int = DEFAULT_MAX, now: Long = System.currentTimeMillis()): List<Event> {
        demo?.let { return it.take(max) }
        if (!allowed(context)) return emptyList()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 12 * 3_600_000L) // las que empezaron hace poco y siguen
            ContentUris.appendId(it, now + AHEAD_HOURS * 3_600_000L)
        }.build()
        val events = mutableListOf<Event>()
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(
                    CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                    CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.SELF_ATTENDEE_STATUS,
                ),
                "${CalendarContract.Instances.END} > ?", arrayOf(now.toString()),
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                while (c.moveToNext() && events.size < max) {
                    if (c.getInt(4) != 0) continue
                    if (c.getInt(5) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    events += Event(c.getString(0)?.trim().orEmpty(), c.getLong(1), c.getLong(2), c.getString(3)?.trim().orEmpty())
                }
            }
        }.onFailure { SessionLog.log("Calendario: no se pudo leer ($it)") }
        return events
    }
}
