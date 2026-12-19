package top.niunaijun.blackboxa.view.setting

import android.net.VpnService
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import android.net.Uri
import android.provider.OpenableColumns
import top.niunaijun.blackboxa.util.ApprovalUiHelper
import top.niunaijun.blackboxa.util.CloneBackupManager
import top.niunaijun.blackboxa.util.CloneBackupUiHelper
import top.niunaijun.blackboxa.util.ContextUtil.openShortcutPermissionSettings
import top.niunaijun.blackboxa.util.NetworkUiHelper
import top.niunaijun.blackboxa.util.OAuthLoginMode
import top.niunaijun.blackboxa.util.OAuthModeStore
import top.niunaijun.blackboxa.util.PrivacyLockManager
import top.niunaijun.blackboxa.util.TunnelCoordinator
import top.niunaijun.blackboxa.util.UiPreferencesStore
import top.niunaijun.blackboxa.util.WireGuardConfigStore
import top.niunaijun.blackboxa.util.XrayUiHelper
import top.niunaijun.blackboxa.util.toast
import top.niunaijun.blackboxa.view.bubble.FloatingBubbleService
import top.niunaijun.blackboxa.view.gms.GmsManagerActivity
import top.niunaijun.blackboxa.view.vpn.KeepSlotAliveService
import top.niunaijun.blackboxa.view.vpn.WireGuardVpnService
import top.niunaijun.blackboxa.view.vpn.XrayVpnService

class SettingFragment : PreferenceFragmentCompat() {

