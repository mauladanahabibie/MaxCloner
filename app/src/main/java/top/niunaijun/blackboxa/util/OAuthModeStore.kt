package top.niunaijun.blackboxa.util

import android.content.Context
import java.io.File
import java.util.Properties

/**
 * Persists user preference for how cloned apps handle third-party OAuth logins
 * (Google, Discord, etc.) in a cross-process properties file readable by :pX processes.
 */
enum class OAuthLoginMode(val id: String) {
    HOST_BROWSER("host_browser"),
    IN_APP_SHARED("in_app_shared"),
    IN_APP_ISOLATED("in_app_isolated");

    companion object {
        fun fromId(raw: String?): OAuthLoginMode =
            entries.firstOrNull { it.id == raw } ?: IN_APP_SHARED
    }
}

data class PendingOAuthTarget(
    val packageName: String,
    val userId: Int,
    val timestampMs: Long
)

object OAuthModeStore {

    private const val PREFS_FILE = "oauth_prefs.properties"
    private const val PENDING_FILE = "oauth_pending.properties"
    private const val KEY_MODE = "mode"
    private const val KEY_PENDING_PKG = "pending_pkg"
    private const val KEY_PENDING_USER = "pending_user"
    private const val KEY_PENDING_TS = "pending_ts"
    private const val PENDING_TTL_MS = 10 * 60 * 1000L // 10 minutes

    fun getMode(context: Context): OAuthLoginMode {
        val file = File(context.applicationContext.filesDir, PREFS_FILE)
        if (!file.exists()) return OAuthLoginMode.IN_APP_SHARED
        return runCatching {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            OAuthLoginMode.fromId(props.getProperty(KEY_MODE))
        }.getOrDefault(OAuthLoginMode.IN_APP_SHARED)
    }

    fun setMode(context: Context, mode: OAuthLoginMode) {
        val file = File(context.applicationContext.filesDir, PREFS_FILE)
        runCatching {
            val props = Properties()
            props.setProperty(KEY_MODE, mode.id)
            file.outputStream().use { props.store(it, "MaxCloner OAuth Mode") }
        }
    }

    fun readPendingTarget(context: Context): PendingOAuthTarget? {
        val file = File(context.applicationContext.filesDir, PENDING_FILE)
        if (!file.exists()) return null
        return runCatching {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            val pkg = props.getProperty(KEY_PENDING_PKG)?.trim().orEmpty()
            val uid = props.getProperty(KEY_PENDING_USER)?.toIntOrNull() ?: return null
            val ts = props.getProperty(KEY_PENDING_TS)?.toLongOrNull() ?: 0L
            if (pkg.isBlank() || System.currentTimeMillis() - ts > PENDING_TTL_MS) {
                null
            } else {
                PendingOAuthTarget(pkg, uid, ts)
            }
        }.getOrNull()
    }

    fun clearPendingTarget(context: Context) {
        runCatching {
            File(context.applicationContext.filesDir, PENDING_FILE).delete()
        }
    }
}
