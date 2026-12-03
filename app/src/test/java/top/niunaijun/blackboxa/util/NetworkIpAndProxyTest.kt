package top.niunaijun.blackboxa.util

import java.net.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkIpAndProxyTest {

    @Test
    fun proxyConfig_serializesParsesAndValidatesPorts() {
        val socks = CloneProxyConfig(
            type = CloneProxyConfig.ProxyType.SOCKS5,
            host = "127.0.0.1",
            port = 10808,
            username = "alice",
            password = "secret"
        )
        assertTrue(socks.isActive())
        assertTrue(socks.hasCredentials())
        assertEquals("SOCKS5 127.0.0.1:10808", socks.summary())
        assertEquals(Proxy.Type.SOCKS, socks.toJavaProxy()?.type())

        val roundTrip = CloneProxyConfig.parse(socks.serialize())
        assertEquals(socks, roundTrip)

        val invalidPort = CloneProxyConfig(CloneProxyConfig.ProxyType.HTTP, "127.0.0.1", 70000)
        assertFalse(invalidPort.isActive())
        assertNull(invalidPort.toJavaProxy())
        assertEquals("", invalidPort.serialize())
        assertFalse(CloneProxyConfig.parse("http|127.0.0.1|0").isActive())
    }

    @Test
    fun networkIpChecker_parsesAllEndpointFormats() {
        val ipwhoJson = """
            {"ip":"185.220.101.4","success":true,"country":"Singapore","city":"Singapore","connection":{"isp":"DigitalOcean LLC"}}
        """.trimIndent()
        val parsed1 = NetworkIpChecker.parseIpJson(ipwhoJson, "ipwho")
        assertNotNull(parsed1)
        assertEquals("185.220.101.4", parsed1?.ip)
        assertEquals("Singapore", parsed1?.country)
        assertEquals("DigitalOcean LLC", parsed1?.isp)

        val ipwhoFailed = """{"success":false,"message":"rate limited"}"""
        assertNull(NetworkIpChecker.parseIpJson(ipwhoFailed, "ipwho"))

        val ipinfoJson = """{"ip":"103.10.124.5","city":"Jakarta","country":"ID","org":"AS7713 PT Telekomunikasi"}"""
        val parsed2 = NetworkIpChecker.parseIpJson(ipinfoJson, "ipinfo")
        assertNotNull(parsed2)
        assertEquals("103.10.124.5", parsed2?.ip)
        assertEquals("Jakarta", parsed2?.city)
        assertEquals("AS7713 PT Telekomunikasi", parsed2?.isp)

        val ipifyJson = """{"ip":"1.1.1.1"}"""
        val parsed3 = NetworkIpChecker.parseIpJson(ipifyJson, "ipify")
        assertEquals("1.1.1.1", parsed3?.ip)
    }

    @Test
    fun vpnIntegration_resolvesKnownLocalProxyPresets() {
        val v2ray = VpnAppIntegration.resolveLocalProxyPreset("com.v2ray.ang")
        assertEquals(CloneProxyConfig.ProxyType.SOCKS5, v2ray?.type)
        assertEquals(10808, v2ray?.port)

        val clash = VpnAppIntegration.resolveLocalProxyPreset("com.github.metacubex.clash.meta")
        assertEquals(CloneProxyConfig.ProxyType.HTTP, clash?.type)
        assertEquals(7890, clash?.port)

        val orbot = VpnAppIntegration.resolveLocalProxyPreset("org.torproject.android")
        assertEquals(9050, orbot?.port)

        assertNull(VpnAppIntegration.resolveLocalProxyPreset("com.vpn.ninja.app"))
    }
}
