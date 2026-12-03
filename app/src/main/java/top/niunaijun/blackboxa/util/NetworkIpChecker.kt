package top.niunaijun.blackboxa.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Base64
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.NetworkInterface
import java.net.PasswordAuthentication
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

data class LocalNetworkStatus(
    val isConnected: Boolean,
    val isVpnActive: Boolean,
    val vpnInterface: String?,
    val transportLabel: String
)

data class ParsedIpPayload(
    val ip: String,
    val country: String = "",
    val city: String = "",
    val isp: String = ""
)

data class IpCheckResult(
    val success: Boolean,
    val ip: String = "",
    val country: String = "",
    val city: String = "",
    val isp: String = "",
    val latencyMs: Long = 0L,
    val isVpnActive: Boolean = false,
    val vpnInterface: String? = null,
    val transportLabel: String = "",
    val viaProxy: Boolean = false,
    val proxySummary: String = "",
    val errorMessage: String? = null
) {
    fun locationDisplay(): String {
        val parts = listOf(city.trim(), country.trim()).filter { it.isNotEmpty() }
        return parts.joinToString(", ")
    }
}

/**
 * Checks device VPN tunnel state and outgoing public IP (directly or through a per-clone proxy).
 */
object NetworkIpChecker {

    private const val CONNECT_TIMEOUT_MS = 7000
    private const val READ_TIMEOUT_MS = 7000

    private val ENDPOINTS = listOf(
        "ipwho" to "https://ipwho.is/",
        "ipinfo" to "https://ipinfo.io/json",
        "ipify" to "https://api.ipify.org?format=json"
    )

    fun isVpnActive(context: Context): Boolean = inspectLocalNetwork(context).isVpnActive

    fun inspectLocalNetwork(context: Context): LocalNetworkStatus {
        var isConnected = false
        var hasVpnCap = false
        var hasWifi = false
        var hasCell = false
        var hasEth = false

        runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = cm.activeNetwork
                val caps = active?.let { cm.getNetworkCapabilities(it) }
                if (caps != null) {
                    isConnected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    hasVpnCap = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    hasCell = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    hasEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                }
                // Check all networks in case activeNetwork didn't report VPN transport on some OEMs
                if (!hasVpnCap) {
                    @Suppress("DEPRECATION")
                    for (net in cm.allNetworks) {
                        val nc = cm.getNetworkCapabilities(net) ?: continue
                        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                            hasVpnCap = true
                            isConnected = true
                            break
                        }
                    }
                }
            }
        }

        val vpnIface = findActiveVpnInterface()
        val vpnActive = hasVpnCap || vpnIface != null
        val baseTransport = when {
            hasWifi -> "Wi-Fi"
            hasCell -> "Seluler"
            hasEth -> "Ethernet"
            isConnected || vpnActive -> "Online"
            else -> "Offline"
        }
        val transportLabel = if (vpnActive && baseTransport != "Online" && baseTransport != "Offline") {
            "VPN + $baseTransport"
        } else if (vpnActive) {
            "VPN"
        } else {
            baseTransport
        }

        return LocalNetworkStatus(
            isConnected = isConnected || vpnActive,
            isVpnActive = vpnActive,
            vpnInterface = vpnIface,
            transportLabel = transportLabel
        )
    }

    private fun findActiveVpnInterface(): String? {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp) continue
                val name = nif.name?.lowercase(Locale.ROOT) ?: continue
                if (name.startsWith("tun") || name.startsWith("wg") ||
                    name.startsWith("ppp") || name.startsWith("ipsec") || name.startsWith("utun")
                ) {
                    return nif.name
                }
            }
            null
        }.getOrNull()
    }

    fun fetchPublicIp(
        context: Context,
        proxyConfig: CloneProxyConfig? = null
    ): IpCheckResult {
        val local = inspectLocalNetwork(context)
        val useProxy = proxyConfig != null && proxyConfig.isActive()
        val javaProxy = if (useProxy) proxyConfig?.toJavaProxy() else null

        if (useProxy && proxyConfig != null && proxyConfig.hasCredentials() &&
            proxyConfig.type == CloneProxyConfig.ProxyType.SOCKS5
        ) {
            Authenticator.setDefault(object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication {
                    return PasswordAuthentication(proxyConfig.username, proxyConfig.password.toCharArray())
                }
            })
        }

        var lastError: String? = null
        for ((source, endpoint) in ENDPOINTS) {
            val start = System.currentTimeMillis()
            var conn: HttpURLConnection? = null
            try {
                val url = URL(endpoint)
                conn = (if (javaProxy != null) url.openConnection(javaProxy) else url.openConnection()) as HttpURLConnection
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("User-Agent", "MaxCloner/4.1")

                if (useProxy && proxyConfig != null && proxyConfig.hasCredentials() &&
                    proxyConfig.type == CloneProxyConfig.ProxyType.HTTP
                ) {
                    val creds = "${proxyConfig.username}:${proxyConfig.password}"
                    val encoded = Base64.encodeToString(creds.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                    conn.setRequestProperty("Proxy-Authorization", "Basic $encoded")
                }

                val code = conn.responseCode
                val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                if (code in 200..299) {
                    val body = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use {
                        it.readText()
                    }
                    val parsed = parseIpJson(body, source)
                    if (parsed != null && parsed.ip.isNotBlank()) {
                        return IpCheckResult(
                            success = true,
                            ip = parsed.ip,
                            country = parsed.country,
                            city = parsed.city,
                            isp = parsed.isp,
                            latencyMs = latency,
                            isVpnActive = local.isVpnActive,
                            vpnInterface = local.vpnInterface,
                            transportLabel = local.transportLabel,
                            viaProxy = useProxy,
                            proxySummary = if (useProxy) proxyConfig?.summary().orEmpty() else ""
                        )
                    }
                } else {
                    lastError = "HTTP $code"
                }
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            } finally {
                conn?.disconnect()
            }
        }

        return IpCheckResult(
            success = false,
            isVpnActive = local.isVpnActive,
            vpnInterface = local.vpnInterface,
            transportLabel = local.transportLabel,
            viaProxy = useProxy,
            proxySummary = if (useProxy) proxyConfig?.summary().orEmpty() else "",
            errorMessage = lastError ?: "Network unreachable"
        )
    }

    /**
     * Pure-JVM JSON field parser so unit tests work cleanly without Android org.json stubs.
     */
    fun parseIpJson(body: String, source: String): ParsedIpPayload? {
        if (body.isBlank()) return null
        if (source == "ipwho") {
            val successFalse = Regex("\"success\"\\s*:\\s*false").containsMatchIn(body)
            if (successFalse) return null
        }
        val ip = extractJsonString(body, "ip") ?: return null
        val country = extractJsonString(body, "country").orEmpty()
        val city = extractJsonString(body, "city").orEmpty()
        val isp = extractJsonString(body, "isp")
            ?: extractJsonString(body, "org")
            ?: ""
        return ParsedIpPayload(ip = ip, country = country, city = city, isp = isp)
    }

    private fun extractJsonString(json: String, field: String): String? {
        val pattern = Regex("\"${Regex.escape(field)}\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        val match = pattern.find(json) ?: return null
        return match.groupValues[1]
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\/", "/")
            .trim()
            .takeIf { it.isNotEmpty() }
    }
}
