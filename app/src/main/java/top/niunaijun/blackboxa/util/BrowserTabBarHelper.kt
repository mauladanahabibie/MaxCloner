package top.niunaijun.blackboxa.util

import android.app.Activity
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.view.main.MainActivity
import top.niunaijun.blackboxa.view.main.ShortcutActivity
import top.niunaijun.blackboxa.view.web.WebCloneActivity

/**
 * Renders and wires the synced browser-style Tab Bar in both MainActivity and WebCloneActivity.
 * Switching between tabs uses zero-animation transitions so it behaves like browser tabs
 * while keeping every Web Clone in its own isolated :web<k> process (zero cookie collision).
 */
object BrowserTabBarHelper {

    fun openCloneInTab(activity: Activity, info: AppInfo) {
        val tab = CloneTab(
            id = ActiveTabsStore.buildTabId(info.userId, info.packageName),
            title = info.name,
            packageName = info.packageName,
            userId = info.userId,
            isWeb = WebCloneStore.isWebClonePackage(info.packageName)
        )
        ActiveTabsStore.openOrUpdateTab(activity, tab)
        switchToTab(activity, tab)
    }

    @Suppress("DEPRECATION")
    fun switchToHome(activity: Activity) {
        if (activity is MainActivity) return
        val intent = Intent(activity, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        activity.startActivity(intent)
        activity.overridePendingTransition(0, 0)
    }

    @Suppress("DEPRECATION")
    fun switchToTab(activity: Activity, tab: CloneTab) {
        if (tab.isWeb) {
            val profile = WebCloneStore.getProfileByPackage(activity, tab.packageName)
            if (profile != null) {
                RecentClonesStore.recordClone(activity, profile.userId, tab.packageName)
                WebCloneActivity.launch(activity, profile, noAnimation = true)
                activity.overridePendingTransition(0, 0)
                return
            }
            ActiveTabsStore.closeTab(activity, tab.id)
            return
        }
        val intent = Intent(activity, ShortcutActivity::class.java).apply {
            action = ShortcutActivity.ACTION_LAUNCH_CLONE
            putExtra(ShortcutActivity.EXTRA_PKG, tab.packageName)
            putExtra(ShortcutActivity.EXTRA_USER_ID, tab.userId)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        activity.startActivity(intent)
        activity.overridePendingTransition(0, 0)
    }

    fun bindTabBar(
        activity: Activity,
        tabBarRoot: View,
        activeTabId: String?,
        hideWhenEmpty: Boolean = false,
        onTabsChanged: () -> Unit = {}
    ) {
        val tabs = ActiveTabsStore.getTabs(activity)
        if (hideWhenEmpty && tabs.isEmpty()) {
            tabBarRoot.visibility = View.GONE
            return
        }
        tabBarRoot.visibility = View.VISIBLE

        val btnHome = tabBarRoot.findViewById<TextView>(R.id.btnTabHome)
        val container = tabBarRoot.findViewById<LinearLayout>(R.id.tabStripContainer)
        val btnAdd = tabBarRoot.findViewById<ImageButton>(R.id.btnTabAdd)

        val isHomeActive = activeTabId == null
        btnHome.setBackgroundResource(if (isHomeActive) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
        btnHome.setTextColor(
            ContextCompat.getColor(
                activity,
                if (isHomeActive) R.color.mc_on_primary_container else R.color.mc_text_primary
            )
        )
        btnHome.setOnClickListener {
            switchToHome(activity)
        }

        container.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        for (tab in tabs) {
            val itemView = inflater.inflate(R.layout.item_browser_tab, container, false)
            val tvTitle = itemView.findViewById<TextView>(R.id.tvTabTitle)
            val btnClose = itemView.findViewById<ImageButton>(R.id.btnCloseTab)
            val isActive = tab.id == activeTabId

            itemView.setBackgroundResource(if (isActive) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
            tvTitle.text = tab.title
            tvTitle.setTextColor(
                ContextCompat.getColor(
                    activity,
                    if (isActive) R.color.mc_on_primary_container else R.color.mc_text_primary
                )
            )

            itemView.setOnClickListener {
                if (!isActive) {
                    switchToTab(activity, tab)
                }
            }

            btnClose.setOnClickListener {
                val remaining = ActiveTabsStore.closeTab(activity, tab.id)
                if (isActive && activity !is MainActivity) {
                    val nextTab = remaining.lastOrNull()
                    if (nextTab != null) {
                        switchToTab(activity, nextTab)
                    } else {
                        switchToHome(activity)
                    }
                    activity.finish()
                } else {
                    bindTabBar(activity, tabBarRoot, activeTabId, hideWhenEmpty, onTabsChanged)
                    onTabsChanged()
                }
            }
            container.addView(itemView)
        }

        btnAdd.setOnClickListener {
            showQuickNewTabPicker(activity)
        }
    }

    private fun showQuickNewTabPicker(activity: Activity) {
        val webClones = WebCloneStore.toAppInfoList(activity)
        val appClones = loadAppClonesForPicker(activity)
        val combined = webClones + appClones

        if (combined.isEmpty()) {
            if (activity is MainActivity) {
                activity.showCloneTypeChooser()
            } else {
                switchToHome(activity)
            }
            return
        }

        val labels = combined.map { info ->
            val tag = if (WebCloneStore.isWebClonePackage(info.packageName)) {
                "Web · ${info.originalName}"
            } else {
                AppManager.getSpaceDisplayName(info.userId)
            }
            "${info.name} ($tag)"
        }.toTypedArray()

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.new_tab_picker_title)
            .setItems(labels) { _, which ->
                openCloneInTab(activity, combined[which])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun loadAppClonesForPicker(activity: Activity): List<AppInfo> {
        val result = mutableListOf<AppInfo>()
        runCatching {
            val core = BlackBoxCore.get()
            if (!core.areServicesAvailable()) return emptyList()
            val pm = activity.packageManager
            val users = core.users.sortedBy { it.id }
            for (user in users) {
                val apps = core.getInstalledApplications(0, user.id).orEmpty()
                for (app in apps) {
                    val pkg = app.packageName ?: continue
                    val orig = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(pkg)
                    val display = CloneMetadataStore.resolveDisplayName(activity, user.id, pkg, orig)
                    result.add(
                        AppInfo(
                            name = display,
                            icon = null,
                            packageName = pkg,
                            sourceDir = app.sourceDir ?: "",
                            isXpModule = false,
                            userId = user.id,
                            originalName = orig
                        )
                    )
                }
            }
        }
        return result
    }
}
