package headlink.app

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

/**
 * Lee y controla la sesión multimedia activa de cualquier app (Spotify, YouTube Music…).
 * Android exige que el usuario conceda "acceso a notificaciones" a [MediaListenerService] (una sola vez).
 */
object MediaControl {

    data class NowPlaying(
        val title: String,
        val artist: String?,
        val app: String?,
        val playing: Boolean,
        val art: android.graphics.Bitmap? = null,
        /** Avance 0..1 de la canción, si la app lo informa. */
        val progress: Float? = null,
        /** App que reproduce (para abrirla al tocar la carátula). */
        val packageName: String? = null,
        val positionMs: Long? = null,
        val durationMs: Long? = null,
    )

    fun hasAccess(context: Context): Boolean =
        android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?.contains(context.packageName) == true

    private fun controller(context: Context): MediaController? {
        if (!hasAccess(context)) return null
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
        val sessions = try {
            manager.getActiveSessions(ComponentName(context, MediaListenerService::class.java))
        } catch (_: SecurityException) {
            return null
        }
        return sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: sessions.firstOrNull()
    }

    /** Solo para capturas de la versión debug (`DebugDemoReceiver`): reemplaza la canción real. */
    @Volatile var demo: NowPlaying? = null

    fun current(context: Context): NowPlaying? {
        demo?.let { return it }
        val c = controller(context) ?: return null
        val meta = c.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return null
        val appLabel = try {
            context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(c.packageName, 0)).toString()
        } catch (_: Exception) {
            c.packageName
        }
        return NowPlaying(
            title = title,
            artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST),
            app = appLabel,
            playing = c.playbackState?.state == PlaybackState.STATE_PLAYING,
            art = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART),
            progress = progressOf(c, meta),
            packageName = c.packageName,
            positionMs = positionOf(c, meta),
            durationMs = meta.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 },
        )
    }

    private fun progressOf(c: MediaController, meta: MediaMetadata): Float? {
        val duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 } ?: return null
        val position = positionOf(c, meta) ?: return null
        return (position.toFloat() / duration).coerceIn(0f, 1f)
    }

    /** Posición actual en ms (extrapolada si está sonando), acotada a la duración. */
    private fun positionOf(c: MediaController, meta: MediaMetadata): Long? {
        val duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 } ?: return null
        val state = c.playbackState ?: return null
        var position = state.position
        if (state.state == PlaybackState.STATE_PLAYING) {
            position += ((android.os.SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        }
        return position.coerceIn(0, duration)
    }

    fun playPause(context: Context) {
        val c = controller(context) ?: return
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
    }

    /** App de la sesión multimedia activa (la que suena o la última), si hay. */
    fun currentPackage(context: Context): String? = controller(context)?.packageName // la radio es Headlink mismo

    fun pause(context: Context) = controller(context)?.transportControls?.pause()
    /** Pausa a `pkg` si suena. `false` = no tiene sesión multimedia (o falta el acceso): no se sabe si suena. */
    fun pause(context: Context, pkg: String): Boolean {
        if (!hasAccess(context)) return false
        val sessions = runCatching {
            context.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(context, MediaListenerService::class.java))
        }.getOrDefault(emptyList()).filter { it.packageName == pkg }
        sessions.forEach { it.transportControls.pause() }
        return sessions.isNotEmpty()
    }

    private fun session(context: Context, pkg: String): MediaController? = if (!hasAccess(context)) null else runCatching {
        context.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(context, MediaListenerService::class.java))
    }.getOrNull()?.firstOrNull { it.packageName == pkg }

    /** Canción de `pkg`, suene o esté en pausa. */
    fun title(context: Context, pkg: String): String? =
        session(context, pkg)?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }

    /** Sigue con lo que `pkg` tenía en pausa. */
    fun play(context: Context, pkg: String) = session(context, pkg)
        ?.takeIf { it.playbackState?.state != PlaybackState.STATE_PLAYING }?.transportControls?.play()

    fun play(context: Context) = controller(context)?.transportControls?.play()

    fun next(context: Context) = controller(context)?.transportControls?.skipToNext()
    fun previous(context: Context) = controller(context)?.transportControls?.skipToPrevious()
}

/** Permite leer las sesiones multimedia y las notificaciones recientes del dashboard ([CarNotifications]). */
class MediaListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
        refresh()
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) = refresh()
    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification?) = refresh()

    private fun refresh() {
        val active = try { activeNotifications } catch (_: Exception) { null }
        CarNotifications.update(active, packageName)
        CarMessages.update(active, packageName)
        CarNavigation.update(active)
    }

    companion object {
        /** Servicio conectado, para descartar notificaciones ([CarNotifications.dismiss]). */
        @Volatile var instance: MediaListenerService? = null
            private set
    }
}
