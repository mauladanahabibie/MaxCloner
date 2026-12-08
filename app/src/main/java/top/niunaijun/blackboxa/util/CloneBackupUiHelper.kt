package top.niunaijun.blackboxa.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.view.base.LoadingActivity

/**
 * Shared UI coordinator for Overlay Permission prompts and Export/Import backup flows
 * across MainActivity and SettingFragment without duplicating dialog or threading code.
 */
object CloneBackupUiHelper {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun showOverlayPermissionDialog(context: Context, launchSettings: (Intent) -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.overlay_perm_dialog_title)
            .setMessage(R.string.overlay_perm_dialog_message)
            .setPositiveButton(R.string.open_permission_settings) { _, _ ->
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                launchSettings(intent)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun hasAnyClones(): Boolean {
        val core = BlackBoxCore.get()
        val hasAppClones = runCatching {
            core.users.any { user ->
                core.getInstalledApplications(0, user.id).isNotEmpty()
            }
        }.getOrDefault(false)
        if (hasAppClones) return true
        return runCatching {
            WebCloneStore.getAllProfiles(top.niunaijun.blackboxa.app.App.getContext()).isNotEmpty()
        }.getOrDefault(false)
    }

    fun exportToUri(
        context: Context,
        singleClone: AppInfo?,
        uri: Uri,
        loadingHost: LoadingActivity? = null,
        onFinished: (success: Boolean, message: String) -> Unit
    ) {
        val progress = showProgress(context, loadingHost, context.getString(R.string.exporting_backup_progress))
        Thread({
            val result = runCatching {
                if (singleClone != null) {
                    CloneBackupManager.exportSingleClone(context, singleClone, uri)
                } else {
                    CloneBackupManager.exportAllClones(context, uri)
                }
            }
            mainHandler.post {
                hideProgress(loadingHost, progress)
                result.onSuccess { manifest ->
                    val count = manifest.entries.size
                    val msg = if (count > 0) {
                        context.getString(R.string.export_success_msg, count)
                    } else {
                        context.getString(R.string.export_no_clones)
                    }
                    onFinished(count > 0, msg)
                }.onFailure { err ->
                    onFinished(
                        false,
                        context.getString(R.string.export_fail_msg, err.message ?: "unknown")
                    )
                }
            }
        }, "ExportCloneBackup").start()
    }

    fun inspectAndImportUri(
        context: Context,
        uri: Uri,
        loadingHost: LoadingActivity? = null,
        onFinished: (restoredCount: Int, message: String) -> Unit
    ) {
        val inspectProgress = showProgress(context, loadingHost, context.getString(R.string.importing_backup_progress))
        Thread({
            val inspectResult = runCatching { CloneBackupManager.inspectBackup(context, uri) }
            mainHandler.post {
                hideProgress(loadingHost, inspectProgress)
                inspectResult.onFailure { err ->
                    onFinished(0, context.getString(R.string.import_fail_msg, err.message ?: "unknown"))
                }.onSuccess { manifest ->
                    if (manifest.entries.isEmpty()) {
                        onFinished(0, context.getString(R.string.export_no_clones))
                        return@onSuccess
                    }
                    if (manifest.mode == CloneBackupManager.BackupMode.SINGLE && manifest.entries.size == 1) {
                        val entry = manifest.entries.first()
                        val spaceLabel = entry.spaceRemark?.takeIf { it.isNotBlank() }
                            ?: AppManager.getSpaceDisplayName(entry.userId)
                        MaterialAlertDialogBuilder(context)
                            .setTitle(context.getString(R.string.import_choice_title, entry.appName))
                            .setMessage(context.getString(R.string.import_choice_message, spaceLabel))
                            .setPositiveButton(context.getString(R.string.import_restore_original, spaceLabel)) { _, _ ->
                                executeImport(context, uri, false, loadingHost, onFinished)
                            }
                            .setNeutralButton(R.string.import_as_new_clone) { _, _ ->
                                executeImport(context, uri, true, loadingHost, onFinished)
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    } else {
                        executeImport(context, uri, false, loadingHost, onFinished)
                    }
                }
            }
        }, "InspectCloneBackup").start()
    }

    private fun executeImport(
        context: Context,
        uri: Uri,
        importAsNewSlotForSingle: Boolean,
        loadingHost: LoadingActivity?,
        onFinished: (restoredCount: Int, message: String) -> Unit
    ) {
        val progress = showProgress(context, loadingHost, context.getString(R.string.importing_backup_progress))
        Thread({
            val res = runCatching {
                CloneBackupManager.importBackup(context, uri, importAsNewSlotForSingle)
            }
            mainHandler.post {
                hideProgress(loadingHost, progress)
                res.onSuccess { importRes ->
                    val message = if (importRes.skippedPackages.isEmpty()) {
                        context.getString(R.string.import_success_msg, importRes.restoredCount)
                    } else {
                        context.getString(
                            R.string.import_partial_msg,
                            importRes.restoredCount,
                            importRes.skippedPackages.joinToString(", ")
                        )
                    }
                    onFinished(importRes.restoredCount, message)
                }.onFailure { err ->
                    onFinished(0, context.getString(R.string.import_fail_msg, err.message ?: "unknown"))
                }
            }
        }, "ExecuteCloneImport").start()
    }

    private fun showProgress(context: Context, loadingHost: LoadingActivity?, message: String): AlertDialog? {
        if (loadingHost != null) {
            loadingHost.showLoading(message)
            return null
        }
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_loading, null)
        view.findViewById<TextView>(R.id.tvLoadingMessage)?.text = message
        return MaterialAlertDialogBuilder(context)
            .setView(view)
            .setCancelable(false)
            .create()
            .apply { show() }
    }

    private fun hideProgress(loadingHost: LoadingActivity?, dialog: AlertDialog?) {
        if (loadingHost != null) {
            loadingHost.hideLoading()
        } else {
            runCatching { dialog?.dismiss() }
        }
    }
}
