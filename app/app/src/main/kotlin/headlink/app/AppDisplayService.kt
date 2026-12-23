package headlink.app

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import kotlin.system.exitProcess

/**
 * Corre en un proceso aparte con uid `shell` (Shizuku UserService, ADR 0005). Desde ahí se puede crear un display
 * virtual **confiable, siempre desbloqueado y con grupo propio** (como `scrcpy --new-display`): otras apps se abren
 * en él y siguen activas aunque el teléfono esté bloqueado o con la pantalla apagada. Usa APIs ocultas por
 * reflexión (en un proceso `app_process` no hay restricción de APIs ocultas).
 */
class AppDisplayService : IAppDisplay.Stub() {

    /** Displays por slot: 0 = pantalla completa; 1, 2… = paneles de la pantalla dividida. */
    private val displays = HashMap<Int, VirtualDisplay>()
    /** Paquetes abiertos en el auto en esta sesión (aunque luego Android los haya movido a la pantalla del teléfono). */
    private val launched = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val sizes = HashMap<Int, Triple<Int, Int, Int>>()

    private val shellContext: Context by lazy { ShellContext(systemContext()) }

    private fun displayId(slot: Int): Int? = synchronized(displays) { displays[slot]?.display?.displayId }

    override fun create(surface: Surface, width: Int, height: Int, dpi: Int): Int = createSlot(0, surface, width, height, dpi)

