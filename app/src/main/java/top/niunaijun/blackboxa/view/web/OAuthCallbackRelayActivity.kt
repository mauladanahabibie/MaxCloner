package top.niunaijun.blackboxa.view.web

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.util.CloneMetadataStore
import top.niunaijun.blackboxa.util.OAuthModeStore
import top.niunaijun.blackboxa.view.base.BaseActivity

/**
 * Receives OAuth / App-Link redirect callbacks from the host browser (Chrome / Custom Tabs)
 * when the user selects MaxCloner in Android's "Select app" chooser, and relays the callback
 * straight into the exact cloned app & Space that initiated the login.
 */
class OAuthCallbackRelayActivity : BaseActivity() {

    companion object {
        private const val TAG = "OAuthCallbackRelay"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleCallbackIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleCallbackIntent(intent)
    }

    private fun handleCallbackIntent(incoming: Intent?) {
        val uri = incoming?.data
        if (uri == null) {
            finish()
            return
        }

        Thread({
            runCatching {
                if (!BlackBoxCore.get().areServicesAvailable()) {
                    BlackBoxCore.get().waitForServicesAvailable(3000L)
                }
            }

            val pending = OAuthModeStore.readPendingTarget(this)
            var dispatchedLabel: Pair<String, String>? = null

            if (pending != null) {
                dispatchedLabel = tryDispatchToSpace(uri, pending.packageName, pending.userId)
                if (dispatchedLabel != null) {
                    OAuthModeStore.clearPendingTarget(this)
                }
            }

            if (dispatchedLabel == null) {
                val users = runCatching { BlackBoxCore.get().users.sortedBy { it.id } }
                    .getOrDefault(emptyList())
                for (user in users) {
                    dispatchedLabel = tryDispatchToSpace(uri, null, user.id)
                    if (dispatchedLabel != null) break
                }
            }

            runOnUiThread {
                if (dispatchedLabel != null) {
                    Toast.makeText(
                        applicationContext,
                        getString(
                            R.string.oauth_redirected_to_clone,
                            dispatchedLabel.first,
                            dispatchedLabel.second
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        applicationContext,
                        R.string.oauth_no_matching_clone,
                        Toast.LENGTH_SHORT
                    ).show()
                }
                finish()
            }
        }, "OAuthCallbackRelay").start()
    }

    private fun tryDispatchToSpace(uri: Uri, preferredPkg: String?, userId: Int): Pair<String, String>? {
        val relayIntent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        if (!preferredPkg.isNullOrBlank()) {
            relayIntent.setPackage(preferredPkg)
        }
        val resolved = runCatching {
            BlackBoxCore.getBPackageManager().resolveActivity(
                relayIntent,
                PackageManager.GET_ACTIVITIES,
                null,
                userId
            )
        }.getOrNull() ?: return null

        val activityInfo = resolved.activityInfo ?: return null
        return try {
            relayIntent.component = ComponentName(activityInfo.packageName, activityInfo.name)
            relayIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            BlackBoxCore.getBActivityManager().startActivity(relayIntent, userId)
            val originalName = runCatching {
                val ai = BlackBoxCore.getBPackageManager().getApplicationInfo(activityInfo.packageName, 0, userId)
                    ?: packageManager.getApplicationInfo(activityInfo.packageName, 0)
                packageManager.getApplicationLabel(ai).toString()
            }.getOrDefault(activityInfo.packageName)
            val displayName = CloneMetadataStore.resolveDisplayName(this, userId, activityInfo.packageName, originalName)
            displayName to AppManager.getSpaceDisplayName(userId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed relaying OAuth callback to ${activityInfo.packageName} u$userId: ${e.message}", e)
            null
        }
    }
}
