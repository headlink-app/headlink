package headlink.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import java.io.File

/**
 * Informe de compatibilidad (opcional, apagado por defecto) para sumar soporte a otros radios.
 *
 * - Con la opción activada, la sesión registra además lo que el radio cuenta de sí mismo (`CLIENT_INFO` y los demás
 *   mensajes PXC) en una sola línea `[compat]`, **ya limpia** de identificadores ([sanitizeJson]).
 * - «Enviar informe» arma un texto con los datos del teléfono y las líneas técnicas de las últimas sesiones
 *   ([KEEP]: protocolo, red, video). Nunca incluye toques, mensajes, apps abiertas, destinos ni voz.
 * - No hay servidor: el usuario lo revisa y lo comparte él mismo (issue de GitHub, correo…).
 */
object CompatReport {
    const val REPO = "headlink-app/headlink"
    private const val ISSUE_URL = "https://github.com/$REPO/issues/new?template=head_unit_report.yml"
    private const val PREF = "compatReport"
    private const val MAX_SESSIONS = 5
    private const val MAX_LINES = 1_500

    fun enabled(context: Context) = prefs(context).getBoolean(PREF, false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(PREF, on).apply()
        SessionLog.log(if (on) "Informe de compatibilidad: activado" else "Informe de compatibilidad: desactivado")
    }

    /** Mensaje PXC del radio (incluido `CLIENT_INFO`), solo con la opción activada y ya limpio. */
    fun onCarMessage(context: Context, command: String, body: ByteArray) {
        if (!enabled(context)) return
        val text = String(body, Charsets.UTF_8).replace(Regex("\\s+"), " ").take(4_000)
        SessionLog.log("[compat] $command ${sanitizeJson(text)}")
    }

