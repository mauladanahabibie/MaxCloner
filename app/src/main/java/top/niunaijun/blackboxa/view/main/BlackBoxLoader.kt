package top.niunaijun.blackboxa.view.main

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import java.io.File
import java.io.IOException
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.app.configuration.ClientConfiguration
import top.niunaijun.blackboxa.app.App
import top.niunaijun.blackboxa.app.rocker.RockerManager
import top.niunaijun.blackboxa.biz.cache.AppSharedPreferenceDelegate
import top.niunaijun.blackboxa.util.CloneMetadataStore
import top.niunaijun.blackboxa.util.CloneProxyConfig

class BlackBoxLoader {

    private var mHideRoot by AppSharedPreferenceDelegate(App.getContext(), false)
    private var mDaemonEnable by AppSharedPreferenceDelegate(App.getContext(), false)
    private var mShowShortcutPermissionDialog by AppSharedPreferenceDelegate(App.getContext(), true)
    private var mAutoPinShortcut by AppSharedPreferenceDelegate(App.getContext(), true)
    private var mUseVpnNetwork by AppSharedPreferenceDelegate(App.getContext(), false)
    private var mDisableFlagSecure by AppSharedPreferenceDelegate(App.getContext(), false)
    private var mFloatingBubbleEnable by AppSharedPreferenceDelegate(App.getContext(), false)
    private var mThemeMode by AppSharedPreferenceDelegate(App.getContext(), AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)

