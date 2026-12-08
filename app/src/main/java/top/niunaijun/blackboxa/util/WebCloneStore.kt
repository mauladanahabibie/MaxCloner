package top.niunaijun.blackboxa.util

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Process
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.data.AppsRepository

data class WebCloneProfile(
    val id: String,
    val name: String,
    val url: String,
    val domain: String,
    val userId: Int = 0,
    val desktopMode: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val adBlockEnabled: Boolean = true,
    val webrtcShieldEnabled: Boolean = true,
    val customUserAgent: String = ""
) {
    fun syntheticPackageName(): String = WebCloneStore.syntheticPackage(id)
}

data class WebProcessLease(
    val slotIndex: Int,
    val profileId: String,
    val lastUsedAt: Long
)

data class WebLeaseDecision(
    val slotIndex: Int,
    val evictedProfileId: String?
)

/**
 * Multi-process safe store for UNLIMITED isolated Website Clones.
 * Each profile owns its own permanent WebView data directory suffix ("web_prof_<id>"),
 * while runtime execution dynamically leases from the 20-process pool (:web0..:web19)
 * using LRU recycling so there is no limit on total website clones and cookies never collide.
 */
object WebCloneStore {

    const val PROCESS_POOL_SIZE = 20
    const val WEB_CLONE_PREFIX = "webclone://"
    private const val STORE_FILE = "web_clones.properties"
    private const val LEASE_FILE = "web_process_leases.properties"
    private val idCounter = AtomicInteger(0)

    private val ICON_PALETTE = intArrayOf(
        0xFF1E4ED8.toInt(),
        0xFF0F6E66.toInt(),
        0xFF7C3AED.toInt(),
        0xFFB45309.toInt(),
        0xFFBE123C.toInt(),
        0xFF0369A1.toInt(),
        0xFF15803D.toInt()
    )

    fun syntheticPackage(id: String): String = "$WEB_CLONE_PREFIX$id"

    fun isWebClonePackage(packageName: String?): Boolean =
        packageName != null && packageName.startsWith(WEB_CLONE_PREFIX)

    fun extractId(packageName: String): String = packageName.removePrefix(WEB_CLONE_PREFIX)

    fun profileDataSuffix(profileId: String): String {
        val safe = profileId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return "web_prof_$safe"
    }

