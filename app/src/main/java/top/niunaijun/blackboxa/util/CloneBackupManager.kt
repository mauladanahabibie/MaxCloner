package top.niunaijun.blackboxa.util

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.fake.frameworks.BAccountManager
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.data.AppsRepository

/**
 * Exports and imports cloned app data, WebView cookies, persisted device identity,
 * and virtual AccountManager credentials so logged-in sessions survive backup/restore.
 */
object CloneBackupManager {

    private const val TAG = "CloneBackupManager"
    const val SCHEMA_VERSION = 1
    private const val MANIFEST_ENTRY = "backup_manifest.properties"
    private const val BUFFER_SIZE = 16 * 1024
    private val SKIPPED_DIR_NAMES = setOf("code_cache", "lib")

    enum class BackupMode {
        SINGLE,
        FULL
    }

    data class BackupEnvironment(
        val virtualRoot: File,
        val externalRoot: File,
        val hostDataDir: File
    ) {
        fun dataUserDir(userId: Int, pkg: String): File =
            File(virtualRoot, "data/user/$userId/$pkg")

        fun dataDeDir(userId: Int, pkg: String): File =
            File(virtualRoot, "data/user_de/$userId/$pkg")

        fun externalDataDir(userId: Int, pkg: String): File =
            File(externalRoot, "storage/emulated/$userId/Android/data/$pkg")

        fun appDir(pkg: String): File =
            File(virtualRoot, "data/app/$pkg")

        fun baseApkFile(pkg: String): File =
            File(appDir(pkg), "base.apk")

        fun splitApkDir(pkg: String): File =
            File(appDir(pkg), "splits")

        fun findWebViewDirs(userId: Int, pkg: String): List<File> {
            if (WebCloneStore.isWebClonePackage(pkg)) {
                val suffix = WebCloneStore.profileDataSuffix(WebCloneStore.extractId(pkg))
                val dir = File(hostDataDir, "app_webview_$suffix")
                return if (dir.isDirectory) listOf(dir) else emptyList()
            }
            val files = hostDataDir.listFiles() ?: return emptyList()
            val colonExact = "app_webview_${userId}:$pkg"
            val colonPrefix = "$colonExact:"
            val underPrefix = "app_webview_${userId}_${pkg}"
            return files.filter { dir ->
                dir.isDirectory && (
                    dir.name == colonExact ||
                        dir.name.startsWith(colonPrefix) ||
                        dir.name.startsWith(underPrefix)
                    )
            }
        }
    }

    data class CloneBackupTarget(
        val packageName: String,
        val appName: String,
        val userId: Int,
        val spaceRemark: String? = null,
        val versionCode: Long = 0L,
        val customLabel: String? = null,
        val webUrl: String? = null,
        val webDesktopMode: Boolean = false
    )

    data class CloneBackupEntry(
        val index: Int,
        val packageName: String,
        val appName: String,
        val userId: Int,
        val spaceRemark: String?,
        val versionCode: Long,
        val hasEmbeddedApk: Boolean,
        val customLabel: String? = null,
        val webUrl: String? = null,
        val webDesktopMode: Boolean = false
    )

    data class BackupManifest(
        val schemaVersion: Int,
        val mode: BackupMode,
        val createdAtMillis: Long,
        val entries: List<CloneBackupEntry>
    )

    data class ImportedCloneItem(
        val packageName: String,
        val appName: String,
        val sourceUserId: Int,
        val targetUserId: Int
    )

    data class ImportResult(
        val restoredCount: Int,
        val skippedPackages: List<String>,
        val restoredItems: List<ImportedCloneItem>
    )

    fun buildSuggestedFilename(singleAppName: String? = null, userId: Int = -1): String {
        return if (!singleAppName.isNullOrBlank() && userId >= 0) {
            val safeName = singleAppName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(32)
            "MaxCloner_${safeName}_Space${userId + 1}.mcbackup.zip"
        } else {
            "MaxCloner_AllClones_Backup.mcbackup.zip"
        }
    }

