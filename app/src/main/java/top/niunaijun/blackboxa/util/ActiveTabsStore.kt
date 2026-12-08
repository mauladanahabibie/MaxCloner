package top.niunaijun.blackboxa.util

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

data class CloneTab(
    val id: String,
    val title: String,
    val packageName: String,
    val userId: Int,
    val isWeb: Boolean
)

/**
 * Multi-process safe store for the synced browser-style Tab Bar shared across
 * MainActivity and every isolated :web<k> WebCloneActivity process.
 */
object ActiveTabsStore {

    private const val FILE_NAME = "active_tabs.properties"

    fun buildTabId(userId: Int, packageName: String): String = "${userId}_$packageName"

    fun upsertTab(existing: List<CloneTab>, incoming: CloneTab): List<CloneTab> {
        val idx = existing.indexOfFirst { it.id == incoming.id }
        return if (idx >= 0) {
            existing.toMutableList().apply { this[idx] = incoming }
        } else {
            existing + incoming
        }
    }

    fun removeTabById(existing: List<CloneTab>, tabId: String): List<CloneTab> {
        return existing.filterNot { it.id == tabId }
    }

    @Synchronized
    fun getTabs(context: Context): List<CloneTab> {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        if (!file.isFile) return emptyList()
        val props = Properties()
        runCatching {
            FileInputStream(file).use { props.load(it) }
        }.onFailure { return emptyList() }

        val count = props.getProperty("count")?.toIntOrNull() ?: 0
        if (count <= 0) return emptyList()

        val result = ArrayList<CloneTab>(count)
        for (i in 0 until count) {
            val id = props.getProperty("t.$i.id")?.trim().orEmpty()
            val pkg = props.getProperty("t.$i.pkg")?.trim().orEmpty()
            if (id.isEmpty() || pkg.isEmpty()) continue
            val title = props.getProperty("t.$i.title")?.trim()?.takeIf { it.isNotEmpty() } ?: pkg
            val userId = props.getProperty("t.$i.uid")?.toIntOrNull() ?: 0
            val isWeb = props.getProperty("t.$i.web")?.toBoolean() ?: WebCloneStore.isWebClonePackage(pkg)
            result.add(CloneTab(id = id, title = title, packageName = pkg, userId = userId, isWeb = isWeb))
        }
        return result
    }

    @Synchronized
    fun openOrUpdateTab(context: Context, tab: CloneTab): List<CloneTab> {
        val updated = upsertTab(getTabs(context), tab)
        saveTabs(context, updated)
        return updated
    }

    @Synchronized
    fun closeTab(context: Context, tabId: String): List<CloneTab> {
        val updated = removeTabById(getTabs(context), tabId)
        saveTabs(context, updated)
        return updated
    }

    @Synchronized
    fun clearAllTabs(context: Context) {
        saveTabs(context, emptyList())
    }

    private fun saveTabs(context: Context, tabs: List<CloneTab>) {
        runCatching {
            val props = Properties()
            props.setProperty("count", tabs.size.toString())
            tabs.forEachIndexed { i, tab ->
                props.setProperty("t.$i.id", tab.id)
                props.setProperty("t.$i.title", tab.title)
                props.setProperty("t.$i.pkg", tab.packageName)
                props.setProperty("t.$i.uid", tab.userId.toString())
                props.setProperty("t.$i.web", tab.isWeb.toString())
            }
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            FileOutputStream(tmp).use { props.store(it, "MaxCloner Active Tabs") }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { props.store(it, "MaxCloner Active Tabs") }
                tmp.delete()
            }
        }
    }
}
