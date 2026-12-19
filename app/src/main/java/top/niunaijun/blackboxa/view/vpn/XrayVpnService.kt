package top.niunaijun.blackboxa.view.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import com.v2ray.ang.service.TProxyService
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.util.XrayConfigStore
import top.niunaijun.blackboxa.view.setting.SettingActivity
import java.io.File

/**
 * Xray (VLESS/VMess) VPN. AndroidLibXrayLite v26.11.9 core TUN inbound
 * fails to build on Android, so: core runs SOCKS-only (startLoop fd=0)
 * and hev-socks5-tunnel forwards the VpnService TUN fd to that SOCKS
 * inbound — the v2rayNG pattern.
 */
class XrayVpnService : VpnService(), CoreCallbackHandler {

    private var tunInterface: ParcelFileDescriptor? = null
    private var controller: CoreController? = null

    override fun startup(): Long = 0
    override fun shutdown(): Long = 0
    override fun onEmitStatus(code: Long, message: String?): Long {
        Log.i(TAG, "core status $code: $message")
        return 0
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                stopSelf()
            }
            else -> Thread { startTunnel() }.start()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        stopTunnel()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    private fun startTunnel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            lastError = "Xray butuh Android 7.0+"
            stopSelf()
            return
        }
        val profile = XrayConfigStore.current(this)
        if (profile == null) {
            Log.w(TAG, "No Xray config imported")
            stopSelf()
            return
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification(profile.name))
            val builder = Builder()
                .setSession("MaxCloner Xray")
                .setMtu(1500)
                .addAddress("172.19.0.2", 30)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
            // Per-app VPN includes MaxCloner itself, so the core's own
            // outbound to the proxy server would loop back into the TUN.
            // Exclude the server IP(s) from TUN routes (split CIDRs).
            val serverIps = runCatching {
                java.net.InetAddress.getAllByName(profile.address)
                    .filterIsInstance<java.net.Inet4Address>()
                    .map { it.address }
            }.getOrDefault(emptyList())
            if (serverIps.isEmpty()) {
                builder.addRoute("0.0.0.0", 0)
            } else {
                var ranges = listOf(0L to 0xFFFFFFFFL)
                for (ip in serverIps) {
                    val v = ip.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
                    ranges = ranges.flatMap { (lo, hi) ->
                        when {
                            v < lo || v > hi -> listOf(lo to hi)
                            lo == hi -> emptyList()
                            v == lo -> listOf(lo + 1 to hi)
                            v == hi -> listOf(lo to hi - 1)
                            else -> listOf(lo to v - 1, v + 1 to hi)
                        }
                    }
                }
                for ((lo, hi) in ranges) {
                    var start = lo
                    while (start <= hi) {
                        var size = 32
                        while (size > 0) {
                            val block = 1L shl (32 - (size - 1))
                            if (start % block != 0L || start + block - 1 > hi) break
                            size--
                        }
                        val addr = (24 downTo 0 step 8).joinToString(".") {
                            ((start shr it) and 0xFF).toString()
                        }
                        builder.addRoute(addr, size)
                        start += 1L shl (32 - size)
                    }
                }
            }
            builder.addRoute("::", 0)
            // Per-app VPN: only MaxCloner itself (including its web slot
            // processes, same package) goes through the TUN. Other apps
            // keep their normal connection. The core binds its outbounds
            // core outbound sockets are excluded by Android for the VPN owner;
            // a routing loop.
            try {
                builder.addAllowedApplication(packageName)
            } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
                Log.w(TAG, "addAllowedApplication failed, falling back to system-wide", e)
            }
            val tun = builder.establish()
                ?: throw IllegalStateException("TUN gagal dibuat (izin VPN?)")
            tunInterface = tun

            val assetDir = File(filesDir, "xray").apply { mkdirs() }
            Libv2ray.initCoreEnv(assetDir.absolutePath, "")
            val core = Libv2ray.newCoreController(this)
            controller = core
            // fd=0: no core TUN inbound (broken on Android in this AAR).
            core.startLoop(XrayConfigStore.buildCoreConfig(this), 0)
            TProxyService.start(this, tun.fd, XrayConfigStore.SOCKS_PORT)
            isRunning = true
            lastError = null
            Log.i(TAG, "Xray started: ${profile.name}, core ${Libv2ray.checkVersionX()}")
        } catch (e: Exception) {
            Log.e(TAG, "Xray start failed", e)
            lastError = e.message ?: e.javaClass.simpleName
            isRunning = false
            stopTunnel()
            stopSelf()
        }
    }

    private fun stopTunnel() {
        runCatching { TProxyService.stop() }
        runCatching { controller?.stopLoop() }
        controller = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        isRunning = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        } else {
            @Suppress("DEPRECATION") runCatching { stopForeground(true) }
        }
    }

    private fun buildNotification(name: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_key)
            .setContentTitle(getString(R.string.xray_notification_title, name))
            .setContentText(getString(R.string.xray_notification_text))
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, SettingActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .addAction(
                0, getString(R.string.wireguard_stop),
                PendingIntent.getService(
                    this, 1,
                    Intent(this, XrayVpnService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    companion object {
        private const val TAG = "XrayVpnService"
        private const val CHANNEL_ID = "maxcloner_xray"
        private const val NOTIFICATION_ID = 4202
        const val ACTION_START = "top.niunaijun.blackboxa.XRAY_START"
        const val ACTION_STOP = "top.niunaijun.blackboxa.XRAY_STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var lastError: String? = null
            private set

        fun clearLastError() {
            lastError = null
        }

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.xray_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }

        /** Caller must have obtained VpnService.prepare() consent first. */
        fun start(context: Context) {
            ensureChannel(context)
            val intent = Intent(context, XrayVpnService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, XrayVpnService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
            isRunning = false
        }
    }
}
