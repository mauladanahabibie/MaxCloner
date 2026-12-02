package top.niunaijun.blackboxa.util

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloneBackupManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createEnv(): CloneBackupManager.BackupEnvironment {
        val root = tempFolder.newFolder("sandbox_${System.nanoTime()}")
        return CloneBackupManager.BackupEnvironment(
            virtualRoot = File(root, "blackbox").apply { mkdirs() },
            externalRoot = File(root, "ext_blackbox").apply { mkdirs() },
            hostDataDir = File(root, "host_data").apply { mkdirs() }
        )
    }

    private fun seedCloneSession(
        env: CloneBackupManager.BackupEnvironment,
        userId: Int,
        pkg: String,
        tokenValue: String,
        deviceId: String,
        cookieValue: String
    ) {
        val userDir = env.dataUserDir(userId, pkg).apply { mkdirs() }
        File(userDir, "shared_prefs").apply { mkdirs() }.let {
            File(it, "auth_tokens.xml").writeText("<map><string name=\"token\">$tokenValue</string></map>")
        }
        File(userDir, "databases").apply { mkdirs() }.let {
            File(it, "session.db").writeBytes(byteArrayOf(1, 2, 3, userId.toByte()))
            File(it, "session.db-wal").writeBytes(byteArrayOf(9, 8, 7, userId.toByte()))
        }
        File(userDir, "files/datastore").apply { mkdirs() }.let {
            File(it, "user.preferences_pb").writeText("pb:$tokenValue")
        }
        File(userDir, ".maxcloner_device_identity").writeText(deviceId)
        File(userDir, "code_cache").apply { mkdirs() }.let {
            File(it, "stale_jit.bin").writeText("ignore-me")
        }
        File(userDir, "lib").apply { mkdirs() }.let {
            File(it, "libnative.so").writeText("ignore-lib")
        }

        val deDir = env.dataDeDir(userId, pkg).apply { mkdirs() }
        File(deDir, "shared_prefs").apply { mkdirs() }.let {
            File(it, "tink_keyset.xml").writeText("key-$tokenValue")
        }

        val extDir = env.externalDataDir(userId, pkg).apply { mkdirs() }
        File(extDir, "files/cache_session.dat").apply { parentFile?.mkdirs() }.writeText("ext-$tokenValue")

        val webViewDir = File(env.hostDataDir, "app_webview_${userId}:$pkg:${pkg}").apply { mkdirs() }
        File(webViewDir, "Cookies").writeText(cookieValue)
    }

    @Test
    fun singleCloneExportAndRestoreToOriginalAndNewSlot_preservesSessionsAndIdentity() {
        val env = createEnv()
        val pkg = "com.muse.app"
        seedCloneSession(
            env = env,
            userId = 0,
            pkg = pkg,
            tokenValue = "TOKEN_ALICE_0",
            deviceId = "AABBCCDDEEFF0011",
            cookieValue = "SID=ALICE_COOKIE"
        )
        val fakeAccountBytes = byteArrayOf(0x41, 0x43, 0x43, 0x01)
        val baos = ByteArrayOutputStream()

        val manifest = CloneBackupManager.exportClonesToStream(
            targets = listOf(
                CloneBackupManager.CloneBackupTarget(
                    packageName = pkg,
                    appName = "Muse",
                    userId = 0,
                    spaceRemark = "Akun Utama",
                    versionCode = 420L
                )
            ),
            mode = CloneBackupManager.BackupMode.SINGLE,
            env = env,
            outputStream = baos,
            accountsProvider = { uid -> if (uid == 0) fakeAccountBytes else ByteArray(0) }
        )

        assertEquals(CloneBackupManager.BackupMode.SINGLE, manifest.mode)
        assertEquals(1, manifest.entries.size)
        assertEquals("Akun Utama", manifest.entries[0].spaceRemark)

        val backupBytes = baos.toByteArray()
        val parsedManifest = CloneBackupManager.readManifestFromStream(ByteArrayInputStream(backupBytes))
        assertEquals(1, parsedManifest.entries.size)
        assertEquals(420L, parsedManifest.entries[0].versionCode)

        // Wipe user 0 data completely to simulate reinstall/data loss, then restore back to userId 0
        env.dataUserDir(0, pkg).deleteRecursively()
        env.dataDeDir(0, pkg).deleteRecursively()
        env.externalDataDir(0, pkg).deleteRecursively()
        env.findWebViewDirs(0, pkg).forEach { it.deleteRecursively() }

        val restoredAccounts = mutableMapOf<Int, ByteArray>()
        val restoredRemarks = mutableMapOf<Int, String>()

        val restoreSameResult = CloneBackupManager.importFromStream(
            backupStreamFactory = { ByteArrayInputStream(backupBytes) },
            env = env,
            targetUserResolver = { it.userId },
            accountsImporter = { uid, bytes ->
                restoredAccounts[uid] = bytes
                true
            },
            remarkRestorer = { uid, remark ->
                restoredRemarks[uid] = remark
            }
        )

        assertEquals(1, restoreSameResult.restoredCount)
        assertTrue(restoreSameResult.skippedPackages.isEmpty())
        assertArrayEquals(fakeAccountBytes, restoredAccounts[0])
        assertEquals("Akun Utama", restoredRemarks[0])
        assertEquals("AABBCCDDEEFF0011", File(env.dataUserDir(0, pkg), ".maxcloner_device_identity").readText())
        assertTrue(File(env.dataUserDir(0, pkg), "shared_prefs/auth_tokens.xml").readText().contains("TOKEN_ALICE_0"))
        assertTrue(File(env.dataUserDir(0, pkg), "databases/session.db-wal").isFile)
        assertEquals("SID=ALICE_COOKIE", File(env.hostDataDir, "app_webview_0:$pkg:$pkg/Cookies").readText())
        // Skipped dirs must not be backed up or restored
        assertFalse(File(env.dataUserDir(0, pkg), "code_cache").exists())
        assertFalse(File(env.dataUserDir(0, pkg), "lib").exists())

        // Now import the same SINGLE archive as a NEW clone into userId = 2 (verify WebView suffix rewrite!)
        val importNewResult = CloneBackupManager.importFromStream(
            backupStreamFactory = { ByteArrayInputStream(backupBytes) },
            env = env,
            targetUserResolver = { 2 },
            accountsImporter = { uid, bytes ->
                restoredAccounts[uid] = bytes
                true
            }
        )

        assertEquals(1, importNewResult.restoredCount)
        assertArrayEquals(fakeAccountBytes, restoredAccounts[2])
        assertEquals("AABBCCDDEEFF0011", File(env.dataUserDir(2, pkg), ".maxcloner_device_identity").readText())
        assertEquals("SID=ALICE_COOKIE", File(env.hostDataDir, "app_webview_2:$pkg:$pkg/Cookies").readText())
    }

    @Test
    fun fullMultiCloneBackup_restoresAllInstancesIndependentlyAndIncludesEmbeddedApk() {
        val env = createEnv()
        val pkg = "com.muse.app"
        seedCloneSession(env, userId = 0, pkg = pkg, tokenValue = "USER_A", deviceId = "ID_A_111111111111", cookieValue = "COOKIE_A")
        seedCloneSession(env, userId = 1, pkg = pkg, tokenValue = "USER_B", deviceId = "ID_B_222222222222", cookieValue = "COOKIE_B")

        env.appDir(pkg).mkdirs()
        env.baseApkFile(pkg).writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        env.splitApkDir(pkg).mkdirs()
        File(env.splitApkDir(pkg), "split_config.arm64_v8a.apk").writeBytes(byteArrayOf(0x50, 0x4B, 0x05, 0x06))

        val baos = ByteArrayOutputStream()
        val manifest = CloneBackupManager.exportClonesToStream(
            targets = listOf(
                CloneBackupManager.CloneBackupTarget(pkg, "Muse", 0, "Kerja", 10L),
                CloneBackupManager.CloneBackupTarget(pkg, "Muse", 1, "Pribadi", 10L)
            ),
            mode = CloneBackupManager.BackupMode.FULL,
            env = env,
            outputStream = baos,
            accountsProvider = { uid -> byteArrayOf(uid.toByte(), 0x7F) }
        )

        assertEquals(CloneBackupManager.BackupMode.FULL, manifest.mode)
        assertEquals(2, manifest.entries.size)
        assertTrue(manifest.entries[0].hasEmbeddedApk)
        // Embedded APK is deduplicated once per package across spaces
        assertFalse(manifest.entries[1].hasEmbeddedApk)

        // Wipe everything in sandbox
        env.virtualRoot.deleteRecursively()
        env.virtualRoot.mkdirs()
        env.externalRoot.deleteRecursively()
        env.externalRoot.mkdirs()
        env.hostDataDir.deleteRecursively()
        env.hostDataDir.mkdirs()

        val installedCalls = mutableListOf<Triple<String, Int, Boolean>>()
        val accountsByUser = mutableMapOf<Int, ByteArray>()

        val res = CloneBackupManager.importFromStream(
            backupStreamFactory = { ByteArrayInputStream(baos.toByteArray()) },
            env = env,
            installerHook = { installedPkg, uid, baseApk, splitsDir ->
                val hasSplits = splitsDir?.listFiles()?.isNotEmpty() == true
                installedCalls.add(Triple(installedPkg, uid, baseApk != null && hasSplits))
                true
            },
            accountsImporter = { uid, bytes ->
                accountsByUser[uid] = bytes
                true
            }
        )

        assertEquals(2, res.restoredCount)
        assertTrue(installedCalls[0].third)
        assertEquals("USER_A", File(env.dataDeDir(0, pkg), "shared_prefs/tink_keyset.xml").readText().removePrefix("key-"))
        assertEquals("USER_B", File(env.dataDeDir(1, pkg), "shared_prefs/tink_keyset.xml").readText().removePrefix("key-"))
        assertEquals("COOKIE_A", File(env.hostDataDir, "app_webview_0:$pkg:$pkg/Cookies").readText())
        assertEquals("COOKIE_B", File(env.hostDataDir, "app_webview_1:$pkg:$pkg/Cookies").readText())
        assertArrayEquals(byteArrayOf(0, 0x7F), accountsByUser[0])
        assertArrayEquals(byteArrayOf(1, 0x7F), accountsByUser[1])
    }

    @Test(expected = SecurityException::class)
    fun zipSlipTraversal_isRejectedBeforeWriting() {
        val env = createEnv()
        val maliciousZip = ByteArrayOutputStream()
        ZipOutputStream(maliciousZip).use { zos ->
            zos.putNextEntry(ZipEntry("backup_manifest.properties"))
            zos.write("schemaVersion=1\nmode=FULL\ncreatedAt=1\ncloneCount=0\n".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("../../evil_escape.sh"))
            zos.write("rm -rf /".toByteArray())
            zos.closeEntry()
        }

        CloneBackupManager.importFromStream(
            backupStreamFactory = { ByteArrayInputStream(maliciousZip.toByteArray()) },
            env = env
        )
    }
}
