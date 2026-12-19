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
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.util.XrayConfigStore
import top.niunaijun.blackboxa.view.setting.SettingActivity
import java.io.File

/**
 * Xray (VLESS/VMess) VPN via AndroidLibXrayLite native TUN inbound.
 * TUN fd from VpnService is handed to the core via startLoop(config, tunFd);
 * config uses minimal Android tun settings (name+mtu); desktop-only fields break inbound build.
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
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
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
            core.startLoop(XrayConfigStore.buildCoreConfig(this), tun.fd)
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
