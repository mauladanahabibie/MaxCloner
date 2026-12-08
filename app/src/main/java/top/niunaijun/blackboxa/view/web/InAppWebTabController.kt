package top.niunaijun.blackboxa.view.web

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.ByteArrayInputStream
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.databinding.ActivityMainBinding
import top.niunaijun.blackboxa.databinding.DialogWebToolsBinding
import top.niunaijun.blackboxa.util.CloneDetailsInspector
import top.niunaijun.blackboxa.util.CloneMetadataStore
import top.niunaijun.blackboxa.util.NetworkIpChecker
import top.niunaijun.blackboxa.util.NetworkUiHelper
import top.niunaijun.blackboxa.util.RecentClonesStore
import top.niunaijun.blackboxa.util.UiPreferencesStore
import top.niunaijun.blackboxa.util.VpnAppIntegration
import top.niunaijun.blackboxa.util.VpnKillSwitchMonitor
import top.niunaijun.blackboxa.util.WebClonePrivacyHelper
import top.niunaijun.blackboxa.util.WebCloneProfile
import top.niunaijun.blackboxa.util.WebCloneStore
import top.niunaijun.blackboxa.view.main.MainActivity

/**
 * True In-App Multi-Profile Browser Tab Controller running directly inside MainActivity.
 * Uses AndroidX WebViewCompat.setProfile() (Chromium Multi-Profile) so each tab has its own
 * 100% isolated CookieManager / LocalStorage / IndexedDB right inside MaxCloner without
 * switching to a separate Activity. Falls back automatically to WebCloneActivity on WebView < 119.
 */
