package top.niunaijun.blackboxa.util

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ShortcutManager
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

/**
 * Persists per-clone customization (custom display label, pinned favorite, category override,
 * and notification toggle) and mirrors shared keys to filesDir/clone_metadata.properties so
 * the :blackbox server process can read them without cross-process SharedPreferences issues.
 */
object CloneMetadataStore {

    private const val PREF_NAME = "CloneMetadata"
    private const val MIRROR_FILE_NAME = "clone_metadata.properties"

    private const val PREFIX_LABEL = "label|"
    private const val PREFIX_FAV = "fav|"
    private const val PREFIX_CAT = "cat|"
    private const val PREFIX_NOTIF = "notif|"
    private const val PREFIX_REQ_VPN = "reqvpn|"
    private const val PREFIX_VPN_PKG = "vpnpkg|"
    private const val PREFIX_PROXY = "proxy|"

    @Volatile
    private var shortcutLabelCache: Map<String, String>? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun key(prefix: String, userId: Int, packageName: String): String =
        "$prefix$userId|$packageName"

    fun mirrorLabelKey(userId: Int, packageName: String): String = "label.$userId.$packageName"

    fun mirrorNotifKey(userId: Int, packageName: String): String = "notif.$userId.$packageName"

    fun mirrorProxyKey(userId: Int, packageName: String): String = "proxy.$userId.$packageName"

    fun getCustomLabel(context: Context, userId: Int, packageName: String): String? {
        val sp = prefs(context)
        val k = key(PREFIX_LABEL, userId, packageName)
        val direct = sp.getString(k, null)?.trim()?.takeIf { it.isNotEmpty() }
        if (direct != null) return direct

        // Fallback: inherit already-customized label from Home Screen pinned shortcuts.
        val fromShortcut = loadPinnedShortcutLabels(context)[ShortcutUtil.buildShortcutId(userId, packageName)]
            ?: return null
        val clean = fromShortcut.trim().takeIf { it.isNotEmpty() } ?: return null
        sp.edit().putString(k, clean).commit()
        updateMirrorProperty(context, mirrorLabelKey(userId, packageName), clean)
        return clean
    }

    fun setCustomLabel(context: Context, userId: Int, packageName: String, label: String?) {
        val clean = label?.trim()?.takeIf { it.isNotEmpty() }
        val editor = prefs(context).edit()
        val k = key(PREFIX_LABEL, userId, packageName)
        if (clean == null) {
            editor.remove(k)
        } else {
            editor.putString(k, clean)
        }
        editor.commit()
        updateMirrorProperty(context, mirrorLabelKey(userId, packageName), clean)
    }

    fun resolveDisplayName(
        context: Context,
        userId: Int,
        packageName: String,
        originalLabel: String
    ): String {
        return getCustomLabel(context, userId, packageName)
            ?.takeIf { it.isNotBlank() }
            ?: originalLabel
    }

    fun isPinnedFavorite(context: Context, userId: Int, packageName: String): Boolean =
        prefs(context).getBoolean(key(PREFIX_FAV, userId, packageName), false)

    fun setPinnedFavorite(context: Context, userId: Int, packageName: String, pinned: Boolean) {
        val k = key(PREFIX_FAV, userId, packageName)
        val editor = prefs(context).edit()
        if (pinned) editor.putBoolean(k, true) else editor.remove(k)
        editor.commit()
    }

    fun getCategoryOverride(context: Context, userId: Int, packageName: String): String? =
        prefs(context).getString(key(PREFIX_CAT, userId, packageName), null)

    fun setCategoryOverride(context: Context, userId: Int, packageName: String, categoryId: String?) {
        val k = key(PREFIX_CAT, userId, packageName)
        val editor = prefs(context).edit()
        if (categoryId.isNullOrBlank() || categoryId == AppCategoryDetector.AppCategory.ALL.id) {
            editor.remove(k)
        } else {
            editor.putString(k, categoryId)
        }
        editor.commit()
    }

    fun isNotificationEnabled(context: Context, userId: Int, packageName: String): Boolean =
        prefs(context).getBoolean(key(PREFIX_NOTIF, userId, packageName), true)

    fun setNotificationEnabled(context: Context, userId: Int, packageName: String, enabled: Boolean) {
        val k = key(PREFIX_NOTIF, userId, packageName)
        prefs(context).edit().putBoolean(k, enabled).commit()
        updateMirrorProperty(
            context,
            mirrorNotifKey(userId, packageName),
            if (enabled) null else "false"
        )
    }

    fun isRequireVpn(context: Context, userId: Int, packageName: String): Boolean =
        prefs(context).getBoolean(key(PREFIX_REQ_VPN, userId, packageName), false)

    fun setRequireVpn(context: Context, userId: Int, packageName: String, required: Boolean) {
        val k = key(PREFIX_REQ_VPN, userId, packageName)
        val editor = prefs(context).edit()
        if (required) editor.putBoolean(k, true) else editor.remove(k)
        editor.commit()
        updateMirrorProperty(
            context,
            mirrorReqVpnKey(userId, packageName),
            if (required) "true" else null
        )
    }