    fun themeMode(): Int {
        return runCatching { mThemeMode }.getOrDefault(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    fun setThemeMode(mode: Int) {
        runCatching {
            this.mThemeMode = mode
            AppCompatDelegate.setDefaultNightMode(mode)
        }.onFailure {
            Log.e(TAG, "Error setting themeMode: ${it.message}")
        }
    }

    fun floatingBubbleEnable(): Boolean {
        return try {
            mFloatingBubbleEnable
        } catch (e: Exception) {
            Log.e(TAG, "Error getting floatingBubbleEnable: ${e.message}")
            false
        }
    }

    fun invalidFloatingBubbleEnable(enable: Boolean) {
        try {
            this.mFloatingBubbleEnable = enable
        } catch (e: Exception) {
            Log.e(TAG, "Error setting floatingBubbleEnable: ${e.message}")
        }
    }

    fun autoPinShortcut(): Boolean {
        return try {
            mAutoPinShortcut
        } catch (e: Exception) {
            Log.e(TAG, "Error getting autoPinShortcut: ${e.message}")
            true
        }
    }

    fun invalidAutoPinShortcut(enable: Boolean) {
        try {
            this.mAutoPinShortcut = enable
        } catch (e: Exception) {
            Log.e(TAG, "Error setting autoPinShortcut: ${e.message}")
        }
    }

    fun hideRoot(): Boolean {
        return try {
            mHideRoot
        } catch (e: Exception) {
            Log.e(TAG, "Error getting hideRoot: ${e.message}")
            false
        }
    }

    fun invalidHideRoot(hideRoot: Boolean) {
        try {
            this.mHideRoot = hideRoot
        } catch (e: Exception) {
            Log.e(TAG, "Error setting hideRoot: ${e.message}")
        }
    }

    fun disableFlagSecure(): Boolean {
        return try {
            mDisableFlagSecure
        } catch (e: Exception) {
            Log.e(TAG, "Error getting disableFlagSecure: ${e.message}")
            false
        }
    }

    fun invalidDisableFlagSecure(disable: Boolean) {
        try {
            this.mDisableFlagSecure = disable
        } catch (e: Exception) {
            Log.e(TAG, "Error setting disableFlagSecure: ${e.message}")
        }
    }

    fun daemonEnable(): Boolean {
        return try {
            mDaemonEnable
        } catch (e: Exception) {
            Log.e(TAG, "Error getting daemonEnable: ${e.message}")
            false
        }
    }

    fun invalidDaemonEnable(enable: Boolean) {
        try {
            this.mDaemonEnable = enable
        } catch (e: Exception) {
            Log.e(TAG, "Error setting daemonEnable: ${e.message}")
        }
    }

    fun showShortcutPermissionDialog(): Boolean {
        return try {
            mShowShortcutPermissionDialog
        } catch (e: Exception) {
            Log.e(TAG, "Error getting showShortcutPermissionDialog: ${e.message}")
            true
        }
    }

    fun invalidShortcutPermissionDialog(show: Boolean) {
        try {
            this.mShowShortcutPermissionDialog = show
        } catch (e: Exception) {
            Log.e(TAG, "Error setting showShortcutPermissionDialog: ${e.message}")
        }
    }

    fun useVpnNetwork(): Boolean {
        return try {
            mUseVpnNetwork
        } catch (e: Exception) {
            Log.e(TAG, "Error getting useVpnNetwork: ${e.message}")
            false
        }
    }

    fun invalidUseVpnNetwork(enable: Boolean) {
        try {
            this.mUseVpnNetwork = enable
        } catch (e: Exception) {
            Log.e(TAG, "Error setting useVpnNetwork: ${e.message}")
        }
    }

    fun getBlackBoxCore(): BlackBoxCore {
        return try {
            BlackBoxCore.get()
        } catch (e: Exception) {
            Log.e(TAG, "Error getting BlackBoxCore: ${e.message}")
            throw e
        }
    }

    fun addLifecycleCallback() {
        try {
            BlackBoxCore.get()
                .addAppLifecycleCallback(
                    object : AppLifecycleCallback() {
                        override fun beforeCreateApplication(
                            packageName: String?,
                            processName: String?,
                            context: Context?,
                            userId: Int
                        ) {
                            try {
                                Log.d(
                                    TAG,
                                    "beforeCreateApplication: pkg $packageName, processName $processName,userID:${BActivityThread.getUserId()}"
                                )
                                if (!packageName.isNullOrBlank()) {
                                    applyPerCloneProxyIfConfigured(packageName, userId)
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Error in beforeCreateApplication: ${e.message}")
                            }
                        }

                        override fun beforeApplicationOnCreate(
                            packageName: String?,
                            processName: String?,
                            application: Application?,
                            userId: Int
                        ) {
                            try {
                                Log.d(
                                    TAG,
                                    "beforeApplicationOnCreate: pkg $packageName, processName $processName"
                                )
                            } catch (e: Exception) {
                                Log.e(TAG, "Error in beforeApplicationOnCreate: ${e.message}")
                            }
                        }

                        override fun afterApplicationOnCreate(
                            packageName: String?,
                            processName: String?,
                            application: Application?,
                            userId: Int
                        ) {
                            try {
                                Log.d(
                                    TAG,
                                    "afterApplicationOnCreate: pkg $packageName, processName $processName"
                                )
                                RockerManager.init(application, userId)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error in afterApplicationOnCreate: ${e.message}")
                            }
                        }

                        override fun onStoragePermissionNeeded(
                            packageName: String?,
                            userId: Int
                        ): Boolean {
                            try {
                                Log.w(TAG, "Storage permission needed for launching: $packageName")
                                val intent =
                                    android.content.Intent("top.niunaijun.blackboxa.REQUEST_STORAGE_PERMISSION")
                                intent.putExtra("package_name", packageName)
                                intent.putExtra("user_id", userId)
                                intent.setPackage(App.getContext().packageName)
                                App.getContext().sendBroadcast(intent)
                                return false
                            } catch (e: Exception) {
                                Log.e(TAG, "Error in onStoragePermissionNeeded: ${e.message}")
                                return false
                            }
                        }
                    }
                )
        } catch (e: Exception) {
            Log.e(TAG, "Error adding lifecycle callback: ${e.message}")
        }
    }

    fun attachBaseContext(context: Context) {
        try {
            BlackBoxCore.get()
                .doAttachBaseContext(
                    context,
                    object : ClientConfiguration() {
                        override fun getHostPackageName(): String {
                            return try {
                                context.packageName
                            } catch (e: Exception) {
                                Log.e(TAG, "Error getting package name: ${e.message}")
                                "unknown"
                            }
                        }

                        override fun isHideRoot(): Boolean {
                            return try {
                                mHideRoot
                            } catch (e: Exception) {
                                Log.e(TAG, "Error checking hideRoot: ${e.message}")
                                false
                            }
                        }

                        override fun isEnableDaemonService(): Boolean {
                            return try {
                                mDaemonEnable
                            } catch (e: Exception) {
                                Log.e(TAG, "Error checking daemonEnable: ${e.message}")
                                false
                            }
                        }

                        override fun isUseVpnNetwork(): Boolean {
                            return try {
                                mUseVpnNetwork
                            } catch (e: Exception) {
                                Log.e(TAG, "Error checking useVpnNetwork: ${e.message}")
                                false
                            }
                        }

                        override fun isDisableFlagSecure(): Boolean {
                            return try {
                                mDisableFlagSecure
                            } catch (e: Exception) {
                                Log.e(TAG, "Error checking disableFlagSecure: ${e.message}")
                                false
                            }
                        }

                        override fun requestInstallPackage(file: File?, userId: Int): Boolean {
                            return try {
                                if (file == null) {
                                    Log.w(TAG, "requestInstallPackage: file is null")
                                    return false
                                }
                                context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
                                false
                            } catch (e: Exception) {
                                Log.e(TAG, "Error in requestInstallPackage: ${e.message}")
                                false
                            }
                        }
                    }
                )
        } catch (e: Exception) {
            Log.e(TAG, "Error in attachBaseContext: ${e.message}")
        }
    }

    private fun applyPerCloneProxyIfConfigured(packageName: String, userId: Int) {
        val hostFilesDir = runCatching { BlackBoxCore.getContext()?.filesDir }.getOrNull()
            ?: runCatching { App.getContext().filesDir }.getOrNull()
            ?: return
        val config = CloneMetadataStore.readMirrorProxyConfig(hostFilesDir, userId, packageName)
        if (!config.isActive()) return
        val javaProxy = config.toJavaProxy() ?: return

        when (config.type) {
            CloneProxyConfig.ProxyType.HTTP -> {
                System.setProperty("http.proxyHost", config.host)
                System.setProperty("http.proxyPort", config.port.toString())
                System.setProperty("https.proxyHost", config.host)
                System.setProperty("https.proxyPort", config.port.toString())
            }
            CloneProxyConfig.ProxyType.SOCKS5 -> {
                System.setProperty("socksProxyHost", config.host)
                System.setProperty("socksProxyPort", config.port.toString())
                System.setProperty("socksProxyVersion", "5")
            }
            CloneProxyConfig.ProxyType.NONE -> return
        }

        if (config.hasCredentials()) {
            Authenticator.setDefault(object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication {
                    return PasswordAuthentication(config.username, config.password.toCharArray())
                }
            })
        }

        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                val h = uri?.host?.lowercase().orEmpty()
                if (h == "127.0.0.1" || h == "localhost" || h == "::1") {
                    return listOf(Proxy.NO_PROXY)
                }
                return listOf(javaProxy)
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
                Log.w(TAG, "Clone proxy connectFailed for $uri: ${ioe?.message}")
            }
        })
        Log.d(TAG, "Applied per-clone proxy ${config.summary()} for $packageName (user=$userId)")
    }

    fun doOnCreate(context: Context) {
        try {
            BlackBoxCore.get().doCreate()
        } catch (e: Exception) {
            Log.e(TAG, "Error in doOnCreate: ${e.message}")
        }
    }

    companion object {
        val TAG: String = BlackBoxLoader::class.java.simpleName
    }
}
