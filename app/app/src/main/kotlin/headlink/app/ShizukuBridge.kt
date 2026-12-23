package headlink.app

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Lado app de Shizuku (ADR 0005): permiso y conexión con [AppDisplayService] (que corre como `shell`).
 *
 * **Reconexión automática:** Shizuku puede morir mientras la app sigue viva (p. ej. el Bloqueador automático de
 * Samsung corta adb y lo mata) y volver más tarde. [install] escucha el ciclo de vida del binder:
 * - binder muerto o servicio desconectado → [service] = null y se avisa a los oyentes con `null`;
 * - binder recibido (Shizuku volvió) con permiso → se vuelve a enlazar [AppDisplayService] sin intervención;
 * - si solo murió el proceso del servicio y Shizuku sigue vivo → se reintenta enlazar tras [REBIND_DELAY_MS].
 *
 * Límite ✅ (log del servidor, 2026-12-04): Shizuku solo entrega el binder cuando el proceso de la app **arranca**
 * (`BinderSender: Uid … starts`). Si Shizuku vuelve con la app ya abierta, no llega nada hasta reiniciarla;
 * `tools/shizuku.sh` lo hace. No se puede pedir el binder desde la app.
 */
object ShizukuBridge {

    @Volatile
    private var connected: IAppDisplay? = null

    /** Servicio de apps conectado; `null` sin Shizuku o en [forcedBasic]. */
    val service: IAppDisplay? get() = if (forcedBasic) null else connected

    /** Servicio conectado aunque esté el modo básico (para lo que no son apps en el auto, como [PhoneHotspot]). */
    val connectedService: IAppDisplay? get() = connected

    /**
     * **Modo básico** (por defecto, ADR 0009): toda la app se comporta como si Shizuku no estuviera. Las apps del
     * teléfono en el auto se activan a mano en el teléfono («Apps del teléfono en el auto»), y solo con Shizuku listo
     * ([granted]). Shizuku puede seguir conectado por debajo; al activarlas vuelve el modo avanzado al instante.
     */
    @Volatile
    var forcedBasic = true
        private set

    /** Modo avanzado: Shizuku activo y permitido, y el modo básico no está forzado. */
    fun advanced(): Boolean = !forcedBasic && granted()

