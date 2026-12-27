package headlink.app

import android.content.Context
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.annotation.OptIn
import androidx.media.MediaBrowserServiceCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem as Stream
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.icy.IcyInfo

/** Textos del reproductor: «emisora» y «canal» no concuerdan igual en todos los idiomas. */
class StationTexts(val all: Int, val favorites: Int, val genres: Int, val add: Int, val remove: Int, val notResponding: Int)

/** Reproductor de la Headapp «Radio» (ADR 0016). */
class RadioService : StationService(RadioStations, HeadApp.RADIO, StationTexts(
    R.string.car_radio_popular, R.string.car_radio_favorites, R.string.car_radio_genres,
    R.string.car_radio_favorite_add, R.string.car_radio_favorite_remove, R.string.car_radio_not_responding))

/**
 * Reproductor de las Headapps en vivo, «Radio» y «TV» ([TvService]). Se ofrece como cualquier app de música —biblioteca y sesión de Android—,
 * pero solo a Headlink: así la muestra la misma vista ([MusicScreen]) y la manejan el widget de música y la voz.
 *
 * Reproduce con ExoPlayer y no con el `MediaPlayer` de Android, que no abre varias emisoras HLS grandes ni dice la canción.
 *
 * Sin notificación propia: se detiene con [MirrorService] ([stopAll]) y si el auto se va. Mientras espera por si vuelve,
 * no suena por el parlante del teléfono.
 */
@OptIn(UnstableApi::class)
abstract class StationService(private val stations: StationList, private val app: HeadApp, private val texts: StationTexts) : MediaBrowserServiceCompat() {

