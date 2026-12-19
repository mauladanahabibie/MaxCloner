package com.v2ray.ang.service

import android.content.Context
import java.io.File

/**
 * JNI bridge to hev-socks5-tunnel (tun2socks). The native library
 * registers its methods on this exact class name in JNI_OnLoad, so the
 * package/class must stay as-is. Forwards the VpnService TUN fd to the
 * local Xray SOCKS inbound — the same pattern v2rayNG uses with
 * AndroidLibXrayLite, whose core TUN inbound does not build on Android.
 */
object TProxyService {

    init {
        System.loadLibrary("hev-socks5-tunnel")
    }

    @JvmStatic
    @Suppress("FunctionName")
    private external fun TProxyStartService(configPath: String, fd: Int): Boolean

    @JvmStatic
    @Suppress("FunctionName")
    private external fun TProxyStopService(): Boolean

    @JvmStatic
    @Suppress("FunctionName")
    private external fun TProxyIsRunning(): Boolean

    fun start(context: Context, tunFd: Int, socksPort: Int, mtu: Int = 1500) {
        val yaml = """
            tunnel:
              mtu: $mtu
              ipv4: 172.19.0.2
            socks5:
              port: $socksPort
              address: 127.0.0.1
              udp: 'udp'
            misc:
              tcp-read-write-timeout: 300000
              udp-read-write-timeout: 60000
              log-level: warn
        """.trimIndent()
        val configFile = File(context.filesDir, "hev-socks5-tunnel.yaml")
        configFile.writeText(yaml)
        if (!TProxyStartService(configFile.absolutePath, tunFd)) {
            throw IllegalStateException("tun2socks gagal start")
        }
    }

    fun stop() {
        runCatching { if (TProxyIsRunning()) TProxyStopService() }
    }
}