    override fun createSlot(slot: Int, surface: Surface, width: Int, height: Int, dpi: Int): Int = synchronized(displays) {
        displays[slot]?.let { vd ->
            val size = Triple(width, height, dpi)
            if (sizes[slot] != size) {
                vd.resize(width, height, dpi)
                sizes[slot] = size
            }
            vd.surface = surface
            return vd.display.displayId
        }
        val dm = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }
            .newInstance(shellContext)
        val vd = dm.createVirtualDisplay("headlink-apps-$slot", width, height, dpi, surface, FLAGS)
            ?: error("createVirtualDisplay devolvió null")
        displays[slot] = vd
        sizes[slot] = Triple(width, height, dpi)
        Log.i(TAG, "slot $slot: display ${vd.display.displayId} ${width}x$height creado")
        setLocalIme(vd.display.displayId)
        vd.display.displayId
    }

    override fun setSurface(surface: Surface?) = setSlotSurface(0, surface)

    override fun setSlotDpi(slot: Int, dpi: Int): Unit = synchronized(displays) {
        val vd = displays[slot] ?: return
        val (w, h, old) = sizes[slot] ?: return
        if (old == dpi) return
        vd.resize(w, h, dpi)
        sizes[slot] = Triple(w, h, dpi)
        Log.i(TAG, "slot $slot: $dpi dpi")
    }

    override fun hasVisibleTask(slot: Int): Boolean {
        val id = displayId(slot) ?: return false
        return try {
            @Suppress("UNCHECKED_CAST")
            val tasks = activityTaskManager.javaClass.getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
                .invoke(activityTaskManager, id) as List<Any>
            tasks.any { t ->
                val visible = t.javaClass.getField("visible").getBoolean(t)
                val top = runCatching { t.javaClass.getField("topActivity").get(t) }.getOrNull()
                visible && top != null
            }
        } catch (e: Throwable) {
            Log.w(TAG, "no se pudo consultar las tareas del display $id", e)
            true // ante la duda, no sacar al usuario de la app
        }
    }

    @get:SuppressLint("PrivateApi")
    private val activityTaskManager: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    override fun setSlotSurface(slot: Int, surface: Surface?) {
        synchronized(displays) { displays[slot]?.surface = surface }
    }

    override fun launch(component: String): String = launchOn(0, component)

    override fun launchOn(slot: Int, component: String): String {
        val id = displayId(slot) ?: return "sin display en slot $slot"
        launched += component.substringBefore('/')
        val p = ProcessBuilder("am", "start", "--display", id.toString(), "-n", component).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out.trim()
    }

    override fun launchFreshOn(slot: Int, component: String): String {
        val id = displayId(slot) ?: return "sin display en slot $slot"
        val pkg = component.substringBefore('/')
        launched += pkg
        val elsewhere = taskDisplays(pkg).any { it != id }
        val args = mutableListOf("am", "start", "--display", id.toString())
        if (elsewhere) args += "--activity-clear-task"
        args += listOf("-n", component)
        val p = ProcessBuilder(args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return (if (elsewhere) "(desde cero) " else "") + out.trim()
    }

    override fun moveOrLaunchOn(slot: Int, component: String, relayout: Boolean): String {
        val id = displayId(slot) ?: return "sin display en slot $slot"
        val pkg = component.substringBefore('/')
        launched += pkg
        bringTo(id, pkg)?.let { return it }
        return if (relayout) launchFreshOn(slot, component) else launchOn(slot, component)
    }

    /**
     * Si `pkg` está en otro display del auto (p. ej. un lado de la pantalla dividida, que sigue vivo aunque ya no se
     * vea) o en la pantalla del teléfono, y no en `id`, mueve su tarea a `id`. Sin esto, un intent a una app de
     * instancia única (Maps) se entrega a la instancia que está en el otro display y el de `id` queda vacío: el auto ve
     * la imagen congelada. Y la del teléfono: si este servicio se reinicia, sus displays desaparecen y Android pasa sus
     * apps al teléfono; Maps guiando quedaba allá y abrirlo en el auto mostraba otra ventana, sin la ruta (2026-12-05).
     * Devuelve el resultado si la movió, o `null`.
     */
    private fun bringTo(id: Int, pkg: String): String? {
        val ours = synchronized(displays) { displays.values.map { it.display.displayId }.toSet() } + android.view.Display.DEFAULT_DISPLAY
        val tasks = rootTasks(pkg)
        val onOtherCarDisplay = tasks.firstOrNull { (_, display) -> display != id && display in ours }
        if (onOtherCarDisplay == null || tasks.any { (_, display) -> display == id }) return null
        val out = run("am", "display", "move-stack", onOtherCarDisplay.first.toString(), id.toString())
        if (out.isNotEmpty() && out.contains("Exception", ignoreCase = true)) {
            Log.w(TAG, "move-stack falló: $out")
            return null
        }
        return "(movida desde display ${onOtherCarDisplay.second}) $out".trim()
    }

    private fun run(vararg args: String): String {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out.trim()
    }

    /** Tareas raíz de `pkg`: (id de tarea, display). Vacío si no tiene o si no se pudo consultar. */
    private fun rootTasks(pkg: String): List<Pair<Int, Int>> = try {
        @Suppress("UNCHECKED_CAST")
        val tasks = activityTaskManager.javaClass.getMethod("getAllRootTaskInfos").invoke(activityTaskManager) as List<Any>
        tasks.filter { t ->
            val base = runCatching { t.javaClass.getField("baseActivity").get(t) as? android.content.ComponentName }.getOrNull()
            val top = runCatching { t.javaClass.getField("topActivity").get(t) as? android.content.ComponentName }.getOrNull()
            base?.packageName == pkg || top?.packageName == pkg
        }.map { t ->
            val taskId = runCatching { t.javaClass.getField("taskId").getInt(t) }.getOrNull()
                ?: t.javaClass.superclass.getField("taskId").getInt(t)
            taskId to t.javaClass.getField("displayId").getInt(t)
        }
    } catch (e: Throwable) {
        Log.w(TAG, "no se pudo consultar las tareas de $pkg", e)
        emptyList()
    }

    /** Displays donde `pkg` tiene una tarea raíz. Vacío si no tiene o si no se pudo consultar. */
    private fun taskDisplays(pkg: String): List<Int> = try {
        @Suppress("UNCHECKED_CAST")
        val tasks = activityTaskManager.javaClass.getMethod("getAllRootTaskInfos").invoke(activityTaskManager) as List<Any>
        tasks.filter { t ->
            val base = runCatching { t.javaClass.getField("baseActivity").get(t) as? android.content.ComponentName }.getOrNull()
            val top = runCatching { t.javaClass.getField("topActivity").get(t) as? android.content.ComponentName }.getOrNull()
            base?.packageName == pkg || top?.packageName == pkg
        }.map { it.javaClass.getField("displayId").getInt(it) }
    } catch (e: Throwable) {
        Log.w(TAG, "no se pudo consultar las tareas de $pkg", e)
        emptyList()
    }

    override fun playFromSearchOn(slot: Int, query: String, pkg: String): String {
        launched += pkg
        val id = displayId(slot) ?: return "sin display en slot $slot"
        bringTo(id, pkg)
        val p = ProcessBuilder(
            "am", "start", "--display", id.toString(), "-a", "android.media.action.MEDIA_PLAY_FROM_SEARCH",
            "--es", "query", query, "--es", "android.intent.extra.focus", "vnd.android.cursor.item/*", "-p", pkg,
        ).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out.trim()
    }

    override fun dumpUi(slot: Int): String {
        val id = displayId(slot) ?: return ""
        val file = java.io.File("/data/local/tmp/carbit-ui.xml")
        return try {
            file.delete()
            val out = ProcessBuilder("uiautomator", "dump", "--windows", file.path).redirectErrorStream(true).start().run {
                val text = inputStream.bufferedReader().readText()
                waitFor()
                text
            }
            if (!file.exists()) {
                Log.w(TAG, "uiautomator dump sin archivo: ${out.trim()}")
                return ""
            }
            val xml = file.readText()
            val start = xml.indexOf("<display id=\"$id\"")
            if (start < 0) "" else xml.substring(start, xml.indexOf("</display>", start).let { if (it < 0) xml.length else it + 10 })
        } catch (e: Exception) {
            Log.w(TAG, "uiautomator dump falló", e)
            ""
        } finally {
            file.delete()
        }
    }

    override fun viewOn(slot: Int, uri: String, pkg: String): String {
        launched += pkg
        val id = displayId(slot) ?: return "sin display en slot $slot"
        val moved = bringTo(id, pkg)?.let { "$it\n" }.orEmpty()
        // Sin shell de por medio: cada argumento llega tal cual a `am` (la dirección puede tener espacios, &, etc.).
        val p = ProcessBuilder("am", "start", "--display", id.toString(), "-a", "android.intent.action.VIEW", "-d", uri, "-p", pkg)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return moved + out.trim()
    }

    override fun touch(action: Int, x: Float, y: Float, downTime: Long) = touchOn(0, action, x, y, downTime)

    override fun touchOn(slot: Int, action: Int, x: Float, y: Float, downTime: Long) {
        val id = displayId(slot) ?: return
        val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        inject(ev, id)
        ev.recycle()
    }

    override fun key(keyCode: Int) = keyOn(0, keyCode)

    override fun keyOn(slot: Int, keyCode: Int) {
        val id = displayId(slot) ?: return
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val ev = KeyEvent(now, now, action, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            inject(ev, id)
        }
    }

    /**
     * Sin decoraciones de sistema, Android muestra el teclado de este display en la pantalla principal (apagada).
     * `DISPLAY_IME_POLICY_LOCAL` (0) lo deja en el propio display del auto.
     */
    @SuppressLint("PrivateApi")
    private fun setLocalIme(displayId: Int) {
        try {
            // WindowManagerGlobal falla en app_process (ApplicationSharedMemory); se usa el binder "window" directo.
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "window") as android.os.IBinder
            val wm = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
                .invoke(null, binder)!!
            wm.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(wm, displayId, 0)
            Log.i(TAG, "teclado local en display $displayId")
        } catch (e: Throwable) {
            Log.w(TAG, "no se pudo fijar el teclado local", e)
        }
    }

    override fun grantOverlay(pkg: String) {
        ProcessBuilder("appops", "set", pkg, "SYSTEM_ALERT_WINDOW", "allow").redirectErrorStream(true).start().waitFor()
    }

    override fun closeApps(keep: List<String>): List<String> {
        val ours = synchronized(displays) { displays.values.map { it.display.displayId }.toSet() }
        val onCar = try {
            @Suppress("UNCHECKED_CAST")
            val tasks = activityTaskManager.javaClass.getMethod("getAllRootTaskInfos").invoke(activityTaskManager) as List<Any>
            tasks.filter { it.javaClass.getField("displayId").getInt(it) in ours }.flatMap { t ->
                listOf("baseActivity", "topActivity").mapNotNull { f ->
                    runCatching { (t.javaClass.getField(f).get(t) as? android.content.ComponentName)?.packageName }.getOrNull()
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "no se pudo consultar las tareas del auto", e)
            emptyList()
        }
        val targets = (synchronized(launched) { launched.toList() } + onCar).distinct().filter { it !in keep }
        targets.forEach { run("am", "force-stop", it) }
        launched.clear()
        // El resto de procesos en segundo plano (sin dejar las apps «detenidas»: siguen recibiendo notificaciones).
        run("am", "kill-all")
        return targets
    }

    override fun wake() {
        try {
            ProcessBuilder("input", "keyevent", "KEYCODE_WAKEUP").redirectErrorStream(true).start().waitFor()
        } catch (e: Exception) {
            Log.w(TAG, "no se pudo despertar", e)
        }
    }

    override fun setPanelOn(on: Boolean) {
        try {
            val mode = if (on) 2 /* POWER_MODE_NORMAL */ else 0 /* POWER_MODE_OFF */
            val sc = Class.forName("android.view.SurfaceControl")
            val set = sc.getMethod("setDisplayPowerMode", android.os.IBinder::class.java, Int::class.javaPrimitiveType)
            for (token in physicalDisplayTokens()) set.invoke(null, token, mode)
            Log.i(TAG, "panel físico ${if (on) "encendido" else "apagado"}")
        } catch (e: Throwable) {
            Log.w(TAG, "no se pudo cambiar el panel", e)
        }
    }

    /** Tokens de las pantallas físicas. Android 14+: `DisplayControl` (services.jar), igual que scrcpy. */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun physicalDisplayTokens(): List<android.os.IBinder> {
        if (Build.VERSION.SDK_INT < 34) {
            val sc = Class.forName("android.view.SurfaceControl")
            val ids = sc.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
            val get = sc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
            return ids.toList().mapNotNull { get.invoke(null, it) as android.os.IBinder? }
        }
        val dc = displayControl
        val ids = dc.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
        val get = dc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
        return ids.toList().mapNotNull { get.invoke(null, it) as android.os.IBinder? }
    }

    /**
     * `DisplayControl` y su librería nativa, como scrcpy. Lint marca `loadLibrary0` como bloqueada para apps con
     * targetSdk 36, pero este código no corre en la app: corre en el proceso `app_process` de Shizuku con uid
     * `shell` (ver la clase), que no tiene las restricciones de API ocultas de una app. Probado en Android 16.
     */
    private val displayControl: Class<*> by lazy {
        @SuppressLint("PrivateApi")
        val factory = Class.forName("com.android.internal.os.ClassLoaderFactory")
        val create = factory.getDeclaredMethod(
            "createClassLoader", String::class.java, String::class.java, String::class.java,
            ClassLoader::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java,
        )
        val loader = create.invoke(null, "/system/framework/services.jar", null, null, ClassLoader.getSystemClassLoader(), 0, true, null) as ClassLoader
        val cls = loader.loadClass("com.android.server.display.DisplayControl")
        @SuppressLint("BlockedPrivateApi", "DiscouragedPrivateApi") // proceso de Shizuku, no la app: ver arriba
        val loadLibrary = Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java)
        loadLibrary.apply { isAccessible = true }.invoke(Runtime.getRuntime(), cls, "android_servers")
        cls
    }

    override fun release() {
        synchronized(displays) {
            displays.values.forEach { it.release() }
            displays.clear()
            sizes.clear()
        }
        releaseMirror()
    }

    override fun cpuStat(): String = try {
        java.io.File("/proc/stat").bufferedReader().use { it.readLine().orEmpty() }
    } catch (_: Exception) {
        ""
    }

    // Para devolver el permiso se usa «allow», no «default»: `appops set … default` guarda MODE_DEFAULT, que el
    // chequeo de audio no toma como permitido, y la app quedaba muda para siempre («muted: opPlayAudio»; la voz de
    // Maps/Waze y la música de inicio, 2026-12-09). «allow» es el valor de fábrica de las dos operaciones.
    override fun setAppAudio(pkg: String, allowed: Boolean): String =
        run("appops", "set", pkg, "PLAY_AUDIO", if (allowed) "allow" else "ignore")

    override fun setAppPip(pkg: String, allowed: Boolean): String =
        run("appops", "set", pkg, "PICTURE_IN_PICTURE", if (allowed) "allow" else "ignore")

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    override fun stopApp(pkg: String) { run("am", "force-stop", pkg) }

    override fun lastSleepReason(): Int = try {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "power") as android.os.IBinder
        val power = Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
            .invoke(null, binder)
        power.javaClass.getMethod("getLastSleepReason").invoke(power) as Int
    } catch (e: Throwable) {
        Log.w(TAG, "no se pudo leer el motivo del último apagado", e)
        -1
    }

    private val calls by lazy { ShellCalls(shellContext) }

    override fun setCarCalls(address: String, onCar: Boolean): String? = calls.setCarCalls(address, onCar)

    override fun setCallSpeaker(address: String, on: Boolean): Boolean = calls.setSpeaker(address, on)

    // ---- Hotspot del teléfono ----

    /**
     * Hotspot vía el binder `tethering` (`ITetheringConnector`), sin `Context`: `TetheringManager` lo necesita y armar
     * uno de sistema falla en Samsung. El shell tiene `TETHER_PRIVILEGED`; `cmd wifi start-softap` no sirve (pide ser
     * sistema). Sin `softApConfig` usa la configuración guardada del hotspot (mismo nombre y clave).
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    override fun setHotspot(on: Boolean, local: Boolean): Int {
        return try {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "tethering") as android.os.IBinder
            val connector = Class.forName("android.net.ITetheringConnector\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
                .invoke(null, binder)
            val result = java.util.concurrent.LinkedBlockingQueue<Int>(1)
            val listenerBinder = object : android.os.Binder() {
                override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
                    if (code == FIRST_CALL_TRANSACTION) {
                        data.enforceInterface("android.net.IIntResultListener")
                        result.offer(data.readInt())
                    }
                    return true
                }
            }
            val listenerClass = Class.forName("android.net.IIntResultListener")
            val listener = Class.forName("android.net.IIntResultListener\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
                .invoke(null, listenerBinder)
            val uid = android.os.Process.myUid()
            val pkg = when (uid) { 0 -> "root"; 1000 -> "android"; else -> "com.android.shell" }
            if (on) {
                val builder = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
                val request = builder.getMethod("build").invoke(builder.getConstructor(Int::class.javaPrimitiveType).newInstance(TETHERING_WIFI))
                val parcel = request.javaClass.getMethod("getParcel").invoke(request)
                parcel.javaClass.getField("packageName").set(parcel, pkg)
                parcel.javaClass.getField("uid").setInt(parcel, uid)
                // Sin tocarlo es global (comparte internet). El campo existe desde Android 12; si falta, no hay modo local.
                if (local) {
                    val scope = runCatching { parcel.javaClass.getField("connectivityScope") }.getOrNull() ?: return HOTSPOT_NO_LOCAL
                    scope.setInt(parcel, CONNECTIVITY_SCOPE_LOCAL)
                }
                connector.javaClass.getMethod("startTethering", parcel.javaClass, String::class.java, String::class.java, listenerClass)
                    .invoke(connector, parcel, pkg, null, listener)
                (result.poll(HOTSPOT_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) ?: -1).also {
                    Log.i(TAG, "hotspot encendido${if (local) " (local, sin internet)" else ""}: resultado $it")
                }
            } else {
                connector.javaClass.getMethod("stopTethering", Int::class.javaPrimitiveType, String::class.java, String::class.java, listenerClass)
                    .invoke(connector, TETHERING_WIFI, pkg, null, listener)
                Log.i(TAG, "hotspot: apagado pedido")
                -1
            }
        } catch (e: Throwable) {
            Log.w(TAG, "no se pudo cambiar el hotspot", e)
            HOTSPOT_FAILED
        }
    }

    // ---- Espejo de la pantalla del teléfono ----

    private var mirror: VirtualDisplay? = null
    private var mirrorW = 0
    private var mirrorH = 0
    /** Rotación del teléfono antes del espejo (accelerometer_rotation, user_rotation), para restaurarla. */
    private var savedRotation: Pair<String, String>? = null

    private val displayManager: DisplayManager by lazy {
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(shellContext)
    }

    override fun createMirror(surface: Surface, width: Int, height: Int): Unit = synchronized(this) {
        mirror?.let { vd ->
            if (width != mirrorW || height != mirrorH) {
                val m = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                vd.display.getRealMetrics(m)
                vd.resize(width, height, m.densityDpi)
                mirrorW = width
                mirrorH = height
            }
            vd.surface = surface
            return
        }
        landscape()
        // API oculta (la misma de scrcpy): display virtual que refleja el display 0. Android lo escala manteniendo la
        // proporción y lo centra (sin franjas si la superficie tiene la proporción del teléfono, como en MirrorScreen).
        val create = DisplayManager::class.java.getMethod(
            "createVirtualDisplay", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Surface::class.java,
        )
        mirror = create.invoke(null, "headlink-mirror", width, height, 0, surface) as VirtualDisplay?
            ?: error("createVirtualDisplay (espejo) devolvió null")
        mirrorW = width
        mirrorH = height
        Log.i(TAG, "espejo ${width}x$height creado")
    }

    override fun releaseMirror(): Unit = synchronized(this) {
        mirror?.release()
        mirror = null
        savedRotation?.let { (auto, user) ->
            run("settings", "put", "system", "user_rotation", user)
            run("settings", "put", "system", "accelerometer_rotation", auto)
        }
        savedRotation = null
    }

    /** Horizontal mientras dure el espejo: en vertical el teléfono ocuparía un tercio del ancho del auto. */
    private fun landscape() {
        if (savedRotation == null) {
            savedRotation = run("settings", "get", "system", "accelerometer_rotation").ifEmpty { "1" } to
                run("settings", "get", "system", "user_rotation").ifEmpty { "0" }
        }
        run("settings", "put", "system", "accelerometer_rotation", "0")
        run("settings", "put", "system", "user_rotation", "1")
    }

    /** Tamaño actual del teléfono (ya rotado) y el rectángulo que ocupa dentro del espejo: (escala, x0, y0, ancho, alto). */
    private fun phoneRect(): FloatArray? {
        if (mirror == null || mirrorW == 0) return null
        val p = android.graphics.Point()
        @Suppress("DEPRECATION")
        displayManager.getDisplay(0)?.getRealSize(p) ?: return null
        val s = minOf(mirrorW.toFloat() / p.x, mirrorH.toFloat() / p.y)
        return floatArrayOf(s, (mirrorW - p.x * s) / 2f, (mirrorH - p.y * s) / 2f, p.x.toFloat(), p.y.toFloat())
    }

    override fun touchMirror(action: Int, x: Float, y: Float, downTime: Long) {
        val (s, x0, y0, w, h) = phoneRect() ?: return
        val px = ((x - x0) / s).coerceIn(0f, w - 1)
        val py = ((y - y0) / s).coerceIn(0f, h - 1)
        val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, px, py, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        inject(ev, 0)
        ev.recycle()
    }

    override fun touchPointers(target: Int, action: Int, ids: IntArray, xs: FloatArray, ys: FloatArray, downTime: Long) {
        val n = minOf(ids.size, xs.size, ys.size)
        if (n == 0) return
        val displayId: Int
        val map: (Float, Float) -> Pair<Float, Float>
        if (target < 0) {
            val (s, x0, y0, w, h) = phoneRect() ?: return
            displayId = 0
            map = { x, y -> ((x - x0) / s).coerceIn(0f, w - 1) to ((y - y0) / s).coerceIn(0f, h - 1) }
        } else {
            displayId = displayId(target) ?: return
            map = { x, y -> x to y }
        }
        val props = Array(n) { i -> MotionEvent.PointerProperties().apply { id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(n) { i ->
            val (x, y) = map(xs[i], ys[i])
            MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
        }
        val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, n, props, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0)
        inject(ev, displayId)
        ev.recycle()
    }

    override fun keyMirror(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            inject(KeyEvent(now, now, action, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), 0)
        }
    }

    override fun destroy() {
        calls.release()
        release()
        exitProcess(0)
    }

    private fun inject(event: InputEvent, displayId: Int) {
        try {
            setDisplayId.invoke(event, displayId)
            injectMethod.invoke(inputManager, event, 0 /* INJECT_INPUT_EVENT_MODE_ASYNC */)
        } catch (e: Exception) {
            Log.w(TAG, "inyección falló", e)
        }
    }

    private val inputManager: Any by lazy {
        try {
            Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)!!
        } catch (_: ClassNotFoundException) {
            android.hardware.input.InputManager::class.java.getDeclaredMethod("getInstance").invoke(null)!!
        }
    }
    private val injectMethod by lazy {
        inputManager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }
    private val setDisplayId by lazy { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }

    /** Contexto con identidad `com.android.shell`: el sistema exige que el paquete coincida con el uid (2000). */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = SHELL
        override fun getOpPackageName() = SHELL
        override fun getApplicationContext(): Context = this

        @SuppressLint("NewApi")
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(android.os.Process.myUid()).setPackageName(SHELL).build()
    }

    private companion object {
        const val TAG = "headlink-apps"
        const val TETHERING_WIFI = 0
        /** `TetheringManager.CONNECTIVITY_SCOPE_LOCAL`: hotspot sin compartir internet (el radio no usa los datos). */
        const val CONNECTIVITY_SCOPE_LOCAL = 2
        /** Este Android no tiene hotspot local (sin `connectivityScope`, antes de Android 12). */
        const val HOTSPOT_NO_LOCAL = -3
        const val HOTSPOT_WAIT_MS = 5_000L
        /** Excepción al llamar al servicio de tethering (no es un código TETHER_ERROR_*). */
        const val HOTSPOT_FAILED = -2
        const val SHELL = "com.android.shell"

        // Flags de VirtualDisplay (algunos ocultos): PUBLIC | OWN_CONTENT_ONLY | DESTROY_CONTENT_ON_REMOVAL | SYSTEM_DECORATIONS |
        // TRUSTED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED | TOUCH_FEEDBACK_DISABLED | OWN_FOCUS.
        val FLAGS: Int = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            (1 shl 8) or
            // Sin SHOULD_SHOW_SYSTEM_DECORATIONS (1 shl 9): con él Samsung dibuja su barra de tareas abajo (estilo DeX)
            // y las apps no usan todo el display. El teclado lo trae igual la política IME local (setLocalIme).
            (if (Build.VERSION.SDK_INT >= 33) (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 13) or (1 shl 14) else 0)

        /** Contexto de sistema del proceso (igual que scrcpy: crea un ActivityThread si no existe). */
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        fun systemContext(): Context {
            val at = Class.forName("android.app.ActivityThread")
            var thread = at.getMethod("currentActivityThread").invoke(null)
            if (thread == null) {
                if (Looper.getMainLooper() == null) @Suppress("DEPRECATION") Looper.prepareMainLooper()
                thread = at.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                at.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
            }
            return at.getMethod("getSystemContext").invoke(thread) as Context
        }
    }
}
