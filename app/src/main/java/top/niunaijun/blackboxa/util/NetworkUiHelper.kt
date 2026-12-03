package top.niunaijun.blackboxa.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.databinding.DialogCloneNetworkBinding
import top.niunaijun.blackboxa.databinding.DialogNetworkIpBinding

/**
 * Coordinates the Global IP/VPN Integration dialog, Per-Clone IP/VPN/Proxy dialog,
 * and VPN Guard launch warning.
 */
object NetworkUiHelper {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun showGlobalIpAndVpnDialog(context: Context) {
        val inflater = LayoutInflater.from(context)
        val binding = DialogNetworkIpBinding.inflate(inflater)

        fun renderIpResult(result: IpCheckResult) {
            binding.pbIpCheck.visibility = View.GONE
            binding.btnRefreshIp.isEnabled = true

            if (result.isVpnActive) {
                binding.tvVpnStatusBadge.setBackgroundResource(R.drawable.bg_pill_success)
                binding.tvVpnStatusBadge.setTextColor(
                    ContextCompat.getColor(context, R.color.mc_on_success_container)
                )
                binding.tvVpnStatusBadge.text = if (!result.vpnInterface.isNullOrBlank()) {
                    context.getString(R.string.vpn_status_active, result.vpnInterface)
                } else {
                    context.getString(R.string.vpn_status_active_simple)
                }
            } else {
                binding.tvVpnStatusBadge.setBackgroundResource(R.drawable.bg_pill_warning)
                binding.tvVpnStatusBadge.setTextColor(
                    ContextCompat.getColor(context, R.color.mc_on_warning_container)
                )
                binding.tvVpnStatusBadge.text = context.getString(R.string.vpn_status_direct)
            }

            if (result.success) {
                binding.tvPublicIpValue.text = result.ip
                val loc = result.locationDisplay().ifEmpty { result.transportLabel }
                binding.tvIpDetails.text = if (result.isp.isNotBlank()) {
                    context.getString(R.string.ip_meta_format, loc, result.isp, result.latencyMs)
                } else {
                    context.getString(R.string.ip_meta_no_isp, loc, result.latencyMs)
                }
            } else {
                binding.tvPublicIpValue.text = "-"
                binding.tvIpDetails.text = context.getString(
                    R.string.ip_check_failed,
                    result.errorMessage ?: "offline"
                )
            }
        }