    /** Diálogo: compartir el informe o pegarlo en el formulario de GitHub. */
    fun share(activity: Activity) {
        val report = build(activity)
        AlertDialog.Builder(activity)
            .setTitle(activity.tr(R.string.phone_row_compat))
            .setMessage(
                activity.tr(R.string.phone_compat_dialog_message) + "\n\n" +
                    activity.trPlural(R.plurals.phone_compat_lines, report.lines().size, report.lines().size),
            )
            .setPositiveButton(activity.tr(R.string.phone_compat_open_github)) { _, _ ->
                activity.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(activity.tr(R.string.phone_compat_clip_label), report))
                Toast.makeText(activity, activity.tr(R.string.phone_compat_copied), Toast.LENGTH_LONG).show()
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ISSUE_URL)))
            }
            .setNeutralButton(activity.tr(R.string.phone_action_share_ellipsis)) { _, _ ->
                activity.startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, activity.tr(R.string.phone_compat_subject))
                        .putExtra(Intent.EXTRA_TEXT, report),
                    activity.tr(R.string.phone_compat_share_chooser),
                ))
            }
            .setNegativeButton(activity.tr(R.string.phone_action_cancel), null)
            .show()
    }

    fun build(context: Context): String {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val header = listOf(
            "Headlink ${version ?: "?"} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            "Informe de compatibilidad ${if (enabled(context)) "con" else "sin"} detalle del radio",
        )
        val dir = File(context.getExternalFilesDir(null), "logs")
        val sessions = dir.listFiles { f -> f.name.startsWith("session_") }.orEmpty()
            .sortedByDescending { it.name }
            .filter { f -> f.useLines { lines -> lines.any { it.contains("[pxc]") || it.contains("Control conectado") } } }
            .take(MAX_SESSIONS)
            .reversed()
        val body = sessions.flatMap { f -> listOf("", "== ${f.name}") + f.readLines().let(::filter) }
        return (header + body).takeLast(MAX_LINES).joinToString("\n")
    }

    /** Líneas técnicas del registro, limpias. Las líneas sin hora (cuerpos JSON de varias líneas) se descartan. */
    fun filter(lines: List<String>): List<String> = lines.mapNotNull { line ->
        val m = TIMESTAMP.matchEntire(line) ?: return@mapNotNull null
        val msg = m.groupValues[2]
        if (KEEP.none { msg.startsWith(it) } && ERRORS.none { msg.contains(it, ignoreCase = true) }) return@mapNotNull null
        // En `[pxc] ← Ecp(0x…, 120 B: {…` el cuerpo puede traer identificadores: queda solo la cabecera.
        "${m.groupValues[1]} ${redactLine(msg.replace(Regex(" B: .*"), " B)"))}"
    }

    fun redactLine(line: String): String = line
        .replace(MAC, "<mac>")
        .replace(Regex("""clave "[^"]*""""), "clave \"<redactada>\"")
        .replace(IPV4) { ip -> if (isPrivate(ip.value)) ip.value else "<ip>" }

    /**
     * Limpia un JSON (o texto con pares `"clave": valor`) sin parsearlo: los valores de claves sensibles se
     * reemplazan y los textos con pinta de identificador (largos, hexadecimales, Base64, MAC) también. Números y
     * booleanos quedan: son los que sirven (resolución, fps, versiones, funciones).
     */
    fun sanitizeJson(text: String): String = PAIR.replace(text) { m ->
        val key = m.groupValues[1]
        val value = m.groupValues[2]
        val keep = key in SAFE_KEYS && value.length <= 64 && !MAC.containsMatchIn(value)
        val clean = when {
            keep -> value
            value.isEmpty() -> value
            SENSITIVE_KEY.containsMatchIn(key) -> "<redactado>"
            looksLikeId(value) -> "<redactado:${value.length}>"
            else -> redactLine(value)
        }
        "\"$key\":\"$clean\""
    }

    private fun looksLikeId(v: String) = v.length > 32 || MAC.containsMatchIn(v) ||
        Regex("[0-9A-Fa-f]{8,}").containsMatchIn(v) || Regex("[A-Za-z0-9+/=]{16,}").containsMatchIn(v)

    private fun isPrivate(ip: String) =
        ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("127.") ||
            Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(ip)

    private fun prefs(context: Context) = context.getSharedPreferences("headlink", Context.MODE_PRIVATE)

    private val TIMESTAMP = Regex("""^(\d\d:\d\d:\d\d\.\d{3}) (.*)$""")
    private val PAIR = Regex(""""([^"\\]{1,64})"\s*:\s*"((?:[^"\\]|\\.)*)"""")
    private val MAC = Regex("""(?i)\b[0-9a-f]{2}(?::[0-9a-f]{2}){5}\b""")
    private val IPV4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")
    private val SENSITIVE_KEY = Regex(
        "(?i)(huid|uuid|imei|imsi|serial|vin|mac|bt|address|addr|ip$|ssid|pass|pwd|pin|key|token|secret|encrypt|sign|" +
            "cert|phone|user|account|name|nick|email|id$|sn$|location|lat|lon|gps)",
    )

    /** Claves del radio que describen el modelo y no identifican al dueño. */
    private val SAFE_KEYS = setOf(
        "carBrand", "carConfig", "carModel", "carType", "brand", "model", "manufacturer", "platform", "chip",
        "version", "pxcVersion", "sdkVersion", "firmware", "firmwareVersion", "osVersion", "appVersion",
        "packageName", "channel", "resolution", "screen", "language", "transport",
    )

    /** Prefijos (sin la hora) de las líneas técnicas que entran al informe. */
    private val KEEP = listOf(
        "[pxc]", "[wifi]", "[p2p]", "[hotspot]", "[radio]", "[stats]", "[compat]", "Config del auto", "Codecs soportados", "Pantalla del auto",
        "Encoder", "SPS/PPS", "Auto inició", "Auto reconectado", "Control", "Datos", "Canal", "Escuchando", "Modo Wi",
        "USB", "Autoradio", "Bluetooth del auto", "Botón de encendido", "Pantalla del teléfono", "El teléfono estaba dormido", "Servicio", "Esperando autoradio", "Sin imagen", "Informe de compat",
    )
    private val ERRORS = listOf("Exception", "Error", "falló", "no se pudo")
}