    fun readMirrorRequireVpn(filesDir: File, userId: Int, packageName: String): Boolean {
        val file = File(filesDir, MIRROR_FILE_NAME)
        if (!file.isFile) return false
        return runCatching {
            val props = Properties()
            FileInputStream(file).use { props.load(it) }
            props.getProperty(mirrorReqVpnKey(userId, packageName)) == "true"
        }.getOrDefault(false)
    }

    private fun mirrorReqVpnKey(userId: Int, packageName: String): String =
        "req_vpn.$userId.$packageName"

    fun getLinkedVpnPackage(context: Context, userId: Int, packageName: String): String? =
        prefs(context).getString(key(PREFIX_VPN_PKG, userId, packageName), null)
            ?.trim()?.takeIf { it.isNotEmpty() }

    fun setLinkedVpnPackage(context: Context, userId: Int, packageName: String, vpnPkg: String?) {
        val k = key(PREFIX_VPN_PKG, userId, packageName)
        val editor = prefs(context).edit()
        val clean = vpnPkg?.trim()?.takeIf { it.isNotEmpty() }
        if (clean == null) editor.remove(k) else editor.putString(k, clean)
        editor.commit()
    }

    fun getProxyConfig(context: Context, userId: Int, packageName: String): CloneProxyConfig {
        val raw = prefs(context).getString(key(PREFIX_PROXY, userId, packageName), null)
        return CloneProxyConfig.parse(raw)
    }

    fun setProxyConfig(context: Context, userId: Int, packageName: String, config: CloneProxyConfig) {
        val k = key(PREFIX_PROXY, userId, packageName)
        val serialized = config.serialize().takeIf { it.isNotEmpty() }
        val editor = prefs(context).edit()
        if (serialized == null) editor.remove(k) else editor.putString(k, serialized)
        editor.commit()
        updateMirrorProperty(context, mirrorProxyKey(userId, packageName), serialized)
    }

    fun readMirrorProxyConfig(filesDir: File?, userId: Int, packageName: String): CloneProxyConfig {
        if (filesDir == null) return CloneProxyConfig.DISABLED
        return runCatching {
            val file = File(filesDir, MIRROR_FILE_NAME)
            if (!file.isFile) return CloneProxyConfig.DISABLED
            val props = Properties()
            FileInputStream(file).use { props.load(it) }
            CloneProxyConfig.parse(props.getProperty(mirrorProxyKey(userId, packageName)))
        }.getOrDefault(CloneProxyConfig.DISABLED)
    }

    fun removeCloneMetadata(context: Context, userId: Int, packageName: String) {
        prefs(context).edit()
            .remove(key(PREFIX_LABEL, userId, packageName))
            .remove(key(PREFIX_FAV, userId, packageName))
            .remove(key(PREFIX_CAT, userId, packageName))
            .remove(key(PREFIX_NOTIF, userId, packageName))
            .remove(key(PREFIX_REQ_VPN, userId, packageName))
            .remove(key(PREFIX_VPN_PKG, userId, packageName))
            .remove(key(PREFIX_PROXY, userId, packageName))
            .commit()
        updateMirrorProperties(
            context,
            mapOf(
                mirrorLabelKey(userId, packageName) to null,
                mirrorNotifKey(userId, packageName) to null,
                mirrorProxyKey(userId, packageName) to null
            )
        )
    }

    fun invalidateShortcutLabelCache() {
        shortcutLabelCache = null
    }

    private fun loadPinnedShortcutLabels(context: Context): Map<String, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptyMap()
        shortcutLabelCache?.let { return it }
        val resolved = runCatching {
            val sm = context.applicationContext.getSystemService(ShortcutManager::class.java)
                ?: return@runCatching emptyMap()
            val map = mutableMapOf<String, String>()
            for (info in sm.pinnedShortcuts) {
                val id = info.id ?: continue
                val label = info.shortLabel?.toString()?.trim() ?: continue
                if (label.isEmpty()) continue
                if (id.startsWith("clone_")) {
                    val parts = id.split("_")
                    val baseId = if (parts.size >= 4 && parts.last().toLongOrNull() != null) {
                        parts.dropLast(1).joinToString("_")
                    } else {
                        id
                    }
                    map.putIfAbsent(baseId, label)
                }
                map.putIfAbsent(id, label)
            }
            map
        }.getOrDefault(emptyMap())
        shortcutLabelCache = resolved
        return resolved
    }

    private fun updateMirrorProperty(context: Context, propKey: String, value: String?) {
        updateMirrorProperties(context, mapOf(propKey to value))
    }

    @Synchronized
    private fun updateMirrorProperties(context: Context, updates: Map<String, String?>) {
        runCatching {
            val file = File(context.applicationContext.filesDir, MIRROR_FILE_NAME)
            val props = Properties()
            if (file.isFile) {
                FileInputStream(file).use { props.load(it) }
            }
            for ((k, v) in updates) {
                if (v == null) props.remove(k) else props.setProperty(k, v)
            }
            val tmp = File(file.parentFile, "$MIRROR_FILE_NAME.tmp")
            FileOutputStream(tmp).use { props.store(it, "MaxCloner clone metadata") }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { props.store(it, "MaxCloner clone metadata") }
                tmp.delete()
            }
        }
    }
}
