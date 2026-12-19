package top.niunaijun.blackboxa.view.web

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Dialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Process
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.App
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.databinding.ActivityWebCloneBinding
import top.niunaijun.blackboxa.databinding.DialogWebToolsBinding
import top.niunaijun.blackboxa.util.ActiveTabsStore
import top.niunaijun.blackboxa.util.ApprovalDetector
import top.niunaijun.blackboxa.util.ApprovalStore
import top.niunaijun.blackboxa.util.BrowserTabBarHelper
import top.niunaijun.blackboxa.util.CloneDetailsInspector
import top.niunaijun.blackboxa.util.DetectedApproval
import top.niunaijun.blackboxa.util.CloneMetadataStore
import top.niunaijun.blackboxa.util.CloneProxyConfig
import top.niunaijun.blackboxa.util.NetworkIpChecker
import top.niunaijun.blackboxa.util.NetworkUiHelper
import top.niunaijun.blackboxa.util.SlotEmailStore
import top.niunaijun.blackboxa.util.UiPreferencesStore
import top.niunaijun.blackboxa.util.VpnAppIntegration
import top.niunaijun.blackboxa.util.VpnKillSwitchMonitor
import top.niunaijun.blackboxa.util.WebClonePrivacyHelper
import top.niunaijun.blackboxa.util.WebCloneProfile
import top.niunaijun.blackboxa.util.WebCloneStore
import top.niunaijun.blackboxa.view.base.BaseActivity
import top.niunaijun.blackboxa.view.vpn.KeepSlotAliveService

/**
 * Isolated multi-account website container.
 * Each concrete subclass W0..W19 runs in its own :web<k> process with an isolated
 * WebView data directory suffix ("web_slot_<k>"), preserving logins/cookies independently.
 */
open class WebCloneActivity : BaseActivity() {

    private lateinit var binding: ActivityWebCloneBinding
    private var profile: WebCloneProfile? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var desktopMode: Boolean = false
    @Volatile
    private var adBlockEnabled: Boolean = true
    @Volatile
    private var webrtcShieldEnabled: Boolean = true
    private var customUserAgent: String = ""
    private var autoRefreshSeconds: Int = 0
    private val autoRefreshHandler = Handler(Looper.getMainLooper())
    private val autoRefreshRunnable = object : Runnable {
        override fun run() {
            if (autoRefreshSeconds > 0 && !isFinishing && !isDestroyed) {
                if (!VpnKillSwitchMonitor.shouldBlockTraffic(requireVpnGuard, vpnCurrentlyActive)) {
                    binding.webView.reload()
                }
                autoRefreshHandler.postDelayed(this, autoRefreshSeconds * 1000L)
            }
        }
    }
    private var popupDialog: Dialog? = null
    @Volatile
    private var requireVpnGuard: Boolean = false
    @Volatile
    private var vpnCurrentlyActive: Boolean = false
    private var wasBlockedByKillSwitch: Boolean = false
    private var unregisterVpnListener: (() -> Unit)? = null
    private var pendingApproval: DetectedApproval? = null
    private val handledApprovalIds = mutableSetOf<String>()
    private val approvalHandler = Handler(Looper.getMainLooper())
    private val approvalRunnable = object : Runnable {
        override fun run() {
            pollApprovalCard()
            approvalHandler.postDelayed(this, APPROVAL_POLL_MS)
        }
    }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = filePathCallback ?: return@registerForActivityResult
            filePathCallback = null
            val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            cb.onReceiveValue(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebCloneBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupEdgeToEdge(topView = binding.webTopBar, bottomView = binding.webView)

        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)
        val loaded = profileId?.let { WebCloneStore.getProfileById(this, it) }
        if (loaded == null) {
            finish()
            return
        }
        val activeId = App.activeWebProfileId
        if (activeId != null && activeId != loaded.id) {
            // Process was recycled for another profile before OS terminated it; restart cleanly.
            flushCookiesSafely()
            finish()
            launch(applicationContext, loaded)
            Process.killProcess(Process.myPid())
            return
        }
        profile = loaded
        desktopMode = loaded.desktopMode
        adBlockEnabled = loaded.adBlockEnabled
        webrtcShieldEnabled = loaded.webrtcShieldEnabled
        customUserAgent = loaded.customUserAgent

