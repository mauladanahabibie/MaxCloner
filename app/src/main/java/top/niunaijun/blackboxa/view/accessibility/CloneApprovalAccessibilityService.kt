package top.niunaijun.blackboxa.view.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.util.ApprovalStore
import top.niunaijun.blackboxa.util.ApprovalType

/**
 * Optional Auto Approve for cloned apps.
 *
 * Cloned apps run inside MaxCloner's own package (com.maxcloner.app), so this
 * service is restricted twice: the service config declares packageNames for
 * our package only, and every event/window is re-checked here. Windows from
 * any other app are ignored entirely and never read.
 *
 * All window tree traversal runs on a single background executor with bounded
 * depth/node limits and zero parent-IPC walks so the host Main Thread never ANRs.
 */
class CloneApprovalAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "CloneApprovalScanner").apply { isDaemon = true }
    }
    private val scanScheduled = AtomicBoolean(false)
    private val isScanning = AtomicBoolean(false)
    @Volatile private var lastClickAt = 0L
    private val handledSignatures = HashMap<String, Long>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        ensureChannel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        // Hard package filter: cloned apps share our package; ignore the rest.
        if (event.packageName?.toString() != packageName) return
        if (!ApprovalStore.hasAnyAutoApproveEnabled(this)) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            scheduleScan()
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { scanExecutor.shutdownNow() }
        super.onDestroy()
    }

    private fun scheduleScan() {
        if (!scanScheduled.compareAndSet(false, true)) return
        mainHandler.postDelayed({
            scanScheduled.set(false)
            if (isScanning.compareAndSet(false, true)) {
                runCatching {
                    scanExecutor.execute {
                        try {
                            scanWindowOffMainThread()
                        } finally {
                            isScanning.set(false)
                        }
                    }
                }.onFailure {
                    isScanning.set(false)
                }
            }
        }, SCAN_DEBOUNCE_MS)
    }

    private fun scanWindowOffMainThread() {
        if (!ApprovalStore.hasAnyAutoApproveEnabled(this)) return
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        try {
            if (root.packageName?.toString() != packageName) return

            val texts = ArrayList<String>(24)
            var allowNode: AccessibilityNodeInfo? = null
            var denyFound = false
            val visited = IntArray(1)

            collect(
                node = root,
                depth = 0,
                ancestorClickable = false,
                visited = visited,
                texts = texts
            ) { node, label ->
                when {
                    isAllowLabel(label) && allowNode == null ->
                        allowNode = AccessibilityNodeInfo.obtain(node)
                    isDenyLabel(label) -> denyFound = true
                }
            }

            val allow = allowNode ?: return
            if (!denyFound) {
                allow.recycle()
                return
            }

            // Classify from the card text with button labels stripped, so a
            // card with no recognisable context stays UNKNOWN (default OFF).
            val contextText = texts
                .filterNot { isAllowLabel(it) || isDenyLabel(it) }
                .joinToString(" ")
            val type = ApprovalStore.classify(contextText)

            val signature = (type.id + "|" + contextText.take(300)).hashCode().toString()
            val now = System.currentTimeMillis()
            val lastHandled = handledSignatures[signature] ?: 0L
            if (now - lastHandled < SIGNATURE_COOLDOWN_MS) {
                allow.recycle()
                return
            }
            handledSignatures[signature] = now
            if (handledSignatures.size > 64) {
                handledSignatures.entries.removeAll { now - it.value > SIGNATURE_COOLDOWN_MS }
            }

            if (ApprovalStore.shouldAutoApprove(this, type, contextText)) {
                if (now - lastClickAt < CLICK_COOLDOWN_MS) {
                    allow.recycle()
                    return
                }
                if (clickNodeOrAncestor(allow)) {
                    lastClickAt = now
                    mainHandler.post {
                        Toast.makeText(
                            applicationContext,
                            getString(R.string.approval_auto_approved_clone, type.id),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } else {
                notifyApprovalNeeded(type)
            }
            allow.recycle()
        } catch (_: Throwable) {
            // Window closed or recycled mid-scan; ignore safely.
        } finally {
            runCatching { root.recycle() }
        }
    }

    /**
     * Bounded top-down walk collecting visible text and clickable labelled nodes.
     * Tracks clickable ancestors top-down to avoid any per-node parent() Binder IPC.
     */
    private fun collect(
        node: AccessibilityNodeInfo,
        depth: Int,
        ancestorClickable: Boolean,
        visited: IntArray,
        texts: MutableList<String>,
        onClickable: (AccessibilityNodeInfo, String) -> Unit
    ) {
        if (depth > MAX_DEPTH || visited[0] >= MAX_NODES) return
        visited[0]++

        val clickableHere = ancestorClickable || (node.isClickable && node.isEnabled)
        val label = (node.text?.toString() ?: node.contentDescription?.toString())
            ?.trim().orEmpty()
        if (label.isNotEmpty()) {
            texts.add(label)
            if (clickableHere) {
                onClickable(node, label)
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            if (visited[0] >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            try {
                collect(child, depth + 1, clickableHere, visited, texts, onClickable)
            } finally {
                child.recycle()
            }
        }
    }

    private fun clickNodeOrAncestor(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable && current.isEnabled) {
                val clicked = current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                current.recycle()
                return clicked
            }
            val parent = current.parent
            current.recycle()
            current = parent
            depth++
        }
        current?.recycle()
        return false
    }

    private fun isAllowLabel(label: String): Boolean =
        label.trim().lowercase() in ALLOW_LABELS

    private fun isDenyLabel(label: String): Boolean =
        label.trim().lowercase() in DENY_LABELS

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.approval_channel_name),
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
        }
    }

    private fun notifyApprovalNeeded(type: ApprovalType) {
        ensureChannel()
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(getString(R.string.approval_notification_clone_title))
            .setContentText(getString(R.string.approval_notification_clone_text, type.id))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted; the card is still on screen.
        }
    }

    companion object {
        private const val CHANNEL_ID = "approval_requests"
        private const val NOTIFICATION_ID = 4712
        private const val SCAN_DEBOUNCE_MS = 1_800L
        private const val CLICK_COOLDOWN_MS = 3_000L
        private const val SIGNATURE_COOLDOWN_MS = 30_000L
        private const val MAX_NODES = 48
        private const val MAX_DEPTH = 8

        private val ALLOW_LABELS = setOf(
            "allow", "approve", "allow once", "allow always", "always allow", "yes, allow",
            "izinkan", "izinkan sekali", "selalu izinkan", "izinkan selalu",
            "setujui", "boleh", "ya, izinkan"
        )
        private val DENY_LABELS = setOf(
            "deny", "reject", "decline", "don't allow", "do not allow",
            "tolak", "jangan izinkan", "tidak"
        )

        /** True when the user has enabled this service in Android Settings. */
        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val component = ComponentName(
                context,
                CloneApprovalAccessibilityService::class.java
            ).flattenToString()
            return enabled.split(':').any { it.equals(component, ignoreCase = true) }
        }
    }
}
