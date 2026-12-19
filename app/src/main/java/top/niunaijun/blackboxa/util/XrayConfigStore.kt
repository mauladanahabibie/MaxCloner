package top.niunaijun.blackboxa.util

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

data class XrayProfile(
    val name: String,
    val protocol: String,
    val address: String,
    val port: Int,
    val network: String,
    val security: String
) {
    fun summary(): String = "$name\n$protocol $address:$port ($network/$security)"
}

/**
 * VLESS/VMess share-link import. Raw link is stored encrypted via
 * [SecureConfigStore]; only a non-secret summary is kept in plain prefs.
 */
object XrayConfigStore {
    private const val KEY_LINK = "xray_link"
    private const val PREFS = "xray_profile"
    const val SOCKS_PORT = 10808

    fun importLink(context: Context, rawInput: String): XrayProfile {
        val link = rawInput.trim().lines().firstOrNull {
            it.trim().startsWith("vless://") || it.trim().startsWith("vmess://")
        }?.trim() ?: throw IllegalArgumentException("Link harus diawali vless:// atau vmess://")
        val profile = parse(link)
        SecureConfigStore.put(context, KEY_LINK, link)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("name", profile.name)
            .putString("protocol", profile.protocol)
            .putString("address", profile.address)
            .putInt("port", profile.port)
            .putString("network", profile.network)
            .putString("security", profile.security)
            .apply()
        return profile
    }

