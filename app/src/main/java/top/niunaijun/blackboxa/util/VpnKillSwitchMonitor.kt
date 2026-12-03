package top.niunaijun.blackboxa.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R

/**
 * Live VPN Kill Switch monitor:
 * - For Website Clones: provides instant NetworkCallback updates + request-blocking predicate.
 * - For Android App Clones: watches VPN drops in the main process and automatically stops
 *   all clones that have VPN Guard / Kill Switch enabled to prevent real-IP leaks.
 */
object VpnKillSwitchMonitor {

    private const val TAG = "VpnKillSwitchMonitor"
    private const val CHANNEL_ID = "vpn_killswitch"
    private const val NOTIFICATION_ID = 7309

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val appWatcherStarted = AtomicBoolean(false)

    fun shouldBlockTraffic(requireVpn: Boolean, isVpnActive: Boolean): Boolean {
        return requireVpn && !isVpnActive
    }

    fun findGuardedClones(
        clones: List<Pair<Int, String>>,
        isGuarded: (Int, String) -> Boolean
    ): List<Pair<Int, String>> {
        return clones.filter { (userId, pkg) -> isGuarded(userId, pkg) }
    }

    fun registerLiveListener(
        context: Context,
        onVpnStateChanged: (Boolean) -> Unit
    ): () -> Unit {
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return {}

        var lastState: Boolean? = null
        val dispatchState = {
            val active = NetworkIpChecker.isVpnActive(appCtx)
            if (lastState != active) {
                lastState = active
                mainHandler.post { onVpnStateChanged(active) }
            }
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                dispatchState()
            }

            override fun onLost(network: Network) {
                // Brief re-check because Android may tear down old VPN interface before marking inactive
                dispatchState()
                mainHandler.postDelayed({ dispatchState() }, 250L)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                dispatchState()
            }
        }

        val registered = runCatching {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.registerNetworkCallback(request, callback)
            true
        }.getOrDefault(false)

        if (!registered) return {}

        return {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }

    fun startAppCloneWatcher(context: Context) {
        if (!appWatcherStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        var wasVpnActive = NetworkIpChecker.isVpnActive(appCtx)

        registerLiveListener(appCtx) { isNowActive ->
            if (wasVpnActive && !isNowActive) {
                Log.w(TAG, "VPN dropped! Stopping all VPN-guarded app clones.")
                stopAllGuardedAppClonesAsync(appCtx)
            }
            wasVpnActive = isNowActive
        }
    }

    private fun stopAllGuardedAppClonesAsync(context: Context) {
        Thread({
            runCatching {
                val core = BlackBoxCore.get()
                if (!core.areServicesAvailable()) return@Thread
                val users = runCatching { core.users }.getOrDefault(emptyList())
                val allInstalled = mutableListOf<Pair<Int, String>>()
                for (user in users) {
                    val apps = runCatching { core.getInstalledApplications(0, user.id) }
                        .getOrNull().orEmpty()
                    for (app in apps) {
                        val pkg = app.packageName ?: continue
                        allInstalled.add(user.id to pkg)
                    }
                }
                val guarded = findGuardedClones(allInstalled) { uid, pkg ->
                    CloneMetadataStore.isRequireVpn(context, uid, pkg)
                }
                if (guarded.isEmpty()) return@Thread

                var stoppedCount = 0
                for ((uid, pkg) in guarded) {
                    runCatching {
                        core.stopPackage(pkg, uid)
                        stoppedCount++
                    }
                }
                if (stoppedCount > 0) {
                    postKillSwitchNotification(context, stoppedCount)
                }
            }.onFailure {
                Log.e(TAG, "Error stopping guarded clones on VPN drop: ${it.message}")
            }
        }, "VpnKillSwitchStopper").start()
    }

    private fun postKillSwitchNotification(context: Context, stoppedCount: Int) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.vpn_killswitch_title),
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            val vpnIntent = Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pendingIntent = PendingIntent.getActivity(context, 0, vpnIntent, flags)

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_vpn_key)
                .setContentTitle(context.getString(R.string.vpn_killswitch_stopped_title))
                .setContentText(context.getString(R.string.vpn_killswitch_stopped_msg, stoppedCount))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            nm.notify(NOTIFICATION_ID, notification)
        }
    }
}
