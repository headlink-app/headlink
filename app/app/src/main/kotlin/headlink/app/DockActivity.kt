package headlink.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import headlink.app.PhoneUi.button
import headlink.app.PhoneUi.card
import headlink.app.PhoneUi.dp
import headlink.app.PhoneUi.screen
import headlink.app.PhoneUi.section
import headlink.app.PhoneUi.text

/**
 * «Barra de apps»: las apps fijadas en la barra del dashboard ([DockApps]), para ordenarlas, quitarlas o agregar otras
 * con calma y el auto detenido. En el auto se fija y desfija manteniendo presionado un ícono.
 */
class DockActivity : Activity() {

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var list: LinearLayout
    private lateinit var addButton: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(screen {
            addView(text(tr(R.string.phone_dock_title), 26f, bold = true))
            addView(text(
                tr(R.string.phone_dock_intro, DockApps.SLOTS),
                14f, PhoneUi.MUTED,
            ).apply { setPadding(0, dp(6), 0, dp(4)) })
            addView(section(tr(R.string.phone_dock_section_pinned)))
            list = card {}
            addView(list, PhoneUi.matchWidth())
            addButton = button(tr(R.string.phone_dock_add)) { addApp() }
            addView(addButton, PhoneUi.matchWidth().apply { topMargin = dp(16) })
            addView(button(tr(R.string.phone_dock_reset_button), primary = false) { confirmReset() },
                PhoneUi.matchWidth().apply { topMargin = dp(10) })
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val pinned = DockApps.pinned(this)
        if (pinned.isEmpty()) {
            list.addView(text(tr(R.string.phone_dock_empty), 14f, PhoneUi.MUTED).apply {
                setPadding(dp(16), dp(16), dp(16), dp(16))
            })
        }
        pinned.forEachIndexed { i, pkg ->
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(8), dp(8))
                addView(ImageView(this@DockActivity).apply {
                    setImageDrawable(runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull())
                }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
                addView(text(label(pkg), 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(iconButton(R.drawable.ic_up, tr(R.string.phone_dock_move_left), enabled = i > 0) { DockApps.move(this@DockActivity, pkg, -1) })
                addView(iconButton(R.drawable.ic_down, tr(R.string.phone_dock_move_right), enabled = i < pinned.lastIndex) { DockApps.move(this@DockActivity, pkg, 1) })
                addView(iconButton(R.drawable.ic_close, tr(R.string.phone_dock_remove), enabled = true) { DockApps.unpin(this@DockActivity, pkg) })
            }, PhoneUi.matchWidth())
            if (i < pinned.lastIndex) list.addView(View(this).apply { setBackgroundColor(PhoneUi.CARD_HI) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(66) })
        }
        val full = pinned.size >= DockApps.SLOTS
        addButton.isEnabled = !full
        addButton.alpha = if (full) 0.4f else 1f
    }

    private fun iconButton(icon: Int, description: String, enabled: Boolean, action: () -> Unit) = View(this).apply {
        with(Icons) { setIcon(icon, dp(22), PhoneUi.FG) }
        contentDescription = description
        alpha = if (enabled) 1f else 0.25f
        isEnabled = enabled
        background = PhoneUi.pressable(PhoneUi.CARD, dp(20).toFloat())
        setOnClickListener { action(); refresh() }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
    }

    /** Apps con ícono que aún no están fijadas, por nombre. */
    private fun addApp() {
        val pinned = DockApps.pinned(this).toSet()
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != packageName && it !in pinned }
            .map { it to label(it) }
            .sortedBy { it.second.lowercase() }
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_dock_add_title))
            .setItems(apps.map { it.second }.toTypedArray()) { _, i ->
                if (!DockApps.pin(this, apps[i].first)) Toast.makeText(this, tr(R.string.phone_dock_full), Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    private fun confirmReset() {
        val names = DockApps.defaults(this).joinToString(tr(R.string.phone_list_separator)) { label(it) }.ifEmpty { tr(R.string.phone_dock_none_word) }
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.phone_dock_reset_title))
            .setMessage(tr(R.string.phone_dock_reset_message, names))
            .setPositiveButton(tr(R.string.phone_dock_reset_confirm)) { _, _ -> DockApps.reset(this); refresh() }
            .setNegativeButton(tr(R.string.phone_action_cancel), null)
            .show()
    }

    private fun label(pkg: String) =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
}
