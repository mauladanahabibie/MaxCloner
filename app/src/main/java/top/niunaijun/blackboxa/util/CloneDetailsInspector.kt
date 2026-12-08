package top.niunaijun.blackboxa.util

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.Locale
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.databinding.DialogCloneDetailsBinding

data class CloneDetailsSnapshot(
    val isWebClone: Boolean,
    val versionDisplay: String,
    val packageOrUrl: String,
    val spaceName: String,
    val isRunning: Boolean,
    val runningPid: Int?,
    val ramPssKb: Int,
    val dataSizeBytes: Long,
    val cacheSizeBytes: Long,
    val vpnGuardEnabled: Boolean,
    val proxySummary: String
)

/**
 * Inspects version, live RAM usage (PSS), process state, and isolated storage/cache sizes
 * for both Android App Clones and Website Clones.
 */
object CloneDetailsInspector {

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatRamKb(pssKb: Int): String {
        if (pssKb <= 0) return "0 MB"
        return String.format(Locale.US, "%.1f MB", pssKb / 1024.0)
    }

    fun inspect(context: Context, info: AppInfo): CloneDetailsSnapshot {
        val appCtx = context.applicationContext
        val isWeb = WebCloneStore.isWebClonePackage(info.packageName)
        val spaceName = AppManager.getSpaceDisplayName(info.userId)
        val vpnGuard = CloneMetadataStore.isRequireVpn(appCtx, info.userId, info.packageName) ||
            CloneMetadataStore.readMirrorRequireVpn(appCtx.filesDir, info.userId, info.packageName)
        val proxy = CloneMetadataStore.getProxyConfig(appCtx, info.userId, info.packageName)
        val proxySummary = if (proxy.isActive()) proxy.summary() else ""

        if (isWeb) {
            val profileId = WebCloneStore.extractId(info.packageName)
            val profile = WebCloneStore.getProfileById(appCtx, profileId)
            val suffix = WebCloneStore.profileDataSuffix(profileId)
            val dataDir = File(File(appCtx.applicationInfo.dataDir), "app_webview_$suffix")
            val cacheDir = File(appCtx.cacheDir, "WebView_$suffix")
            val dataBytes = computeDirSize(dataDir)
            val cacheBytes = computeDirSize(cacheDir)

            val slot = WebCloneStore.findSlotForProfile(appCtx, profileId)
            val (pid, pssKb) = if (slot != null) {
                measureProcessRamByName(appCtx, "${appCtx.packageName}:web$slot")
            } else {
                null to 0
            }

            val modeLabel = if (profile?.desktopMode == true) "Web · Desktop" else "Web · Mobile"
            return CloneDetailsSnapshot(
                isWebClone = true,
                versionDisplay = modeLabel,
                packageOrUrl = profile?.url ?: info.sourceDir,
                spaceName = spaceName,
                isRunning = pid != null,
                runningPid = pid,
                ramPssKb = pssKb,
                dataSizeBytes = dataBytes,
                cacheSizeBytes = cacheBytes,
                vpnGuardEnabled = vpnGuard,
                proxySummary = proxySummary
            )
        }

        val versionDisplay = resolveAppVersion(appCtx, info.packageName, info.userId)
        val (runningPid, totalPssKb) = measureAppCloneRam(appCtx, info.packageName, info.userId)

        val internalDataDir = runCatching { BEnvironment.getDataDir(info.packageName, info.userId) }.getOrNull()
        val internalCacheDir = internalDataDir?.let { File(it, "cache") }
        val externalDataDir = runCatching { BEnvironment.getExternalDataDir(info.packageName, info.userId) }.getOrNull()
        val externalCacheDir = runCatching { BEnvironment.getExternalDataCacheDir(info.packageName, info.userId) }.getOrNull()

        val cacheBytes = computeDirSize(internalCacheDir) + computeDirSize(externalCacheDir)
        val totalDataBytes = computeDirSize(internalDataDir) + computeDirSize(externalDataDir)
        val pureDataBytes = (totalDataBytes - cacheBytes).coerceAtLeast(0L)

        return CloneDetailsSnapshot(
            isWebClone = false,
            versionDisplay = versionDisplay,
            packageOrUrl = info.packageName,
            spaceName = spaceName,
            isRunning = runningPid != null,
            runningPid = runningPid,
            ramPssKb = totalPssKb,
            dataSizeBytes = pureDataBytes,
            cacheSizeBytes = cacheBytes,
            vpnGuardEnabled = vpnGuard,
            proxySummary = proxySummary
        )
    }

    fun clearCacheOnly(context: Context, info: AppInfo): Long {
        val appCtx = context.applicationContext
        if (WebCloneStore.isWebClonePackage(info.packageName)) {
            val profileId = WebCloneStore.extractId(info.packageName)
            val suffix = WebCloneStore.profileDataSuffix(profileId)
            val cacheDir = File(appCtx.cacheDir, "WebView_$suffix")
            val freed = computeDirSize(cacheDir)
            runCatching { cacheDir.deleteRecursively() }
            return freed
        }
        val internalCache = runCatching { BEnvironment.getDataDir(info.packageName, info.userId) }
            .getOrNull()?.let { File(it, "cache") }
        val externalCache = runCatching { BEnvironment.getExternalDataCacheDir(info.packageName, info.userId) }.getOrNull()
        val freed = computeDirSize(internalCache) + computeDirSize(externalCache)
        runCatching { clearDirectoryContents(internalCache) }
        runCatching { clearDirectoryContents(externalCache) }
        return freed
    }

