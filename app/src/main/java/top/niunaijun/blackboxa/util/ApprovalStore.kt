package top.niunaijun.blackboxa.util

import android.content.Context

/** Permission categories a Muse approval card can fall into. */
enum class ApprovalType(val id: String) {
    BROWSER("browser"),
    FILE("file"),
    SHELL("shell"),
    OTHER("other"),
    UNKNOWN("unknown");

    companion object {
        fun fromId(raw: String?): ApprovalType =
            entries.firstOrNull { it.id == raw } ?: UNKNOWN
    }
}

/**
 * Auto Approve rules, stored in SharedPreferences.
 * Every category defaults OFF. UNKNOWN is a separate explicit toggle:
 * a card we cannot classify is never auto-approved unless the user
 * deliberately turned that one on.
 */
object ApprovalStore {

    private const val PREF_NAME = "MaxClonerApprovalPrefs"
    private const val KEY_ENABLED = "approval_panel_enabled"
    private const val KEY_AUTO_PREFIX = "auto_approve_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isPanelEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    fun setPanelEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun isAutoApprove(context: Context, type: ApprovalType): Boolean =
        prefs(context).getBoolean(KEY_AUTO_PREFIX + type.id, false)

    fun setAutoApprove(context: Context, type: ApprovalType, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_PREFIX + type.id, enabled).apply()
    }


    /** YOLO mode: panel on + every category (including Unknown) auto-approved. */
    fun isYolo(context: Context): Boolean =
        isPanelEnabled(context) && ApprovalType.entries.all { isAutoApprove(context, it) }

    fun setYolo(context: Context, enabled: Boolean) {
        if (enabled) setPanelEnabled(context, true)
        ApprovalType.entries.forEach { setAutoApprove(context, it, enabled) }
    }

    fun shouldAutoApprove(context: Context, type: ApprovalType): Boolean =
        isPanelEnabled(context) && isAutoApprove(context, type)

    /** Best-effort classification from the card text. Order matters: shell > file > browser. */
    fun classify(text: String): ApprovalType {
        val t = text.lowercase()
        fun has(vararg words: String) = words.any { t.contains(it) }
        return when {
            has(
                "shell", "terminal", "command", "exec", "bash", "powershell",
                "run a script", "jalankan perintah", "perintah"
            ) -> ApprovalType.SHELL
            has(
                "file", "folder", "directory", "read ", "write ", "delete",
                "download", "upload", "berkas", "unduh", "unggah", "hapus"
            ) -> ApprovalType.FILE
            has(
                "browser", "website", "web page", "open ", "visit", "navigate",
                "url", "situs", "halaman web", "buka"
            ) -> ApprovalType.BROWSER
            has(
                "permission", "approve", "approval", "allow", "izin", "setuju"
            ) -> ApprovalType.OTHER
            else -> ApprovalType.UNKNOWN
        }
    }
}