    fun resolveSafeZipTarget(destDir: File, relativePath: String): File {
        if (relativePath.isBlank() || relativePath.startsWith("/")) {
            throw SecurityException("Invalid zip entry path: $relativePath")
        }
        val baseCanonical = destDir.canonicalFile
        val targetFile = File(baseCanonical, relativePath).canonicalFile
        val basePrefix = baseCanonical.path.let {
            if (it.endsWith(File.separator)) it else it + File.separator
        }
        if (targetFile.path != baseCanonical.path && !targetFile.path.startsWith(basePrefix)) {
            throw SecurityException("Zip path traversal blocked: $relativePath")
        }
        return targetFile
    }

    fun rewriteWebViewDirName(dirName: String, fromUserId: Int, toUserId: Int, pkg: String): String {
        if (fromUserId == toUserId) return dirName
        val oldColon = "app_webview_${fromUserId}:$pkg"
        val newColon = "app_webview_${toUserId}:$pkg"
        if (dirName == oldColon || dirName.startsWith("$oldColon:")) {
            return newColon + dirName.removePrefix(oldColon)
        }
        val oldUnder = "app_webview_${fromUserId}_$pkg"
        val newUnder = "app_webview_${toUserId}_$pkg"
        if (dirName.startsWith(oldUnder)) {
            return newUnder + dirName.removePrefix(oldUnder)
        }
        return dirName
    }

    fun exportClonesToStream(
        targets: List<CloneBackupTarget>,
        mode: BackupMode,
        env: BackupEnvironment,
        outputStream: OutputStream,
        accountsProvider: (Int) -> ByteArray = { ByteArray(0) },
        stopHook: (String, Int) -> Unit = { _, _ -> }
    ): BackupManifest {
        val manifestProps = Properties().apply {
            setProperty("schemaVersion", SCHEMA_VERSION.toString())
            setProperty("mode", mode.name)
            setProperty("createdAt", System.currentTimeMillis().toString())
            setProperty("cloneCount", targets.size.toString())
        }

        val manifestEntries = ArrayList<CloneBackupEntry>(targets.size)
        val embeddedApksWritten = HashSet<String>()

        ZipOutputStream(outputStream.buffered()).use { zos ->
            targets.forEachIndexed { index, target ->
                runCatching { stopHook(target.packageName, target.userId) }

                val clonePrefix = "clones/$index/"
                val dataUser = env.dataUserDir(target.userId, target.packageName)
                if (dataUser.isDirectory) {
                    writeDirectoryToZip(zos, dataUser, "${clonePrefix}data_user/")
                }

                val dataDe = env.dataDeDir(target.userId, target.packageName)
                if (dataDe.isDirectory) {
                    writeDirectoryToZip(zos, dataDe, "${clonePrefix}data_de/")
                }

                val externalData = env.externalDataDir(target.userId, target.packageName)
                if (externalData.isDirectory) {
                    writeDirectoryToZip(zos, externalData, "${clonePrefix}external_data/")
                }

                env.findWebViewDirs(target.userId, target.packageName).forEach { wvDir ->
                    writeDirectoryToZip(zos, wvDir, "${clonePrefix}host_webview/${wvDir.name}/")
                }

                val accountBytes = runCatching { accountsProvider(target.userId) }.getOrDefault(ByteArray(0))
                if (accountBytes.isNotEmpty()) {
                    writeBytesToZip(zos, "${clonePrefix}accounts.bin", accountBytes)
                }

                var hasEmbeddedApk = false
                val baseApk = env.baseApkFile(target.packageName)
                if (baseApk.isFile && embeddedApksWritten.add(target.packageName)) {
                    writeFileToZip(zos, "${clonePrefix}apk/base.apk", baseApk)
                    hasEmbeddedApk = true
                    val splitsDir = env.splitApkDir(target.packageName)
                    if (splitsDir.isDirectory) {
                        splitsDir.listFiles()?.forEach { split ->
                            if (split.isFile && split.name.endsWith(".apk")) {
                                writeFileToZip(zos, "${clonePrefix}apk/splits/${split.name}", split)
                            }
                        }
                    }
                }

                manifestEntries.add(
                    CloneBackupEntry(
                        index = index,
                        packageName = target.packageName,
                        appName = target.appName,
                        userId = target.userId,
                        spaceRemark = target.spaceRemark,
                        versionCode = target.versionCode,
                        hasEmbeddedApk = hasEmbeddedApk,
                        customLabel = target.customLabel,
                        webUrl = target.webUrl,
                        webDesktopMode = target.webDesktopMode
                    )
                )

                val keyPrefix = "clone.$index."
                manifestProps.setProperty("${keyPrefix}pkg", target.packageName)
                manifestProps.setProperty("${keyPrefix}appName", target.appName)
                manifestProps.setProperty("${keyPrefix}userId", target.userId.toString())
                if (!target.spaceRemark.isNullOrBlank()) {
                    manifestProps.setProperty("${keyPrefix}spaceRemark", target.spaceRemark)
                }
                if (!target.customLabel.isNullOrBlank()) {
                    manifestProps.setProperty("${keyPrefix}customLabel", target.customLabel)
                }
                if (!target.webUrl.isNullOrBlank()) {
                    manifestProps.setProperty("${keyPrefix}webUrl", target.webUrl)
                    manifestProps.setProperty("${keyPrefix}webDesktop", target.webDesktopMode.toString())
                }
                manifestProps.setProperty("${keyPrefix}versionCode", target.versionCode.toString())
                manifestProps.setProperty("${keyPrefix}hasEmbeddedApk", hasEmbeddedApk.toString())
            }

            val propsBytes = ByteArrayOutputStream()
            manifestProps.store(propsBytes, "MaxCloner Backup Manifest")
            writeBytesToZip(zos, MANIFEST_ENTRY, propsBytes.toByteArray())
            zos.flush()
        }

        return BackupManifest(
            schemaVersion = SCHEMA_VERSION,
            mode = mode,
            createdAtMillis = manifestProps.getProperty("createdAt").toLong(),
            entries = manifestEntries
        )
    }

