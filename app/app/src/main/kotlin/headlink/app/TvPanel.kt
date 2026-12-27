package headlink.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/** Headapp «TV» (ADR 0018): canales en vivo; la imagen, solo con el auto detenido ([Parked]) salvo que se apague [SafeDriving]. */
@SuppressLint("ViewConstructor")
class TvPanel(context: Context, host: Host) :
    StationPanel(context, host, HeadApp.TV, TvChannels, TvService::class.java, R.string.car_tv_which_country) {

    override val video: View = TvScreen(context, theme, onMoving = { leaveFull() })

    companion object {
        val setting = countrySetting(TvChannels, R.string.phone_tv_country)
    }
}

/**
 * Reproductor de la Headapp «TV» (ADR 0018): el de la radio, y además pinta en la [TvScreen] que esté a la vista. Sin
 * ella (otra app en ese lado, o el auto en movimiento) sigue solo el audio.
 */
@OptIn(UnstableApi::class)
class TvService : StationService(TvChannels, HeadApp.TV, StationTexts(
    R.string.car_tv_all, R.string.car_tv_favorites, R.string.car_tv_categories,
    R.string.car_tv_favorite_add, R.string.car_tv_favorite_remove, R.string.car_tv_not_responding)) {

    private var ready: ExoPlayer? = null
    private var playing = false

    override fun onCreate() { super.onCreate(); instance = this }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacks(disableVideo)
        super.onDestroy()
        ready = null
    }

    override fun onPlayerReady(player: ExoPlayer) {
        ready = player
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.height > 0) screen?.ratio(size.width * size.pixelWidthHeightRatio / size.height)
            }
        })
        refresh()
    }

    override fun onChanged(playing: Boolean) {
        this.playing = playing
        screen?.live(playing)
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val disableVideo = Runnable { selectTracks(video = false) }

    /**
     * Conecta la imagen con la vista que haya. Apagar la pista de video y volver a pedirla recarga el canal: al
     * redimensionar o pasar a pantalla completa la vista falta un instante, así que solo se apaga pasado un rato sin ella.
     */
    private fun refresh() {
        val player = ready ?: return
        val view = screen
        player.videoSize.let { if (it.height > 0) view?.ratio(it.width * it.pixelWidthHeightRatio / it.height) }
        handler.removeCallbacks(disableVideo)
        if (view != null) selectTracks(video = true) else handler.postDelayed(disableVideo, NO_SCREEN_MS)
        player.setVideoTextureView(view?.texture)
        view?.live(playing)
    }

    private fun selectTracks(video: Boolean) {
        val player = ready ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !video)
            .setMaxVideoSize(MAX_W, MAX_H).setMaxVideoBitrate(MAX_BITRATE) // la pantalla no da para más, y son datos móviles
            .build()
    }

    companion object {
        private const val NO_SCREEN_MS = 60_000L
        private const val MAX_W = 1280
        private const val MAX_H = 720
        private const val MAX_BITRATE = 3_000_000

        private var instance: TvService? = null
        /** Las que están a la vista. Pinta en una: la de la Headapp o, si no hay, la del widget del inicio. */
        private val screens = mutableListOf<TvScreen>()
        private val screen get() = screens.lastOrNull { !it.widget } ?: screens.lastOrNull()

        fun show(view: TvScreen) = change { if (view !in screens) screens += view }

        fun hide(view: TvScreen) = change { screens -= view }

        /** El canal pasa de una pantalla a otra sin recargarse. */
        private fun change(edit: () -> Unit) {
            val before = screen
            edit()
            if (screen === before) return
            before?.live(false)
            instance?.refresh()
        }
    }
}

/** La imagen del canal, entera y centrada, o el aviso de que solo se ve con el auto detenido. */
@SuppressLint("ViewConstructor")
class TvScreen(
    context: Context, theme: HomeTheme,
    /** Es la del inicio ([TvWidget]): cede la imagen a la de la Headapp y no lleva el aviso. */
    val widget: Boolean = false,
    /** El auto se puso en marcha con el modo seguro: que vuelva a verse el resto de la pantalla. */
    private val onMoving: () -> Unit = {},
) : FrameLayout(context) {

    val texture = TextureView(context)
    private var ratio = 16f / 9f
    private var allowed = false
    private val note = theme.textView(context, 16f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        val pad = (10 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
        setBackgroundColor(Color.argb(0xB0, 0, 0, 0))
    }
    private val parked = Parked(context) { now -> allow(now); if (!now) post { onMoving() } }

    init {
        addView(texture, LayoutParams(0, 0, Gravity.CENTER))
        addView(note, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        live(false)
    }

    private var working = false

    /** Al aparecer y desaparecer, también si solo quedó tapada: sin nadie mirando no se baja la imagen. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == working) return
        working = isVisible
        if (!isVisible) parked.stop()
        allow(false)
        if (isVisible) parked.start()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        texture.layoutParams.apply {
            width = minOf(w, (h * ratio).toInt())
            height = minOf(h, (w / ratio).toInt())
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    fun ratio(new: Float) { if (new != ratio) { ratio = new; requestLayout() } }

    /** Sin imagen se ve el logo del canal, que está detrás. */
    fun live(on: Boolean) {
        val shown = on && allowed
        texture.alpha = if (shown) 1f else 0f
        setBackgroundColor(if (shown) Color.BLACK else Color.TRANSPARENT)
    }

    private fun allow(on: Boolean) {
        allowed = on
        note.text = context.tr(R.string.car_parked_only)
        note.visibility = if (on || widget) GONE else VISIBLE
        live(false)
        if (on) TvService.show(this) else TvService.hide(this)
    }
}
