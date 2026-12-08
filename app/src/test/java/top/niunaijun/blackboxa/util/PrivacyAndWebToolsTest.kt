package top.niunaijun.blackboxa.util

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyAndWebToolsTest {

    @Test
    fun privacyLock_validatesAndVerifiesHashedPin() {
        assertFalse(PrivacyLockManager.isValidPin("123"))
        assertFalse(PrivacyLockManager.isValidPin("123456789"))
        assertFalse(PrivacyLockManager.isValidPin("12ab"))
        assertTrue(PrivacyLockManager.isValidPin("2580"))
        assertTrue(PrivacyLockManager.isValidPin("12345678"))

        val hash = PrivacyLockManager.hashPin("2580")
        assertTrue(PrivacyLockManager.verifyPinHash("2580", hash))
        assertFalse(PrivacyLockManager.verifyPinHash("0000", hash))
        assertFalse(PrivacyLockManager.verifyPinHash("2580", null))
    }

    @Test
    fun webClonePrivacy_blocksAdAndTrackerHostsAndSubdomains() {
        assertTrue(WebClonePrivacyHelper.shouldBlockAdOrTracker("doubleclick.net"))
        assertTrue(WebClonePrivacyHelper.shouldBlockAdOrTracker("ads.doubleclick.net"))
        assertTrue(WebClonePrivacyHelper.shouldBlockAdOrTracker("pagead2.googlesyndication.com"))
        assertTrue(WebClonePrivacyHelper.shouldBlockAdOrTracker("www.google-analytics.com"))

        assertFalse(WebClonePrivacyHelper.shouldBlockAdOrTracker("instagram.com"))
        assertFalse(WebClonePrivacyHelper.shouldBlockAdOrTracker("shopee.co.id"))
        assertFalse(WebClonePrivacyHelper.shouldBlockAdOrTracker("mail.google.com"))
        assertFalse(WebClonePrivacyHelper.shouldBlockAdOrTracker(null))
    }

    @Test
    fun cloneBackupManager_roundTripsWebCloneEntryInManifest() {
        val tempRoot = File.createTempFile("mc_web_backup_", "").apply {
            delete()
            mkdirs()
        }
        try {
            val hostData = File(tempRoot, "host_data").apply { mkdirs() }
            val webProfileId = "w_999_1"
            val wvDir = File(hostData, "app_webview_${WebCloneStore.profileDataSuffix(webProfileId)}")
            wvDir.mkdirs()
            File(wvDir, "Cookies").writeText("session_token=abc123")

            val env = CloneBackupManager.BackupEnvironment(
                virtualRoot = File(tempRoot, "virtual").apply { mkdirs() },
                externalRoot = File(tempRoot, "external").apply { mkdirs() },
                hostDataDir = hostData
            )

            val target = CloneBackupManager.CloneBackupTarget(
                packageName = WebCloneStore.syntheticPackage(webProfileId),
                appName = "IG Toko A",
                userId = 0,
                webUrl = "https://www.instagram.com",
                webDesktopMode = true
            )

            val zipBytes = ByteArrayOutputStream()
            CloneBackupManager.exportClonesToStream(
                targets = listOf(target),
                mode = CloneBackupManager.BackupMode.SINGLE,
                env = env,
                outputStream = zipBytes
            )

            val manifest = CloneBackupManager.readManifestFromStream(ByteArrayInputStream(zipBytes.toByteArray()))
            assertEquals(1, manifest.entries.size)
            val entry = manifest.entries.first()
            assertEquals("webclone://w_999_1", entry.packageName)
            assertEquals("https://www.instagram.com", entry.webUrl)
            assertTrue(entry.webDesktopMode)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
