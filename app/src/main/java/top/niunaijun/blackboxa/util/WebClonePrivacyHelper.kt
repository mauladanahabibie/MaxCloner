package top.niunaijun.blackboxa.util

import java.util.Locale

/**
 * Pure privacy and browser-power helpers for Website Clones:
 * - O(1) ad & tracker host blocking
 * - WebRTC local-IP leak shield JS
 * - Curated User-Agent / device fingerprint presets
 */
object WebClonePrivacyHelper {

    const val UA_WINDOWS_CHROME =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val UA_MAC_SAFARI =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Safari/605.1.15"
    const val UA_IPHONE_SAFARI =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1"

    private val BLOCKED_HOSTS = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "google-analytics.com",
        "googletagmanager.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "analytics.tiktok.com",
        "ads.tiktok.com",
        "taboola.com",
        "outbrain.com",
        "criteo.com",
        "adnxs.com",
        "popads.net",
        "mgid.com",
        "propellerads.com",
        "exoclick.com",
        "scorecardresearch.com",
        "hotjar.com",
        "mixpanel.com",
        "appsflyer.com",
        "branch.io",
        "adjust.com",
        "moatads.com",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "amazon-adsystem.com",
        "ads.yahoo.com",
        "adcolony.com"
    )

    fun shouldBlockAdOrTracker(host: String?): Boolean {
        val clean = host?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (clean.isEmpty()) return false
        if (clean in BLOCKED_HOSTS) return true
        var dot = clean.indexOf('.')
        while (dot >= 0 && dot + 1 < clean.length) {
            val parent = clean.substring(dot + 1)
            if (parent in BLOCKED_HOSTS) return true
            dot = clean.indexOf('.', dot + 1)
        }
        return false
    }

    const val WEBRTC_SHIELD_JS = """
        (function() {
            try {
                if (window.__mcWebRtcShielded) return;
                window.__mcWebRtcShielded = true;
                var noopRtc = function() {
                    throw new Error('WebRTC disabled by MaxCloner IP Leak Shield');
                };
                try { Object.defineProperty(window, 'RTCPeerConnection', { value: noopRtc, configurable: false }); } catch(e) {}
                try { Object.defineProperty(window, 'webkitRTCPeerConnection', { value: noopRtc, configurable: false }); } catch(e) {}
                try { Object.defineProperty(window, 'mozRTCPeerConnection', { value: noopRtc, configurable: false }); } catch(e) {}
            } catch (e) {}
        })();
    """
}