    private lateinit var session: MediaSessionCompat
    private val handler = Handler(Looper.getMainLooper())
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private var station: Station? = null
    /** De dónde se eligió la que suena: Anterior y Siguiente recorren esa lista. */
    private var list: List<Station> = emptyList()
    private var state = PlaybackStateCompat.STATE_NONE
    private var art: android.graphics.Bitmap? = null
    /** «Artista - Canción», si la emisora lo manda. */
    private var song: String? = null
    private var tries = 0
    private var playingSince = 0L
    private var pausedByFocus = false
    private var carGone = 0

    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes).setOnAudioFocusChangeListener({ change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { SessionLog.log("${stations.tag}: otra app tomó el audio"); halt() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (state == PlaybackStateCompat.STATE_PLAYING || state == PlaybackStateCompat.STATE_BUFFERING) { halt(keepFocus = true); pausedByFocus = true }
            AudioManager.AUDIOFOCUS_GAIN -> if (pausedByFocus) station?.let(::start)
        }
    }, handler).build()

    /** Audio, video y listas HLS que bajan ([DataUsage]). */
    private val meter = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork) DataUsage.add(this@StationService, app, bytesTransferred.toLong())
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }

    protected val player: ExoPlayer by lazy {
        val http = DefaultHttpDataSource.Factory().setUserAgent("Headlink") // sin el modelo del teléfono
            .setTransferListener(meter)
        ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(http)).build().apply {
            setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
            setWakeMode(C.WAKE_MODE_LOCAL)
            addListener(events)
            onPlayerReady(this)
        }
    }

    /** Recién creado el reproductor. */
    protected open fun onPlayerReady(player: ExoPlayer) {}

    /** Empezó, se cortó o cambió lo que se reproduce. */
    protected open fun onChanged(playing: Boolean) {}

    private val events = object : Player.Listener {
        override fun onPlaybackStateChanged(now: Int) {
            when (now) {
                Player.STATE_BUFFERING -> { if (playingSince > 0) SessionLog.log("${stations.tag}: ${station?.name}: sin datos, recargando"); setState(PlaybackStateCompat.STATE_BUFFERING); handler.removeCallbacks(giveUp); handler.postDelayed(giveUp, ANSWER_MS) }
                Player.STATE_READY -> { handler.removeCallbacks(giveUp); playingSince = SystemClock.elapsedRealtime(); setState(PlaybackStateCompat.STATE_PLAYING) }
                Player.STATE_ENDED -> failed("se cortó") // una emisora no termina
                Player.STATE_IDLE -> {}
            }
        }
        override fun onPlayerError(error: PlaybackException) = failed(error.errorCodeName)
        override fun onMetadata(metadata: Metadata) {
            for (i in 0 until metadata.length()) (metadata[i] as? IcyInfo)?.let { info ->
                song = info.title?.trim()?.takeIf { s -> s.any(Char::isLetter) && !s.equals(station?.name, ignoreCase = true) }
                publish()
            }
        }
    }

    /** Se desconectó la salida (p. ej. el Bluetooth del auto): que no siga por el parlante del teléfono. */
    private val noisy = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (playingSince > 0) SessionLog.log("${stations.tag}: se desconectó la salida de audio, se detiene")
            halt()
        }
    }

    private val watchCar = object : Runnable {
        override fun run() {
            carGone = if (MirrorService.instance?.isCarConnected == true) 0 else carGone + 1
            mute(carGone > 0 && onPhoneSpeaker())
            if (carGone >= CAR_GONE_CHECKS) { SessionLog.log("${stations.tag}: el auto se fue, se detiene"); return waitCar() }
            handler.postDelayed(this, CAR_CHECK_MS)
        }
    }

    private var muted = false

    private fun mute(on: Boolean) {
        if (on == muted) return
        muted = on
        player.volume = if (on) 0f else 1f
        SessionLog.log("${stations.tag}: ${if (on) "sin el auto, en silencio" else "vuelve el sonido"}")
    }

    /** Sin Bluetooth, cable ni USB: el sonido sale por el teléfono. */
    private fun onPhoneSpeaker() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type in EXTERNAL_OUTPUTS }

    /** Detenida porque el auto se fue: si vuelve pronto, sigue donde estaba. */
    private fun waitCar() {
        halt(keepService = true)
        waitingUntil = SystemClock.elapsedRealtime() + CAR_BACK_MS
        handler.postDelayed(carBack, CAR_CHECK_MS)
    }

    private var waitingUntil = 0L
    private val carBack = object : Runnable {
        override fun run() {
            when {
                SystemClock.elapsedRealtime() > waitingUntil -> stopSelf()
                MirrorService.instance?.isCarConnected != true -> handler.postDelayed(this, 1_000)
                audio.isMusicActive -> stopSelf() // ya suena otra cosa
                else -> { SessionLog.log("${stations.tag}: el auto volvió, sigue"); station?.let(::play) }
            }
        }
    }

    private val giveUp = Runnable { failed("no contestó") }

    override fun onCreate() {
        super.onCreate()
        running += this
        session = MediaSessionCompat(this, stations.tag).apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { (station ?: stations.last(this@StationService))?.let(::play) }
                override fun onPause() { SessionLog.log("${stations.tag}: pausa (${station?.name})"); halt() }
                override fun onStop() = halt()
                override fun onSkipToNext() = step(1)
                override fun onSkipToPrevious() = step(-1)
                override fun onPlayFromMediaId(mediaId: String, extras: Bundle?) = playId(mediaId)
                override fun onCustomAction(action: String, extras: Bundle?) {
                    if (action != ACTION_FAVORITE) return
                    stations.toggleFavorite(this@StationService, station ?: return)
                    publish()
                    notifyChildrenChanged(FAVORITES)
                }
            })
        }
        sessionToken = session.sessionToken
        (session.controller.mediaController as? android.media.session.MediaController)?.let(MediaControl::share)
        station = stations.last(this)
        state = if (station != null) PlaybackStateCompat.STATE_PAUSED else PlaybackStateCompat.STATE_NONE
        loadArt()
        publish()
        registerReceiver(noisy, android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)) // solo lo manda el sistema
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_ID)?.let(::playId)
        intent?.getIntExtra(EXTRA_STEP, 0)?.takeIf { it != 0 }?.let(::step)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running -= this
        halt()
        player.release()
        unregisterReceiver(noisy)
        session.release()
        super.onDestroy()
    }

    // ---- Biblioteca ----

    override fun onGetRoot(client: String, uid: Int, hints: Bundle?): BrowserRoot? =
        if (client == packageName) BrowserRoot(ROOT, Bundle().apply { putBoolean("android.media.browse.SEARCH_SUPPORTED", true) }) else null

    override fun onLoadChildren(parent: String, result: Result<MutableList<MediaItem>>) {
        when {
            parent == ROOT -> result.sendResult(mutableListOf(
                folder(POPULAR, tr(texts.all)), folder(FAVORITES, tr(texts.favorites)), folder(GENRES, tr(texts.genres))))
            parent == FAVORITES -> result.sendResult(stations.favorites(this).map { item(it, FAVORITES) }.toMutableList())
            else -> {
                result.detach()
                stations.load(this) { all ->
                    result.sendResult(when {
                        all == null -> null
                        parent == GENRES -> stations.genres.mapNotNull { (key, label) ->
                            all.count { key in it.genres }.takeIf { it > 0 }?.let { folder("$GENRE$key", tr(label), it.toString()) }
                        }.toMutableList()
                        else -> of(all, parent).map { item(it, parent) }.toMutableList()
                    })
                }
            }
        }
    }

    override fun onSearch(query: String, extras: Bundle?, result: Result<MutableList<MediaItem>>) {
        result.detach()
        stations.load(this) { all -> result.sendResult(stations.search(all.orEmpty(), query).take(60).map { item(it, POPULAR) }.toMutableList()) }
    }

    private fun of(all: List<Station>, folder: String) =
        if (folder.startsWith(GENRE)) all.filter { folder.removePrefix(GENRE) in it.genres } else all

    private fun folder(id: String, title: String, detail: String? = null) =
        MediaItem(MediaDescriptionCompat.Builder().setMediaId(id).setTitle(title).setSubtitle(detail).build(), MediaItem.FLAG_BROWSABLE)

    /** El id lleva la carpeta, para que Siguiente recorra la misma lista. */
    private fun item(s: Station, folder: String) = MediaItem(MediaDescriptionCompat.Builder()
        .setMediaId("$folder|${s.id}").setTitle(s.name).setSubtitle(detail(s)).setIconUri(s.logo?.let(Uri::parse)).build(), MediaItem.FLAG_PLAYABLE)

    private fun detail(s: Station) = s.genres.take(2).mapNotNull { stations.genres[it] }.joinToString(" · ") { tr(it) }

    // ---- Reproducir ----

    private fun playId(mediaId: String) {
        val folder = mediaId.substringBefore('|', POPULAR)
        val id = mediaId.substringAfter('|')
        stations.load(this) { all ->
            list = if (folder == FAVORITES) stations.favorites(this) else of(all.orEmpty(), folder)
            (list.firstOrNull { it.id == id } ?: stations.byId(this, id))?.let(::play)
        }
    }

    private fun step(by: Int) {
        val now = station ?: return
        if (list.isEmpty()) return stations.load(this) { all -> list = all.orEmpty(); if (list.isNotEmpty()) step(by) }
        val i = list.indexOfFirst { it.id == now.id }
        play(list[if (i < 0) 0 else (i + by).mod(list.size)])
    }

    private fun play(s: Station) {
        SessionLog.log("${stations.tag}: ${s.name}")
        val changed = station?.id != s.id
        played = true
        station = s
        latest = app
        tries = 0
        carGone = 0
        mute(false)
        stations.setLast(this, s)
        if (changed) { art = null; loadArt() }
        // Enlazado solo por la vista, el servicio se cerraría al cerrarla.
        runCatching { startService(Intent(this, javaClass)) }
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            SessionLog.log("${stations.tag}: Android no dio el audio")
            return failed(null)
        }
        start(s)
        handler.removeCallbacks(watchCar)
        handler.postDelayed(watchCar, CAR_CHECK_MS)
    }

    private fun start(s: Station) {
        pausedByFocus = false
        release()
        setState(PlaybackStateCompat.STATE_BUFFERING)
        player.setMediaItem(Stream.fromUri(s.url))
        player.playWhenReady = true
        player.prepare()
    }

    /** Vuelve a intentar unas veces (un túnel, un cambio de antena) y después avisa en el lugar del artista. */
    private fun failed(why: String?) {
        if (playingSince > 0 && SystemClock.elapsedRealtime() - playingSince > STEADY_MS) tries = 0
        release()
        val s = station
        if (why != null) SessionLog.log("${stations.tag}: ${s?.name}: $why (intento ${tries + 1})")
        if (why != null && s != null && ++tries < MAX_TRIES) {
            setState(PlaybackStateCompat.STATE_BUFFERING)
            handler.postDelayed(retry, RETRY_MS * tries)
        } else {
            handler.removeCallbacks(watchCar)
            setState(PlaybackStateCompat.STATE_ERROR)
        }
    }

    private val retry = Runnable { station?.let(::start) }

    /** En vivo no hay pausa: se corta, y al seguir se vuelve a conectar. */
    private fun halt(keepFocus: Boolean = false, keepService: Boolean = false) {
        pausedByFocus = false
        release()
        handler.removeCallbacks(watchCar)
        if (!keepFocus) { audio.abandonAudioFocusRequest(focus); if (!keepService) stopSelf() }
        if (state != PlaybackStateCompat.STATE_NONE) setState(PlaybackStateCompat.STATE_PAUSED)
    }

    private fun release() {
        handler.removeCallbacks(giveUp)
        handler.removeCallbacks(retry)
        handler.removeCallbacks(carBack)
        playingSince = 0L
        song = null
        player.stop()
        player.clearMediaItems()
    }

    // ---- Lo que se ve ----

    private fun setState(new: Int) {
        state = new
        stations.playing = new == PlaybackStateCompat.STATE_PLAYING || new == PlaybackStateCompat.STATE_BUFFERING
        publish()
        onChanged(new == PlaybackStateCompat.STATE_PLAYING)
    }

    /** Sonó desde que se abrió el servicio; abrir solo la vista no la pone en el widget. */
    private var played = false

    private fun publish() {
        val s = station
        session.isActive = s != null
        session.setMetadata(MediaMetadataCompat.Builder().apply {
            if (s == null) return@apply
            putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, s.id)
            putString(MediaMetadataCompat.METADATA_KEY_TITLE, s.name)
            putString(MediaMetadataCompat.METADATA_KEY_ARTIST, when (state) {
                PlaybackStateCompat.STATE_BUFFERING -> tr(R.string.car_radio_connecting)
                PlaybackStateCompat.STATE_ERROR -> tr(texts.notResponding)
                PlaybackStateCompat.STATE_PAUSED -> detail(s)
                else -> song ?: listOf(tr(R.string.car_radio_live), detail(s)).filter { it.isNotEmpty() }.joinToString(" · ")
            })
            art?.let { putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
        }.build())
        if (s != null && played) MediaControl.station = MediaControl.NowPlaying(
            title = s.name,
            artist = song?.takeIf { stations.playing } ?: detail(s),
            app = null,
            playing = stations.playing,
            art = art,
            packageName = packageName,
        )
        val favorite = s != null && stations.isFavorite(this, s.id)
        session.setPlaybackState(PlaybackStateCompat.Builder()
            .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
            .setActions(PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID)
            .apply {
                if (state == PlaybackStateCompat.STATE_ERROR) setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, tr(texts.notResponding))
                if (s != null) addCustomAction(ACTION_FAVORITE, tr(if (favorite) texts.remove else texts.add),
                    if (favorite) R.drawable.ic_star else R.drawable.ic_star_outline)
            }.build())
    }

    private fun loadArt() {
        val s = station ?: return
        ArtLoader.load(this, Uri.parse(s.logo ?: return), ART_PX, { station === s }, app) { image ->
            if (station === s && image is BitmapDrawable) { art = image.bitmap; publish() }
        }
    }

    companion object {
        private const val ROOT = "root"
        private const val POPULAR = "popular"
        private const val FAVORITES = "favorites"
        private const val GENRES = "genres"
        private const val GENRE = "genre:"
        private const val ACTION_FAVORITE = "favorite"
        private const val EXTRA_ID = "id"
        private const val EXTRA_STEP = "step"
        private const val ANSWER_MS = 15_000L
        private const val RETRY_MS = 2_000L
        private const val MAX_TRIES = 4
        /** Tras sonar este rato, un corte vuelve a contar desde cero. */
        private const val STEADY_MS = 30_000L
        private const val CAR_CHECK_MS = 1_000L
        /** Un minuto: el radio cierra la proyección mientras muestra la cámara (hasta 26 s en la Jetour) y no debe cortarla. */
        private const val CAR_GONE_CHECKS = 60
        private const val CAR_BACK_MS = 10 * 60_000L
        private const val ART_PX = 480

        private val EXTERNAL_OUTPUTS = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_DOCK,
        )

        private val running = mutableSetOf<StationService>()

        /** Al cerrar Headlink: se callan ya, sin esperar por si vuelve el auto. En el hilo principal. */
        fun stopAll() = running.toList().forEach { it.halt() }

        /** La última en reproducir: la que se abre al tocar la música del inicio. */
        var latest = HeadApp.RADIO
            private set

        /** Desde el inicio, sin la vista: se llaman en el hilo principal. */
        fun pause(app: HeadApp) = running.filter { it.app == app }.forEach { SessionLog.log("${it.stations.tag}: pausa (${it.station?.name})"); it.halt() }
        /** Por intent: en pausa el servicio está cerrado. */
        fun step(context: Context, app: HeadApp, by: Int) {
            val service = if (app == HeadApp.TV) TvService::class.java else RadioService::class.java
            runCatching { context.startService(Intent(context, service).putExtra(EXTRA_STEP, by)) }
                .onFailure { SessionLog.log("${service.simpleName}: no se pudo iniciar (${it.javaClass.simpleName})") }
        }

        /** Desde la voz, sin abrir la vista. */
        fun play(context: Context, service: Class<out StationService>, s: Station) {
            runCatching { context.startService(Intent(context, service).putExtra(EXTRA_ID, s.id)) }
                .onFailure { SessionLog.log("${service.simpleName}: no se pudo iniciar (${it.javaClass.simpleName})") }
        }

        /** Sigue con la última, salvo que ya suene. */
        fun resume(context: Context, service: Class<out StationService>, stations: StationList) {
            if (stations.playing) return
            stations.last(context)?.let { play(context, service, it) }
        }
    }
}