    fun setForcedBasic(context: android.content.Context, on: Boolean) {
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY_BASIC, on).apply()
        if (forcedBasic == on) return
        forcedBasic = on
        SessionLog.log(if (on) "Modo básico: se usa la app como si Shizuku no estuviera" else "Modo avanzado: con Shizuku")
        val s = connected
        when {
            s != null -> notifyListeners(service) // el auto quita o recupera las apps
            !on && granted() -> bind()
        }
    }

    private const val PREFS = "mode"
    private const val KEY_BASIC = "basic"
    private val waiting = mutableListOf<(IAppDisplay?) -> Unit>()
    private val listeners = CopyOnWriteArrayList<(IAppDisplay?) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var installed = false
    @Volatile private var binding = false
    /** Desconectado a propósito ([disconnect]): no reenlazar solo hasta el próximo [connect]/[withService]. */
    @Volatile private var stopped = false
    private var bindGeneration = 0

    fun running(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    fun granted(): Boolean = running() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    fun isInstalled(context: android.content.Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) }.isSuccess

    /** Ficha de Shizuku en Google Play (o la web de Play si no hay tienda). */
    fun openStore(context: android.content.Context) {
        val market = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$SHIZUKU_PACKAGE"))
        val web = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://play.google.com/store/apps/details?id=$SHIZUKU_PACKAGE"))
        try { context.startActivity(market) } catch (_: Exception) { quietly { context.startActivity(web) } }
    }

    /** Intent para abrir la app de Shizuku (para iniciarlo por depuración inalámbrica, sin la Mac). */
    fun openAppIntent(context: android.content.Context): android.content.Intent? =
        context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)

    /**
     * Aviso en el teléfono cuando se pidió una app desde el auto y Shizuku no corre: al tocarlo se abre el asistente ([SetupActivity]). Es
     * para hacerlo con el auto detenido; en la pantalla del auto solo sale un mensaje.
     */
    fun notifyNotRunning(context: android.content.Context) {
        val open = android.content.Intent(context, SetupActivity::class.java)
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL, "Shizuku", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val pending = android.app.PendingIntent.getActivity(
            context, 0, open, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(NOTIFICATION_ID, android.app.Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(context.tr(R.string.phone_shizuku_notif_title))
            .setContentText(context.tr(R.string.phone_shizuku_notif_text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build())
    }

    /** Quita el aviso de [notifyNotRunning] (Shizuku volvió). */
    fun clearNotRunning(context: android.content.Context) {
        context.getSystemService(android.app.NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private const val CHANNEL = "shizuku"
    private const val NOTIFICATION_ID = 42

    /** Pide el permiso de Shizuku (diálogo en el teléfono, una sola vez). */
    fun requestPermission() {
        if (running() && !granted()) Shizuku.requestPermission(REQUEST_CODE)
    }

    /** Engancha los oyentes de Shizuku una sola vez por proceso (llamar desde la actividad y el servicio). */
    fun install(context: android.content.Context) {
        forcedBasic = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getBoolean(KEY_BASIC, true)
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
        }
        Shizuku.addBinderReceivedListenerSticky(onBinderReceived)
        Shizuku.addBinderDeadListener(onBinderDead)
        Shizuku.addRequestPermissionResultListener(onPermissionResult)
    }

    /** [listener] recibe el servicio al (re)conectarse y `null` al perderse. Se llama en el hilo principal. */
    fun addListener(listener: (IAppDisplay?) -> Unit) { listeners += listener }

    fun removeListener(listener: (IAppDisplay?) -> Unit) { listeners -= listener }

    private val onBinderReceived = Shizuku.OnBinderReceivedListener {
        if (granted()) {
            SessionLog.log("Shizuku disponible: conectando el servicio de apps")
            bind()
        } else {
            // El permiso se pide en la guía (SetupActivity), no al abrir la app: con el modo básico por defecto, un
            // diálogo de Shizuku apenas se instala Headlink confunde (instalación limpia, 2026-12-07).
            SessionLog.log("Shizuku activo: falta el permiso para Headlink (guía de configuración)")
        }
    }

    private val onBinderDead = Shizuku.OnBinderDeadListener {
        SessionLog.log("Shizuku se detuvo: apps nativas no disponibles hasta que vuelva")
        lost()
    }

    private val onPermissionResult = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQUEST_CODE && result == PackageManager.PERMISSION_GRANTED) bind()
    }

    private val args = Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, AppDisplayService::class.java.name))
        .daemon(false)
        .processNameSuffix("apps")
        .version(30) // subir al cambiar IAppDisplay/AppDisplayService: Shizuku reinicia el proceso con el código nuevo

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val s = IAppDisplay.Stub.asInterface(binder)
            binding = false
            connected = s
            SessionLog.log("Shizuku: servicio de apps conectado")
            flush(service)
            notifyListeners(service)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            SessionLog.log("Shizuku: servicio de apps desconectado")
            lost()
            // Si Shizuku sigue vivo solo murió el proceso del servicio: reintentar. Si murió Shizuku, al volver
            // llega un binder nuevo y [onBinderReceived] vuelve a enlazar.
            main.postDelayed({ if (!stopped && connected == null && granted()) bind() }, REBIND_DELAY_MS)
        }
    }

    /**
     * Entrega el servicio (en el hilo principal), o null si Shizuku no está activo/permitido. Con [anyMode] también en el
     * modo básico: para lo que no son apps en el auto (encender el hotspot, [PhoneHotspot]).
     */
    fun withService(anyMode: Boolean = false, callback: (IAppDisplay?) -> Unit) {
        if (forcedBasic && !anyMode) return callback(null)
        connected?.let { return callback(it) }
        if (!granted()) {
            SessionLog.log(if (running()) "Shizuku: falta permitir a Headlink" else "Shizuku no está en ejecución")
            return callback(null)
        }
        synchronized(waiting) { waiting += callback }
        bind()
    }

    /** Enlaza el servicio de apps ya, si Shizuku está activo y permitido (al arrancar el servicio del auto). */
    fun connect() {
        if (granted()) main.post { bind() }
    }

    /**
     * «Cerrar» de la notificación: quita el servicio de apps del proceso de Shizuku (no detiene Shizuku, que sigue
     * corriendo como siempre). Al volver a abrir la app o arrancarla el Bluetooth del auto, [connect] lo vuelve a
     * enlazar al instante, sin red ni adb.
     */
    fun disconnect() {
        stopped = true
        bindGeneration++
        val had = connected != null || binding
        quietly { Shizuku.unbindUserService(args, connection, true) }
        if (had) SessionLog.log("Shizuku: servicio de apps cerrado (Shizuku sigue activo)")
        lost()
    }

    private fun bind() {
        if (connected != null || binding) return
        stopped = false
        binding = true
        val gen = ++bindGeneration
        // Si el servicio nunca llega a conectarse, no dejar a nadie esperando para siempre.
        main.postDelayed({
            if (gen == bindGeneration && binding && connected == null) {
                binding = false
                SessionLog.log("Shizuku: el servicio de apps no respondió")
                flush(null)
            }
        }, BIND_TIMEOUT_MS)
        try {
            Shizuku.bindUserService(args, connection)
        } catch (e: Throwable) {
            binding = false
            SessionLog.log("Shizuku: no se pudo enlazar el servicio de apps: $e")
            flush(null)
        }
    }

    private fun lost() {
        binding = false
        val had = connected != null
        connected = null
        flush(null)
        if (had && !forcedBasic) notifyListeners(null)
    }

    private fun notifyListeners(s: IAppDisplay?) {
        main.post { listeners.forEach { quietly { it(s) } } }
    }

    private fun flush(s: IAppDisplay?) {
        val list = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
        list.forEach { it(s) }
    }

    private const val REQUEST_CODE = 0x5a
    private const val REBIND_DELAY_MS = 2_000L
    private const val BIND_TIMEOUT_MS = 10_000L
}

