package top.niunaijun.blackboxa.util

import org.junit.Assert.assertEquals
import org.junit.Test

class CloneDetailsAndTabsTest {

    @Test
    fun formatBytes_formatsUnitsAccurately() {
        assertEquals("0 B", CloneDetailsInspector.formatBytes(-5L))
        assertEquals("512 B", CloneDetailsInspector.formatBytes(512L))
        assertEquals("2.0 KB", CloneDetailsInspector.formatBytes(2048L))
        assertEquals("1.50 MB", CloneDetailsInspector.formatBytes(1572864L))
        assertEquals("2.00 GB", CloneDetailsInspector.formatBytes(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun formatRamKb_formatsPssInMegabytes() {
        assertEquals("0 MB", CloneDetailsInspector.formatRamKb(0))
        assertEquals("128.0 MB", CloneDetailsInspector.formatRamKb(128 * 1024))
    }

    @Test
    fun activeTabsStore_upsertsAndRemovesTabsWithoutDuplicates() {
        val tab1 = CloneTab(
            id = ActiveTabsStore.buildTabId(0, "webclone://w1"),
            title = "IG Toko A",
            packageName = "webclone://w1",
            userId = 0,
            isWeb = true
        )
        val tab2 = CloneTab(
            id = ActiveTabsStore.buildTabId(1, "com.whatsapp"),
            title = "WA Kerja",
            packageName = "com.whatsapp",
            userId = 1,
            isWeb = false
        )

        var list = ActiveTabsStore.upsertTab(emptyList(), tab1)
        list = ActiveTabsStore.upsertTab(list, tab2)
        assertEquals(2, list.size)

        // Updating tab1 title keeps order and avoids duplicates
        list = ActiveTabsStore.upsertTab(list, tab1.copy(title = "IG Utama"))
        assertEquals(2, list.size)
        assertEquals("IG Utama", list[0].title)
        assertEquals("WA Kerja", list[1].title)

        // Removing tab1 leaves only tab2
        list = ActiveTabsStore.removeTabById(list, tab1.id)
        assertEquals(1, list.size)
        assertEquals(tab2.id, list[0].id)
    }
}
