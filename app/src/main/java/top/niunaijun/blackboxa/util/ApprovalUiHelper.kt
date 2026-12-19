package top.niunaijun.blackboxa.util

import android.content.Context
import android.content.Intent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.view.accessibility.CloneApprovalAccessibilityService

/** Approval panel + Auto Approve settings dialog. */
object ApprovalUiHelper {

    fun showApprovalSettings(context: Context) {
        val pad = (20 * context.resources.displayMetrics.density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val typeSwitches = mutableMapOf<ApprovalType, MaterialSwitch>()
        var panelSwitch: MaterialSwitch? = null
        var yoloSwitch: MaterialSwitch? = null
        var refreshing = false

        fun refresh() {
            refreshing = true
            panelSwitch?.isChecked = ApprovalStore.isPanelEnabled(context)
            typeSwitches.forEach { (type, sw) ->
                sw.isChecked = ApprovalStore.isAutoApprove(context, type)
            }
            yoloSwitch?.isChecked = ApprovalStore.isYolo(context)
            refreshing = false
        }

        fun addSwitch(
            titleRes: Int, summaryRes: Int, checked: Boolean,
            target: LinearLayout = container,
            onChange: (Boolean) -> Unit
        ): MaterialSwitch {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = pad }
            }
            val switch = MaterialSwitch(context).apply {
                setText(titleRes)
                isChecked = checked
                textSize = 16f
                setOnCheckedChangeListener { _, value ->
                    if (!refreshing) onChange(value)
                }
            }
            row.addView(switch)
            row.addView(TextView(context).apply {
                setText(summaryRes)
                textSize = 13f
                alpha = 0.75f
            })
            target.addView(row)
            return switch
        }

        // YOLO master toggle on top: ON = panel + every type incl. Unknown,
        // after one warning. OFF = all Auto Approve types off, panel as-is.
        yoloSwitch = addSwitch(
            R.string.yolo_mode_title,
            R.string.yolo_mode_summary,
            ApprovalStore.isYolo(context)
        ) { value ->
            if (!value) {
                ApprovalStore.setYolo(context, false)
                refresh()
            } else {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.yolo_mode_title)
                    .setMessage(R.string.yolo_mode_warning)
                    .setPositiveButton(R.string.yolo_mode_confirm) { _, _ ->
                        ApprovalStore.setYolo(context, true)
                        refresh()
                    }
                    .setNegativeButton(R.string.cancel) { _, _ -> refresh() }
                    .setOnCancelListener { refresh() }
                    .show()
            }
        }

        panelSwitch = addSwitch(
            R.string.approval_panel_title,
            R.string.approval_panel_summary,
            ApprovalStore.isPanelEnabled(context)
        ) {
            ApprovalStore.setPanelEnabled(context, it)
            refresh()
        }

        val advanced = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        container.addView(Button(context).apply {
            setText(R.string.advanced_settings)
            setOnClickListener {
                advanced.visibility =
                    if (advanced.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        })
        container.addView(advanced)

        val rows = listOf(
            Triple(ApprovalType.BROWSER, R.string.auto_approve_browser_title, R.string.auto_approve_browser_summary),
            Triple(ApprovalType.FILE, R.string.auto_approve_file_title, R.string.auto_approve_file_summary),
            Triple(ApprovalType.SHELL, R.string.auto_approve_shell_title, R.string.auto_approve_shell_summary),
            Triple(ApprovalType.OTHER, R.string.auto_approve_other_title, R.string.auto_approve_other_summary)
        )
        rows.forEach { (type, title, summary) ->
            typeSwitches[type] = addSwitch(
                title, summary, ApprovalStore.isAutoApprove(context, type), advanced
            ) {
                ApprovalStore.setAutoApprove(context, type, it)
                refresh()
            }
        }

        // Unknown stays separate and defaults OFF; turning it on asks first.
        typeSwitches[ApprovalType.UNKNOWN] = addSwitch(
            R.string.auto_approve_unknown_title,
            R.string.auto_approve_unknown_summary,
            ApprovalStore.isAutoApprove(context, ApprovalType.UNKNOWN),
            advanced
        ) { value ->
            if (!value) {
                ApprovalStore.setAutoApprove(context, ApprovalType.UNKNOWN, false)
                refresh()
            } else {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.auto_approve_unknown_title)
                    .setMessage(R.string.auto_approve_unknown_warning)
                    .setPositiveButton(R.string.auto_approve_unknown_confirm) { _, _ ->
                        ApprovalStore.setAutoApprove(context, ApprovalType.UNKNOWN, true)
                        refresh()
                    }
                    .setNegativeButton(R.string.cancel) { _, _ -> refresh() }
                    .setOnCancelListener { refresh() }
                    .show()
            }
        }

        // Trusted Rules input (muse2gate-style: domain/action keywords auto-approved for non-purchase cards)
        val trustedLabel = TextView(context).apply {
            setText(R.string.approval_trusted_rules_title)
            textSize = 14f
            setPadding(0, pad / 2, 0, 4)
        }
        val trustedInput = EditText(context).apply {
            setHint(R.string.approval_trusted_rules_hint)
            setText(ApprovalStore.getTrustedRulesRaw(context))
            textSize = 13.5f
            minLines = 2
            maxLines = 4
        }
        container.addView(trustedLabel)
        container.addView(trustedInput)
        container.addView(TextView(context).apply {
            setText(R.string.approval_purchase_guard_note)
            textSize = 12f
            alpha = 0.72f
            setPadding(0, 6, 0, pad / 2)
        })

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.approval_settings_title)
            .setView(ScrollView(context).apply { addView(container) })
            .setPositiveButton(R.string.done) { _, _ ->
                ApprovalStore.setTrustedRulesRaw(context, trustedInput.text?.toString().orEmpty())
            }
            .show()
    }

    /**
     * Explains the optional accessibility service for cloned apps and opens
     * Android Accessibility settings. The user must enable it manually there;
     * MaxCloner cannot (and does not) turn it on itself. Default is OFF.
     */
    fun showAccessibilityApprovalSettings(context: Context) {
        val status = if (CloneApprovalAccessibilityService.isEnabled(context)) {
            context.getString(R.string.accessibility_approval_status_on)
        } else {
            context.getString(R.string.accessibility_approval_status_off)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.accessibility_approval_dialog_title)
            .setMessage(context.getString(R.string.accessibility_approval_dialog_message, status))
            .setPositiveButton(R.string.accessibility_approval_open_settings) { _, _ ->
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Simple checklist for cloned-app notifications, in plain Indonesian. */
    fun showNotificationChecklist(context: Context) {
        val notifOn = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val accessOn = CloneApprovalAccessibilityService.isEnabled(context)
        fun label(on: Boolean) = context.getString(
            if (on) R.string.notif_on else R.string.notif_off
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.notif_check_title)
            .setMessage(context.getString(R.string.notif_check_body, label(notifOn), label(accessOn)))
            .setPositiveButton(R.string.notif_open_settings) { _, _ ->
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            .setNeutralButton(R.string.notif_test) { _, _ -> sendTestNotification(context) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun sendTestNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            nm.getNotificationChannel("approval_requests") == null
        ) {
            nm.createNotificationChannel(
                NotificationChannel(
                    "approval_requests",
                    context.getString(R.string.approval_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
        val notification = NotificationCompat.Builder(context, "approval_requests")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(context.getString(R.string.notif_test_title))
            .setContentText(context.getString(R.string.notif_test_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(4713, notification) }
    }
}
