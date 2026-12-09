package headlink.app

import android.content.Context

/**
 * Apps de la barra del dashboard (dock): primero las **fijadas**, en el orden del usuario, y en los lugares que sobran
 * las **recientes** (las últimas abiertas en el auto). Las fijadas no se mueven solas: manejando se toca de memoria
 * por posición; las recientes solo ocupan los huecos del final.
 *
 * La primera vez se fijan apps por tipo y no por marca ([defaults]): navegación, música, YouTube y mensajes, de las
 * instaladas. Se fija y desfija manteniendo presionado un ícono en el auto (barra o pantalla «Apps») y se ordena en
 * la fila «Barra de apps» del teléfono ([DockActivity]).
 */
object DockApps {
    /** Lugares para apps en la barra (después de Apps, Dividir, Espejo y Cerrar apps). */
    const val SLOTS = 7

    private const val PREFS = "dock"
    private const val KEY_PINNED = "pinned"
    private const val KEY_RECENT = "recent"
    private const val RECENT_MAX = 20

    data class Item(val pkg: String, val pinned: Boolean)

    /** Música conocida, por si todavía no sonó nada (la que suena manda, ver [defaults]). */
    private val MUSIC = listOf("com.spotify.music") + AppCatalog.YT_MUSIC + listOf(
        "deezer.android.app", "com.apple.android.music", "com.amazon.mp3", "com.aspiro.tidal", "com.soundcloud.android",
    )
    private val MESSAGING = listOf("com.whatsapp", "org.telegram.messenger")

    /** Lo que se ve en la barra: fijadas y, en los lugares libres, recientes. */
    fun items(context: Context): List<Item> {
        val pinned = pinned(context)
        val recent = recent(context).filter { it !in pinned }
        return (pinned.map { Item(it, true) } + recent.map { Item(it, false) }).take(SLOTS)
    }

    /** Fijadas e instaladas, en orden. La primera vez se crean con [defaults]. */
    fun pinned(context: Context): List<String> {
        val prefs = prefs(context)
        val stored = prefs.getString(KEY_PINNED, null) ?: defaults(context).also { save(context, it) }.joinToString(",")
        return split(stored).filter { launchable(context, it) }
    }

    fun isPinned(context: Context, pkg: String) = pkg in pinned(context)

    fun isFull(context: Context) = pinned(context).size >= SLOTS

    /** Fija al final de las fijadas. `false` si la barra está llena. */
    fun pin(context: Context, pkg: String): Boolean {
        val list = storedPinned(context)
        if (pkg in list) return true
        if (pinned(context).size >= SLOTS) return false
        save(context, list + pkg)
        SessionLog.log("Barra: fijada $pkg")
        return true
    }

    fun unpin(context: Context, pkg: String) {
        save(context, storedPinned(context) - pkg)
        SessionLog.log("Barra: desfijada $pkg")
    }

    /** Mueve una fijada [delta] lugares (−1 = a la izquierda), entre las instaladas. */
    fun move(context: Context, pkg: String, delta: Int) {
        val list = pinned(context).toMutableList()
        val from = list.indexOf(pkg)
        val to = from + delta
        if (from < 0 || to !in list.indices) return
        list.add(to, list.removeAt(from))
        save(context, list)
    }

    /** Vuelve a las apps de la primera vez y olvida las recientes. */
    fun reset(context: Context) {
        prefs(context).edit().remove(KEY_RECENT).apply()
        save(context, defaults(context))
        SessionLog.log("Barra: configuración inicial")
    }

    /** Se abrió [pkg] en el auto: pasa a ser la más reciente. */
    fun noteOpened(context: Context, pkg: String) {
        if (pkg == context.packageName) return
        val list = listOf(pkg) + recent(context).filter { it != pkg }
        prefs(context).edit().putString(KEY_RECENT, list.take(RECENT_MAX).joinToString(",")).apply()
    }

    /**
     * Primera vez, por tipo: la app de navegación elegida (y la otra, si están Maps y Waze), la música que suena o la
     * primera conocida instalada, YouTube y la app de mensajes.
     */
    fun defaults(context: Context): List<String> {
        val nav = listOfNotNull(Places.appFor(context)) + Places.NAV_APPS.map { it.pkg }
        val playing = MediaControl.currentPackage(context)?.takeIf { it != context.packageName && it !in AppCatalog.YOUTUBE }
        val music = listOfNotNull(playing) + MUSIC
        return (nav.filter { launchable(context, it) }.distinct() +
            listOfNotNull(music.firstOrNull { launchable(context, it) }) +
            listOfNotNull(AppCatalog.YOUTUBE.firstOrNull { launchable(context, it) }) +
            listOfNotNull(MESSAGING.firstOrNull { launchable(context, it) }))
            .distinct()
            .take(SLOTS)
    }

    private fun recent(context: Context) =
        split(prefs(context).getString(KEY_RECENT, null).orEmpty()).filter { launchable(context, it) }

    /** Lo guardado tal cual (incluye las desinstaladas: si vuelven, vuelven a su lugar). */
    private fun storedPinned(context: Context): List<String> {
        pinned(context) // crea las de la primera vez si hace falta
        return split(prefs(context).getString(KEY_PINNED, null).orEmpty())
    }

    private fun save(context: Context, list: List<String>) {
        prefs(context).edit().putString(KEY_PINNED, list.distinct().joinToString(",")).apply()
    }

    private fun launchable(context: Context, pkg: String) =
        pkg != context.packageName && context.packageManager.getLaunchIntentForPackage(pkg) != null

    private fun split(value: String) = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