class InAppWebTabController(
    private val activity: MainActivity,
    private val binding: ActivityMainBinding
) {

    private class TabSession(
        var profile: WebCloneProfile,
        val webView: WebView,
        val cookieManager: CookieManager,
        @Volatile var requireVpn: Boolean = false,
        var wasBlocked: Boolean = false,
        var autoRefreshSeconds: Int = 0,
        var autoRefreshRunnable: Runnable? = null
    )

    private val sessions = LinkedHashMap<String, TabSession>()
    private var activeProfileId: String? = null
    private var popupDialog: Dialog? = null
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var vpnActive: Boolean = NetworkIpChecker.isVpnActive(activity)
    private var unregisterVpnListener: (() -> Unit)? = null

    fun init() {
        unregisterVpnListener = VpnKillSwitchMonitor.registerLiveListener(activity) { active ->
            vpnActive = active
            updateKillSwitchUi(autoReloadOnRecover = true)
        }

        binding.btnInAppWebBack.setOnClickListener {
            val active = activeSession()
            if (active != null && active.webView.canGoBack()) {
                active.webView.goBack()
            } else {
                showHomeTab()
            }
        }

        binding.inAppWebAddressBar.setOnClickListener {
            activeSession()?.let { showWebToolsDialog(it) }
        }

        binding.btnInAppWebReload.setOnClickListener {
            val active = activeSession() ?: return@setOnClickListener
            val currentUrl = active.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                ?: active.profile.url
            loadUrlWithMode(active, currentUrl)
        }

        binding.btnInAppWebDesktop.setOnClickListener {
            val active = activeSession() ?: return@setOnClickListener
            val nextDesktop = !active.profile.desktopMode
            active.profile = active.profile.copy(desktopMode = nextDesktop)
            WebCloneStore.updateProfile(activity, active.profile)
            applyUserAgent(active.webView, active.profile)
            updateDesktopTint(nextDesktop)
            val currentUrl = active.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                ?: active.profile.url
            loadUrlWithMode(active, currentUrl)
            Toast.makeText(
                activity,
                if (nextDesktop) R.string.web_desktop_mode_on else R.string.web_desktop_mode_off,
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnInAppWebNetwork.setOnClickListener {
            val active = activeSession() ?: return@setOnClickListener
            val p = active.profile
            val info = AppInfo(
                name = p.name,
                icon = WebCloneStore.buildWebIconDrawable(activity, p.domain, p.name),
                packageName = p.syntheticPackageName(),
                sourceDir = p.url,
                isXpModule = false,
                userId = p.userId,
                originalName = p.domain
            )
            NetworkUiHelper.showCloneNetworkDialog(activity, info) {
                refreshSessionVpnState(active)
                updateKillSwitchUi(autoReloadOnRecover = true)
            }
        }

        binding.btnInAppWebPopout.setOnClickListener {
            val active = activeSession() ?: return@setOnClickListener
            val prof = active.profile
            closeTab(prof.id)
            WebCloneActivity.launch(activity, prof)
        }

        binding.btnInAppKillSwitchOpenVpn.setOnClickListener {
            val active = activeSession()
            val preferred = active?.let {
                CloneMetadataStore.getLinkedVpnPackage(activity, it.profile.userId, it.profile.syntheticPackageName())
            } ?: UiPreferencesStore.getDefaultVpnPackage(activity)
                ?: VpnAppIntegration.discoverInstalledVpnApps(activity).firstOrNull()?.packageName
            if (preferred == null || !VpnAppIntegration.launchVpnApp(activity, preferred)) {
                VpnAppIntegration.openSystemVpnSettings(activity)
            }
        }

        binding.btnInAppKillSwitchRetry.setOnClickListener {
            vpnActive = NetworkIpChecker.isVpnActive(activity)
            val active = activeSession() ?: return@setOnClickListener
            refreshSessionVpnState(active)
            if (VpnKillSwitchMonitor.shouldBlockTraffic(active.requireVpn, vpnActive)) {
                Toast.makeText(activity, R.string.vpn_killswitch_still_off, Toast.LENGTH_SHORT).show()
            } else {
                updateKillSwitchUi(autoReloadOnRecover = true)
            }
        }
    }

    fun isWebTabVisible(): Boolean = activeProfileId != null

    fun handleBackPress(): Boolean {
        val active = activeSession() ?: return false
        if (active.webView.canGoBack()) {
            active.webView.goBack()
        } else {
            showHomeTab()
        }
        return true
    }

    fun onResume() {
        vpnActive = NetworkIpChecker.isVpnActive(activity)
        activeSession()?.let {
            refreshSessionVpnState(it)
            updateKillSwitchUi(autoReloadOnRecover = true)
        }
        renderTabStrip()
    }

    fun onPause() {
        sessions.values.forEach { runCatching { it.cookieManager.flush() } }
    }

    fun onDestroy() {
        unregisterVpnListener?.invoke()
        unregisterVpnListener = null
        popupDialog?.dismiss()
        popupDialog = null
        sessions.values.forEach { session ->
            session.autoRefreshRunnable?.let { handler.removeCallbacks(it) }
            runCatching { session.cookieManager.flush() }
            runCatching { session.webView.destroy() }
        }
        sessions.clear()
        binding.inAppWebContainer.removeAllViews()
    }

    fun openProfileInTab(profile: WebCloneProfile) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            // Fallback for very old Android WebView (< 119): isolate via dedicated :web<k> process
            WebCloneActivity.launch(activity, profile)
            return
        }

        RecentClonesStore.recordClone(activity, profile.userId, profile.syntheticPackageName())

        val existing = sessions[profile.id]
        if (existing != null) {
            existing.profile = profile
            switchToTab(profile.id)
            return
        }

        val session = createSession(profile)
        sessions[profile.id] = session
        binding.inAppWebContainer.addView(
            session.webView,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        switchToTab(profile.id)

        if (!VpnKillSwitchMonitor.shouldBlockTraffic(session.requireVpn, vpnActive)) {
            loadUrlWithMode(session, profile.url)
        } else {
            updateKillSwitchUi(autoReloadOnRecover = false)
        }
    }

    fun showHomeTab() {
        activeSession()?.let { runCatching { it.cookieManager.flush() } }
        activeProfileId = null
        binding.homeHeaderGroup.visibility = View.VISIBLE
        binding.viewPager.visibility = View.VISIBLE
        binding.fab.visibility = View.VISIBLE
        binding.inAppTabWorkspace.visibility = View.GONE
        binding.inAppKillSwitchOverlay.visibility = View.GONE
        renderTabStrip()
    }

    fun closeTab(profileId: String) {
        val removed = sessions.remove(profileId) ?: return
        removed.autoRefreshRunnable?.let { handler.removeCallbacks(it) }
        runCatching { removed.cookieManager.flush() }
        binding.inAppWebContainer.removeView(removed.webView)
        runCatching { removed.webView.destroy() }

        if (activeProfileId == profileId) {
            val nextId = sessions.keys.lastOrNull()
            if (nextId != null) {
                switchToTab(nextId)
            } else {
                showHomeTab()
            }
        } else {
            renderTabStrip()
        }
    }

    private fun switchToTab(profileId: String) {
        val target = sessions[profileId] ?: return
        activeProfileId = profileId

        binding.homeHeaderGroup.visibility = View.GONE
        binding.viewPager.visibility = View.GONE
        binding.fab.visibility = View.GONE
        binding.inAppTabWorkspace.visibility = View.VISIBLE

        for ((id, session) in sessions) {
            session.webView.visibility = if (id == profileId) View.VISIBLE else View.GONE
        }

        binding.tvInAppWebTitle.text = target.profile.name
        val liveUrl = target.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" }
            ?: target.profile.url
        binding.tvInAppWebUrl.text = WebCloneStore.extractDomain(liveUrl)
        updateDesktopTint(target.profile.desktopMode)
        refreshSessionVpnState(target)
        updateKillSwitchUi(autoReloadOnRecover = false)
        renderTabStrip()
    }

    private fun activeSession(): TabSession? = activeProfileId?.let { sessions[it] }

    private fun refreshSessionVpnState(session: TabSession) {
        val pkg = session.profile.syntheticPackageName()
        session.requireVpn = CloneMetadataStore.isRequireVpn(activity, session.profile.userId, pkg) ||
            CloneMetadataStore.readMirrorRequireVpn(activity.filesDir, session.profile.userId, pkg)
    }

    private fun updateKillSwitchUi(autoReloadOnRecover: Boolean) {
        val active = activeSession()
        if (active == null) {
            binding.inAppKillSwitchOverlay.visibility = View.GONE
            return
        }
        val shouldBlock = VpnKillSwitchMonitor.shouldBlockTraffic(active.requireVpn, vpnActive)
        if (shouldBlock) {
            active.wasBlocked = true
            runCatching { active.webView.stopLoading() }
            binding.inAppKillSwitchOverlay.visibility = View.VISIBLE
        } else {
            val recovering = active.wasBlocked
            active.wasBlocked = false
            binding.inAppKillSwitchOverlay.visibility = View.GONE
            if (recovering && autoReloadOnRecover) {
                val targetUrl = active.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                    ?: active.profile.url
                loadUrlWithMode(active, targetUrl)
            }
        }
    }

    private fun updateDesktopTint(desktop: Boolean) {
        val tint = ContextCompat.getColor(
            activity,
            if (desktop) R.color.mc_primary else R.color.mc_text_secondary
        )
        ImageViewCompat.setImageTintList(binding.btnInAppWebDesktop, ColorStateList.valueOf(tint))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createSession(profile: WebCloneProfile): TabSession {
        val webView = WebView(activity)
        val profileName = WebCloneStore.profileDataSuffix(profile.id)
        runCatching { WebViewCompat.setProfile(webView, profileName) }

        val cookieManager = runCatching {
            WebViewCompat.getProfile(webView).cookieManager
        }.getOrElse { CookieManager.getInstance() }

        cookieManager.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cookieManager.setAcceptThirdPartyCookies(webView, true)
        }

        val session = TabSession(
            profile = profile,
            webView = webView,
            cookieManager = cookieManager
        )
        refreshSessionVpnState(session)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            allowFileAccess = true
            allowContentAccess = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
        }
        applyUserAgent(webView, profile)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (VpnKillSwitchMonitor.shouldBlockTraffic(session.requireVpn, vpnActive)) {
                    activity.runOnUiThread {
                        if (activeProfileId == session.profile.id) {
                            updateKillSwitchUi(autoReloadOnRecover = false)
                        }
                    }
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                if (session.profile.adBlockEnabled &&
                    WebClonePrivacyHelper.shouldBlockAdOrTracker(request?.url?.host)
                ) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                if (VpnKillSwitchMonitor.shouldBlockTraffic(session.requireVpn, vpnActive)) {
                    if (activeProfileId == session.profile.id) {
                        updateKillSwitchUi(autoReloadOnRecover = false)
                    }
                    return true
                }
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "blob") {
                    return false
                }
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (view != null) {
                    if (session.profile.webrtcShieldEnabled) {
                        view.evaluateJavascript(WebClonePrivacyHelper.WEBRTC_SHIELD_JS, null)
                    }
                    if (session.profile.desktopMode) {
                        view.evaluateJavascript(DESKTOP_VIEWPORT_JS, null)
                    }
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (view != null) {
                    if (session.profile.webrtcShieldEnabled) {
                        view.evaluateJavascript(WebClonePrivacyHelper.WEBRTC_SHIELD_JS, null)
                    }
                    if (session.profile.desktopMode) {
                        view.evaluateJavascript(DESKTOP_VIEWPORT_JS, null)
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (activeProfileId == session.profile.id && !url.isNullOrBlank()) {
                    binding.tvInAppWebUrl.text = WebCloneStore.extractDomain(url)
                }
                if (view != null) {
                    if (session.profile.webrtcShieldEnabled) {
                        view.evaluateJavascript(WebClonePrivacyHelper.WEBRTC_SHIELD_JS, null)
                    }
                    if (session.profile.desktopMode) {
                        view.evaluateJavascript(DESKTOP_VIEWPORT_JS, null)
                    }
                }
                runCatching { session.cookieManager.flush() }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (activeProfileId == session.profile.id) {
                    binding.inAppWebProgress.progress = newProgress
                    binding.inAppWebProgress.visibility =
                        if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val popupWeb = WebView(activity)
                runCatching { WebViewCompat.setProfile(popupWeb, profileName) }
                popupWeb.settings.javaScriptEnabled = true
                popupWeb.settings.domStorageEnabled = true
                applyUserAgent(popupWeb, session.profile)
                val dlg = Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar).apply {
                    setContentView(popupWeb)
                    setOnDismissListener {
                        runCatching { session.cookieManager.flush() }
                        runCatching { popupWeb.destroy() }
                    }
                }
                popupWeb.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView?, url: String?) {
                        runCatching { session.cookieManager.flush() }
                    }
                }
                popupWeb.webChromeClient = object : WebChromeClient() {
                    override fun onCloseWindow(window: WebView?) {
                        dlg.dismiss()
                    }
                }
                popupDialog?.dismiss()
                popupDialog = dlg
                dlg.show()
                transport.webView = popupWeb
                resultMsg.sendToTarget()
                return true
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            runCatching {
                val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
                val req = DownloadManager.Request(Uri.parse(url)).apply {
                    setMimeType(mimetype)
                    addRequestHeader("User-Agent", userAgent)
                    val cookie = session.cookieManager.getCookie(url)
                    if (!cookie.isNullOrEmpty()) addRequestHeader("Cookie", cookie)
                    setTitle(fileName)
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                }
                val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                dm.enqueue(req)
                Toast.makeText(activity, activity.getString(R.string.web_downloading, fileName), Toast.LENGTH_SHORT).show()
            }.onFailure {
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }

        return session
    }

    private fun loadUrlWithMode(session: TabSession, rawUrl: String) {
        if (session.profile.desktopMode) {
            val targetUrl = WebCloneStore.rewriteUrlForDesktopMode(rawUrl)
            session.webView.loadUrl(targetUrl, DESKTOP_EXTRA_HEADERS)
        } else {
            session.webView.loadUrl(rawUrl)
        }
    }

    private fun applyUserAgent(webView: WebView, prof: WebCloneProfile) {
        val defaultUa = WebSettings.getDefaultUserAgent(activity)
        webView.settings.userAgentString = when {
            prof.customUserAgent.isNotBlank() -> prof.customUserAgent
            prof.desktopMode -> WebClonePrivacyHelper.UA_WINDOWS_CHROME
            else -> defaultUa.replace("; wv", "")
        }
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
        webView.settings.setSupportZoom(true)
        webView.setInitialScale(if (prof.desktopMode) 1 else 0)
    }

    private fun renderTabStrip() {
        val tabBarRoot = binding.browserTabBar.root
        if (sessions.isEmpty()) {
            tabBarRoot.visibility = View.GONE
            return
        }
        tabBarRoot.visibility = View.VISIBLE

        val btnHome = tabBarRoot.findViewById<TextView>(R.id.btnTabHome)
        val container = tabBarRoot.findViewById<LinearLayout>(R.id.tabStripContainer)
        val btnAdd = tabBarRoot.findViewById<ImageButton>(R.id.btnTabAdd)

        val isHomeActive = activeProfileId == null
        btnHome.setBackgroundResource(if (isHomeActive) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
        btnHome.setTextColor(
            ContextCompat.getColor(
                activity,
                if (isHomeActive) R.color.mc_on_primary_container else R.color.mc_text_primary
            )
        )
        btnHome.setOnClickListener { showHomeTab() }

        container.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        for ((id, session) in sessions) {
            val itemView = inflater.inflate(R.layout.item_browser_tab, container, false)
            val tvTitle = itemView.findViewById<TextView>(R.id.tvTabTitle)
            val btnClose = itemView.findViewById<ImageButton>(R.id.btnCloseTab)
            val isActive = id == activeProfileId

            itemView.setBackgroundResource(if (isActive) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
            tvTitle.text = session.profile.name
            tvTitle.setTextColor(
                ContextCompat.getColor(
                    activity,
                    if (isActive) R.color.mc_on_primary_container else R.color.mc_text_primary
                )
            )
            itemView.setOnClickListener { switchToTab(id) }
            btnClose.setOnClickListener { closeTab(id) }
            container.addView(itemView)
        }

        btnAdd.setOnClickListener { showQuickAddTabPicker() }
    }

    private fun showQuickAddTabPicker() {
        val allWebs = WebCloneStore.getAllProfiles(activity)
        val items = allWebs.map { "${it.name} (${it.domain})" } +
            activity.getString(R.string.clone_website_option)
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.new_tab_picker_title)
            .setItems(items.toTypedArray()) { _, which ->
                if (which < allWebs.size) {
                    openProfileInTab(allWebs[which])
                } else {
                    activity.showCreateWebCloneDialog()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showWebToolsDialog(session: TabSession) {
        val toolsBinding = DialogWebToolsBinding.inflate(LayoutInflater.from(activity))
        val liveUrl = session.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" }
            ?: session.profile.url
        toolsBinding.etWebToolUrl.setText(liveUrl)
        toolsBinding.switchWebAdBlock.isChecked = session.profile.adBlockEnabled
        toolsBinding.switchWebRtcShield.isChecked = session.profile.webrtcShieldEnabled

        fun refreshAutoRefreshLabel() {
            toolsBinding.btnWebToolAutoRefresh.text = when (session.autoRefreshSeconds) {
                30 -> activity.getString(R.string.web_auto_refresh_active, "30s")
                60 -> activity.getString(R.string.web_auto_refresh_active, "1m")
                300 -> activity.getString(R.string.web_auto_refresh_active, "5m")
                else -> activity.getString(R.string.web_auto_refresh_off)
            }
        }
        refreshAutoRefreshLabel()

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(session.profile.name)
            .setView(toolsBinding.root)
            .setPositiveButton(R.string.done, null)
            .create()

        toolsBinding.btnWebToolGo.setOnClickListener {
            val typed = toolsBinding.etWebToolUrl.text?.toString()?.trim().orEmpty()
            val normalized = WebCloneStore.normalizeUrl(typed)
            if (normalized.isNotBlank()) {
                loadUrlWithMode(session, normalized)
                dialog.dismiss()
            }
        }

        toolsBinding.btnWebToolCopyUrl.setOnClickListener {
            val urlToCopy = toolsBinding.etWebToolUrl.text?.toString()?.trim().orEmpty().ifBlank { liveUrl }
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("url", urlToCopy))
            Toast.makeText(activity, R.string.web_url_copied, Toast.LENGTH_SHORT).show()
        }

        toolsBinding.btnWebToolFind.setOnClickListener {
            val query = toolsBinding.etWebToolFind.text?.toString()?.trim().orEmpty()
            if (query.isEmpty()) {
                session.webView.clearMatches()
            } else {
                session.webView.findAllAsync(query)
                dialog.dismiss()
            }
        }

        toolsBinding.rowWebAdBlock.setOnClickListener { toolsBinding.switchWebAdBlock.toggle() }
        toolsBinding.switchWebAdBlock.setOnCheckedChangeListener { _, checked ->
            session.profile = session.profile.copy(adBlockEnabled = checked)
            WebCloneStore.updateProfile(activity, session.profile)
        }

        toolsBinding.rowWebRtcShield.setOnClickListener { toolsBinding.switchWebRtcShield.toggle() }
        toolsBinding.switchWebRtcShield.setOnCheckedChangeListener { _, checked ->
            session.profile = session.profile.copy(webrtcShieldEnabled = checked)
            WebCloneStore.updateProfile(activity, session.profile)
        }

        toolsBinding.btnWebToolAutoRefresh.setOnClickListener {
            session.autoRefreshSeconds = when (session.autoRefreshSeconds) {
                0 -> 30
                30 -> 60
                60 -> 300
                else -> 0
            }
            session.autoRefreshRunnable?.let { handler.removeCallbacks(it) }
            session.autoRefreshRunnable = null
            if (session.autoRefreshSeconds > 0) {
                val r = object : Runnable {
                    override fun run() {
                        if (session.autoRefreshSeconds > 0 && !activity.isFinishing && !activity.isDestroyed) {
                            if (!VpnKillSwitchMonitor.shouldBlockTraffic(session.requireVpn, vpnActive)) {
                                session.webView.reload()
                            }
                            handler.postDelayed(this, session.autoRefreshSeconds * 1000L)
                        }
                    }
                }
                session.autoRefreshRunnable = r
                handler.postDelayed(r, session.autoRefreshSeconds * 1000L)
            }
            refreshAutoRefreshLabel()
        }

        toolsBinding.btnWebToolUaPreset.setOnClickListener {
            val labels = arrayOf(
                activity.getString(R.string.web_ua_default),
                "Windows Chrome (Desktop)",
                "macOS Safari (Desktop)",
                "iPhone Safari (Mobile)"
            )
            val values = arrayOf(
                "",
                WebClonePrivacyHelper.UA_WINDOWS_CHROME,
                WebClonePrivacyHelper.UA_MAC_SAFARI,
                WebClonePrivacyHelper.UA_IPHONE_SAFARI
            )
            val currentIdx = values.indexOf(session.profile.customUserAgent).coerceAtLeast(0)
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.web_ua_preset_button)
                .setSingleChoiceItems(labels, currentIdx) { picker, which ->
                    val chosenUa = values[which]
                    val nextDesktop = if (which > 0) (which == 1 || which == 2) else session.profile.desktopMode
                    session.profile = session.profile.copy(customUserAgent = chosenUa, desktopMode = nextDesktop)
                    WebCloneStore.updateProfile(activity, session.profile)
                    updateDesktopTint(nextDesktop)
                    applyUserAgent(session.webView, session.profile)
                    loadUrlWithMode(session, liveUrl)
                    picker.dismiss()
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        toolsBinding.btnWebToolDetails.setOnClickListener {
            dialog.dismiss()
            val p = session.profile
            val info = AppInfo(
                name = p.name,
                icon = WebCloneStore.buildWebIconDrawable(activity, p.domain, p.name),
                packageName = p.syntheticPackageName(),
                sourceDir = p.url,
                isXpModule = false,
                userId = p.userId,
                originalName = p.domain
            )
            CloneDetailsInspector.showDialog(activity, info)
        }

        dialog.show()
    }

    companion object {
        private val DESKTOP_EXTRA_HEADERS = mapOf(
            "Sec-CH-UA-Mobile" to "?0",
            "Sec-CH-UA-Platform" to "\"Windows\""
        )

        private const val DESKTOP_VIEWPORT_JS = """
            (function() {
                try {
                    var content = 'width=1280, initial-scale=0.35, minimum-scale=0.2, maximum-scale=5.0, user-scalable=yes';
                    function enforce() {
                        var head = document.head || document.getElementsByTagName('head')[0];
                        if (!head) return;
                        var metas = head.querySelectorAll('meta[name="viewport"]');
                        if (metas.length === 0) {
                            var m = document.createElement('meta');
                            m.name = 'viewport';
                            m.content = content;
                            head.appendChild(m);
                        } else {
                            for (var i = 0; i < metas.length; i++) {
                                if (metas[i].getAttribute('content') !== content) {
                                    metas[i].setAttribute('content', content);
                                }
                            }
                        }
                    }
                    enforce();
                    if (!window.__mcDesktopObserver && document.head) {
                        window.__mcDesktopObserver = new MutationObserver(enforce);
                        window.__mcDesktopObserver.observe(document.head, { childList: true, subtree: true, attributes: true });
                    }
                    window.dispatchEvent(new Event('resize'));
                } catch (e) {}
            })();
        """
    }
}
