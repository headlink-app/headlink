package headlink.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import headlink.app.PhoneUi.button
import headlink.app.PhoneUi.dp
import headlink.app.PhoneUi.text

/** Registro de la sesión en vivo (lo mismo que se guarda en `files/logs`), con copiar y compartir. */
class LogActivity : Activity() {

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private var follow = true
    private val onLine: (String) -> Unit = { line -> runOnUiThread { append(line) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        window.statusBarColor = PhoneUi.BG
        window.navigationBarColor = PhoneUi.BG
        SessionLog.init(this)

        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(PhoneUi.FG)
            setTextIsSelectable(true)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        scroll = ScrollView(this).apply {
            background = PhoneUi.rounded(PhoneUi.CARD, dp(16).toFloat())
            // Las líneas largas no se parten: se desplazan de lado.
            addView(HorizontalScrollView(this@LogActivity).apply { addView(logView) })
            setOnScrollChangeListener { v, _, y, _, _ ->
                val child = (v as ScrollView).getChildAt(0)
                follow = y + v.height >= child.height - dp(24) // si el usuario sube, no se le mueve la vista
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(text("‹", 30f).apply {
                setPadding(0, 0, dp(16), dp(4))
                setOnClickListener { finish() }
            })
            addView(LinearLayout(this@LogActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(tr(R.string.phone_log_title), 24f, bold = true))
                addView(text(SessionLog.file?.name ?: "", 12f, PhoneUi.MUTED))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button(tr(R.string.phone_log_copy), primary = false) { copy() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            addView(button(tr(R.string.phone_log_share)) { share() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PhoneUi.BG)
            addView(header, PhoneUi.matchWidth())
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12); bottomMargin = dp(12) })
            addView(actions, PhoneUi.matchWidth())
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(dp(16), insets.systemWindowInsetTop + dp(8), dp(16), insets.systemWindowInsetBottom + dp(16))
                insets
            }
        }
        setContentView(root)
        SessionLog.snapshot().forEach(::append)
        SessionLog.addListener(onLine)
    }

    override fun onDestroy() {
        SessionLog.removeListener(onLine)
        super.onDestroy()
    }

    private fun append(line: String) {
        logView.append(line + "\n")
        if (follow) scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun copy() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(tr(R.string.phone_log_clip_label), logView.text))
        Toast.makeText(this, tr(R.string.phone_log_copied), Toast.LENGTH_SHORT).show()
    }

    /** Comparte el texto del registro (sin archivos: no hace falta un FileProvider). */
    private fun share() {
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, tr(R.string.phone_log_subject, SessionLog.file?.name.orEmpty()))
                .putExtra(Intent.EXTRA_TEXT, logView.text.toString()),
            tr(R.string.phone_log_share_chooser),
        ))
    }
}
