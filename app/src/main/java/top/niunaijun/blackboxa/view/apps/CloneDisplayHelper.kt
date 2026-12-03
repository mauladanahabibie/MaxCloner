package top.niunaijun.blackboxa.view.apps

import android.graphics.drawable.Drawable
import java.util.Locale
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.util.AppCategoryDetector
import top.niunaijun.blackboxa.util.WebCloneStore

sealed class CloneDisplayRow {
    data class GroupHeader(
        val packageName: String,
        val title: String,
        val icon: Drawable?,
        val count: Int
    ) : CloneDisplayRow()

    data class CloneCard(
        val app: AppInfo,
        val isActive: Boolean = false
    ) : CloneDisplayRow()
}

/**
 * Pure row-builder for both MaxCloner Main Screen and Floating Quick Switcher:
 * handles category filtering, search, favorite pinning, and grouping clones of the same app.
 */
object CloneDisplayHelper {

    const val SINGLETON_GROUP_PKG = "__singletons__"

    fun buildDisplayRows(
        clones: List<AppInfo>,
        searchQuery: String,
        categoryId: String,
        groupSameApp: Boolean,
        activeKey: Pair<Int, String>? = null,
        prioritizeRecent: List<Pair<Int, String>>? = null,
        singletonsHeaderTitle: String = "Single clones",
        spaceNameResolver: (Int) -> String = { "Space ${it + 1}" }
    ): List<CloneDisplayRow> {
        if (clones.isEmpty()) return emptyList()

        val allId = AppCategoryDetector.AppCategory.ALL.id
        val query = searchQuery.trim()
        val recentRank = prioritizeRecent
            ?.mapIndexed { index, key -> key to index }
            ?.toMap()
            ?: emptyMap()

        val filtered = clones.filter { app ->
            val catMatch = categoryId == allId || app.categoryId == categoryId
            if (!catMatch) return@filter false
            if (query.isEmpty()) return@filter true
            app.name.contains(query, ignoreCase = true) ||
                app.originalName.contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true) ||
                spaceNameResolver(app.userId).contains(query, ignoreCase = true)
        }
        if (filtered.isEmpty()) return emptyList()

        val cardComparator = Comparator<AppInfo> { a, b ->
            if (a.isFavorite != b.isFavorite) return@Comparator if (a.isFavorite) -1 else 1
            if (recentRank.isNotEmpty()) {
                val ra = recentRank[a.userId to a.packageName] ?: Int.MAX_VALUE
                val rb = recentRank[b.userId to b.packageName] ?: Int.MAX_VALUE
                if (ra != rb) return@Comparator ra.compareTo(rb)
            }
            val origCmp = a.originalName.lowercase(Locale.getDefault())
                .compareTo(b.originalName.lowercase(Locale.getDefault()))
            if (origCmp != 0) return@Comparator origCmp
            val idxCmp = a.cloneIndex.compareTo(b.cloneIndex)
            if (idxCmp != 0) return@Comparator idxCmp
            val nameCmp = a.name.lowercase(Locale.getDefault())
                .compareTo(b.name.lowercase(Locale.getDefault()))
            if (nameCmp != 0) return@Comparator nameCmp
            a.userId.compareTo(b.userId)
        }

        if (!groupSameApp) {
            return filtered.sortedWith(cardComparator).map { app ->
                CloneDisplayRow.CloneCard(app, activeKey == (app.userId to app.packageName))
            }
        }

        val groupedMap = filtered.groupBy { app ->
            if (WebCloneStore.isWebClonePackage(app.packageName)) {
                "webdomain://${app.originalName.lowercase(Locale.ROOT)}"
            } else {
                app.packageName
            }
        }
        val multiGroups = groupedMap.values
            .filter { it.size >= 2 }
            .sortedWith { gA, gB ->
                val favA = gA.any { it.isFavorite }
                val favB = gB.any { it.isFavorite }
                if (favA != favB) return@sortedWith if (favA) -1 else 1
                if (recentRank.isNotEmpty()) {
                    val minA = gA.minOf { recentRank[it.userId to it.packageName] ?: Int.MAX_VALUE }
                    val minB = gB.minOf { recentRank[it.userId to it.packageName] ?: Int.MAX_VALUE }
                    if (minA != minB) return@sortedWith minA.compareTo(minB)
                }
                val titleA = gA.first().originalName.ifBlank { gA.first().name }
                val titleB = gB.first().originalName.ifBlank { gB.first().name }
                titleA.lowercase(Locale.getDefault()).compareTo(titleB.lowercase(Locale.getDefault()))
            }

        val singletons = groupedMap.values
            .filter { it.size == 1 }
            .flatten()
            .sortedWith(cardComparator)

        val rows = ArrayList<CloneDisplayRow>(filtered.size + multiGroups.size + 1)
        for (group in multiGroups) {
            val sortedItems = group.sortedWith(cardComparator)
            val rep = sortedItems.first()
            rows.add(
                CloneDisplayRow.GroupHeader(
                    packageName = rep.packageName,
                    title = rep.originalName.ifBlank { rep.name },
                    icon = rep.icon,
                    count = sortedItems.size
                )
            )
            for (item in sortedItems) {
                rows.add(CloneDisplayRow.CloneCard(item, activeKey == (item.userId to item.packageName)))
            }
        }

        if (singletons.isNotEmpty()) {
            if (multiGroups.isNotEmpty()) {
                rows.add(
                    CloneDisplayRow.GroupHeader(
                        packageName = SINGLETON_GROUP_PKG,
                        title = singletonsHeaderTitle,
                        icon = null,
                        count = singletons.size
                    )
                )
            }
            for (item in singletons) {
                rows.add(CloneDisplayRow.CloneCard(item, activeKey == (item.userId to item.packageName)))
            }
        }

        return rows
    }
}