    fun slotFallbackSuffix(slotIndex: Int): String = "web_slot_$slotIndex"

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase(Locale.ROOT)
        return if (lower.startsWith("http://") || lower.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun rewriteUrlForDesktopMode(rawUrl: String): String {
        val url = rawUrl.trim()
        if (url.isEmpty()) return url
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val scheme = url.substring(0, schemeEnd + 3)
        val rest = url.substring(schemeEnd + 3)
        val slashIdx = rest.indexOf('/')
        val host = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
        val path = if (slashIdx >= 0) rest.substring(slashIdx) else ""
        val lowerHost = host.lowercase(Locale.ROOT)
        val rewrittenHost = when {
            lowerHost == "mobile.twitter.com" || lowerHost == "m.twitter.com" -> "x.com"
            lowerHost.startsWith("mobile.") -> "www." + host.substring("mobile.".length)
            lowerHost.startsWith("m.") -> "www." + host.substring("m.".length)
            else -> host
        }
        return "$scheme$rewrittenHost$path"
    }

    fun extractDomain(rawUrl: String): String {
        val normalized = normalizeUrl(rawUrl)
        val parsed = runCatching { Uri.parse(normalized).host }.getOrNull()
        val host = if (!parsed.isNullOrBlank()) {
            parsed
        } else {
            normalized
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore("/")
                .substringBefore("?")
                .substringBefore(":")
        }
        return host.lowercase(Locale.ROOT).removePrefix("www.").ifBlank { "web" }
    }

    /**
     * Pure LRU slot selector for the :web0..:web<poolSize-1> process pool:
     * 1. Reuse existing slot if profileId is already leased.
     * 2. Otherwise allocate lowest free slot.
     * 3. Otherwise recycle the least-recently-used slot (evicting its old process, keeping its cookies on disk).
     */
    fun selectProcessSlot(
        profileId: String,
        currentLeases: Map<Int, WebProcessLease>,
        poolSize: Int = PROCESS_POOL_SIZE
    ): WebLeaseDecision {
        currentLeases.values.firstOrNull { it.profileId == profileId }?.let { existing ->
            return WebLeaseDecision(slotIndex = existing.slotIndex, evictedProfileId = null)
        }
        for (slot in 0 until poolSize) {
            if (slot !in currentLeases) {
                return WebLeaseDecision(slotIndex = slot, evictedProfileId = null)
            }
        }
        val victim = currentLeases.values.minWithOrNull(
            compareBy<WebProcessLease> { it.lastUsedAt }.thenBy { it.slotIndex }
        )
        return if (victim != null) {
            WebLeaseDecision(slotIndex = victim.slotIndex, evictedProfileId = victim.profileId)
        } else {
            WebLeaseDecision(slotIndex = 0, evictedProfileId = null)
        }
    }

    @Synchronized
    fun assignProcessSlot(context: Context, profileId: String): WebLeaseDecision {
        val leases = loadLeases(context).toMutableMap()
        val decision = selectProcessSlot(profileId, leases, PROCESS_POOL_SIZE)
        val previousInSlot = leases[decision.slotIndex]?.profileId
        val slotChangedOwner = previousInSlot != null && previousInSlot != profileId

        leases[decision.slotIndex] = WebProcessLease(
            slotIndex = decision.slotIndex,
            profileId = profileId,
            lastUsedAt = System.currentTimeMillis()
        )
        saveLeases(context, leases)

        if (slotChangedOwner) {
            killWebProcessForSlot(context, decision.slotIndex)
        }
        return decision
    }

    @Synchronized
    fun getLeasedProfileId(context: Context, slotIndex: Int): String? {
        return loadLeases(context)[slotIndex]?.profileId
    }

    @Synchronized
    fun findSlotForProfile(context: Context, profileId: String): Int? {
        return loadLeases(context).values.firstOrNull { it.profileId == profileId }?.slotIndex
    }

    @Synchronized
    fun releaseProcessLease(context: Context, profileId: String) {
        val leases = loadLeases(context).toMutableMap()
        val matchingSlots = leases.values.filter { it.profileId == profileId }.map { it.slotIndex }
        if (matchingSlots.isEmpty()) return
        for (slot in matchingSlots) {
            leases.remove(slot)
            killWebProcessForSlot(context, slot)
        }
        saveLeases(context, leases)
    }

    private fun killWebProcessForSlot(context: Context, slotIndex: Int) {
        runCatching {
            val targetName = "${context.applicationContext.packageName}:web$slotIndex"
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return
            am.runningAppProcesses?.forEach { proc ->
                if (proc.processName == targetName && proc.pid != Process.myPid()) {
                    Process.killProcess(proc.pid)
                }
            }
        }
    }

    private fun loadLeases(context: Context): Map<Int, WebProcessLease> {
        val file = File(context.applicationContext.filesDir, LEASE_FILE)
        if (!file.isFile) return emptyMap()
        val props = Properties()
        runCatching {
            FileInputStream(file).use { props.load(it) }
        }.onFailure { return emptyMap() }

        val map = mutableMapOf<Int, WebProcessLease>()
        for (slot in 0 until PROCESS_POOL_SIZE) {
            val id = props.getProperty("slot.$slot.id")?.trim().orEmpty()
            if (id.isNotEmpty()) {
                val ts = props.getProperty("slot.$slot.ts")?.toLongOrNull() ?: 0L
                map[slot] = WebProcessLease(slotIndex = slot, profileId = id, lastUsedAt = ts)
            }
        }
        return map
    }

    private fun saveLeases(context: Context, leases: Map<Int, WebProcessLease>) {
        runCatching {
            val props = Properties()
            for ((slot, lease) in leases) {
                props.setProperty("slot.$slot.id", lease.profileId)
                props.setProperty("slot.$slot.ts", lease.lastUsedAt.toString())
            }
            val file = File(context.applicationContext.filesDir, LEASE_FILE)
            val tmp = File(file.parentFile, "$LEASE_FILE.tmp")
            FileOutputStream(tmp).use { props.store(it, "MaxCloner Web Process Leases") }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { props.store(it, "MaxCloner Web Process Leases") }
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun getAllProfiles(context: Context): List<WebCloneProfile> {
        val file = File(context.applicationContext.filesDir, STORE_FILE)
        if (!file.isFile) return emptyList()
        val props = Properties()
        runCatching {
            FileInputStream(file).use { props.load(it) }
        }.onFailure { return emptyList() }

        val ids = props.getProperty("ids", "")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        return ids.mapNotNull { id ->
            val p = "w.$id."
            val url = props.getProperty("${p}url")?.trim().orEmpty()
            if (url.isEmpty()) return@mapNotNull null
            val domain = props.getProperty("${p}domain")?.trim()?.takeIf { it.isNotEmpty() }
                ?: extractDomain(url)
            val name = props.getProperty("${p}name")?.trim()?.takeIf { it.isNotEmpty() } ?: domain
            val userId = props.getProperty("${p}userId")?.toIntOrNull() ?: 0
            val desktop = props.getProperty("${p}desktop")?.toBoolean() ?: false
            val createdAt = props.getProperty("${p}createdAt")?.toLongOrNull() ?: 0L
            val adBlock = props.getProperty("${p}adBlock")?.toBoolean() ?: true
            val webrtcShield = props.getProperty("${p}webrtcShield")?.toBoolean() ?: true
            val customUa = props.getProperty("${p}customUa")?.trim().orEmpty()
            WebCloneProfile(
                id = id,
                name = name,
                url = url,
                domain = domain,
                userId = userId.coerceAtLeast(0),
                desktopMode = desktop,
                createdAt = createdAt,
                adBlockEnabled = adBlock,
                webrtcShieldEnabled = webrtcShield,
                customUserAgent = customUa
            )
        }
    }

    fun getProfileById(context: Context, id: String): WebCloneProfile? =
        getAllProfiles(context).firstOrNull { it.id == id }

    fun getProfileByPackage(context: Context, packageName: String): WebCloneProfile? {
        if (!isWebClonePackage(packageName)) return null
        return getProfileById(context, extractId(packageName))
    }

    @Synchronized
    fun createProfile(
        context: Context,
        name: String?,
        rawUrl: String,
        userId: Int = 0,
        desktopMode: Boolean = false
    ): WebCloneProfile? {
        val normalizedUrl = normalizeUrl(rawUrl)
        if (normalizedUrl.isBlank()) return null
        val existing = getAllProfiles(context)
        val domain = extractDomain(normalizedUrl)
        val sameDomainCount = existing.count { it.domain == domain }
        val resolvedName = name?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (sameDomainCount == 0) domain else "$domain ${sameDomainCount + 1}"

        val now = System.currentTimeMillis()
        val id = "w_${now}_${idCounter.incrementAndGet()}"

        val profile = WebCloneProfile(
            id = id,
            name = resolvedName,
            url = normalizedUrl,
            domain = domain,
            userId = userId.coerceAtLeast(0),
            desktopMode = desktopMode,
            createdAt = now
        )
        saveAllProfiles(context, existing + profile)
        return profile
    }

    @Synchronized
    fun updateProfile(context: Context, updated: WebCloneProfile) {
        val all = getAllProfiles(context).map { if (it.id == updated.id) updated else it }
        saveAllProfiles(context, all)
    }

    @Synchronized
    fun upsertRestoredProfile(context: Context, restored: WebCloneProfile): WebCloneProfile {
        val all = getAllProfiles(context)
        val exists = all.any { it.id == restored.id }
        val next = if (exists) {
            all.map { if (it.id == restored.id) restored else it }
        } else {
            all + restored
        }
        saveAllProfiles(context, next)
        return restored
    }

    @Synchronized
    fun deleteProfile(context: Context, id: String): Boolean {
        val all = getAllProfiles(context)
        val target = all.firstOrNull { it.id == id } ?: return false
        saveAllProfiles(context, all.filterNot { it.id == id })
        releaseProcessLease(context, id)
        wipeProfileStorage(context, id)
        val pkg = target.syntheticPackageName()
        CloneMetadataStore.removeCloneMetadata(context, target.userId, pkg)
        RecentClonesStore.removeClone(context, target.userId, pkg)
        ShortcutUtil.disableShortcut(context, target.userId, pkg)
        return true
    }

    fun clearProfileSession(context: Context, id: String): Boolean {
        getProfileById(context, id) ?: return false
        releaseProcessLease(context, id)
        wipeProfileStorage(context, id)
        return true
    }

    private fun wipeProfileStorage(context: Context, profileId: String) {
        val suffix = profileDataSuffix(profileId)
        runCatching {
            val dataDir = File(context.applicationContext.applicationInfo.dataDir)
            File(dataDir, "app_webview_$suffix").deleteRecursively()
            File(context.applicationContext.cacheDir, "WebView_$suffix").deleteRecursively()
        }
    }

    private fun saveAllProfiles(context: Context, profiles: List<WebCloneProfile>) {
        runCatching {
            val props = Properties()
            props.setProperty("ids", profiles.joinToString(",") { it.id })
            for (prof in profiles) {
                val p = "w.${prof.id}."
                props.setProperty("${p}name", prof.name)
                props.setProperty("${p}url", prof.url)
                props.setProperty("${p}domain", prof.domain)
                props.setProperty("${p}userId", prof.userId.toString())
                props.setProperty("${p}desktop", prof.desktopMode.toString())
                props.setProperty("${p}createdAt", prof.createdAt.toString())
                props.setProperty("${p}adBlock", prof.adBlockEnabled.toString())
                props.setProperty("${p}webrtcShield", prof.webrtcShieldEnabled.toString())
                if (prof.customUserAgent.isNotBlank()) {
                    props.setProperty("${p}customUa", prof.customUserAgent)
                }
            }
            val file = File(context.applicationContext.filesDir, STORE_FILE)
            val tmp = File(file.parentFile, "$STORE_FILE.tmp")
            FileOutputStream(tmp).use { props.store(it, "MaxCloner Web Clones") }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { props.store(it, "MaxCloner Web Clones") }
                tmp.delete()
            }
        }
    }

    fun toAppInfoList(
        context: Context,
        filterUserId: Int = AppsRepository.ALL_USERS_ID
    ): List<AppInfo> {
        val all = getAllProfiles(context)
        val domainGroups = all.groupBy { it.domain }
        val filtered = if (filterUserId == AppsRepository.ALL_USERS_ID) {
            all
        } else {
            all.filter { it.userId == filterUserId }
        }
        return filtered.map { profile ->
            val pkg = profile.syntheticPackageName()
            val siblings = domainGroups[profile.domain].orEmpty()
            val cloneIndex = (siblings.indexOfFirst { it.id == profile.id }.takeIf { it >= 0 } ?: 0) + 1
            val displayName = CloneMetadataStore.resolveDisplayName(context, profile.userId, pkg, profile.name)
            val cat = AppCategoryDetector.detect(
                null,
                profile.domain,
                CloneMetadataStore.getCategoryOverride(context, profile.userId, pkg)
            )
            AppInfo(
                name = displayName,
                icon = buildWebIconDrawable(context, profile.domain, displayName),
                packageName = pkg,
                sourceDir = profile.url,
                isXpModule = false,
                userId = profile.userId,
                cloneIndex = cloneIndex,
                totalClones = siblings.size.coerceAtLeast(1),
                originalName = profile.domain,
                categoryId = cat.id,
                isFavorite = CloneMetadataStore.isPinnedFavorite(context, profile.userId, pkg),
                notificationsEnabled = CloneMetadataStore.isNotificationEnabled(context, profile.userId, pkg),
                requireVpn = CloneMetadataStore.isRequireVpn(context, profile.userId, pkg),
                hasCustomProxy = CloneMetadataStore.getProxyConfig(context, profile.userId, pkg).isActive()
            )
        }
    }

    fun buildWebIconDrawable(context: Context, domain: String, displayName: String): Drawable {
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgColor = ICON_PALETTE[(domain.hashCode() and 0x7fffffff) % ICON_PALETTE.size]
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(4f, 4f, size - 4f, size - 4f), 28f, 28f, bgPaint)

        val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString()
            ?: domain.firstOrNull()?.uppercaseChar()?.toString()
            ?: "W"
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFAF8F4.toInt()
            textSize = 56f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val textY = size / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(initial, size / 2f, textY, textPaint)

        val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCC181B20.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(size - 52f, size - 34f, size - 8f, size - 8f), 10f, 10f, tagBg)
        val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFAF8F4.toInt()
            textSize = 15f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val tagY = (size - 21f) - (tagText.descent() + tagText.ascent()) / 2f
        canvas.drawText("WEB", size - 30f, tagY, tagText)

        return BitmapDrawable(context.resources, bmp)
    }
}