        applyTaskLabel(loaded.name)
        applyPerCloneProxyIfConfigured(loaded)
        refreshVpnKillSwitchState(loaded)
        initTopBar(loaded)
        refreshTabBar(loaded)
        initKillSwitchOverlay()
        initApprovalPanel()
        initWebView(loaded)
        setupBackNavigation()

        unregisterVpnListener = VpnKillSwitchMonitor.registerLiveListener(this) { isActive ->
            vpnCurrentlyActive = isActive
            updateKillSwitchOverlay(autoReloadOnRecover = true)
        }

        if (!VpnKillSwitchMonitor.shouldBlockTraffic(requireVpnGuard, vpnCurrentlyActive)) {
            if (savedInstanceState == null) {
                loadUrlWithMode(loaded.url)
            } else {
                binding.webView.restoreState(savedInstanceState)
            }
        } else {
            updateKillSwitchOverlay(autoReloadOnRecover = false)
        }
    }

    override fun onResume() {
        super.onResume()
        approvalHandler.removeCallbacks(approvalRunnable)
        approvalHandler.postDelayed(approvalRunnable, 800L)
        profile?.let {
            refreshVpnKillSwitchState(it)
            refreshTabBar(it)
        }
        updateKillSwitchOverlay(autoReloadOnRecover = true)
    }

    private fun refreshTabBar(prof: WebCloneProfile) {
        val currentTabId = ActiveTabsStore.buildTabId(prof.userId, prof.syntheticPackageName())
        BrowserTabBarHelper.bindTabBar(
            activity = this,
            tabBarRoot = binding.browserTabBar.root,
            activeTabId = currentTabId,
            hideWhenEmpty = true
        )
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newId = intent?.getStringExtra(EXTRA_PROFILE_ID) ?: return
        val current = profile
        if (current == null || current.id != newId) {
            val reloaded = WebCloneStore.getProfileById(this, newId) ?: return
            flushCookiesSafely()
            finish()
            launch(applicationContext, reloaded)
            Process.killProcess(Process.myPid())
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.webView.saveState(outState)
    }

    override fun onPause() {
        if (!KeepSlotAliveService.isEnabled(this)) {
            approvalHandler.removeCallbacks(approvalRunnable)
        }
        super.onPause()
        flushCookiesSafely()
    }

    override fun onStop() {
        super.onStop()
        flushCookiesSafely()
    }

    override fun onDestroy() {
        approvalHandler.removeCallbacks(approvalRunnable)
        autoRefreshHandler.removeCallbacks(autoRefreshRunnable)
        unregisterVpnListener?.invoke()
        unregisterVpnListener = null
        flushCookiesSafely()
        popupDialog?.dismiss()
        popupDialog = null
        runCatching { binding.webView.destroy() }
        super.onDestroy()
    }

    private fun refreshVpnKillSwitchState(prof: WebCloneProfile) {
        val pkg = prof.syntheticPackageName()
        requireVpnGuard = CloneMetadataStore.readMirrorRequireVpn(filesDir, prof.userId, pkg) ||
            CloneMetadataStore.isRequireVpn(this, prof.userId, pkg)
        vpnCurrentlyActive = NetworkIpChecker.isVpnActive(this)
    }

    private fun initKillSwitchOverlay() {
        binding.btnKillSwitchOpenVpn.setOnClickListener {
            val current = profile
            val preferred = current?.let {
                CloneMetadataStore.getLinkedVpnPackage(this, it.userId, it.syntheticPackageName())
            } ?: UiPreferencesStore.getDefaultVpnPackage(this)
                ?: VpnAppIntegration.discoverInstalledVpnApps(this).firstOrNull()?.packageName
            if (preferred == null || !VpnAppIntegration.launchVpnApp(this, preferred)) {
                VpnAppIntegration.openSystemVpnSettings(this)
            }
        }
        binding.btnKillSwitchRetry.setOnClickListener {
            profile?.let { refreshVpnKillSwitchState(it) }
            if (VpnKillSwitchMonitor.shouldBlockTraffic(requireVpnGuard, vpnCurrentlyActive)) {
                Toast.makeText(this, R.string.vpn_killswitch_still_off, Toast.LENGTH_SHORT).show()
            } else {
                updateKillSwitchOverlay(autoReloadOnRecover = true)
            }
        }
    }

    private fun updateKillSwitchOverlay(autoReloadOnRecover: Boolean) {
        val shouldBlock = VpnKillSwitchMonitor.shouldBlockTraffic(requireVpnGuard, vpnCurrentlyActive)
        if (shouldBlock) {
            wasBlockedByKillSwitch = true
            runCatching { binding.webView.stopLoading() }
            binding.vpnKillSwitchOverlay.visibility = View.VISIBLE
        } else {
            val recovering = wasBlockedByKillSwitch
            wasBlockedByKillSwitch = false
            binding.vpnKillSwitchOverlay.visibility = View.GONE
            if (recovering && autoReloadOnRecover) {
                val targetUrl = binding.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                    ?: profile?.url
                if (!targetUrl.isNullOrBlank()) {
                    loadUrlWithMode(targetUrl)
                }
            }
        }
    }


    private fun initApprovalPanel() {
        binding.btnApprovalApprove.setOnClickListener {
            pendingApproval?.let { actOnApproval(it, approve = true) }
        }
        binding.btnApprovalDeny.setOnClickListener {
            pendingApproval?.let { actOnApproval(it, approve = false) }
        }
    }

    private fun isMuseHost(): Boolean {
        val host = runCatching { Uri.parse(binding.webView.url ?: "").host }.getOrNull()
            ?: return false
        return host == "muse.ai" || host.endsWith(".muse.ai")
    }

    private fun pollApprovalCard() {
        if (isFinishing || isDestroyed) return
        if (!ApprovalStore.isPanelEnabled(this)) {
            hideApprovalPanel()
            return
        }
        if (!isMuseHost()) return
        binding.webView.evaluateJavascript(ApprovalDetector.detectScript()) { raw ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val detected = ApprovalDetector.parse(raw)
            if (detected == null) {
                if (pendingApproval != null) hideApprovalPanel()
                return@evaluateJavascript
            }
            if (detected.id in handledApprovalIds) return@evaluateJavascript
            if (ApprovalStore.shouldAutoApprove(this, detected.type, detected.body)) {
                handledApprovalIds.add(detected.id)
                clickApproval(detected, approve = true)
                Toast.makeText(
                    this,
                    getString(
                        R.string.approval_auto_approved,
                        detected.type.id,
                        profile?.name ?: ""
                    ),
                    Toast.LENGTH_SHORT
                ).show()
                hideApprovalPanel()
                return@evaluateJavascript
            }
            if (pendingApproval?.id != detected.id) {
                pendingApproval = detected
                showApprovalPanel(detected)
                notifyApproval(detected)
            }
        }
    }

    private fun showApprovalPanel(detected: DetectedApproval) {
        binding.tvApprovalTitle.text =
            getString(R.string.approval_card_title, detected.type.id)
        binding.tvApprovalBody.text = detected.body
        binding.approvalPanel.visibility = View.VISIBLE
    }

    private fun hideApprovalPanel() {
        pendingApproval = null
        binding.approvalPanel.visibility = View.GONE
    }

    private fun actOnApproval(detected: DetectedApproval, approve: Boolean) {
        handledApprovalIds.add(detected.id)
        clickApproval(detected, approve)
        hideApprovalPanel()
    }

    private fun clickApproval(detected: DetectedApproval, approve: Boolean) {
        ApprovalDetector.triggerApproveClick(binding.webView, detected, approve)
    }

    private fun notifyApproval(detected: DetectedApproval) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                nm.getNotificationChannel(APPROVAL_CHANNEL_ID) == null
            ) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        APPROVAL_CHANNEL_ID,
                        getString(R.string.approval_channel_name),
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
            val intent = Intent(this, this::class.java).apply {
                profile?.let { putExtra(EXTRA_PROFILE_ID, it.id) }
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pending = PendingIntent.getActivity(
                this, detected.id.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(this, APPROVAL_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_vpn_key)
                .setContentTitle(
                    getString(R.string.approval_notification_title, profile?.name ?: "")
                )
                .setContentText(detected.title)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detected.body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            nm.notify(detected.id.hashCode(), notification)
        }
    }

    private fun flushCookiesSafely() {
        runCatching { CookieManager.getInstance().flush() }
    }

    @Suppress("DEPRECATION")
    private fun applyTaskLabel(label: String) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                setTaskDescription(ActivityManager.TaskDescription(label))
            }
        }
    }

    private fun applyPerCloneProxyIfConfigured(prof: WebCloneProfile) {
        val config = CloneMetadataStore.readMirrorProxyConfig(
            filesDir,
            prof.userId,
            prof.syntheticPackageName()
        )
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
                Log.w(TAG, "Web proxy connectFailed: ${ioe?.message}")
            }
        })
    }

    private fun initTopBar(prof: WebCloneProfile) {
        binding.tvWebTitle.text = prof.name
        binding.tvWebUrl.text = prof.domain
        updateDesktopTint()

        val openTools = View.OnClickListener {
            showWebToolsDialog()
        }
        binding.tvWebTitle.setOnClickListener(openTools)
        binding.tvWebUrl.setOnClickListener(openTools)

        binding.btnWebBack.setOnClickListener {
            flushCookiesSafely()
            finish()
        }
        binding.btnWebReload.setOnClickListener {
            val currentUrl = binding.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                ?: profile?.url
            if (!currentUrl.isNullOrBlank()) {
                loadUrlWithMode(currentUrl)
            } else {
                binding.webView.reload()
            }
        }
        binding.btnWebDesktop.setOnClickListener {
            desktopMode = !desktopMode
            profile?.let { current ->
                val updated = current.copy(desktopMode = desktopMode)
                profile = updated
                WebCloneStore.updateProfile(this, updated)
            }
            updateDesktopTint()
            applyUserAgent(binding.webView, desktopMode)
            val currentUrl = binding.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                ?: profile?.url
            if (!currentUrl.isNullOrBlank()) {
                loadUrlWithMode(currentUrl)
            } else {
                binding.webView.reload()
            }
            Toast.makeText(
                this,
                if (desktopMode) R.string.web_desktop_mode_on else R.string.web_desktop_mode_off,
                Toast.LENGTH_SHORT
            ).show()
        }
        binding.btnWebNetwork.setOnClickListener {
            val current = profile ?: return@setOnClickListener
            val info = AppInfo(
                name = current.name,
                icon = WebCloneStore.buildWebIconDrawable(this, current.domain, current.name),
                packageName = current.syntheticPackageName(),
                sourceDir = current.url,
                isXpModule = false,
                userId = current.userId,
                originalName = current.domain
            )
            NetworkUiHelper.showCloneNetworkDialog(this, info) {
                refreshVpnKillSwitchState(current)
                updateKillSwitchOverlay(autoReloadOnRecover = true)
            }
        }
    }

    private fun updateDesktopTint() {
        val tint = ContextCompat.getColor(
            this,
            if (desktopMode) R.color.mc_primary else R.color.mc_text_secondary
        )
        ImageViewCompat.setImageTintList(binding.btnWebDesktop, ColorStateList.valueOf(tint))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebView(prof: WebCloneProfile) {
        val webView = binding.webView
        configureWebSettings(webView, desktopMode)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (VpnKillSwitchMonitor.shouldBlockTraffic(requireVpnGuard, vpnCurrentlyActive)) {
                    runOnUiThread { updateKillSwitchOverlay(autoReloadOnRecover = false) }
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                if (adBlockEnabled && WebClonePrivacyHelper.shouldBlockAdOrTracker(request?.url?.host)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                if (VpnKillSwitchMonitor.shouldBlockTraffic(requireVpnGuard, vpnCurrentlyActive)) {
                    updateKillSwitchOverlay(autoReloadOnRecover = false)
                    return true
                }
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "blob") {
                    return false
                }
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (view != null) {
                    if (webrtcShieldEnabled) {
                        view.evaluateJavascript(WebClonePrivacyHelper.WEBRTC_SHIELD_JS, null)
                    }
                    if (desktopMode) {
                        injectDesktopViewport(view)
                    }
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (view != null) {
                    if (webrtcShieldEnabled) {
                        view.evaluateJavascript(WebClonePrivacyHelper.WEBRTC_SHIELD_JS, null)
                    }
                    if (desktopMode) {
                        injectDesktopViewport(view)
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrBlank()) {
                    binding.tvWebUrl.text = WebCloneStore.extractDomain(url)
                }
                if (view != null) {
                    if (webrtcShieldEnabled) {
                        view.evaluateJavascript(WebClonePrivacyHelper.WEBRTC_SHIELD_JS, null)
                    }
                    if (desktopMode) {
                        injectDesktopViewport(view)
                    }
                    autofillSlotEmail(view, url)
                }
                // Commit login cookies to disk immediately so sessions never auto-logout.
                flushCookiesSafely()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.webProgressBar.progress = newProgress
                binding.webProgressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                val intent = runCatching { fileChooserParams?.createIntent() }.getOrNull()
                    ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                return runCatching {
                    fileChooserLauncher.launch(intent)
                    true
                }.getOrElse {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = null
                    false
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val popupWeb = WebView(this@WebCloneActivity)
                configureWebSettings(popupWeb, desktopMode)
                val dlg = Dialog(this@WebCloneActivity, android.R.style.Theme_DeviceDefault_NoActionBar).apply {
                    setContentView(popupWeb)
                    setOnDismissListener {
                        flushCookiesSafely()
                        runCatching { popupWeb.destroy() }
                    }
                }
                popupWeb.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView?, url: String?) {
                        flushCookiesSafely()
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
                    val cookie = CookieManager.getInstance().getCookie(url)
                    if (!cookie.isNullOrEmpty()) addRequestHeader("Cookie", cookie)
                    setTitle(fileName)
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                }
                val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                dm.enqueue(req)
                Toast.makeText(this, getString(R.string.web_downloading, fileName), Toast.LENGTH_SHORT).show()
            }.onFailure {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebSettings(webView: WebView, desktop: Boolean) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptThirdPartyCookies(webView, true)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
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
        applyUserAgent(webView, desktop)
    }

    private fun loadUrlWithMode(rawUrl: String) {
        if (desktopMode) {
            val targetUrl = WebCloneStore.rewriteUrlForDesktopMode(rawUrl)
            binding.webView.loadUrl(targetUrl, DESKTOP_EXTRA_HEADERS)
        } else {
            binding.webView.loadUrl(rawUrl)
        }
    }

    private fun showWebToolsDialog() {
        val current = profile ?: return
        val toolsBinding = DialogWebToolsBinding.inflate(layoutInflater)
        val liveUrl = binding.webView.url?.takeIf { it.isNotBlank() && it != "about:blank" } ?: current.url
        toolsBinding.etWebToolUrl.setText(liveUrl)
        toolsBinding.switchWebAdBlock.isChecked = adBlockEnabled
        toolsBinding.switchWebRtcShield.isChecked = webrtcShieldEnabled

        fun refreshAutoRefreshLabel() {
            toolsBinding.btnWebToolAutoRefresh.text = when (autoRefreshSeconds) {
                30 -> getString(R.string.web_auto_refresh_active, "30s")
                60 -> getString(R.string.web_auto_refresh_active, "1m")
                300 -> getString(R.string.web_auto_refresh_active, "5m")
                else -> getString(R.string.web_auto_refresh_off)
            }
        }
        refreshAutoRefreshLabel()

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(current.name)
            .setView(toolsBinding.root)
            .setPositiveButton(R.string.done, null)
            .create()

        toolsBinding.btnWebToolGo.setOnClickListener {
            val typed = toolsBinding.etWebToolUrl.text?.toString()?.trim().orEmpty()
            val normalized = WebCloneStore.normalizeUrl(typed)
            if (normalized.isNotBlank()) {
                loadUrlWithMode(normalized)
                dialog.dismiss()
            }
        }

        toolsBinding.btnWebToolCopyUrl.setOnClickListener {
            val urlToCopy = toolsBinding.etWebToolUrl.text?.toString()?.trim().orEmpty().ifBlank { liveUrl }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("url", urlToCopy))
            Toast.makeText(this, R.string.web_url_copied, Toast.LENGTH_SHORT).show()
        }

        toolsBinding.btnWebToolFind.setOnClickListener {
            val query = toolsBinding.etWebToolFind.text?.toString()?.trim().orEmpty()
            if (query.isEmpty()) {
                binding.webView.clearMatches()
            } else {
                binding.webView.findAllAsync(query)
                dialog.dismiss()
            }
        }

        toolsBinding.rowWebAdBlock.setOnClickListener { toolsBinding.switchWebAdBlock.toggle() }
        toolsBinding.switchWebAdBlock.setOnCheckedChangeListener { _, checked ->
            adBlockEnabled = checked
            profile?.let { p ->
                val updated = p.copy(adBlockEnabled = checked)
                profile = updated
                WebCloneStore.updateProfile(this, updated)
            }
        }

        toolsBinding.rowWebRtcShield.setOnClickListener { toolsBinding.switchWebRtcShield.toggle() }
        toolsBinding.switchWebRtcShield.setOnCheckedChangeListener { _, checked ->
            webrtcShieldEnabled = checked
            profile?.let { p ->
                val updated = p.copy(webrtcShieldEnabled = checked)
                profile = updated
                WebCloneStore.updateProfile(this, updated)
            }
        }

        toolsBinding.btnWebToolAutoRefresh.setOnClickListener {
            autoRefreshSeconds = when (autoRefreshSeconds) {
                0 -> 30
                30 -> 60
                60 -> 300
                else -> 0
            }
            autoRefreshHandler.removeCallbacks(autoRefreshRunnable)
            if (autoRefreshSeconds > 0) {
                autoRefreshHandler.postDelayed(autoRefreshRunnable, autoRefreshSeconds * 1000L)
            }
            refreshAutoRefreshLabel()
        }

        toolsBinding.btnWebToolUaPreset.setOnClickListener {
            val labels = arrayOf(
                getString(R.string.web_ua_default),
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
            val currentIdx = values.indexOf(customUserAgent).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.web_ua_preset_button)
                .setSingleChoiceItems(labels, currentIdx) { picker, which ->
                    customUserAgent = values[which]
                    val isDesktopUa = which == 1 || which == 2
                    if (which > 0) {
                        desktopMode = isDesktopUa
                    }
                    profile?.let { p ->
                        val updated = p.copy(customUserAgent = customUserAgent, desktopMode = desktopMode)
                        profile = updated
                        WebCloneStore.updateProfile(this, updated)
                    }
                    updateDesktopTint()
                    applyUserAgent(binding.webView, desktopMode)
                    loadUrlWithMode(liveUrl)
                    picker.dismiss()
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        toolsBinding.btnWebToolSlotEmail.setOnClickListener {
            dialog.dismiss()
            showSlotEmailDialog(current)
        }

        toolsBinding.btnWebToolDetails.setOnClickListener {
            dialog.dismiss()
            val info = AppInfo(
                name = current.name,
                icon = WebCloneStore.buildWebIconDrawable(this, current.domain, current.name),
                packageName = current.syntheticPackageName(),
                sourceDir = current.url,
                isXpModule = false,
                userId = current.userId,
                originalName = current.domain
            )
            CloneDetailsInspector.showDialog(this, info)
        }

        dialog.show()
    }

    /** Fill-only email autofill on Muse login pages. Never touches passwords. */
    private fun autofillSlotEmail(view: WebView, url: String?) {
        val prof = profile ?: return
        val host = url?.let { runCatching { Uri.parse(it).host }.getOrNull() } ?: return
        if (!host.contains("muse.ai") && !host.contains("anthropic.com")) return
        val email = SlotEmailStore.emailFor(this, prof.id)
        if (email.isBlank()) return
        // Login form may render after page finish (SPA), retry a few times.
        val script = SlotEmailStore.autofillScript(email)
        view.evaluateJavascript(script, null)
        view.postDelayed({ runCatching { view.evaluateJavascript(script, null) } }, 1500L)
        view.postDelayed({ runCatching { view.evaluateJavascript(script, null) } }, 3500L)
    }

    private fun showSlotEmailDialog(current: WebCloneProfile) {
        val input = android.widget.EditText(this).apply {
            hint = "email@contoh.com"
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(SlotEmailStore.emailFor(this@WebCloneActivity, current.id))
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.slot_email_title)
            .setView(container)
            .setPositiveButton(R.string.done) { _, _ ->
                SlotEmailStore.setEmail(this, current.id, input.text.toString())
                Toast.makeText(this, R.string.slot_email_saved, Toast.LENGTH_SHORT).show()
                autofillSlotEmail(binding.webView, binding.webView.url)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun applyUserAgent(webView: WebView, desktop: Boolean) {
        val defaultUa = WebSettings.getDefaultUserAgent(this)
        webView.settings.userAgentString = when {
            customUserAgent.isNotBlank() -> customUserAgent
            desktop -> DESKTOP_USER_AGENT
            else -> defaultUa.replace("; wv", "")
        }
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
        webView.settings.setSupportZoom(true)
        // Zoom out to fit full 1280px desktop layout on phone screen; reset to natural scale in mobile mode.
        webView.setInitialScale(if (desktop) 1 else 0)
    }

    private fun injectDesktopViewport(webView: WebView) {
        webView.evaluateJavascript(DESKTOP_VIEWPORT_JS, null)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    flushCookiesSafely()
                    finish()
                }
            }
        })
    }

    class W0 : WebCloneActivity()
    class W1 : WebCloneActivity()
    class W2 : WebCloneActivity()
    class W3 : WebCloneActivity()
    class W4 : WebCloneActivity()
    class W5 : WebCloneActivity()
    class W6 : WebCloneActivity()
    class W7 : WebCloneActivity()
    class W8 : WebCloneActivity()
    class W9 : WebCloneActivity()
    class W10 : WebCloneActivity()
    class W11 : WebCloneActivity()
    class W12 : WebCloneActivity()
    class W13 : WebCloneActivity()
    class W14 : WebCloneActivity()
    class W15 : WebCloneActivity()
    class W16 : WebCloneActivity()
    class W17 : WebCloneActivity()
    class W18 : WebCloneActivity()
    class W19 : WebCloneActivity()

    companion object {
        private const val TAG = "WebCloneActivity"
        private const val APPROVAL_POLL_MS = 3000L
        private const val APPROVAL_CHANNEL_ID = "maxcloner_approval"
        const val EXTRA_PROFILE_ID = "web_profile_id"
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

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

        private val SLOT_CLASSES: Array<Class<out WebCloneActivity>> = arrayOf(
            W0::class.java, W1::class.java, W2::class.java, W3::class.java, W4::class.java,
            W5::class.java, W6::class.java, W7::class.java, W8::class.java, W9::class.java,
            W10::class.java, W11::class.java, W12::class.java, W13::class.java, W14::class.java,
            W15::class.java, W16::class.java, W17::class.java, W18::class.java, W19::class.java
        )

        fun slotClass(slotIndex: Int): Class<out WebCloneActivity> =
            SLOT_CLASSES[slotIndex.coerceIn(0, SLOT_CLASSES.lastIndex)]

        // Opening a web clone must be instant: the system activity transition
        // (~300ms slide/fade) made every tab open feel laggy. All callers get
        // no animation unless they explicitly opt back in.
        fun launch(context: Context, profile: WebCloneProfile, noAnimation: Boolean = true) {
            val decision = WebCloneStore.assignProcessSlot(context, profile.id)
            val intent = Intent(context, slotClass(decision.slotIndex)).apply {
                putExtra(EXTRA_PROFILE_ID, profile.id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (noAnimation) {
                    addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
            }
            context.startActivity(intent)
        }
    }
}
