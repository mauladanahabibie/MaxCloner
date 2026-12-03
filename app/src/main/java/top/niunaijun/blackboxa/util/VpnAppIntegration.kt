package top.niunaijun.blackboxa.util

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.provider.Settings
import java.util.Locale

data class InstalledVpnApp(
    val name: String,
    val packageName: String,
    val icon: Drawable?,
    val localProxyPreset: CloneProxyConfig? = null
)

/**
 * Discovers installed third-party VPN apps (VPN Ninja, ProtonVPN, 1.1.1.1, WireGuard,
 * v2rayNG, Clash, NekoBox, Orbot, etc.) via Android's VpnService intent and keyword fallback.
 */
object VpnAppIntegration {

    private val VPN_KEYWORDS = listOf(
        "vpn", "wireguard", "v2ray", "clash", "nekobox", "sagernet",
        "orbot", "psiphon", "lantern", "warp", "cloudflare.onedot", "openvpn"
    )

    fun resolveLocalProxyPreset(packageName: String): CloneProxyConfig? {
        val lower = packageName.lowercase(Locale.ROOT)
        return when {
            lower.contains("v2ray") -> CloneProxyConfig(CloneProxyConfig.ProxyType.SOCKS5, "127.0.0.1", 10808)
            lower.contains("clash") -> CloneProxyConfig(CloneProxyConfig.ProxyType.HTTP, "127.0.0.1", 7890)
            lower.contains("nekobox") || lower.contains("sagernet") ->
                CloneProxyConfig(CloneProxyConfig.ProxyType.SOCKS5, "127.0.0.1", 2080)
            lower.contains("torproject") || lower.contains("orbot") ->
                CloneProxyConfig(CloneProxyConfig.ProxyType.SOCKS5, "127.0.0.1", 9050)
            else -> null
        }
    }

    fun discoverInstalledVpnApps(context: Context): List<InstalledVpnApp> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val candidatePkgs = LinkedHashSet<String>()

        // 1. Primary: any app declaring android.net.VpnService (catches VPN Ninja, 1.1.1.1, ProtonVPN, etc.)
        runCatching {
            val vpnIntent = Intent("android.net.VpnService")
            @Suppress("DEPRECATION")
            val services = pm.queryIntentServices(vpnIntent, 0)
            for (ri in services) {
                val pkg = ri.serviceInfo?.packageName ?: continue
                if (pkg != selfPkg) {
                    candidatePkgs.add(pkg)
                }
            }
        }

        // 2. Fallback: launchable apps whose package or name contains VPN/proxy keywords
        runCatching {
            @Suppress("DEPRECATION")
            val installed = pm.getInstalledApplications(0)
            for (ai in installed) {
                val pkg = ai.packageName ?: continue
                if (pkg == selfPkg || pkg in candidatePkgs) continue
                val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault("")
                val hay = "${pkg.lowercase(Locale.ROOT)} ${label.lowercase(Locale.ROOT)}"
                if (VPN_KEYWORDS.any { hay.contains(it) } && pm.getLaunchIntentForPackage(pkg) != null) {
                    candidatePkgs.add(pkg)
                }
            }
        }

        val defaultPkg = UiPreferencesStore.getDefaultVpnPackage(context)
        val result = candidatePkgs.mapNotNull { pkg ->
            runCatching {
                if (pm.getLaunchIntentForPackage(pkg) == null) return@runCatching null
                val ai = pm.getApplicationInfo(pkg, 0)
                val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(pkg)
                val icon = runCatching { pm.getApplicationIcon(ai) }.getOrNull()
                InstalledVpnApp(
                    name = label,
                    packageName = pkg,
                    icon = icon,
                    localProxyPreset = resolveLocalProxyPreset(pkg)
                )
            }.getOrNull()
        }

        return result.sortedWith(
            compareByDescending<InstalledVpnApp> { it.packageName == defaultPkg }
                .thenBy { it.name.lowercase(Locale.getDefault()) }
        )
    }

    fun getAppLabel(context: Context, packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null
        return runCatching {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(ai).toString()
        }.getOrNull()
    }

    fun launchVpnApp(context: Context, packageName: String): Boolean {
        return runCatching {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            true
        }.getOrDefault(false)
    }

    fun openSystemVpnSettings(context: Context) {
        val opened = runCatching {
            val intent = Intent(Settings.ACTION_VPN_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!opened) {
            runCatching {
                val fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            }
        }
    }
}
