package top.niunaijun.blackboxa.view.web

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.databinding.ActivityOauthBridgeBinding
import top.niunaijun.blackboxa.util.CloneMetadataStore
import top.niunaijun.blackboxa.util.inflate
import top.niunaijun.blackboxa.view.base.BaseActivity

/**
 * In-app OAuth / Custom-Tab bridge for cloned apps.
 *
 * When a cloned app opens a third-party sign-in flow (Google, Discord, GitHub, X, etc.),
 * host Chrome cannot redirect custom schemes / App Links back into MaxCloner's virtualized
 * clone because the clone is not registered as a separate APK in host PackageManager.
 *
 * This bridge runs the OAuth flow with per-clone isolated cookies and immediately dispatches
 * any custom-scheme or app-link redirect straight back into the exact source clone & Space.
 */
class OAuthBridgeActivity : BaseActivity() {

    private val binding: ActivityOauthBridgeBinding by inflate()
    private var initialUrl: String = ""
    private var sourcePkg: String = ""
    private var targetUserId: Int = 0
    private var cloneDisplayName: String = ""
    private var popupDialog: Dialog? = null
    private var cookieManager: CookieManager? = null
    private var dispatchedRedirect = false

    companion object {
        private const val TAG = "OAuthBridgeActivity"
        const val EXTRA_URL = "mc_oauth_url"
        const val EXTRA_SOURCE_PKG = "mc_oauth_source_pkg"
        const val EXTRA_USER_ID = "mc_oauth_user_id"
        const val EXTRA_ISOLATED = "mc_oauth_isolated"

        private const val CHROME_MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.200 Mobile Safari/537.36"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(topView = binding.oauthTopBar)

        initialUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        sourcePkg = intent.getStringExtra(EXTRA_SOURCE_PKG).orEmpty()
        targetUserId = intent.getIntExtra(EXTRA_USER_ID, 0)

        if (initialUrl.isBlank()) {
            finish()
            return
        }

        cloneDisplayName = resolveCloneName(sourcePkg, targetUserId)
        val spaceName = AppManager.getSpaceDisplayName(targetUserId)
        binding.tvOAuthTitle.text = "$cloneDisplayName · $spaceName"
        binding.tvOAuthHost.text = Uri.parse(initialUrl).host ?: initialUrl

        binding.btnOAuthClose.setOnClickListener { finish() }
        binding.btnOAuthReload.setOnClickListener { binding.oauthWebView.reload() }
        binding.btnOAuthExternal.setOnClickListener {
            val current = binding.oauthWebView.url?.takeIf { it.startsWith("http") } ?: initialUrl
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            finish()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.oauthWebView.canGoBack()) {
                    binding.oauthWebView.goBack()
                } else {
                    finish()
                }
            }
        })

        configureWebView(binding.oauthWebView)
        binding.oauthWebView.loadUrl(initialUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(webView: WebView) {
        // Isolate OAuth cookies per clone & Space, or share one session across clones
        val isolated = intent.getBooleanExtra(EXTRA_ISOLATED, true)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            val profileKey = if (isolated && sourcePkg.isNotBlank()) {
                "oauth_u${targetUserId}_${sourcePkg.replace('.', '_')}"
            } else {
                "oauth_shared_host"
            }
            runCatching {
                WebViewCompat.setProfile(webView, profileKey)
                cookieManager = WebViewCompat.getProfile(webView).cookieManager
            }.onFailure {
                Log.w(TAG, "Falling back to default CookieManager: ${it.message}")
            }
        }
        val cm = cookieManager ?: CookieManager.getInstance().also { cookieManager = it }
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = CHROME_MOBILE_UA
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.oauthProgress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                binding.oauthProgress.progress = newProgress
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val popupWebView = WebView(this@OAuthBridgeActivity).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                configureWebView(popupWebView)
                popupWebView.webChromeClient = object : WebChromeClient() {
                    override fun onCloseWindow(window: WebView?) {
                        popupDialog?.dismiss()
                        popupDialog = null
                    }
                }
                popupDialog?.dismiss()
                popupDialog = Dialog(this@OAuthBridgeActivity, android.R.style.Theme_DeviceDefault_Light_NoActionBar).apply {
                    setContentView(popupWebView)
                    setOnDismissListener {
                        runCatching { popupWebView.destroy() }
                    }
                    show()
                }
                transport.webView = popupWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrBlank()) {
                    val parsed = runCatching { Uri.parse(url) }.getOrNull()
                    binding.tvOAuthHost.text = parsed?.host ?: url
                    if (parsed != null && url != initialUrl && tryDispatchAppLink(parsed)) {
                        view?.stopLoading()
                    }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                return handleNavigation(view, uri)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val uri = url?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return false
                return handleNavigation(view, uri)
            }
        }
    }

    private fun handleNavigation(view: WebView?, uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val urlStr = uri.toString()

        // 1. Custom URL scheme or intent:// redirect (e.g. muse://..., com.googleusercontent.apps.xxx:/oauth2redirect)
        if (scheme != "http" && scheme != "https" && scheme != "about" && scheme != "javascript") {
            if (dispatchRedirectToVirtualClone(uri)) {
                return true
            }
            if (scheme == "intent") {
                val fallback = runCatching {
                    Intent.parseUri(urlStr, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
                }.getOrNull()
                if (!fallback.isNullOrBlank()) {
                    view?.loadUrl(fallback)
                    return true
                }
            }
            // Fallback to host OS only if no virtual app handles it
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return true
        }

        // 2. HTTPS App Link / Universal Link redirect back into the source clone
        if (urlStr != initialUrl && tryDispatchAppLink(uri)) {
            return true
        }

        return false
    }

    private fun tryDispatchAppLink(uri: Uri): Boolean {
        if (sourcePkg.isBlank()) return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return false
        val appLinkIntent = Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(sourcePkg)
        val resolved = runCatching {
            BlackBoxCore.getBPackageManager().resolveActivity(
                appLinkIntent,
                PackageManager.GET_ACTIVITIES,
                null,
                targetUserId
            )
        }.getOrNull()
        if (resolved?.activityInfo != null && resolved.activityInfo.packageName == sourcePkg) {
            return launchVirtualIntent(appLinkIntent, resolved.activityInfo.packageName, resolved.activityInfo.name)
        }
        return false
    }

    private fun dispatchRedirectToVirtualClone(uri: Uri): Boolean {
        val urlStr = uri.toString()
        val baseIntent = if (uri.scheme.equals("intent", ignoreCase = true)) {
            runCatching { Intent.parseUri(urlStr, Intent.URI_INTENT_SCHEME) }.getOrNull()
                ?: Intent(Intent.ACTION_VIEW, uri)
        } else {
            Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        }

        // Try resolving with explicit sourcePkg first so the exact clone that started OAuth gets the callback
        if (sourcePkg.isNotBlank()) {
            val scoped = Intent(baseIntent).setPackage(sourcePkg).setComponent(null)
            val scopedRi = runCatching {
                BlackBoxCore.getBPackageManager().resolveActivity(
                    scoped,
                    PackageManager.GET_ACTIVITIES,
                    null,
                    targetUserId
                )
            }.getOrNull()
            if (scopedRi?.activityInfo != null) {
                return launchVirtualIntent(scoped, scopedRi.activityInfo.packageName, scopedRi.activityInfo.name)
            }
        }

        // Fallback: resolve across any cloned app installed in the same Space
        val anyRi = runCatching {
            BlackBoxCore.getBPackageManager().resolveActivity(
                baseIntent,
                PackageManager.GET_ACTIVITIES,
                null,
                targetUserId
            )
        }.getOrNull()
        if (anyRi?.activityInfo != null) {
            return launchVirtualIntent(baseIntent, anyRi.activityInfo.packageName, anyRi.activityInfo.name)
        }

        return false
    }

    private fun launchVirtualIntent(intent: Intent, pkg: String, className: String): Boolean {
        if (dispatchedRedirect) return true
        dispatchedRedirect = true
        return try {
            runCatching { cookieManager?.flush() }
            intent.component = ComponentName(pkg, className)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            BlackBoxCore.getBActivityManager().startActivity(intent, targetUserId)
            Toast.makeText(
                this,
                getString(R.string.oauth_redirected_to_clone, cloneDisplayName, AppManager.getSpaceDisplayName(targetUserId)),
                Toast.LENGTH_SHORT
            ).show()
            popupDialog?.dismiss()
            popupDialog = null
            finish()
            true
        } catch (e: Exception) {
            dispatchedRedirect = false
            Log.e(TAG, "Failed to dispatch OAuth redirect to $pkg (u$targetUserId): ${e.message}", e)
            false
        }
    }

    private fun resolveCloneName(pkg: String, userId: Int): String {
        if (pkg.isBlank()) return getString(R.string.app_name)
        val original = runCatching {
            val ai = BlackBoxCore.getBPackageManager().getApplicationInfo(pkg, 0, userId)
                ?: packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)
        return CloneMetadataStore.resolveDisplayName(this, userId, pkg, original)
    }

    override fun onPause() {
        super.onPause()
        runCatching { cookieManager?.flush() }
    }

    override fun onDestroy() {
        popupDialog?.dismiss()
        popupDialog = null
        runCatching { cookieManager?.flush() }
        runCatching { binding.oauthWebView.destroy() }
        super.onDestroy()
    }
}