        fun runIpCheck() {
            binding.pbIpCheck.visibility = View.VISIBLE
            binding.btnRefreshIp.isEnabled = false
            binding.tvVpnStatusBadge.setBackgroundResource(R.drawable.bg_pill_muted)
            binding.tvVpnStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.mc_text_secondary))
            binding.tvVpnStatusBadge.text = context.getString(R.string.checking_ip_status)
            Thread({
                val res = NetworkIpChecker.fetchPublicIp(context, null)
                mainHandler.post { renderIpResult(res) }
            }, "GlobalIpCheck").start()
        }

        fun populateVpnApps() {
            binding.vpnAppsContainer.removeAllViews()
            val vpnApps = VpnAppIntegration.discoverInstalledVpnApps(context)
            val defaultPkg = UiPreferencesStore.getDefaultVpnPackage(context)
            if (vpnApps.isEmpty()) {
                binding.tvNoVpnApps.visibility = View.VISIBLE
                return
            }
            binding.tvNoVpnApps.visibility = View.GONE
            for (vpn in vpnApps) {
                val row = inflater.inflate(R.layout.item_vpn_app, binding.vpnAppsContainer, false)
                val ivIcon = row.findViewById<ImageView>(R.id.ivVpnAppIcon)
                val tvName = row.findViewById<TextView>(R.id.tvVpnAppName)
                val tvMeta = row.findViewById<TextView>(R.id.tvVpnAppMeta)
                val btnDefault = row.findViewById<TextView>(R.id.btnVpnSetDefault)
                val btnOpen = row.findViewById<TextView>(R.id.btnVpnLaunch)

                ivIcon.setImageDrawable(
                    vpn.icon ?: ContextCompat.getDrawable(context, R.drawable.ic_vpn_key)
                )
                tvName.text = vpn.name
                tvMeta.text = vpn.localProxyPreset?.summary()?.takeIf { it.isNotEmpty() }
                    ?: vpn.packageName

                val isDefault = vpn.packageName == defaultPkg
                if (isDefault) {
                    btnDefault.setText(R.string.default_vpn_badge)
                    btnDefault.setBackgroundResource(R.drawable.bg_pill_success)
                    btnDefault.setTextColor(ContextCompat.getColor(context, R.color.mc_on_success_container))
                } else {
                    btnDefault.setText(R.string.set_default_vpn)
                    btnDefault.setBackgroundResource(R.drawable.bg_pill_muted)
                    btnDefault.setTextColor(ContextCompat.getColor(context, R.color.mc_text_secondary))
                }

                btnDefault.setOnClickListener {
                    val nextPkg = if (isDefault) null else vpn.packageName
                    UiPreferencesStore.setDefaultVpnPackage(context, nextPkg)
                    populateVpnApps()
                }
                btnOpen.setOnClickListener {
                    VpnAppIntegration.launchVpnApp(context, vpn.packageName)
                }
                binding.vpnAppsContainer.addView(row)
            }
        }

        binding.tvPublicIpValue.setOnClickListener {
            val ip = binding.tvPublicIpValue.text?.toString()?.trim().orEmpty()
            if (ip.isNotEmpty() && ip != "..." && ip != "-") {
                copyToClipboard(context, ip)
            }
        }
        binding.btnRefreshIp.setOnClickListener { runIpCheck() }
        binding.btnOpenSystemVpnSettings.setOnClickListener {
            VpnAppIntegration.openSystemVpnSettings(context)
        }

        populateVpnApps()
        runIpCheck()

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.network_ip_vpn_title)
            .setView(binding.root)
            .setPositiveButton(R.string.done, null)
            .show()
    }

    fun showCloneNetworkDialog(
        context: Context,
        info: AppInfo,
        onSaved: () -> Unit = {}
    ) {
        val inflater = LayoutInflater.from(context)
        val binding = DialogCloneNetworkBinding.inflate(inflater)

        val userId = info.userId
        val pkg = info.packageName
        var selectedVpnPkg = CloneMetadataStore.getLinkedVpnPackage(context, userId, pkg)
        val initialProxy = CloneMetadataStore.getProxyConfig(context, userId, pkg)

        binding.switchRequireVpn.isChecked = CloneMetadataStore.isRequireVpn(context, userId, pkg)
        binding.rowCloneVpnGuard.setOnClickListener { binding.switchRequireVpn.toggle() }

        fun resolveEffectiveVpnPkg(): String? =
            selectedVpnPkg ?: UiPreferencesStore.getDefaultVpnPackage(context)

        fun updateLinkedVpnUi() {
            val explicitLabel = VpnAppIntegration.getAppLabel(context, selectedVpnPkg)
            val defaultLabel = VpnAppIntegration.getAppLabel(context, UiPreferencesStore.getDefaultVpnPackage(context))
            binding.tvCloneLinkedVpn.text = when {
                explicitLabel != null -> explicitLabel
                defaultLabel != null -> "${context.getString(R.string.linked_vpn_follow_default)} ($defaultLabel)"
                else -> context.getString(R.string.linked_vpn_follow_default)
            }
        }

        when (initialProxy.type) {
            CloneProxyConfig.ProxyType.HTTP -> binding.chipProxyHttp.isChecked = true
            CloneProxyConfig.ProxyType.SOCKS5 -> binding.chipProxySocks5.isChecked = true
            CloneProxyConfig.ProxyType.NONE -> binding.chipProxyNone.isChecked = true
        }
        binding.etProxyHost.setText(initialProxy.host)
        if (initialProxy.port > 0) binding.etProxyPort.setText(initialProxy.port.toString())
        binding.etProxyUser.setText(initialProxy.username)
        binding.etProxyPass.setText(initialProxy.password)

        fun updateProxyFieldsVisibility() {
            val show = !binding.chipProxyNone.isChecked
            binding.proxyFieldsContainer.visibility = if (show) View.VISIBLE else View.GONE
        }
        updateProxyFieldsVisibility()
        updateLinkedVpnUi()

        binding.proxyModeChipGroup.setOnCheckedStateChangeListener { _, _ ->
            updateProxyFieldsVisibility()
        }

        binding.btnPresetV2ray.setOnClickListener {
            binding.chipProxySocks5.isChecked = true
            binding.etProxyHost.setText("127.0.0.1")
            binding.etProxyPort.setText("10808")
        }
        binding.btnPresetClash.setOnClickListener {
            binding.chipProxyHttp.isChecked = true
            binding.etProxyHost.setText("127.0.0.1")
            binding.etProxyPort.setText("7890")
        }
        binding.btnPresetOrbot.setOnClickListener {
            binding.chipProxySocks5.isChecked = true
            binding.etProxyHost.setText("127.0.0.1")
            binding.etProxyPort.setText("9050")
        }

        fun buildProxyFromInputs(): CloneProxyConfig? {
            if (binding.chipProxyNone.isChecked) return CloneProxyConfig.DISABLED
            val type = if (binding.chipProxySocks5.isChecked) {
                CloneProxyConfig.ProxyType.SOCKS5
            } else {
                CloneProxyConfig.ProxyType.HTTP
            }
            val host = binding.etProxyHost.text?.toString()?.trim().orEmpty()
            val port = binding.etProxyPort.text?.toString()?.trim()?.toIntOrNull() ?: 0
            if (host.isEmpty() || port !in 1..65535) return null
            val user = binding.etProxyUser.text?.toString()?.trim().orEmpty()
            val pass = binding.etProxyPass.text?.toString().orEmpty()
            return CloneProxyConfig(type, host, port, user, pass)
        }

        fun renderCloneIpResult(result: IpCheckResult) {
            binding.pbCloneIpCheck.visibility = View.GONE
            binding.btnCheckCloneIp.isEnabled = true
            binding.btnSaveCloneNetwork.isEnabled = true

            when {
                result.viaProxy -> {
                    binding.tvCloneVpnBadge.setBackgroundResource(R.drawable.bg_pill_primary)
                    binding.tvCloneVpnBadge.setTextColor(
                        ContextCompat.getColor(context, R.color.mc_on_primary_container)
                    )
                    binding.tvCloneVpnBadge.text = context.getString(
                        R.string.vpn_status_via_proxy,
                        result.proxySummary
                    )
                }
                result.isVpnActive -> {
                    binding.tvCloneVpnBadge.setBackgroundResource(R.drawable.bg_pill_success)
                    binding.tvCloneVpnBadge.setTextColor(
                        ContextCompat.getColor(context, R.color.mc_on_success_container)
                    )
                    binding.tvCloneVpnBadge.text = if (!result.vpnInterface.isNullOrBlank()) {
                        context.getString(R.string.vpn_status_active, result.vpnInterface)
                    } else {
                        context.getString(R.string.vpn_status_active_simple)
                    }
                }
                else -> {
                    binding.tvCloneVpnBadge.setBackgroundResource(R.drawable.bg_pill_warning)
                    binding.tvCloneVpnBadge.setTextColor(
                        ContextCompat.getColor(context, R.color.mc_on_warning_container)
                    )
                    binding.tvCloneVpnBadge.text = context.getString(R.string.vpn_status_direct)
                }
            }

            if (result.success) {
                binding.tvClonePublicIp.text = result.ip
                val loc = result.locationDisplay().ifEmpty { result.transportLabel }
                binding.tvCloneIpDetails.text = if (result.isp.isNotBlank()) {
                    context.getString(R.string.ip_meta_format, loc, result.isp, result.latencyMs)
                } else {
                    context.getString(R.string.ip_meta_no_isp, loc, result.latencyMs)
                }
            } else {
                binding.tvClonePublicIp.text = "-"
                binding.tvCloneIpDetails.text = context.getString(
                    R.string.ip_check_failed,
                    result.errorMessage ?: "offline"
                )
            }
        }

        fun runCloneIpCheck(proxyOverride: CloneProxyConfig) {
            binding.pbCloneIpCheck.visibility = View.VISIBLE
            binding.btnCheckCloneIp.isEnabled = false
            binding.tvCloneVpnBadge.setBackgroundResource(R.drawable.bg_pill_muted)
            binding.tvCloneVpnBadge.setTextColor(ContextCompat.getColor(context, R.color.mc_text_secondary))
            binding.tvCloneVpnBadge.text = context.getString(R.string.checking_ip_status)
            Thread({
                val res = NetworkIpChecker.fetchPublicIp(context, proxyOverride.takeIf { it.isActive() })
                mainHandler.post { renderCloneIpResult(res) }
            }, "CloneIpCheck").start()
        }

        binding.tvClonePublicIp.setOnClickListener {
            val ip = binding.tvClonePublicIp.text?.toString()?.trim().orEmpty()
            if (ip.isNotEmpty() && ip != "..." && ip != "-") {
                copyToClipboard(context, ip)
            }
        }

        binding.btnPickCloneVpn.setOnClickListener {
            val apps = VpnAppIntegration.discoverInstalledVpnApps(context)
            val labels = mutableListOf(context.getString(R.string.linked_vpn_follow_default))
            labels.addAll(apps.map { it.name })
            val currentIdx = if (selectedVpnPkg == null) 0 else {
                val found = apps.indexOfFirst { it.packageName == selectedVpnPkg }
                if (found >= 0) found + 1 else 0
            }
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.linked_vpn_title)
                .setSingleChoiceItems(labels.toTypedArray(), currentIdx) { dlg, which ->
                    selectedVpnPkg = if (which == 0) null else apps[which - 1].packageName
                    updateLinkedVpnUi()
                    dlg.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        binding.btnOpenCloneVpn.setOnClickListener {
            val targetPkg = resolveEffectiveVpnPkg()
            if (targetPkg != null && VpnAppIntegration.launchVpnApp(context, targetPkg)) {
                return@setOnClickListener
            }
            val firstDetected = VpnAppIntegration.discoverInstalledVpnApps(context).firstOrNull()
            if (firstDetected != null) {
                VpnAppIntegration.launchVpnApp(context, firstDetected.packageName)
            } else {
                VpnAppIntegration.openSystemVpnSettings(context)
            }
        }

        binding.btnCheckCloneIp.setOnClickListener {
            val proxy = buildProxyFromInputs()
            if (proxy == null) {
                Toast.makeText(context, R.string.proxy_invalid_input, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            runCloneIpCheck(proxy)
        }

        binding.btnSaveCloneNetwork.setOnClickListener {
            val proxy = buildProxyFromInputs()
            if (proxy == null) {
                Toast.makeText(context, R.string.proxy_invalid_input, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            CloneMetadataStore.setRequireVpn(context, userId, pkg, binding.switchRequireVpn.isChecked)
            CloneMetadataStore.setLinkedVpnPackage(context, userId, pkg, selectedVpnPkg)
            CloneMetadataStore.setProxyConfig(context, userId, pkg, proxy)
            Toast.makeText(context, R.string.proxy_saved_restart_hint, Toast.LENGTH_SHORT).show()
            onSaved()
            runCloneIpCheck(proxy)
        }

        runCloneIpCheck(initialProxy)

        val title = "${info.name} · ${AppManager.getSpaceDisplayName(userId)}"
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(binding.root)
            .setPositiveButton(R.string.done, null)
            .show()
    }

    fun showVpnGuardPrompt(
        context: Context,
        info: AppInfo,
        onProceedAnyway: () -> Unit
    ) {
        val linkedPkg = CloneMetadataStore.getLinkedVpnPackage(context, info.userId, info.packageName)
            ?: UiPreferencesStore.getDefaultVpnPackage(context)
            ?: VpnAppIntegration.discoverInstalledVpnApps(context).firstOrNull()?.packageName
        val vpnLabel = VpnAppIntegration.getAppLabel(context, linkedPkg)
            ?: context.getString(R.string.open_system_vpn_settings)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.vpn_guard_dialog_title)
            .setMessage(context.getString(R.string.vpn_guard_dialog_message, info.name))
            .setPositiveButton(context.getString(R.string.open_linked_vpn_btn, vpnLabel)) { _, _ ->
                if (linkedPkg != null && VpnAppIntegration.launchVpnApp(context, linkedPkg)) {
                    return@setPositiveButton
                }
                VpnAppIntegration.openSystemVpnSettings(context)
            }
            .setNeutralButton(R.string.open_anyway) { _, _ ->
                onProceedAnyway()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun copyToClipboard(context: Context, ip: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("IP", ip))
            Toast.makeText(context, context.getString(R.string.ip_copied, ip), Toast.LENGTH_SHORT).show()
        }
    }
}
