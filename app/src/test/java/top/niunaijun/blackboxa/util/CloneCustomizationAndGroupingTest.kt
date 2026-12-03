package top.niunaijun.blackboxa.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.view.apps.CloneDisplayHelper
import top.niunaijun.blackboxa.view.apps.CloneDisplayRow

class CloneCustomizationAndGroupingTest {

    private fun clone(
        name: String,
        originalName: String = name,
        pkg: String,
        userId: Int,
        cloneIndex: Int = userId + 1,
        totalClones: Int = 1,
        cat: String = AppCategoryDetector.AppCategory.OTHER.id,
        fav: Boolean = false
    ) = AppInfo(
        name = name,
        icon = null,
        packageName = pkg,
        sourceDir = "/data/app/$pkg/base.apk",
        isXpModule = false,
        userId = userId,
        cloneIndex = cloneIndex,
        totalClones = totalClones,
        originalName = originalName,
        categoryId = cat,
        isFavorite = fav
    )

    @Test
    fun categoryDetector_classifiesAndHonorsManualOverride() {
        assertEquals(
            AppCategoryDetector.AppCategory.SOCIAL,
            AppCategoryDetector.detect(null, "com.whatsapp")
        )
        assertEquals(
            AppCategoryDetector.AppCategory.GAMES,
            AppCategoryDetector.detect(null, "com.mobile.legends")
        )
        assertEquals(
            AppCategoryDetector.AppCategory.FINANCE,
            AppCategoryDetector.detect(null, "com.shopee.id")
        )
        assertEquals(
            AppCategoryDetector.AppCategory.MEDIA,
            AppCategoryDetector.detect(null, "com.google.android.youtube")
        )
        assertEquals(
            AppCategoryDetector.AppCategory.PRODUCTIVITY,
            AppCategoryDetector.detect(null, "com.android.chrome")
        )
        assertEquals(
            AppCategoryDetector.AppCategory.OTHER,
            AppCategoryDetector.detect(null, "com.example.customtool")
        )
        assertEquals(
            AppCategoryDetector.AppCategory.FINANCE,
            AppCategoryDetector.detect(null, "com.whatsapp", overrideId = "finance")
        )
    }

    @Test
    fun displayHelper_groupsSamePackageEvenWhenRenamed() {
        val items = listOf(
            clone("WA Pribadi", "WhatsApp", "com.whatsapp", userId = 0, cloneIndex = 1, totalClones = 2, cat = "social"),
            clone("Toko IG", "Instagram", "com.instagram.android", userId = 0, cloneIndex = 1, totalClones = 1, cat = "social"),
            clone("WA Kerja", "WhatsApp", "com.whatsapp", userId = 1, cloneIndex = 2, totalClones = 2, cat = "social")
        )

        val rows = CloneDisplayHelper.buildDisplayRows(
            clones = items,
            searchQuery = "",
            categoryId = "all",
            groupSameApp = true,
            activeKey = 1 to "com.whatsapp",
            prioritizeRecent = listOf(1 to "com.whatsapp")
        )

        // Expect: GroupHeader(WhatsApp, 2), CloneCard(WA Kerja), CloneCard(WA Pribadi), GroupHeader(singletons), CloneCard(Toko IG)
        assertEquals(5, rows.size)
        val header0 = rows[0] as CloneDisplayRow.GroupHeader
        assertEquals("com.whatsapp", header0.packageName)
        assertEquals("WhatsApp", header0.title)
        assertEquals(2, header0.count)

        val firstCard = rows[1] as CloneDisplayRow.CloneCard
        assertEquals("WA Kerja", firstCard.app.name)
        assertTrue(firstCard.isActive)

        val singletonHeader = rows[3] as CloneDisplayRow.GroupHeader
        assertEquals(CloneDisplayHelper.SINGLETON_GROUP_PKG, singletonHeader.packageName)
        assertEquals(1, singletonHeader.count)
    }

    @Test
    fun displayHelper_filtersByCategorySearchAndPinsFavorites() {
        val items = listOf(
            clone("Shopee", "Shopee", "com.shopee.id", userId = 0, cat = "finance", fav = false),
            clone("WA Vip", "WhatsApp", "com.whatsapp", userId = 0, cat = "social", fav = false),
            clone("Telegram VIP", "Telegram", "org.telegram.messenger", userId = 1, cat = "social", fav = true)
        )

        val socialFlat = CloneDisplayHelper.buildDisplayRows(
            clones = items,
            searchQuery = "",
            categoryId = "social",
            groupSameApp = false
        )
        assertEquals(2, socialFlat.size)
        assertEquals("Telegram VIP", (socialFlat[0] as CloneDisplayRow.CloneCard).app.name)

        val spaceSearch = CloneDisplayHelper.buildDisplayRows(
            clones = items,
            searchQuery = "Space 2",
            categoryId = "all",
            groupSameApp = false
        )
        assertEquals(1, spaceSearch.size)
        assertEquals("org.telegram.messenger", (spaceSearch[0] as CloneDisplayRow.CloneCard).app.packageName)
    }

    @Test
    fun layoutModesAndPreferenceKeys_cycleAndStayIndependent() {
        var mode = CloneLayoutMode.LIST
        mode = mode.next(); assertEquals(CloneLayoutMode.GRID_2, mode); assertEquals(2, mode.spanCount)
        mode = mode.next(); assertEquals(CloneLayoutMode.GRID_3, mode); assertEquals(3, mode.spanCount)
        mode = mode.next(); assertEquals(CloneLayoutMode.GRID_4, mode); assertEquals(4, mode.spanCount)
        mode = mode.next(); assertEquals(CloneLayoutMode.LIST, mode); assertEquals(1, mode.spanCount)

        assertNotEquals(UiPreferencesStore.KEY_MAIN_LAYOUT_MODE, UiPreferencesStore.KEY_FLOATING_LAYOUT_MODE)
        assertNotEquals(UiPreferencesStore.KEY_MAIN_GROUP_SAME_APP, UiPreferencesStore.KEY_FLOATING_GROUP_SAME_APP)
        assertNotEquals(UiPreferencesStore.KEY_MAIN_CATEGORY, UiPreferencesStore.KEY_FLOATING_CATEGORY)
    }
}