    private var floatingBubblePref: SwitchPreferenceCompat? = null

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    private val wireGuardConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val ctx = context ?: return@registerForActivityResult
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                TunnelCoordinator.stopOthersForWireGuard(ctx)
                WireGuardVpnService.start(ctx)
                toast(R.string.wireguard_engine_pending)
            }
        }

    private val xrayConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val ctx = context ?: return@registerForActivityResult
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                TunnelCoordinator.stopOthersForXray(ctx)
                XrayVpnService.start(ctx)
                toast(R.string.xray_starting)
            }
        }

    private val wireGuardImportLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val ctx = context ?: return@registerForActivityResult
            if (uri == null) return@registerForActivityResult
            Thread {
                val outcome = runCatching {
                    val raw = ctx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalArgumentException("File tidak bisa dibaca")
                    WireGuardConfigStore.import(ctx, displayName(uri), raw)
                }
                activity?.runOnUiThread {
                    outcome.onSuccess { toast(getString(R.string.wireguard_imported, it.name)) }
                        .onFailure {
                            toast(
                                getString(
                                    R.string.wireguard_import_failed,
                                    it.message ?: "unknown"
                                )
                            )
                        }
                    findPreference<Preference>("notif_check_pref")?.setOnPreferenceClickListener {
            ApprovalUiHelper.showNotificationChecklist(requireContext())
            true
        }

        refreshWireGuardSummary()
                }
            }.start()
        }

    private fun displayName(uri: Uri): String {
        val ctx = context ?: return "WireGuard"
        runCatching {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { return it }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "WireGuard"
    }

    private fun refreshWireGuardSummary() {
        val ctx = context ?: return
        val pref = findPreference<Preference>("wireguard_pref") ?: return
        val current = WireGuardConfigStore.current(ctx)
        pref.summary = current?.summary() ?: getString(R.string.wireguard_summary)
    }

    private fun showWireGuardDialog() {
        val ctx = requireContext()
        val current = WireGuardConfigStore.current(ctx)
        val message = buildString {
            append(current?.summary() ?: getString(R.string.wireguard_none))
            append("\n\n")
            append(getString(R.string.wireguard_engine_pending))
            append("\n\n")
            append(getString(R.string.wireguard_single_tunnel_note))
        }
        val builder = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.wireguard_title)
            .setMessage(message)
            .setPositiveButton(R.string.wireguard_import) { _, _ ->
                wireGuardImportLauncher.launch(arrayOf("*/*"))
            }
            .setNegativeButton(R.string.cancel, null)
        if (current != null) {
            builder.setNeutralButton(R.string.wireguard_start) { _, _ ->
                val consent = VpnService.prepare(ctx)
                if (consent != null) {
                    wireGuardConsentLauncher.launch(consent)
                } else {
                    TunnelCoordinator.stopOthersForWireGuard(ctx)
                    WireGuardVpnService.start(ctx)
                    toast(R.string.wireguard_engine_pending)
                }
            }
        }
        builder.show()
    }

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val ctx = context ?: return@registerForActivityResult
            if (FloatingBubbleService.canDrawOverlays(ctx)) {
                AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(true)
                floatingBubblePref?.isChecked = true
                FloatingBubbleService.syncState(ctx)
                toast(R.string.floating_bubble_enabled)
            } else {
                AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(false)
                floatingBubblePref?.isChecked = false
            }
        }

    private val exportAllLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val ctx = context ?: return@registerForActivityResult
            if (uri == null) return@registerForActivityResult
            CloneBackupUiHelper.exportToUri(ctx, null, uri) { _, msg ->
                toast(msg)
            }
        }

    private val importBackupLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val ctx = context ?: return@registerForActivityResult
            if (uri == null) return@registerForActivityResult
            CloneBackupUiHelper.inspectAndImportUri(ctx, uri) { _, msg ->
                toast(msg)
            }
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.setting, rootKey)

        initHomeShortcuts()
        initPrivacyAndSecurity()
        initThemePreference()
        initOAuthModePreference()
        initBackupAndRestore()
        initGms()

        findPreference<Preference>("approval_settings_pref")?.setOnPreferenceClickListener {
            ApprovalUiHelper.showApprovalSettings(requireContext())
            true
        }

        findPreference<Preference>("accessibility_approval_pref")?.setOnPreferenceClickListener {
            ApprovalUiHelper.showAccessibilityApprovalSettings(requireContext())
            true
        }

        findPreference<Preference>("notif_check_pref")?.setOnPreferenceClickListener {
            ApprovalUiHelper.showNotificationChecklist(requireContext())
            true
        }

        refreshWireGuardSummary()
        findPreference<Preference>("wireguard_pref")?.setOnPreferenceClickListener {
            showWireGuardDialog()
            true
        }

        findPreference<Preference>("xray_pref")?.setOnPreferenceClickListener {
            activity?.let { act ->
                XrayUiHelper.showXrayDialog(act) { consent ->
                    xrayConsentLauncher.launch(consent)
                }
            }
            true
        }

        findPreference<Preference>("free_config_pref")?.setOnPreferenceClickListener {
            activity?.let { XrayUiHelper.showFreeConfigDialog(it) }
            true
        }

        findPreference<Preference>("connection_panel_pref")?.setOnPreferenceClickListener {
            activity?.let { XrayUiHelper.showConnectionPanel(it) }
            true
        }

        findPreference<SwitchPreferenceCompat>("keep_slot_alive")?.apply {
            isChecked = KeepSlotAliveService.isEnabled(requireContext())
            setOnPreferenceChangeListener { _, newValue ->
                KeepSlotAliveService.setEnabled(requireContext(), newValue == true)
                true
            }
        }

        findPreference<Preference>("network_ip_vpn_pref")?.setOnPreferenceClickListener {
            NetworkUiHelper.showGlobalIpAndVpnDialog(requireContext())
            true
        }

        bindEnvironmentToggle("root_hide", AppManager.mBlackBoxLoader.hideRoot()) {
            AppManager.mBlackBoxLoader.invalidHideRoot(it)
        }
        bindEnvironmentToggle("daemon_enable", AppManager.mBlackBoxLoader.daemonEnable()) {
            AppManager.mBlackBoxLoader.invalidDaemonEnable(it)
        }
        bindEnvironmentToggle("use_vpn_network", AppManager.mBlackBoxLoader.useVpnNetwork()) { enabled ->
            AppManager.mBlackBoxLoader.invalidUseVpnNetwork(enabled)
            if (enabled) {
                runCatching {
                    val vpnIntent = VpnService.prepare(requireContext())
                    if (vpnIntent != null) {
                        vpnPermissionLauncher.launch(vpnIntent)
                    }
                }
            }
        }
        bindEnvironmentToggle("disable_flag_secure", AppManager.mBlackBoxLoader.disableFlagSecure()) {
            AppManager.mBlackBoxLoader.invalidDisableFlagSecure(it)
        }
    }

    override fun onResume() {
        super.onResume()
        floatingBubblePref?.isChecked =
            AppManager.mBlackBoxLoader.floatingBubbleEnable() &&
                FloatingBubbleService.canDrawOverlays(requireContext())
    }

    private fun initPrivacyAndSecurity() {
        val ctx = requireContext()
        val appLockPref = findPreference<SwitchPreferenceCompat>("privacy_app_lock")
        appLockPref?.isChecked = PrivacyLockManager.isAppLockEnabled(ctx)
        appLockPref?.setOnPreferenceChangeListener { _, newValue ->
            val enable = newValue == true
            if (enable && !PrivacyLockManager.hasPin(ctx) && !PrivacyLockManager.isDeviceCredentialAvailable(ctx)) {
                PrivacyLockManager.showSetPinDialog(ctx) {
                    appLockPref.isChecked = true
                    toast(R.string.privacy_pin_saved)
                }
                false
            } else {
                PrivacyLockManager.setAppLockEnabled(ctx, enable)
                true
            }
        }

        findPreference<Preference>("privacy_set_pin")?.setOnPreferenceClickListener {
            PrivacyLockManager.showSetPinDialog(ctx) {
                appLockPref?.isChecked = true
                toast(R.string.privacy_pin_saved)
            }
            true
        }

        findPreference<SwitchPreferenceCompat>("privacy_flag_secure")?.apply {
            isChecked = PrivacyLockManager.isPrivacyScreenEnabled(ctx)
            setOnPreferenceChangeListener { _, newValue ->
                PrivacyLockManager.setPrivacyScreenEnabled(ctx, newValue == true)
                activity?.let { PrivacyLockManager.applyPrivacyFlag(it) }
                true
            }
        }
    }

    private fun initHomeShortcuts() {
        findPreference<SwitchPreferenceCompat>("auto_pin_shortcut")?.apply {
            isChecked = AppManager.mBlackBoxLoader.autoPinShortcut()
            setOnPreferenceChangeListener { _, newValue ->
                AppManager.mBlackBoxLoader.invalidAutoPinShortcut(newValue == true)
                true
            }
        }

        findPreference<Preference>("shortcut_permission")?.setOnPreferenceClickListener {
            requireContext().openShortcutPermissionSettings()
            true
        }

        findPreference<SwitchPreferenceCompat>("default_open_in_tab")?.apply {
            isChecked = UiPreferencesStore.isDefaultOpenInTab(requireContext())
            setOnPreferenceChangeListener { _, newValue ->
                UiPreferencesStore.setDefaultOpenInTab(requireContext(), newValue == true)
                true
            }
        }

        floatingBubblePref = findPreference<SwitchPreferenceCompat>("floating_bubble")?.apply {
            isChecked = AppManager.mBlackBoxLoader.floatingBubbleEnable() &&
                FloatingBubbleService.canDrawOverlays(requireContext())
            setOnPreferenceChangeListener { _, newValue ->
                val enable = (newValue == true)
                val ctx = requireContext()
                if (enable && !FloatingBubbleService.canDrawOverlays(ctx)) {
                    CloneBackupUiHelper.showOverlayPermissionDialog(ctx) { intent ->
                        overlayPermissionLauncher.launch(intent)
                    }
                    false
                } else {
                    AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(enable)
                    FloatingBubbleService.syncState(ctx)
                    toast(if (enable) R.string.floating_bubble_enabled else R.string.floating_bubble_disabled)
                    true
                }
            }
        }
    }

    private fun initOAuthModePreference() {
        val pref = findPreference<Preference>("oauth_login_mode_pref") ?: return
        val modes = arrayOf(
            OAuthLoginMode.HOST_BROWSER,
            OAuthLoginMode.IN_APP_SHARED,
            OAuthLoginMode.IN_APP_ISOLATED
        )
        val labels = arrayOf(
            getString(R.string.oauth_mode_host_browser),
            getString(R.string.oauth_mode_in_app_shared),
            getString(R.string.oauth_mode_in_app_isolated)
        )
        val updateSummary = {
            val idx = modes.indexOf(OAuthModeStore.getMode(requireContext())).coerceAtLeast(0)
            pref.summary = labels[idx]
        }
        updateSummary()
        pref.setOnPreferenceClickListener {
            val currentIdx = modes.indexOf(OAuthModeStore.getMode(requireContext())).coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.oauth_login_mode_title)
                .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                    OAuthModeStore.setMode(requireContext(), modes[which])
                    updateSummary()
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            true
        }
    }

    private fun initThemePreference() {
        val pref = findPreference<Preference>("theme_mode") ?: return
        val modes = intArrayOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_NO,
            AppCompatDelegate.MODE_NIGHT_YES
        )
        val labels = arrayOf(
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        val updateSummary = {
            val idx = modes.indexOf(AppManager.mBlackBoxLoader.themeMode()).coerceAtLeast(0)
            pref.summary = labels[idx]
        }
        updateSummary()
        pref.setOnPreferenceClickListener {
            val currentIdx = modes.indexOf(AppManager.mBlackBoxLoader.themeMode()).coerceAtLeast(0)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.theme_mode_title)
                .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                    AppManager.mBlackBoxLoader.setThemeMode(modes[which])
                    updateSummary()
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            true
        }
    }

    private fun initBackupAndRestore() {
        findPreference<Preference>("export_all_clones_pref")?.setOnPreferenceClickListener {
            if (!CloneBackupUiHelper.hasAnyClones()) {
                toast(R.string.export_no_clones)
            } else {
                exportAllLauncher.launch(CloneBackupManager.buildSuggestedFilename())
            }
            true
        }

        findPreference<Preference>("import_clone_backup_pref")?.setOnPreferenceClickListener {
            importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            true
        }
    }

    private fun initGms() {
        val gmsManagerPreference = findPreference<Preference>("gms_manager") ?: return
        if (BlackBoxCore.get().isSupportGms) {
            gmsManagerPreference.setOnPreferenceClickListener {
                GmsManagerActivity.start(requireContext())
                true
            }
        } else {
            gmsManagerPreference.summary = getString(R.string.no_gms)
            gmsManagerPreference.isEnabled = false
        }
    }

    private fun bindEnvironmentToggle(
        key: String,
        initialValue: Boolean,
        onPersist: (Boolean) -> Unit
    ) {
        val pref = findPreference<SwitchPreferenceCompat>(key) ?: return
        pref.isChecked = initialValue
        pref.setOnPreferenceChangeListener { _, newValue ->
            onPersist(newValue == true)
            toast(R.string.restart_module)
            true
        }
    }
}
