package headlink.app

/**
 * Paquetes de YouTube y YouTube Music, en orden de preferencia.
 *
 * Una compilación local puede preferir otras variantes instaladas por el usuario declarándolas en
 * `app/local.properties` (no se versiona), separadas por comas:
 *
 * ```
 * headlink.youtube=otro.paquete.youtube
 * headlink.ytMusic=otro.paquete.youtube.music
 * ```
 *
 * Sin esas claves se usan solo las apps oficiales.
 */
object AppCatalog {
    private const val OFFICIAL_YOUTUBE = "com.google.android.youtube"
    private const val OFFICIAL_YT_MUSIC = "com.google.android.apps.youtube.music"

    val YOUTUBE: List<String> = (split(BuildConfig.EXTRA_YOUTUBE) + OFFICIAL_YOUTUBE).distinct()
    val YT_MUSIC: List<String> = (split(BuildConfig.EXTRA_YT_MUSIC) + OFFICIAL_YT_MUSIC).distinct()

    private fun split(value: String) = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}
