package top.niunaijun.blackboxa.view.main

import android.app.ActivityManager
import android.content.Context
import android.os.Bundle
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.util.RecentClonesStore
import top.niunaijun.blackboxa.util.ShortcutUtil
import top.niunaijun.blackboxa.util.WebCloneStore
import top.niunaijun.blackboxa.view.bubble.FloatingBubbleService
import top.niunaijun.blackboxa.view.web.WebCloneActivity

class ShortcutActivity : AppCompatActivity() {

    companion object {
        const val ACTION_LAUNCH_CLONE = "com.maxcloner.app.ACTION_LAUNCH_CLONE"
        const val EXTRA_PKG = "pkg"
        const val EXTRA_USER_ID = "userId"
        private const val LAUNCH_URI_PREFIX = "maxcloner://launch/"

        fun parseLaunchTarget(
            pkgExtra: String?,
            userIdExtra: Int?,
            dataUriString: String?
        ): Pair<String, Int>? {
            val cleanPkg = pkgExtra?.trim()
            if (!cleanPkg.isNullOrEmpty()) {
                val safeUserId = (userIdExtra ?: 0).coerceAtLeast(0)
                return cleanPkg to safeUserId
            }

            val rawUri = dataUriString?.trim() ?: return null
            if (!rawUri.startsWith(LAUNCH_URI_PREFIX)) return null

            val remainder = rawUri.removePrefix(LAUNCH_URI_PREFIX)
            val parts = remainder.split("/", limit = 2)
            if (parts.size != 2) return null

            val parsedUserId = parts[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val parsedPkg = parts[1].trim().takeIf { it.isNotEmpty() } ?: return null
            return parsedPkg to parsedUserId
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rawUserId = if (intent.hasExtra(EXTRA_USER_ID)) {
            intent.getIntExtra(EXTRA_USER_ID, 0)
        } else {
            null
        }
        val target = parseLaunchTarget(
            pkgExtra = intent.getStringExtra(EXTRA_PKG),
            userIdExtra = rawUserId,
            dataUriString = intent.dataString
        )

        if (target == null) {
            finishAndTransition()
            return
        }

        val (pkg, userId) = target
        if (WebCloneStore.isWebClonePackage(pkg)) {
            val profile = WebCloneStore.getProfileByPackage(this, pkg)
            if (profile != null) {
                RecentClonesStore.recordClone(applicationContext, profile.userId, pkg)
                FloatingBubbleService.syncState(applicationContext)
                WebCloneActivity.launch(this, profile)
            } else {
                Toast.makeText(applicationContext, R.string.shortcut_clone_missing, Toast.LENGTH_SHORT).show()
            }
            finishAndTransition()
            return
        }
        // The floating switcher routes through here: if this clone is already
        // running, bring its existing task to the front instead of launching
        // it again. core.launchApk() would otherwise start a second instance
        // of the clone's launcher activity on top of the running one.
        if (bringLiveCloneToFront(pkg, userId)) {
            finishAndTransition()
            return
        }

        setContentView(R.layout.activity_shortcut_launch)

        val ivIcon = findViewById<ImageView>(R.id.ivShortcutIcon)
        val tvAppName = findViewById<TextView>(R.id.tvShortcutAppName)
        tvAppName.text = getString(R.string.opening_app_progress, pkg)

        lifecycleScope.launch {
            val appInfo = withContext(Dispatchers.IO) {
                ShortcutUtil.loadClonedAppInfo(this@ShortcutActivity, pkg, userId)
            }
            if (appInfo != null) {
                tvAppName.text = getString(R.string.opening_app_progress, appInfo.name)
                appInfo.icon?.let { ivIcon.setImageDrawable(it) }
            }

            val outcome = withContext(Dispatchers.IO) {
                val core = BlackBoxCore.get()
                var servicesReady = core.areServicesAvailable()
                var attempt = 0
                while (!servicesReady && attempt < 6) {
                    delay(250L)
                    servicesReady = core.areServicesAvailable()
                    attempt++
                }

                if (servicesReady && !core.isInstalled(pkg, userId)) {
                    return@withContext LaunchStatus.NOT_INSTALLED
                }

                var launched = runCatching { core.launchApk(pkg, userId) }.getOrDefault(false)
                if (!launched) {
                    delay(300L)
                    launched = runCatching { core.launchApk(pkg, userId) }.getOrDefault(false)
                }

                if (launched) {
                    top.niunaijun.blackboxa.util.RecentClonesStore.recordClone(
                        applicationContext,
                        userId,
                        pkg
                    )
                    top.niunaijun.blackboxa.view.bubble.FloatingBubbleService.syncState(applicationContext)
                    LaunchStatus.LAUNCHED
                } else {
                    LaunchStatus.FAILED
                }
            }

            when (outcome) {
                LaunchStatus.NOT_INSTALLED -> {
                    Toast.makeText(
                        applicationContext,
                        R.string.shortcut_clone_missing,
                        Toast.LENGTH_SHORT
                    ).show()
                }
                LaunchStatus.FAILED -> {
                    Toast.makeText(
                        applicationContext,
                        R.string.start_fail,
                        Toast.LENGTH_SHORT
                    ).show()
                }
                LaunchStatus.LAUNCHED -> Unit
            }

            finishAndTransition()
        }
    }

    /**
     * Returns true when the clone already has a live task and that task was
     * brought to the front, so the caller must NOT launch it again.
     * Returns false when there is no live task (or the lookup failed) and
     * the normal fresh launch should proceed.
     */
    private fun bringLiveCloneToFront(pkg: String, userId: Int): Boolean {
        val liveTaskId = runCatching {
            BlackBoxCore.getBActivityManager().findLiveTaskId(pkg, userId)
        }.getOrDefault(-1)
        if (liveTaskId <= 0) return false
        return runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return false
            am.moveTaskToFront(liveTaskId, 0)
            true
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun finishAndTransition() {
        finish()
        overridePendingTransition(0, 0)
    }

    private enum class LaunchStatus {
        LAUNCHED,
        NOT_INSTALLED,
        FAILED
    }
}
