package top.niunaijun.blackboxa.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore

/**
 * Syncs virtual clones in-place (preserving user data) whenever the host app updates on the device.
 */
class HostPackageUpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (Intent.ACTION_PACKAGE_REPLACED != intent.action) return
        val pkgName = intent.data?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: return
        if (pkgName == context.packageName) return

        val pendingResult = goAsync()
        Thread({
            try {
                val core = BlackBoxCore.get()
                if (core.waitForServicesAvailable(3000L)) {
                    val updated = BlackBoxCore.getBPackageManager().syncPackageWithHost(pkgName)
                    if (updated) {
                        Log.i(TAG, "Synced cloned package after host update: $pkgName")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed host update sync for $pkgName: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }, "HostPkgReplaceSync").start()
    }

    companion object {
        private const val TAG = "HostPkgUpdateReceiver"
    }
}