    fun current(context: Context): XrayProfile? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val name = p.getString("name", null) ?: return null
        if (SecureConfigStore.get(context, KEY_LINK) == null) return null
        return XrayProfile(
            name,
            p.getString("protocol", "") ?: "",
            p.getString("address", "") ?: "",
            p.getInt("port", 0),
            p.getString("network", "") ?: "",
            p.getString("security", "") ?: ""
        )
    }

    fun remove(context: Context) {
        SecureConfigStore.remove(context, KEY_LINK)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun parse(link: String): XrayProfile =
        if (link.startsWith("vless://")) parseVless(link) else parseVmess(link).first

    private fun parseVless(link: String): XrayProfile {
        val uri = Uri.parse(link)
        val host = uri.host ?: throw IllegalArgumentException("Host VLESS kosong")
        val port = if (uri.port > 0) uri.port else 443
        val name = uri.fragment?.let { URLDecoder.decode(it, "UTF-8") }?.ifBlank { null }
            ?: "VLESS $host"
        return XrayProfile(
            name, "VLESS", host, port,
            uri.getQueryParameter("type") ?: "tcp",
            uri.getQueryParameter("security") ?: "none"
        )
    }

    private fun parseVmess(link: String): Pair<XrayProfile, JSONObject> {
        val b64 = link.removePrefix("vmess://").trim()
        val jsonText = runCatching {
            String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrElse {
            String(Base64.decode(b64, Base64.URL_SAFE), Charsets.UTF_8)
        }
        val j = JSONObject(jsonText)
        val host = j.optString("add").ifBlank { throw IllegalArgumentException("Host VMess kosong") }
        val profile = XrayProfile(
            j.optString("ps").ifBlank { "VMess $host" },
            "VMess", host,
            j.optString("port").toIntOrNull() ?: j.optInt("port", 443),
            j.optString("net", "tcp"),
            j.optString("tls", "none").ifBlank { "none" }
        )
        return profile to j
    }

    /** Full Xray JSON config with native TUN inbound + local SOCKS inbound. */
    fun buildCoreConfig(context: Context): String {
        val link = SecureConfigStore.get(context, KEY_LINK)
            ?: throw IllegalStateException("Belum ada config Xray")
        val outbound = if (link.startsWith("vless://")) vlessOutbound(link) else vmessOutbound(link)
        val root = JSONObject()
        root.put("log", JSONObject().put("loglevel", "warning"))
        root.put(
            "inbounds", JSONArray()
                .put(
                    JSONObject()
                        .put("tag", "tun-in")
                        .put("protocol", "tun")
                        // Android: TUN fd comes from VpnService via
                        // startLoop; gateway/dns/autoOutboundsInterface are
                        // desktop-only and make the core fail to build the
                        // inbound on Android. Keep settings minimal.
                        .put(
                            "settings", JSONObject()
                                .put("name", "tun0")
                                .put("mtu", 1500)
                        )
                        .put(
                            "sniffing", JSONObject()
                                .put("enabled", true)
                                .put(
                                    "destOverride",
                                    JSONArray().put("http").put("tls").put("quic")
                                )
                        )
                )
                .put(
                    JSONObject()
                        .put("tag", "socks-in")
                        .put("listen", "127.0.0.1")
                        .put("port", SOCKS_PORT)
                        .put("protocol", "socks")
                        .put("settings", JSONObject().put("udp", true))
                )
        )
        root.put(
            "outbounds", JSONArray()
                .put(outbound)
                .put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
                .put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
        )
        root.put(
            "routing", JSONObject()
                .put("domainStrategy", "AsIs")
                .put(
                    "rules", JSONArray().put(
                        JSONObject()
                            .put("type", "field")
                            // Explicit private CIDRs instead of geoip private,
                            // which needs a geoip.dat file we don't bundle.
                            .put(
                                "ip", JSONArray()
                                    .put("10.0.0.0/8")
                                    .put("172.16.0.0/12")
                                    .put("192.168.0.0/16")
                                    .put("127.0.0.0/8")
                                    .put("169.254.0.0/16")
                                    .put("::1/128")
                                    .put("fc00::/7")
                                    .put("fe80::/10")
                            )
                            .put("outboundTag", "direct")
                    )
                )
        )
        root.put(
            "dns", JSONObject().put(
                "servers", JSONArray().put("1.1.1.1").put("8.8.8.8")
            )
        )
        return root.toString()
    }

    private fun streamSettings(
        network: String,
        security: String,
        host: String,
        path: String,
        sni: String,
        extra: (JSONObject) -> Unit = {}
    ): JSONObject {
        val ss = JSONObject()
            .put("network", network.ifBlank { "tcp" })
            .put("security", security.ifBlank { "none" })
        when (network) {
            "ws" -> ss.put(
                "wsSettings", JSONObject()
                    .put("path", path.ifBlank { "/" })
                    .put("headers", JSONObject().put("Host", host))
            )
            "grpc" -> ss.put(
                "grpcSettings", JSONObject().put("serviceName", path.trim('/'))
            )
            "tcp" -> ss.put("tcpSettings", JSONObject())
        }
        if (security == "tls") {
            ss.put(
                "tlsSettings", JSONObject()
                    .put("serverName", sni.ifBlank { host })
                    .put("allowInsecure", false)
            )
        }
        extra(ss)
        return ss
    }

    private fun vlessOutbound(link: String): JSONObject {
        val uri = Uri.parse(link)
        val uuid = uri.userInfo ?: throw IllegalArgumentException("UUID VLESS kosong")
        val host = uri.host ?: throw IllegalArgumentException("Host VLESS kosong")
        val port = if (uri.port > 0) uri.port else 443
        val security = uri.getQueryParameter("security") ?: "none"
        val ss = streamSettings(
            network = uri.getQueryParameter("type") ?: "tcp",
            security = security,
            host = uri.getQueryParameter("host") ?: host,
            path = uri.getQueryParameter("path") ?: "/",
            sni = uri.getQueryParameter("sni") ?: host
        ) { obj ->
            if (security == "reality") {
                obj.put(
                    "realitySettings", JSONObject()
                        .put("serverName", uri.getQueryParameter("sni") ?: host)
                        .put("publicKey", uri.getQueryParameter("pbk") ?: "")
                        .put("shortId", uri.getQueryParameter("sid") ?: "")
                        .put("fingerprint", uri.getQueryParameter("fp") ?: "chrome")
                )
            }
        }
        return JSONObject()
            .put("tag", "proxy")
            .put("protocol", "vless")
            .put(
                "settings", JSONObject().put(
                    "vnext", JSONArray().put(
                        JSONObject()
                            .put("address", host)
                            .put("port", port)
                            .put(
                                "users", JSONArray().put(
                                    JSONObject()
                                        .put("id", uuid)
                                        .put("encryption", uri.getQueryParameter("encryption") ?: "none")
                                        .put("flow", uri.getQueryParameter("flow") ?: "")
                                )
                            )
                    )
                )
            )
            .put("streamSettings", ss)
    }

    private fun vmessOutbound(link: String): JSONObject {
        val (_, j) = parseVmess(link)
        val host = j.optString("add")
        val security = if (j.optString("tls") == "tls") "tls" else "none"
        val ss = streamSettings(
            network = j.optString("net", "tcp"),
            security = security,
            host = j.optString("host").ifBlank { host },
            path = j.optString("path", "/"),
            sni = j.optString("sni").ifBlank { j.optString("host") }
        )
        return JSONObject()
            .put("tag", "proxy")
            .put("protocol", "vmess")
            .put(
                "settings", JSONObject().put(
                    "vnext", JSONArray().put(
                        JSONObject()
                            .put("address", host)
                            .put("port", j.optString("port").toIntOrNull() ?: j.optInt("port", 443))
                            .put(
                                "users", JSONArray().put(
                                    JSONObject()
                                        .put("id", j.optString("id"))
                                        .put("alterId", j.optString("aid").toIntOrNull() ?: 0)
                                        .put("security", j.optString("scy", "auto"))
                                )
                            )
                    )
                )
            )
            .put("streamSettings", ss)
    }
}
