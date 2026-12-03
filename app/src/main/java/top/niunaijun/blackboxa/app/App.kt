package top.niunaijun.blackboxa.app

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import android.webkit.WebView
import androidx.appcompat.app.AppCompatDelegate
import java.io.File
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.util.WebCloneStore


class App : Application() {

    private var isWebCloneProcess: Boolean = false
    private var webCloneSlotIndex: Int = -1

    companion object {

        @SuppressLint("StaticFieldLeak")
        @Volatile
        private lateinit var mContext: Context

        @Volatile
        var activeWebProfileId: String? = null

        @JvmStatic
        fun getContext(): Context {
            return mContext
        }

        private fun resolveCurrentProcessName(): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { return Application.getProcessName() }
            }
            return runCatching {
                File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n', '\r')
            }.getOrDefault("")
        }
    }

    override fun attachBaseContext(base: Context?) {
        try {
            super.attachBaseContext(base)
            if (base != null) {
                mContext = base
            }

            val proc = resolveCurrentProcessName()
            val webMarker = ":web"
            val idx = proc.indexOf(webMarker)
            if (idx >= 0) {
                val slot = proc.substring(idx + webMarker.length).toIntOrNull()
                if (slot != null && slot in 0 until WebCloneStore.PROCESS_POOL_SIZE) {
                    isWebCloneProcess = true
                    webCloneSlotIndex = slot
                    // Skip BlackBox virtualization hooks in pure WebView clone processes.
                    return
                }
            }

            try {
                BlackBoxCore.get().closeCodeInit()
            } catch (e: Exception) {
                Log.e("App", "Error in closeCodeInit: ${e.message}")
            }

            try {
                BlackBoxCore.get().onBeforeMainApplicationAttach(this, base)
            } catch (e: Exception) {
                Log.e("App", "Error in onBeforeMainApplicationAttach: ${e.message}")
            }

            try {
                if (base != null) {
                    AppManager.doAttachBaseContext(base)
                }
            } catch (e: Exception) {
                Log.e("App", "Error in doAttachBaseContext: ${e.message}")
            }

            try {
                BlackBoxCore.get().onAfterMainApplicationAttach(this, base)
            } catch (e: Exception) {
                Log.e("App", "Error in onAfterMainApplicationAttach: ${e.message}")
            }
        } catch (e: Exception) {
            Log.e("App", "Critical error in attachBaseContext: ${e.message}")
            if (base != null) {
                mContext = base
            }
        }
    }

    override fun onCreate() {
        try {
            super.onCreate()
            if (isWebCloneProcess && webCloneSlotIndex >= 0) {
                val leasedProfileId = WebCloneStore.getLeasedProfileId(this, webCloneSlotIndex)
                activeWebProfileId = leasedProfileId
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val suffix = if (!leasedProfileId.isNullOrBlank()) {
                        WebCloneStore.profileDataSuffix(leasedProfileId)
                    } else {
                        WebCloneStore.slotFallbackSuffix(webCloneSlotIndex)
                    }
                    runCatching {
                        WebView.setDataDirectorySuffix(suffix)
                    }.onFailure {
                        Log.e("App", "setDataDirectorySuffix failed: ${it.message}")
                    }
                }
                runCatching {
                    AppCompatDelegate.setDefaultNightMode(AppManager.mBlackBoxLoader.themeMode())
                }
                return
            }

            AppManager.doOnCreate(mContext)
            if (BlackBoxCore.get().isMainProcess) {
                AppCompatDelegate.setDefaultNightMode(AppManager.mBlackBoxLoader.themeMode())
            }
        } catch (e: Exception) {
            Log.e("App", "Error in onCreate: ${e.message}")
        }
    }
}