    fun readManifestFromStream(inputStream: InputStream): BackupManifest {
        ZipInputStream(inputStream.buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == MANIFEST_ENTRY) {
                    val bytes = zis.readBytes()
                    return parseManifestProperties(bytes)
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        throw IllegalArgumentException("Invalid MaxCloner backup: missing $MANIFEST_ENTRY")
    }

    private fun parseManifestProperties(bytes: ByteArray): BackupManifest {
        val props = Properties()
        props.load(ByteArrayInputStream(bytes))
        val schema = props.getProperty("schemaVersion")?.toIntOrNull() ?: 0
        if (schema <= 0) {
            throw IllegalArgumentException("Unsupported backup schemaVersion: $schema")
        }
        val mode = runCatching {
            BackupMode.valueOf(props.getProperty("mode", BackupMode.FULL.name))
        }.getOrDefault(BackupMode.FULL)
        val createdAt = props.getProperty("createdAt")?.toLongOrNull() ?: 0L
        val count = props.getProperty("cloneCount")?.toIntOrNull() ?: 0
        val entries = ArrayList<CloneBackupEntry>(count)
        for (i in 0 until count) {
            val prefix = "clone.$i."
            val pkg = props.getProperty("${prefix}pkg")?.trim().orEmpty()
            if (pkg.isEmpty()) continue
            entries.add(
                CloneBackupEntry(
                    index = i,
                    packageName = pkg,
                    appName = props.getProperty("${prefix}appName", pkg),
                    userId = props.getProperty("${prefix}userId")?.toIntOrNull() ?: 0,
                    spaceRemark = props.getProperty("${prefix}spaceRemark"),
                    versionCode = props.getProperty("${prefix}versionCode")?.toLongOrNull() ?: 0L,
                    hasEmbeddedApk = props.getProperty("${prefix}hasEmbeddedApk")?.toBoolean() ?: false,
                    customLabel = props.getProperty("${prefix}customLabel")?.takeIf { it.isNotBlank() },
                    webUrl = props.getProperty("${prefix}webUrl")?.takeIf { it.isNotBlank() },
                    webDesktopMode = props.getProperty("${prefix}webDesktop")?.toBoolean() ?: false
                )
            )
        }
        return BackupManifest(
            schemaVersion = schema,
            mode = mode,
            createdAtMillis = createdAt,
            entries = entries
        )
    }

    fun importFromStream(
        backupStreamFactory: () -> InputStream,
        env: BackupEnvironment,
        targetUserResolver: (CloneBackupEntry) -> Int = { it.userId },
        installerHook: (pkg: String, targetUserId: Int, embeddedBaseApk: File?, embeddedSplitsDir: File?) -> Boolean = { _, _, _, _ -> true },
        accountsImporter: (targetUserId: Int, data: ByteArray) -> Boolean = { _, _ -> true },
        remarkRestorer: (targetUserId: Int, remark: String) -> Unit = { _, _ -> },
        stopHook: (String, Int) -> Unit = { _, _ -> },
        postInstallHook: (pkg: String, targetUserId: Int) -> Unit = { _, _ -> },
        labelRestorer: (pkg: String, targetUserId: Int, customLabel: String) -> Unit = { _, _, _ -> },
        webProfileRestorer: ((entry: CloneBackupEntry, targetUserId: Int, stagedWebViewsDir: File?) -> String?)? = null
    ): ImportResult {
        val manifest = backupStreamFactory().use { readManifestFromStream(it) }
        val stagingRoot = File(env.virtualRoot, "cache/backup_import_${System.nanoTime()}").apply {
            mkdirs()
        }

        try {
            // Stage archive entries cleanly with zip-slip validation
            backupStreamFactory().use { stream ->
                ZipInputStream(stream.buffered()).use { zis ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        if (!entry.isDirectory && name != MANIFEST_ENTRY) {
                            val outFile = resolveSafeZipTarget(stagingRoot, name)
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val read = zis.read(buffer)
                                    if (read <= 0) break
                                    fos.write(buffer, 0, read)
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            val restoredItems = mutableListOf<ImportedCloneItem>()
            val skippedPackages = mutableListOf<String>()

            for (cloneEntry in manifest.entries) {
                val cloneStage = File(stagingRoot, "clones/${cloneEntry.index}")
                val targetUserId = targetUserResolver(cloneEntry).coerceAtLeast(0)

                if (WebCloneStore.isWebClonePackage(cloneEntry.packageName) && webProfileRestorer != null) {
                    val stagedWebViews = File(cloneStage, "host_webview").takeIf { it.isDirectory }
                    val restoredPkg = webProfileRestorer(cloneEntry, targetUserId, stagedWebViews)
                    if (restoredPkg != null) {
                        postInstallHook(restoredPkg, targetUserId)
                        restoredItems.add(
                            ImportedCloneItem(
                                packageName = restoredPkg,
                                appName = cloneEntry.appName,
                                sourceUserId = cloneEntry.userId,
                                targetUserId = targetUserId
                            )
                        )
                    } else {
                        skippedPackages.add(cloneEntry.appName)
                    }
                    continue
                }

                val embeddedBase = File(cloneStage, "apk/base.apk").takeIf { it.isFile }
                val embeddedSplits = File(cloneStage, "apk/splits").takeIf { it.isDirectory }

                val installed = installerHook(cloneEntry.packageName, targetUserId, embeddedBase, embeddedSplits)
                if (!installed) {
                    skippedPackages.add(cloneEntry.packageName)
                    continue
                }

                runCatching { stopHook(cloneEntry.packageName, targetUserId) }

                val stagedUserData = File(cloneStage, "data_user")
                if (stagedUserData.isDirectory) {
                    val destUserData = env.dataUserDir(targetUserId, cloneEntry.packageName)
                    replaceDirContents(stagedUserData, destUserData)
                }

                val stagedDeData = File(cloneStage, "data_de")
                if (stagedDeData.isDirectory) {
                    val destDeData = env.dataDeDir(targetUserId, cloneEntry.packageName)
                    replaceDirContents(stagedDeData, destDeData)
                }

                val stagedExternal = File(cloneStage, "external_data")
                if (stagedExternal.isDirectory) {
                    val destExternal = env.externalDataDir(targetUserId, cloneEntry.packageName)
                    replaceDirContents(stagedExternal, destExternal)
                }

                val stagedWebViews = File(cloneStage, "host_webview")
                if (stagedWebViews.isDirectory) {
                    stagedWebViews.listFiles()?.forEach { wvSrc ->
                        if (wvSrc.isDirectory) {
                            val destName = rewriteWebViewDirName(
                                wvSrc.name,
                                cloneEntry.userId,
                                targetUserId,
                                cloneEntry.packageName
                            )
                            val wvDest = resolveSafeZipTarget(env.hostDataDir, destName)
                            replaceDirContents(wvSrc, wvDest)
                        }
                    }
                }

                val accountsFile = File(cloneStage, "accounts.bin")
                if (accountsFile.isFile) {
                    accountsImporter(targetUserId, accountsFile.readBytes())
                }

                cloneEntry.spaceRemark?.takeIf { it.isNotBlank() }?.let {
                    remarkRestorer(targetUserId, it)
                }

                cloneEntry.customLabel?.takeIf { it.isNotBlank() }?.let {
                    labelRestorer(cloneEntry.packageName, targetUserId, it)
                }

                postInstallHook(cloneEntry.packageName, targetUserId)
                restoredItems.add(
                    ImportedCloneItem(
                        packageName = cloneEntry.packageName,
                        appName = cloneEntry.appName,
                        sourceUserId = cloneEntry.userId,
                        targetUserId = targetUserId
                    )
                )
            }

            return ImportResult(
                restoredCount = restoredItems.size,
                skippedPackages = skippedPackages,
                restoredItems = restoredItems
            )
        } finally {
            stagingRoot.deleteRecursively()
        }
    }

    fun androidEnvironment(context: Context): BackupEnvironment {
        val virtualRoot = BEnvironment.getVirtualRoot()
        val externalRoot = BEnvironment.getExternalVirtualRoot()
            ?: context.getExternalFilesDir("blackbox")
            ?: File(virtualRoot, "external")
        val hostDataDir = File(context.applicationInfo.dataDir)
        return BackupEnvironment(virtualRoot, externalRoot, hostDataDir)
    }

    fun exportSingleClone(context: Context, info: AppInfo, outputUri: Uri): BackupManifest {
        val core = BlackBoxCore.get()
        val isWeb = WebCloneStore.isWebClonePackage(info.packageName)
        val webProfile = if (isWeb) WebCloneStore.getProfileByPackage(context, info.packageName) else null
        if (webProfile != null) {
            WebCloneStore.releaseProcessLease(context, webProfile.id)
        }
        val versionCode = if (isWeb) 0L else runCatching {
            val pkgInfo = BlackBoxCore.getBPackageManager().getPackageInfo(info.packageName, 0, info.userId)
            @Suppress("DEPRECATION")
            pkgInfo?.versionCode?.toLong() ?: 0L
        }.getOrDefault(0L)

        val target = CloneBackupTarget(
            packageName = info.packageName,
            appName = webProfile?.name ?: info.name,
            userId = info.userId,
            spaceRemark = AppManager.getCustomSpaceRemark(info.userId),
            versionCode = versionCode,
            customLabel = CloneMetadataStore.getCustomLabel(context, info.userId, info.packageName),
            webUrl = webProfile?.url ?: if (isWeb) info.sourceDir else null,
            webDesktopMode = webProfile?.desktopMode ?: false
        )
        val out = context.contentResolver.openOutputStream(outputUri)
            ?: throw IllegalStateException("Unable to open destination file")
        return out.use { stream ->
            exportClonesToStream(
                targets = listOf(target),
                mode = BackupMode.SINGLE,
                env = androidEnvironment(context),
                outputStream = stream,
                accountsProvider = { uid -> if (isWeb) ByteArray(0) else BAccountManager.get().exportUserAccounts(uid) },
                stopHook = { pkg, uid -> if (!WebCloneStore.isWebClonePackage(pkg)) core.stopPackage(pkg, uid) }
            )
        }
    }

    fun exportAllClones(context: Context, outputUri: Uri): BackupManifest {
        val core = BlackBoxCore.get()
        val pm = context.packageManager
        val users = runCatching { core.users.sortedBy { it.id } }.getOrDefault(emptyList())
        val targets = mutableListOf<CloneBackupTarget>()

        for (user in users) {
            val apps = runCatching { core.getInstalledApplications(0, user.id) }.getOrNull().orEmpty()
            for (app in apps) {
                val pkg = app.packageName ?: continue
                val appName = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(pkg)
                val versionCode = runCatching {
                    val pkgInfo = BlackBoxCore.getBPackageManager().getPackageInfo(pkg, 0, user.id)
                    @Suppress("DEPRECATION")
                    pkgInfo?.versionCode?.toLong() ?: 0L
                }.getOrDefault(0L)
                targets.add(
                    CloneBackupTarget(
                        packageName = pkg,
                        appName = appName,
                        userId = user.id,
                        spaceRemark = AppManager.getCustomSpaceRemark(user.id),
                        versionCode = versionCode,
                        customLabel = CloneMetadataStore.getCustomLabel(context, user.id, pkg)
                    )
                )
            }
        }

        for (webProf in WebCloneStore.getAllProfiles(context)) {
            WebCloneStore.releaseProcessLease(context, webProf.id)
            targets.add(
                CloneBackupTarget(
                    packageName = webProf.syntheticPackageName(),
                    appName = webProf.name,
                    userId = webProf.userId,
                    spaceRemark = AppManager.getCustomSpaceRemark(webProf.userId),
                    versionCode = 0L,
                    customLabel = CloneMetadataStore.getCustomLabel(context, webProf.userId, webProf.syntheticPackageName()),
                    webUrl = webProf.url,
                    webDesktopMode = webProf.desktopMode
                )
            )
        }

        val out = context.contentResolver.openOutputStream(outputUri)
            ?: throw IllegalStateException("Unable to open destination file")
        return out.use { stream ->
            exportClonesToStream(
                targets = targets,
                mode = BackupMode.FULL,
                env = androidEnvironment(context),
                outputStream = stream,
                accountsProvider = { uid -> BAccountManager.get().exportUserAccounts(uid) },
                stopHook = { pkg, uid -> if (!WebCloneStore.isWebClonePackage(pkg)) core.stopPackage(pkg, uid) }
            )
        }
    }

    fun inspectBackup(context: Context, uri: Uri): BackupManifest {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open backup file")
        return stream.use { readManifestFromStream(it) }
    }

    fun importBackup(context: Context, uri: Uri, importAsNewSlotForSingle: Boolean): ImportResult {
        val core = BlackBoxCore.get()
        val env = androidEnvironment(context)
        return importFromStream(
            backupStreamFactory = {
                context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Unable to read backup file")
            },
            env = env,
            targetUserResolver = { entry ->
                if (!importAsNewSlotForSingle) {
                    entry.userId
                } else {
                    val users = runCatching { core.users }.getOrDefault(emptyList())
                    val installedForPkg = users
                        .filter { runCatching { core.isInstalled(entry.packageName, it.id) }.getOrDefault(false) }
                        .map { it.id }
                        .toSet()
                    val maxId = users.maxOfOrNull { it.id } ?: -1
                    AppsRepository.resolveNextFreeUserId(
                        installedUserIdsForPkg = installedForPkg,
                        preferredUserId = AppsRepository.ALL_USERS_ID,
                        maxExistingUserId = maxId
                    )
                }
            },
            installerHook = { pkg, targetUserId, embeddedBase, embeddedSplits ->
                ensureInstalledForImport(pkg, targetUserId, embeddedBase, embeddedSplits)
            },
            accountsImporter = { targetUserId, data ->
                BAccountManager.get().importUserAccounts(targetUserId, data)
            },
            remarkRestorer = { targetUserId, remark ->
                if (AppManager.getCustomSpaceRemark(targetUserId) == null) {
                    AppManager.mRemarkSharedPreferences.edit()
                        .putString("Remark$targetUserId", remark)
                        .apply()
                }
            },
            stopHook = { pkg, uid -> core.stopPackage(pkg, uid) },
            postInstallHook = { pkg, targetUserId ->
                RecentClonesStore.recordClone(context, targetUserId, pkg)
            },
            labelRestorer = { pkg, targetUserId, customLabel ->
                CloneMetadataStore.setCustomLabel(context, targetUserId, pkg, customLabel)
            },
            webProfileRestorer = { entry, targetUserId, stagedWebViewsDir ->
                val url = entry.webUrl?.takeIf { it.isNotBlank() } ?: return@importFromStream null
                val restoredProfile = if (importAsNewSlotForSingle) {
                    WebCloneStore.createProfile(
                        context = context,
                        name = entry.customLabel ?: entry.appName,
                        rawUrl = url,
                        userId = targetUserId,
                        desktopMode = entry.webDesktopMode
                    )
                } else {
                    val originalId = WebCloneStore.extractId(entry.packageName)
                    WebCloneStore.releaseProcessLease(context, originalId)
                    WebCloneStore.upsertRestoredProfile(
                        context,
                        WebCloneProfile(
                            id = originalId,
                            name = entry.customLabel ?: entry.appName,
                            url = WebCloneStore.normalizeUrl(url),
                            domain = WebCloneStore.extractDomain(url),
                            userId = targetUserId,
                            desktopMode = entry.webDesktopMode
                        )
                    )
                } ?: return@importFromStream null

                val srcWebDir = stagedWebViewsDir?.listFiles()?.firstOrNull { it.isDirectory }
                if (srcWebDir != null) {
                    val destSuffix = WebCloneStore.profileDataSuffix(restoredProfile.id)
                    val destDir = resolveSafeZipTarget(env.hostDataDir, "app_webview_$destSuffix")
                    replaceDirContents(srcWebDir, destDir)
                }
                restoredProfile.syntheticPackageName()
            }
        )
    }

    private fun ensureInstalledForImport(
        pkg: String,
        targetUserId: Int,
        embeddedBaseApk: File?,
        embeddedSplitsDir: File?
    ): Boolean {
        val core = BlackBoxCore.get()
        if (runCatching { core.isInstalled(pkg, targetUserId) }.getOrDefault(false)) {
            return true
        }
        val res = if (embeddedBaseApk != null && embeddedBaseApk.isFile) {
            runCatching { core.installPackageAsUser(embeddedBaseApk, targetUserId) }.getOrNull()
        } else {
            runCatching { core.installPackageAsUser(pkg, targetUserId) }.getOrNull()
        }
        if (res?.success != true) {
            Log.w(TAG, "Unable to install $pkg for user $targetUserId during import: ${res?.msg}")
            return false
        }
        if (embeddedSplitsDir != null && embeddedSplitsDir.isDirectory) {
            val splitDestDir = BEnvironment.getSplitApkDir(pkg)
            splitDestDir.mkdirs()
            embeddedSplitsDir.listFiles()?.forEach { split ->
                if (split.isFile && split.name.endsWith(".apk")) {
                    split.copyTo(File(splitDestDir, split.name), overwrite = true)
                }
            }
        }
        return true
    }

    private fun replaceDirContents(srcDir: File, destDir: File) {
        if (destDir.exists()) {
            destDir.deleteRecursively()
        }
        destDir.mkdirs()
        copyTreeFiltered(srcDir, destDir)
    }

    private fun copyTreeFiltered(src: File, dst: File) {
        val children = src.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                if (child.name in SKIPPED_DIR_NAMES) continue
                val subDst = File(dst, child.name)
                subDst.mkdirs()
                copyTreeFiltered(child, subDst)
            } else if (child.isFile) {
                val outFile = File(dst, child.name)
                child.copyTo(outFile, overwrite = true)
            }
        }
    }

    private fun writeDirectoryToZip(zos: ZipOutputStream, dir: File, entryPrefix: String) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                if (child.name in SKIPPED_DIR_NAMES) continue
                writeDirectoryToZip(zos, child, "$entryPrefix${child.name}/")
            } else if (child.isFile) {
                writeFileToZip(zos, "$entryPrefix${child.name}", child)
            }
        }
    }

    private fun writeFileToZip(zos: ZipOutputStream, entryName: String, file: File) {
        val entry = ZipEntry(entryName).apply { time = file.lastModified() }
        zos.putNextEntry(entry)
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = fis.read(buffer)
                if (read <= 0) break
                zos.write(buffer, 0, read)
            }
        }
        zos.closeEntry()
    }

    private fun writeBytesToZip(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        val entry = ZipEntry(entryName)
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }
}
