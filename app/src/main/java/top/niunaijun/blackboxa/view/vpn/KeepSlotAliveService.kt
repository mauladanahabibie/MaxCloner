package top.niunaijun.blackboxa.view.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.view.setting.SettingActivity

/**
 * Keep-slot-alive: foreground service + partial wake lock so slot
 * processes are less likely to be killed in background. Default OFF;
 * costs battery, the settings toggle says so.
 */
class KeepSlotAliveService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            releaseLock()
            stopForegroundCompat()
            stopSelf()
            isRunning = false
            return START_NOT_STICKY
        }
        ensureChannel(this)
        startForeground(NOTIFICATION_ID, buildNotification())
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MaxCloner:KeepSlotAlive")
            .apply { setReferenceCounted(false); acquire() }
        isRunning = true
        return START_STICKY
    }

    override fun onDestroy() {
        releaseLock()
        isRunning = false
        super.onDestroy()
    }

    private fun releaseLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        } else {
            @Suppress("DEPRECATION") runCatching { stopForeground(true) }
        }
    }

    private fun buildNotification() =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_key)
            .setContentTitle(getString(R.string.keep_alive_title))
            .setContentText(getString(R.string.keep_alive_notification_text))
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
        private const val CHANNEL_ID = "maxcloner_keep_alive"
        private const val NOTIFICATION_ID = 4203
        const val ACTION_STOP = "top.niunaijun.blackboxa.KEEP_ALIVE_STOP"
        private const val PREFS = "keep_slot_alive"
        private const val KEY_ENABLED = "enabled"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)

        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, enabled).apply()
            if (enabled) start(context) else stop(context)
        }

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.keep_alive_title),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }

        fun start(context: Context) {
            ensureChannel(context)
            val intent = Intent(context, KeepSlotAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, KeepSlotAliveService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
            isRunning = false
        }
    }
}
