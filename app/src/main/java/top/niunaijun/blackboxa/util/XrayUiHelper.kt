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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.view.vpn.XrayVpnService

/** Xray import/start/stop + free-config helper + connection status panel. */
object XrayUiHelper {

    fun showXrayDialog(activity: Activity, requestVpnConsent: (Intent) -> Unit) {
        val ctx = activity
        val current = XrayConfigStore.current(ctx)
        val status = when {
            XrayVpnService.isRunning -> ctx.getString(R.string.xray_status_running)
            XrayVpnService.lastError != null -> {
                val err = XrayVpnService.lastError!!
                val summary = when {
                    err.contains("config", true) || err.contains("parse", true) ->
                        ctx.getString(R.string.xray_error_config)
                    err.contains("dial", true) || err.contains("connect", true) ||
                        err.contains("timeout", true) ->
                        ctx.getString(R.string.xray_error_connect)
                    else -> ctx.getString(R.string.xray_error_generic)
                }
                // Full detail: truncating hid the root cause twice.
                val detail = err.replace(Regex("\\s+"), " ").take(2000)
                ctx.getString(R.string.xray_status_error, summary) +
                    "\n" + ctx.getString(R.string.xray_error_detail, detail)
            }
            else -> ctx.getString(R.string.xray_status_stopped)
        }
        val appVersion = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: "?"
        val message = buildString {
            append("MaxCloner v").append(appVersion).append("\n\n")
            append(current?.summary() ?: ctx.getString(R.string.xray_none))
            append("\n\n").append(status)
            append("\n\n").append(ctx.getString(R.string.wireguard_single_tunnel_note))
        }
        val builder = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.xray_title)
            .setMessage(message)
            .setPositiveButton(R.string.xray_import_paste) { _, _ ->
                showImportDialog(activity)
            }
            .setNegativeButton(R.string.cancel, null)
        if (current != null) {
            if (XrayVpnService.isRunning) {
                builder.setNeutralButton(R.string.wireguard_stop) { _, _ ->
                    XrayVpnService.stop(ctx)
                    toast(ctx, R.string.xray_stopped)
                }
            } else {
                builder.setNeutralButton(R.string.wireguard_start) { _, _ ->
                    TunnelCoordinator.stopOthersForXray(ctx)
                    val consent = VpnService.prepare(ctx)
                    if (consent != null) {
                        requestVpnConsent(consent)
                    } else {
                        XrayVpnService.start(ctx)
                        toast(ctx, R.string.xray_starting)
                    }
                }
            }
        }
        val dialog = builder.show()
        // Long-press to copy the full error detail.
        dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }

    fun showImportDialog(activity: Activity, prefill: String = "") {
        val ctx = activity
        val input = EditText(ctx).apply {
            hint = "vless://... atau vmess://..."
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
