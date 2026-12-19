package top.niunaijun.blackboxa.util

import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackboxa.R

/** Approval panel + Auto Approve settings dialog. */
object ApprovalUiHelper {

    fun showApprovalSettings(context: Context) {
        val pad = (20 * context.resources.displayMetrics.density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        fun addSwitch(titleRes: Int, summaryRes: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = pad / 2 }
            }
            val switch = SwitchCompat(context).apply {
                setText(titleRes)
                isChecked = checked
                textSize = 15f
                setOnCheckedChangeListener { _, value -> onChange(value) }
            }
            val summary = TextView(context).apply {
                setText(summaryRes)
                textSize = 12.5f
                alpha = 0.75f
            }
            row.addView(switch)
            row.addView(summary)
            container.addView(row)
        }

        addSwitch(
            R.string.approval_panel_title,
            R.string.approval_panel_summary,
            ApprovalStore.isPanelEnabled(context)
        ) { ApprovalStore.setPanelEnabled(context, it) }

        addSwitch(
            R.string.auto_approve_browser_title,
            R.string.auto_approve_browser_summary,
            ApprovalStore.isAutoApprove(context, ApprovalType.BROWSER)
        ) { ApprovalStore.setAutoApprove(context, ApprovalType.BROWSER, it) }

        addSwitch(
            R.string.auto_approve_file_title,
            R.string.auto_approve_file_summary,
            ApprovalStore.isAutoApprove(context, ApprovalType.FILE)
        ) { ApprovalStore.setAutoApprove(context, ApprovalType.FILE, it) }

        addSwitch(
            R.string.auto_approve_shell_title,
            R.string.auto_approve_shell_summary,
            ApprovalStore.isAutoApprove(context, ApprovalType.SHELL)
        ) { ApprovalStore.setAutoApprove(context, ApprovalType.SHELL, it) }

        addSwitch(
            R.string.auto_approve_other_title,
            R.string.auto_approve_other_summary,
            ApprovalStore.isAutoApprove(context, ApprovalType.OTHER)
        ) { ApprovalStore.setAutoApprove(context, ApprovalType.OTHER, it) }

        // Unknown stays separate and defaults OFF; turning it on asks first.
        val unknownRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val unknownSwitch = SwitchCompat(context).apply {
            setText(R.string.auto_approve_unknown_title)
            isChecked = ApprovalStore.isAutoApprove(context, ApprovalType.UNKNOWN)
            textSize = 15f
        }
        unknownSwitch.setOnCheckedChangeListener { _, value ->
            if (!value) {
                ApprovalStore.setAutoApprove(context, ApprovalType.UNKNOWN, false)
            } else {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.auto_approve_unknown_title)
                    .setMessage(R.string.auto_approve_unknown_warning)
                    .setPositiveButton(R.string.auto_approve_unknown_confirm) { _, _ ->
                        ApprovalStore.setAutoApprove(context, ApprovalType.UNKNOWN, true)
                    }
                    .setNegativeButton(R.string.cancel) { _, _ ->
                        unknownSwitch.isChecked = false
                    }
                    .setOnCancelListener { unknownSwitch.isChecked = false }
                    .show()
            }
        }
        unknownRow.addView(unknownSwitch)
        unknownRow.addView(TextView(context).apply {
            setText(R.string.auto_approve_unknown_summary)
            textSize = 12.5f
            alpha = 0.75f
        })
        container.addView(unknownRow)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.approval_settings_title)
            .setView(ScrollView(context).apply { addView(container) })
            .setPositiveButton(R.string.done, null)
            .show()
    }
}
