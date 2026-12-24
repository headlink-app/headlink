package headlink.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import headlink.app.PhoneUi.button
import headlink.app.PhoneUi.card
import headlink.app.PhoneUi.dp
import headlink.app.PhoneUi.screen
import headlink.app.PhoneUi.text

/** «Datos móviles usados»: cuántos bajó cada Headapp desde la última vez que se restableció ([DataUsage]). */
class DataUsageActivity : Activity() {

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var total: TextView
    private lateinit var since: TextView
    private val amounts = mutableMapOf<HeadApp, TextView>()
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(screen {
            addView(text(tr(R.string.phone_usage_title), 26f, bold = true))
            addView(text(tr(R.string.phone_usage_intro), 14f, PhoneUi.MUTED).apply { setPadding(0, dp(6), 0, dp(16)) })
            addView(card {
                setPadding(dp(20), dp(18), dp(20), dp(18))
                addView(text(tr(R.string.phone_usage_total), 13f, PhoneUi.MUTED))
                total = text("", 34f, bold = true).also { addView(it) }
                since = text("", 13f, PhoneUi.MUTED).also { addView(it) }
            }, PhoneUi.matchWidth().apply { bottomMargin = dp(14) })
            addView(card {
                DataUsage.FEATURES.forEachIndexed { i, app ->
                    if (i > 0) addView(View(context).apply { setBackgroundColor(PhoneUi.CARD_HI) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(74) })
                    addView(appRow(app), PhoneUi.matchWidth())
                }
            }, PhoneUi.matchWidth().apply { bottomMargin = dp(20) })
            addView(button(tr(R.string.phone_usage_reset), primary = false) { confirmReset() }, PhoneUi.matchWidth())
        })
    }

    private fun appRow(app: HeadApp) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        addView(ImageView(context).apply { setImageDrawable(HeadApps.icon(context, app.pkg, theme = null)) },
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) })
        addView(text(tr(app.label), 16f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text("", 16f).also { amounts[app] = it }, PhoneUi.wrap())
    }

    /** A la vista, se actualiza solo: el auto puede estar usándolas. */
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun refresh() {
        total.text = DataUsage.size(this, DataUsage.total(this))
        since.text = DataUsage.sinceText(this)
        amounts.forEach { (app, view) -> view.text = DataUsage.size(this, DataUsage.of(this, app)) }
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_usage_reset_title))
            .setMessage(tr(R.string.phone_usage_reset_message))
            .setPositiveButton(tr(R.string.phone_usage_reset)) { _, _ -> DataUsage.reset(this); refresh() }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }
}
