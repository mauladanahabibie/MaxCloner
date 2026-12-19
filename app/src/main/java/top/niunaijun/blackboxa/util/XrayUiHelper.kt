package top.niunaijun.blackboxa.util

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity
import android.view.ViewGroup
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.view.vpn.XrayVpnService

/** Xray import/start/stop + free-config helper + connection status panel. */
object XrayUiHelper {

    fun showXrayDialog(activity: Activity, requestVpnConsent: (Intent) -> Unit) {
        val ctx = activity
        val current = XrayConfigStore.current(ctx)
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val appVersion = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: "?"

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }

        // Big on/off switch at the top — this IS the Start/Stop control.
        val switchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val switchLabel = TextView(ctx).apply {
            textSize = 18f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val spinner = CircularProgressIndicator(ctx).apply {
            isIndeterminate = true
            visibility = android.view.View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) }
        }
        val vpnSwitch = MaterialSwitch(ctx).apply {
            isChecked = XrayVpnService.isRunning
            isEnabled = current != null
        }
        switchRow.addView(switchLabel); switchRow.addView(spinner); switchRow.addView(vpnSwitch)
        container.addView(switchRow)

        // Protocol chips: auto-detected from imported config; tapping one
        // opens import with that protocol as the hint.
        val chips = ChipGroup(ctx).apply {
            isSingleSelection = true
            setPadding(0, dp(12), 0, 0)
        }
        listOf("VLESS", "VMess").forEach { proto ->
            val chip = Chip(ctx).apply {
                text = proto
                isCheckable = true
                isChecked = current?.protocol.equals(proto, ignoreCase = true)
                setOnClickListener { showImportDialog(activity, "", proto) }
            }
            chips.addView(chip)
        }
        container.addView(chips)

        val summaryText = TextView(ctx).apply {
            textSize = 14f
            setPadding(0, dp(12), 0, 0)
            text = if (current != null) current.summary()
                   else ctx.getString(R.string.xray_none_hint)
        }
        container.addView(summaryText)

        val statusText = TextView(ctx).apply {
            textSize = 13f
            alpha = 0.8f
            setPadding(0, dp(8), 0, 0)
            setTextIsSelectable(true)
        }
        container.addView(statusText)

        val noteText = TextView(ctx).apply {
            textSize = 12f
            alpha = 0.65f
            setPadding(0, dp(12), 0, dp(4))
            text = ctx.getString(R.string.wireguard_single_tunnel_note) +
                "\nMaxCloner v" + appVersion
        }
        container.addView(noteText)

        var refreshing = false
        fun refresh() {
            refreshing = true
            vpnSwitch.isChecked = XrayVpnService.isRunning
            refreshing = false
            switchLabel.text = ctx.getString(
                if (XrayVpnService.isRunning) R.string.xray_switch_on
                else R.string.xray_switch_off
            )
            val err = XrayVpnService.lastError
            statusText.text = when {
                XrayVpnService.isRunning -> ctx.getString(R.string.xray_status_running)
                err != null -> {
                    val summary = when {
                        err.contains("config", true) || err.contains("parse", true) ->
                            ctx.getString(R.string.xray_error_config)
                        err.contains("dial", true) || err.contains("connect", true) ||
                            err.contains("timeout", true) ->
                            ctx.getString(R.string.xray_error_connect)
                        else -> ctx.getString(R.string.xray_error_generic)
                    }
                    ctx.getString(R.string.xray_status_error, summary) + "\n" +
                        ctx.getString(
                            R.string.xray_error_detail,
                            err.replace(Regex("\\s+"), " ").take(2000)
                        )
                }
                current == null -> ctx.getString(R.string.xray_import_first)
                else -> ctx.getString(R.string.xray_status_stopped)
            }
        }
        refresh()

        vpnSwitch.setOnCheckedChangeListener { _, on ->
            if (refreshing) return@setOnCheckedChangeListener
            if (on) {
                spinner.visibility = android.view.View.VISIBLE
                vpnSwitch.isEnabled = false
                switchLabel.text = ctx.getString(R.string.xray_switch_starting)
                TunnelCoordinator.stopOthersForXray(ctx)
                val consent = VpnService.prepare(ctx)
                if (consent != null) {
                    requestVpnConsent(consent)
                } else {
                    XrayVpnService.start(ctx)
                }
                // Poll briefly so the switch settles to the real state.
                Thread {
                    repeat(20) {
                        Thread.sleep(500)
                        if (XrayVpnService.isRunning || XrayVpnService.lastError != null) {
                            return@repeat
                        }
                    }
                    activity.runOnUiThread {
                        spinner.visibility = android.view.View.GONE
                        vpnSwitch.isEnabled = current != null
                        refresh()
                    }
                }.start()
            } else {
                XrayVpnService.stop(ctx)
                toast(ctx, R.string.xray_stopped)
                refresh()
            }
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.xray_title)
            .setView(container)
            .setPositiveButton(R.string.xray_import_paste) { _, _ ->
                showImportDialog(activity)
            }
            .setNegativeButton(R.string.done, null)
            .show()
    }

    fun showImportDialog(activity: Activity, prefill: String = "", protocolHint: String? = null) {
        val ctx = activity
        val input = EditText(ctx).apply {
            hint = if (protocolHint != null) protocolHint.lowercase() + "://..." else "vless://... atau vmess://..."
            setText(prefill)
            minLines = 3
        }
        val pad = (16 * ctx.resources.displayMetrics.density).toInt()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.xray_import_title)
            .setView(container)
            .setPositiveButton(R.string.xray_import_button) { _, _ ->
                runCatching { XrayConfigStore.importLink(ctx, input.text.toString()) }
                    .onSuccess { toast(ctx, ctx.getString(R.string.wireguard_imported, it.name)) }
                    .onFailure {
                        toast(ctx, ctx.getString(R.string.wireguard_import_failed, it.message ?: "unknown"))
                    }
            }
            .setNeutralButton(R.string.xray_paste_clipboard) { _, _ ->
                val clip = clipboardText(ctx)
                if (clip.isNullOrBlank()) {
                    toast(ctx, R.string.xray_clipboard_empty)
                } else {
                    showImportDialog(activity, clip)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Free public configs helper: opens vpnlk.online, never scrapes it. */
    fun showFreeConfigDialog(activity: Activity) {
        val ctx = activity
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.free_config_title)
            .setMessage(R.string.free_config_warning)
            .setPositiveButton(R.string.free_config_open) { _, _ ->
                runCatching {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://vpnlk.online/"))
                    )
                }
            }
            .setNeutralButton(R.string.xray_paste_clipboard) { _, _ ->
                val clip = clipboardText(ctx)
                if (clip.isNullOrBlank()) {
                    toast(ctx, R.string.xray_clipboard_empty)
                } else {
                    showImportDialog(activity, clip)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Connection status + exit IP panel with refresh. */
    fun showConnectionPanel(activity: Activity) {
        val ctx = activity
        val pad = (16 * ctx.resources.displayMetrics.density).toInt()
        val text = TextView(ctx).apply {
            setPadding(pad, pad / 2, pad, 0)
            text = ctx.getString(
                R.string.connection_panel_body,
                TunnelCoordinator.modeLabel(ctx),
                ctx.getString(R.string.connection_ip_loading)
            )
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.connection_panel_title)
            .setView(text)
            .setPositiveButton(R.string.connection_refresh) { _, _ ->
                showConnectionPanel(activity)
            }
            .setNegativeButton(R.string.done, null)
            .show()
        Thread {
            val result = NetworkIpChecker.fetchPublicIp(ctx)
            val ipText = if (result.success) {
                buildString {
                    append(result.ip)
                    val loc = result.locationDisplay()
                    if (loc.isNotBlank()) append(" ($loc)")
                    if (result.isp.isNotBlank()) append("\n").append(result.isp)
                    append("\n").append(result.transportLabel)
                    append(" - ").append(result.latencyMs).append(" ms")
                }
            } else {
                ctx.getString(
                    R.string.connection_ip_failed,
                    result.errorMessage ?: "unknown"
                )
            }
            activity.runOnUiThread {
                if (dialog.isShowing) {
                    text.text = ctx.getString(
                        R.string.connection_panel_body,
                        TunnelCoordinator.modeLabel(ctx),
                        ipText
                    )
                }
            }
        }.start()
    }

    private fun clipboardText(ctx: Context): String? {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        return cm?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()
    }

    private fun toast(ctx: Context, resId: Int) =
        android.widget.Toast.makeText(ctx, resId, android.widget.Toast.LENGTH_SHORT).show()

    private fun toast(ctx: Context, msg: String) =
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
}
