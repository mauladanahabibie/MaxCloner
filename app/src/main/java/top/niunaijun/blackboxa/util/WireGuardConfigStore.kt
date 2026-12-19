package top.niunaijun.blackboxa.util

import android.content.Context
import java.io.File

data class WireGuardConfig(
    val name: String,
    val privateKeyPresent: Boolean,
    val addresses: List<String>,
    val dns: List<String>,
    val mtu: Int?,
    val peerPublicKeyPresent: Boolean,
    val presharedKeyPresent: Boolean,
    val endpoint: String,
    val allowedIps: List<String>,
    val persistentKeepalive: Int?
) {
    fun summary(): String {
        val addr = addresses.joinToString(", ").ifBlank { "-" }
        val ep = endpoint.ifBlank { "-" }
        return "$name\nAddress: $addr\nEndpoint: $ep"
    }
}

/**
 * Parses and stores a WireGuard .conf file.
 * The raw config (which contains the private key) is kept in app-private
 * storage only and is never logged or shown in the UI.
 */
object WireGuardConfigStore {

    private const val PREF_NAME = "MaxClonerWireGuardPrefs"
    private const val KEY_NAME = "wg_config_name"
    private const val FILE_NAME = "wireguard.conf"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun configFile(context: Context) =
        File(context.applicationContext.filesDir, FILE_NAME)

    fun hasConfig(context: Context): Boolean = configFile(context).exists()

    fun configName(context: Context): String =
        prefs(context).getString(KEY_NAME, null) ?: "WireGuard"

    fun readRaw(context: Context): String? =
        runCatching { configFile(context).takeIf { it.exists() }?.readText() }.getOrNull()

    fun current(context: Context): WireGuardConfig? =
        readRaw(context)?.let { parse(configName(context), it) }

    /** Returns the parsed config, or throws IllegalArgumentException with a readable reason. */
    fun import(context: Context, name: String, raw: String): WireGuardConfig {
        val parsed = parse(name, raw)
            ?: throw IllegalArgumentException("File bukan config WireGuard yang valid")
        if (!parsed.privateKeyPresent) {
            throw IllegalArgumentException("Config tidak punya PrivateKey di [Interface]")
        }
        if (!parsed.peerPublicKeyPresent || parsed.endpoint.isBlank()) {
            throw IllegalArgumentException("Config tidak punya PublicKey/Endpoint di [Peer]")
        }
        if (parsed.addresses.isEmpty()) {
            throw IllegalArgumentException("Config tidak punya Address di [Interface]")
        }
        val file = configFile(context)
        file.writeText(raw)
        runCatching { file.setReadable(false, false); file.setReadable(true, true) }
        runCatching { file.setWritable(false, false); file.setWritable(true, true) }
        prefs(context).edit().putString(KEY_NAME, name).apply()
        return parsed
    }

    fun clear(context: Context) {
        runCatching { configFile(context).delete() }
        prefs(context).edit().remove(KEY_NAME).apply()
    }

    fun parse(name: String, raw: String): WireGuardConfig? {
        var section = ""
        var privateKey = false
        var addresses = emptyList<String>()
        var dns = emptyList<String>()
        var mtu: Int? = null
        var peerPublicKey = false
        var presharedKey = false
        var endpoint = ""
        var allowedIps = emptyList<String>()
        var keepalive: Int? = null
        var sawInterface = false
        var sawPeer = false

        fun splitList(value: String) =
            value.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        for (line in raw.lineSequence()) {
            val trimmed = line.substringBefore('#').substringBefore(';').trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                section = trimmed.removeSurrounding("[", "]").trim().lowercase()
                if (section == "interface") sawInterface = true
                if (section == "peer") sawPeer = true
                continue
            }
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val key = trimmed.substring(0, eq).trim().lowercase()
            val value = trimmed.substring(eq + 1).trim()
            when (section) {
                "interface" -> when (key) {
                    "privatekey" -> privateKey = value.isNotBlank()
                    "address" -> addresses = splitList(value)
                    "dns" -> dns = splitList(value)
                    "mtu" -> mtu = value.toIntOrNull()
                }
                "peer" -> when (key) {
                    "publickey" -> peerPublicKey = value.isNotBlank()
                    "presharedkey" -> presharedKey = value.isNotBlank()
                    "endpoint" -> endpoint = value
                    "allowedips" -> allowedIps = splitList(value)
                    "persistentkeepalive" -> keepalive = value.toIntOrNull()
                }
            }
        }
        if (!sawInterface || !sawPeer) return null
        return WireGuardConfig(
            name = name,
            privateKeyPresent = privateKey,
            addresses = addresses,
            dns = dns,
            mtu = mtu,
            peerPublicKeyPresent = peerPublicKey,
            presharedKeyPresent = presharedKey,
            endpoint = endpoint,
            allowedIps = allowedIps,
            persistentKeepalive = keepalive
        )
    }
}
