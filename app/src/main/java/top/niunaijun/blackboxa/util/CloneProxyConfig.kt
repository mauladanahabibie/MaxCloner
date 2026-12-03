package top.niunaijun.blackboxa.util

import java.net.InetSocketAddress
import java.net.Proxy

data class CloneProxyConfig(
    val type: ProxyType = ProxyType.NONE,
    val host: String = "",
    val port: Int = 0,
    val username: String = "",
    val password: String = ""
) {
    enum class ProxyType(val id: String) {
        NONE("none"),
        HTTP("http"),
        SOCKS5("socks5");

        companion object {
            fun fromId(raw: String?): ProxyType =
                entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: NONE
        }
    }

    fun isActive(): Boolean = type != ProxyType.NONE && host.trim().isNotEmpty() && port in 1..65535

    fun hasCredentials(): Boolean = username.isNotBlank()

    fun toJavaProxy(): Proxy? {
        if (!isActive()) return null
        val javaType = when (type) {
            ProxyType.HTTP -> Proxy.Type.HTTP
            ProxyType.SOCKS5 -> Proxy.Type.SOCKS
            ProxyType.NONE -> return null
        }
        return Proxy(javaType, InetSocketAddress.createUnresolved(host.trim(), port))
    }

    fun summary(): String {
        if (!isActive()) return ""
        val prefix = if (type == ProxyType.SOCKS5) "SOCKS5" else "HTTP"
        return "$prefix ${host.trim()}:$port"
    }

    fun serialize(): String {
        if (!isActive()) return ""
        return listOf(
            type.id,
            host.trim().replace("|", ""),
            port.toString(),
            username.replace("|", ""),
            password.replace("|", "")
        ).joinToString("|")
    }

    companion object {
        val DISABLED = CloneProxyConfig()

        fun parse(raw: String?): CloneProxyConfig {
            if (raw.isNullOrBlank()) return DISABLED
            val parts = raw.split("|")
            if (parts.size < 3) return DISABLED
            val type = ProxyType.fromId(parts[0])
            val host = parts[1].trim()
            val port = parts[2].trim().toIntOrNull() ?: 0
            if (type == ProxyType.NONE || host.isEmpty() || port !in 1..65535) {
                return DISABLED
            }
            val user = parts.getOrNull(3)?.trim().orEmpty()
            val pass = parts.getOrNull(4).orEmpty()
            return CloneProxyConfig(type, host, port, user, pass)
        }
    }
}
