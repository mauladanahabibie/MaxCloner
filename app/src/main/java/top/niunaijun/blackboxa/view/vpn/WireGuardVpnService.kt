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
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.util.WireGuardConfigStore
import top.niunaijun.blackboxa.view.setting.SettingActivity

/**
 * Built-in WireGuard VPN service.
 *
 * HONEST STATUS: config import/parsing/storage and the VpnService plumbing
 * (permission, foreground notification, start/stop, TUN builder parameters
 * derived from the config) are in place, but the WireGuard packet engine
 * itself is NOT bundled yet. Establishing a TUN interface without an engine
 * forwarding packets would black-hole all traffic, so [startTunnel]
 * deliberately refuses to establish the interface until the official
 * wireguard-android tunnel backend (com.wireguard.android:tunnel, GoBackend)
 * is added and verified on a real build/device.
 *
 * TODO(wireguard): add the tunnel dependency, create GoBackend, build a
 * com.wireguard.config.Config from WireGuardConfigStore.readRaw(), and call
 * backend.setState(tunnel, Tunnel.State.UP, config) here instead of the
 * refusal below. Android allows only ONE active VPN at a time, system-wide,
 * so this replaces any third-party VPN while it runs; per-slot separation
 * still comes from the per-clone proxy, not from the VPN.
 */
class WireGuardVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                stopSelf()
            }
            else -> startTunnel()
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
        val config = WireGuardConfigStore.current(this)
        if (config == null) {
            Log.w(TAG, "No WireGuard config imported; not starting")
            stopSelf()
            return
        }
        startForeground(NOTIFICATION_ID, buildNotification(config.name))

        // See class doc: no packet engine yet, so do not establish a TUN
        // that would swallow traffic. Surface that clearly instead.
        Log.w(TAG, "WireGuard engine not bundled yet; TUN not established for ${config.name}")
        isRunning = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
        stopSelf()
    }

    private fun stopTunnel() {
        runCatching { tunInterface?.close() }
        tunInterface = null
        isRunning = false
    }

    private fun buildNotification(name: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_key)
            .setContentTitle(getString(R.string.wireguard_notification_title, name))
            .setContentText(getString(R.string.wireguard_engine_pending))
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, SettingActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    companion object {
        private const val TAG = "WireGuardVpnService"
        private const val CHANNEL_ID = "maxcloner_wireguard"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_START = "top.niunaijun.blackboxa.WG_START"
        const val ACTION_STOP = "top.niunaijun.blackboxa.WG_STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.wireguard_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }

        /** Caller must have obtained VpnService.prepare() consent first. */
        fun start(context: Context) {
            ensureChannel(context)
            val intent = Intent(context, WireGuardVpnService::class.java)
                .setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, WireGuardVpnService::class.java)
                .setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }
    }
}
