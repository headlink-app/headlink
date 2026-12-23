package headlink.app

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import headlink.app.PhoneUi.State
import headlink.app.PhoneUi.card
import headlink.app.PhoneUi.dp
import headlink.app.PhoneUi.row
import headlink.app.PhoneUi.screen
import headlink.app.PhoneUi.text

/** «Headapps»: las apps propias de Headlink ([HeadApps]), cada una con su interruptor y, si está activada, sus ajustes. */
class HeadAppsActivity : Activity() {

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(screen {
            addView(text(HeadApps.NAME, 26f, bold = true))
            addView(text(tr(R.string.phone_headapps_intro), 14f, PhoneUi.MUTED).apply { setPadding(0, dp(6), 0, dp(16)) })
            list = LinearLayout(this@HeadAppsActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(list, PhoneUi.matchWidth())
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        HeadApp.entries.forEach { list.addView(appCard(it), PhoneUi.matchWidth().apply { bottomMargin = dp(14) }) }
    }

    private fun appCard(app: HeadApp) = card {
        val on = HeadApps.enabled(this@HeadAppsActivity, app)
        val settings = if (on) app.settings() else emptyList()
        addView(header(app, on))
        settings.forEachIndexed { i, s ->
            if (i == 0) addView(View(context).apply { setBackgroundColor(PhoneUi.CARD_HI) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            addView(row(s.icon, tr(s.title), divider = i < settings.lastIndex) { s.change(this@HeadAppsActivity) { if (!isDestroyed) refresh() } }
                .apply {
                    val now = s.value(this@HeadAppsActivity)
                    update(now, State.OFF, tr(R.string.phone_action_change))
                }.view)
        }
    }

    private fun header(app: HeadApp, on: Boolean) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = PhoneUi.pressable(PhoneUi.CARD, 0f)
        addView(ImageView(context).apply { setImageDrawable(HeadApps.icon(context, app.pkg, theme = null)) },
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(14) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(tr(app.label), 18f, bold = true))
            addView(text(tr(app.about), 13f, PhoneUi.MUTED))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(ToggleSwitch(this@HeadAppsActivity, PhoneUi.BLUE, PhoneUi.CARD_HI).apply { setOn(on) },
            LinearLayout.LayoutParams(dp(48), dp(28)).apply { marginStart = dp(12) })
        contentDescription = tr(app.label)
        setOnClickListener { HeadApps.setEnabled(this@HeadAppsActivity, app, !on); refresh() }
    }
}
