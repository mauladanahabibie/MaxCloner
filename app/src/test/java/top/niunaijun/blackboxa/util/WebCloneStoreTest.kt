package top.niunaijun.blackboxa.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.view.apps.CloneDisplayHelper
import top.niunaijun.blackboxa.view.apps.CloneDisplayRow

class WebCloneStoreTest {

    @Test
    fun normalizeUrl_addsHttpsWhenSchemeMissing() {
        assertEquals("https://instagram.com", WebCloneStore.normalizeUrl("instagram.com"))
        assertEquals("https://shopee.co.id/shop", WebCloneStore.normalizeUrl("  shopee.co.id/shop "))
        assertEquals("http://localhost:8080", WebCloneStore.normalizeUrl("http://localhost:8080"))
        assertEquals("https://x.com", WebCloneStore.normalizeUrl("https://x.com"))
        assertEquals("", WebCloneStore.normalizeUrl("   "))
    }

    @Test
    fun extractDomain_stripsWwwPathAndPort() {
        assertEquals("instagram.com", WebCloneStore.extractDomain("https://www.instagram.com/accounts/login/"))
        assertEquals("shopee.co.id", WebCloneStore.extractDomain("shopee.co.id/cart?ref=1"))
        assertEquals("mail.google.com", WebCloneStore.extractDomain("https://mail.google.com:443/mail/u/0/"))
    }

    @Test
    fun syntheticPackage_roundTripsId() {
        val pkg = WebCloneStore.syntheticPackage("w_12345_1")
        assertTrue(WebCloneStore.isWebClonePackage(pkg))
        assertEquals("w_12345_1", WebCloneStore.extractId(pkg))
        assertFalse(WebCloneStore.isWebClonePackage("com.instagram.android"))
        assertFalse(WebCloneStore.isWebClonePackage(null))
    }

    @Test
    fun selectProcessSlot_supportsUnlimitedProfilesViaLruRecycling() {
        val leases = mutableMapOf<Int, WebProcessLease>()

        // Fill all 20 pool slots
        for (i in 0 until WebCloneStore.PROCESS_POOL_SIZE) {
            val d = WebCloneStore.selectProcessSlot("prof_$i", leases)
            assertEquals(i, d.slotIndex)
            assertNull(d.evictedProfileId)
            leases[d.slotIndex] = WebProcessLease(d.slotIndex, "prof_$i", lastUsedAt = 1000L + i)
        }

        // Re-opening an already-leased profile reuses its exact slot with zero eviction
        val reuse = WebCloneStore.selectProcessSlot("prof_7", leases)
        assertEquals(7, reuse.slotIndex)
        assertNull(reuse.evictedProfileId)

        // Mark slot 0 as recently used so slot 1 becomes the oldest (LRU)
        leases[0] = WebProcessLease(0, "prof_0", lastUsedAt = 9999L)

        // Opening the 21st profile recycles the LRU slot (slot 1) instead of failing
        val overflow = WebCloneStore.selectProcessSlot("prof_20", leases)
        assertEquals(1, overflow.slotIndex)
        assertEquals("prof_1", overflow.evictedProfileId)
    }

    @Test
    fun profileDataSuffix_isUniquePerProfile() {
        val s1 = WebCloneStore.profileDataSuffix("w_100_1")
        val s2 = WebCloneStore.profileDataSuffix("w_100_2")
        assertTrue(s1 != s2)
        assertTrue(s1.startsWith("web_prof_"))
    }

    @Test
    fun rewriteUrlForDesktopMode_upgradesMobileSubdomains() {
        assertEquals(
            "https://www.facebook.com/home.php",
            WebCloneStore.rewriteUrlForDesktopMode("https://m.facebook.com/home.php")
        )
        assertEquals(
            "https://www.youtube.com/watch?v=123",
            WebCloneStore.rewriteUrlForDesktopMode("https://m.youtube.com/watch?v=123")
        )
        assertEquals(
            "https://x.com/explore",
            WebCloneStore.rewriteUrlForDesktopMode("https://mobile.twitter.com/explore")
        )
        assertEquals(
            "https://www.instagram.com/",
            WebCloneStore.rewriteUrlForDesktopMode("https://www.instagram.com/")
        )
    }

    @Test
    fun buildDisplayRows_groupsMultipleWebClonesBySameDomain() {
        val ig1 = AppInfo(
            name = "IG Toko A",
            icon = null,
            packageName = WebCloneStore.syntheticPackage("w_1_1"),
            sourceDir = "https://www.instagram.com",
            isXpModule = false,
            userId = 0,
            cloneIndex = 1,
            totalClones = 2,
            originalName = "instagram.com",
            categoryId = AppCategoryDetector.AppCategory.SOCIAL.id
        )
        val ig2 = AppInfo(
            name = "IG Toko B",
            icon = null,
            packageName = WebCloneStore.syntheticPackage("w_1_2"),
            sourceDir = "https://www.instagram.com",
            isXpModule = false,
            userId = 0,
            cloneIndex = 2,
            totalClones = 2,
            originalName = "instagram.com",
            categoryId = AppCategoryDetector.AppCategory.SOCIAL.id
        )
        val shopee = AppInfo(
            name = "Shopee Utama",
            icon = null,
            packageName = WebCloneStore.syntheticPackage("w_1_3"),
            sourceDir = "https://shopee.co.id",
            isXpModule = false,
            userId = 0,
            cloneIndex = 1,
            totalClones = 1,
            originalName = "shopee.co.id",
            categoryId = AppCategoryDetector.AppCategory.FINANCE.id
        )

        val rows = CloneDisplayHelper.buildDisplayRows(
            clones = listOf(ig1, ig2, shopee),
            searchQuery = "",
            categoryId = AppCategoryDetector.AppCategory.ALL.id,
            groupSameApp = true
        )

        val headers = rows.filterIsInstance<CloneDisplayRow.GroupHeader>()
        assertEquals(2, headers.size)
        assertEquals("instagram.com", headers[0].title)
        assertEquals(2, headers[0].count)
        assertEquals(CloneDisplayHelper.SINGLETON_GROUP_PKG, headers[1].packageName)
        assertEquals(1, headers[1].count)
    }
}
