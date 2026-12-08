package top.niunaijun.blackboxa.util

import android.content.Context
import android.content.SharedPreferences
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.data.AppsRepository

enum class CloneLayoutMode(val id: String, val spanCount: Int, val labelRes: Int) {
    LIST("list", 1, R.string.layout_mode_list),
    GRID_2("grid_2", 2, R.string.layout_mode_grid2),
    GRID_3("grid_3", 3, R.string.layout_mode_grid3),
    GRID_4("grid_4", 4, R.string.layout_mode_grid4);

    fun next(): CloneLayoutMode = when (this) {
        LIST -> GRID_2
        GRID_2 -> GRID_3
        GRID_3 -> GRID_4
        GRID_4 -> LIST
    }

    companion object {
        fun fromId(raw: String?, fallback: CloneLayoutMode): CloneLayoutMode {
            return entries.firstOrNull { it.id == raw } ?: fallback
        }
    }
}

/**
 * Synchronous (.commit) UI state persistence with strictly separate keys
 * for the Main Screen and the Floating Quick Switcher overlay.
 */
object UiPreferencesStore {

    private const val PREF_NAME = "MaxClonerUiPrefs"

    const val KEY_MAIN_LAYOUT_MODE = "main_layout_mode"
    const val KEY_MAIN_GROUP_SAME_APP = "main_group_same_app"
    const val KEY_MAIN_CATEGORY = "main_selected_category"
    const val KEY_MAIN_LAST_SPACE_ID = "main_last_space_user_id"

    const val KEY_FLOATING_LAYOUT_MODE = "floating_layout_mode"
    const val KEY_FLOATING_GROUP_SAME_APP = "floating_group_same_app"
    const val KEY_FLOATING_CATEGORY = "floating_selected_category"
    const val KEY_NOTIF_PERM_ASKED = "notif_perm_prompted"
    const val KEY_DEFAULT_VPN_PKG = "default_vpn_package"
    const val KEY_DEFAULT_OPEN_IN_TAB = "default_open_in_tab"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    // ---- Main Screen UI state ----

    fun getMainLayoutMode(context: Context): CloneLayoutMode =
        CloneLayoutMode.fromId(prefs(context).getString(KEY_MAIN_LAYOUT_MODE, null), CloneLayoutMode.LIST)

    fun setMainLayoutMode(context: Context, mode: CloneLayoutMode) {
        prefs(context).edit().putString(KEY_MAIN_LAYOUT_MODE, mode.id).commit()
    }

    fun isMainGroupSameApp(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MAIN_GROUP_SAME_APP, true)

    fun setMainGroupSameApp(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MAIN_GROUP_SAME_APP, enabled).commit()
    }

    fun getMainCategory(context: Context): String =
        prefs(context).getString(KEY_MAIN_CATEGORY, AppCategoryDetector.AppCategory.ALL.id)
            ?: AppCategoryDetector.AppCategory.ALL.id

    fun setMainCategory(context: Context, categoryId: String) {
        prefs(context).edit().putString(KEY_MAIN_CATEGORY, categoryId).commit()
    }

    fun getLastSpaceUserId(context: Context): Int =
        prefs(context).getInt(KEY_MAIN_LAST_SPACE_ID, AppsRepository.ALL_USERS_ID)

    fun setLastSpaceUserId(context: Context, userId: Int) {
        prefs(context).edit().putInt(KEY_MAIN_LAST_SPACE_ID, userId).commit()
    }

    // ---- Floating Quick Switcher UI state (strictly independent) ----

    fun getFloatingLayoutMode(context: Context): CloneLayoutMode =
        CloneLayoutMode.fromId(prefs(context).getString(KEY_FLOATING_LAYOUT_MODE, null), CloneLayoutMode.GRID_3)

    fun setFloatingLayoutMode(context: Context, mode: CloneLayoutMode) {
        prefs(context).edit().putString(KEY_FLOATING_LAYOUT_MODE, mode.id).commit()
    }

    fun isFloatingGroupSameApp(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FLOATING_GROUP_SAME_APP, true)

    fun setFloatingGroupSameApp(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FLOATING_GROUP_SAME_APP, enabled).commit()
    }

    fun getFloatingCategory(context: Context): String =
        prefs(context).getString(KEY_FLOATING_CATEGORY, AppCategoryDetector.AppCategory.ALL.id)
            ?: AppCategoryDetector.AppCategory.ALL.id

    fun setFloatingCategory(context: Context, categoryId: String) {
        prefs(context).edit().putString(KEY_FLOATING_CATEGORY, categoryId).commit()
    }

    fun hasPromptedNotificationPermission(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NOTIF_PERM_ASKED, false)

    fun markNotificationPermissionPrompted(context: Context) {
        prefs(context).edit().putBoolean(KEY_NOTIF_PERM_ASKED, true).commit()
    }

    fun getDefaultVpnPackage(context: Context): String? =
        prefs(context).getString(KEY_DEFAULT_VPN_PKG, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setDefaultVpnPackage(context: Context, packageName: String?) {
        val editor = prefs(context).edit()
        val clean = packageName?.trim()?.takeIf { it.isNotEmpty() }
        if (clean == null) editor.remove(KEY_DEFAULT_VPN_PKG) else editor.putString(KEY_DEFAULT_VPN_PKG, clean)
        editor.commit()
    }

    fun isDefaultOpenInTab(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DEFAULT_OPEN_IN_TAB, false)

    fun setDefaultOpenInTab(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DEFAULT_OPEN_IN_TAB, enabled).commit()
    }
}