    fun showDialog(
        context: Context,
        info: AppInfo,
        onOpenInTab: (() -> Unit)? = null
    ) {
        val binding = DialogCloneDetailsBinding.inflate(LayoutInflater.from(context))
        binding.ivDetailsIcon.setImageDrawable(
            info.icon ?: ContextCompat.getDrawable(context, R.drawable.ic_brand_logo)
        )
        binding.tvDetailsName.text = info.name
        binding.tvDetailsSubtitle.text = if (WebCloneStore.isWebClonePackage(info.packageName)) {
            info.sourceDir
        } else {
            info.packageName
        }

        if (onOpenInTab == null) {
            binding.btnDetailsOpenInTab.visibility = View.GONE
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.clone_details_title)
            .setView(binding.root)
            .setPositiveButton(R.string.done, null)
            .create()

        fun refreshDetails() {
            binding.pbDetailsLoading.visibility = View.VISIBLE
            Thread({
                val snap = inspect(context, info)
                mainHandler.post {
                    if (!dialog.isShowing) return@post
                    binding.pbDetailsLoading.visibility = View.GONE
                    binding.tvDetailsVersion.text = snap.versionDisplay
                    binding.tvDetailsData.text = formatBytes(snap.dataSizeBytes)
                    binding.tvDetailsCache.text = formatBytes(snap.cacheSizeBytes)

                    if (snap.isRunning) {
                        binding.tvDetailsStatusBadge.text = context.getString(R.string.details_status_running)
                        binding.tvDetailsStatusBadge.setBackgroundResource(R.drawable.bg_pill_success)
                        binding.tvDetailsStatusBadge.setTextColor(
                            ContextCompat.getColor(context, R.color.mc_on_success_container)
                        )
                        val pidPart = snap.runningPid?.let { " (PID $it)" }.orEmpty()
                        binding.tvDetailsRam.text = "${formatRamKb(snap.ramPssKb)}$pidPart"
                    } else {
                        binding.tvDetailsStatusBadge.text = context.getString(R.string.details_status_idle)
                        binding.tvDetailsStatusBadge.setBackgroundResource(R.drawable.bg_pill_muted)
                        binding.tvDetailsStatusBadge.setTextColor(
                            ContextCompat.getColor(context, R.color.mc_text_secondary)
                        )
                        binding.tvDetailsRam.text = context.getString(R.string.details_ram_idle)
                    }

                    binding.tvDetailsNetwork.text = when {
                        snap.proxySummary.isNotEmpty() && snap.vpnGuardEnabled ->
                            "Kill Switch · ${snap.proxySummary}"
                        snap.proxySummary.isNotEmpty() -> snap.proxySummary
                        snap.vpnGuardEnabled -> context.getString(R.string.badge_vpn_guard)
                        else -> context.getString(R.string.clone_network_default_subtitle)
                    }
                }
            }, "CloneDetailsInspect").start()
        }

        binding.btnDetailsClearCache.setOnClickListener {
            binding.btnDetailsClearCache.isEnabled = false
            Thread({
                val freed = clearCacheOnly(context, info)
                mainHandler.post {
                    binding.btnDetailsClearCache.isEnabled = true
                    Toast.makeText(
                        context,
                        context.getString(R.string.details_cache_cleared, formatBytes(freed)),
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshDetails()
                }
            }, "CloneClearCache").start()
        }

        binding.btnDetailsOpenInTab.setOnClickListener {
            dialog.dismiss()
            onOpenInTab?.invoke()
        }

        dialog.setOnShowListener { refreshDetails() }
        dialog.show()
    }

    private fun resolveAppVersion(context: Context, packageName: String, userId: Int): String {
        val pkgInfo = runCatching {
            BlackBoxCore.getBPackageManager().getPackageInfo(packageName, 0, userId)
        }.getOrNull() ?: runCatching {
            context.packageManager.getPackageInfo(packageName, 0)
        }.getOrNull() ?: return "-"

        val vName = pkgInfo.versionName ?: "-"
        val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }
        return "v$vName ($vCode)"
    }

    private fun measureProcessRamByName(context: Context, processName: String): Pair<Int?, Int> {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return null to 0
            val proc = am.runningAppProcesses?.firstOrNull { it.processName == processName }
                ?: return null to 0
            val memInfo = am.getProcessMemoryInfo(intArrayOf(proc.pid))
            val pss = memInfo?.firstOrNull()?.totalPss ?: 0
            proc.pid to pss
        }.getOrDefault(null to 0)
    }

    private fun measureAppCloneRam(context: Context, packageName: String, userId: Int): Pair<Int?, Int> {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return null to 0
            val runningInfo = BlackBoxCore.getBActivityManager().getRunningAppProcesses(packageName, userId)
            val pids = runningInfo?.mAppProcessInfoList
                ?.map { it.pid }
                ?.filter { it > 0 }
                ?.distinct()
                .orEmpty()
            if (pids.isEmpty()) return null to 0
            val memInfos = am.getProcessMemoryInfo(pids.toIntArray())
            val totalPss = memInfos?.sumOf { it.totalPss } ?: 0
            pids.first() to totalPss
        }.getOrDefault(null to 0)
    }

    private fun computeDirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isFile) {
                    total += child.length()
                } else if (child.isDirectory) {
                    stack.add(child)
                }
            }
        }
        return total
    }

    private fun clearDirectoryContents(dir: File?) {
        if (dir == null || !dir.isDirectory) return
        dir.listFiles()?.forEach { child -> child.deleteRecursively() }
    }
}
