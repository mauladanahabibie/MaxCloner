package top.niunaijun.blackboxa.view.bubble

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.util.RecentClonesStore
import top.niunaijun.blackboxa.view.main.MainActivity
import top.niunaijun.blackboxa.view.main.ShortcutActivity
import kotlin.math.abs

/**
 * Overlay bubble service allowing 1-tap switching between cloned apps without returning to home.
 */
class FloatingBubbleService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelView: View? = null
    private var panelAdapter: QuickSwitchAdapter? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val idleHandler = Handler(Looper.getMainLooper())
    private val dimBubbleRunnable = Runnable {
        bubbleView?.animate()?.alpha(0.75f)?.setDuration(250)?.start()
    }

    // A Service has no theme of its own; layouts that use theme attrs fail to inflate without this.
    private val themedInflater: LayoutInflater by lazy {
        LayoutInflater.from(ContextThemeWrapper(this, R.style.Theme_BlackBox))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        // Start foreground immediately so Android 8-15 never kills or throws ForegroundServiceDidNotStartInTimeException.
        ensureForeground()
        if (!canDrawOverlays(this)) {
            stopSelf()
            return
        }
        createBubbleOverlay()
    }

    private fun ensureForeground() {
        runCatching { startForeground(NOTIFICATION_ID, buildNotification()) }
            .onFailure { Log.e(TAG, "startForeground failed: ${it.message}") }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.floating_bubble_title),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            flags
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bubble_switch)
            .setContentTitle(getString(R.string.floating_bubble_title))
            .setContentText(getString(R.string.floating_notification_text))
            .setContentIntent(openApp)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        if (!AppManager.mBlackBoxLoader.floatingBubbleEnable() || !canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (bubbleView == null) {
            createBubbleOverlay()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        idleHandler.removeCallbacks(dimBubbleRunnable)
        serviceScope.cancel()
        removePanelOverlay()
        bubbleView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        bubbleView = null
        super.onDestroy()
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createBubbleOverlay() {
        val view = runCatching { themedInflater.inflate(R.layout.view_floating_bubble, null) }
            .getOrElse {
                failAndStop("inflate bubble", it)
                return
            }

        val metrics = resources.displayMetrics
        val prefs = getSharedPreferences(PREF_POS, Context.MODE_PRIVATE)
        val margin = (8 * metrics.density).toInt()
        val bubblePx = (52 * metrics.density).toInt()
        val defaultX = prefs.getInt(KEY_X, (metrics.widthPixels - bubblePx - margin).coerceAtLeast(margin))
        val defaultY = prefs.getInt(KEY_Y, (metrics.heightPixels * 0.28f).toInt())

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = defaultX
            y = FloatingBubbleHelper.clampBubbleY(defaultY, bubblePx, metrics.heightPixels)
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    idleHandler.removeCallbacks(dimBubbleRunnable)
                    v.animate().alpha(1f).setDuration(100).start()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val w = v.width.coerceAtLeast(bubblePx)
                        val h = v.height.coerceAtLeast(bubblePx)
                        val currentMetrics = resources.displayMetrics
                        params.x = (startX + dx).coerceIn(0, (currentMetrics.widthPixels - w).coerceAtLeast(0))
                        params.y = FloatingBubbleHelper.clampBubbleY(startY + dy, h, currentMetrics.heightPixels)
                        runCatching { windowManager.updateViewLayout(v, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val w = v.width.coerceAtLeast(bubblePx)
                        val snapX = FloatingBubbleHelper.computeEdgeSnapX(
                            currentX = params.x,
                            bubbleWidth = w,
                            screenWidth = resources.displayMetrics.widthPixels,
                            marginPx = margin
                        )
                        animateSnapX(v, params, snapX)
                        prefs.edit {
                            putInt(KEY_X, snapX)
                            putInt(KEY_Y, params.y)
                        }
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        togglePanel()
                    }
                    scheduleIdleDim()
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(view, params)
            bubbleView = view
            bubbleParams = params
            scheduleIdleDim()
        }.onFailure {
            failAndStop("add bubble window", it)
        }
    }

    private fun failAndStop(step: String, error: Throwable) {
        Log.e(TAG, "Floating bubble failed to $step", error)
        Toast.makeText(applicationContext, R.string.floating_bubble_failed, Toast.LENGTH_LONG).show()
        AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(false)
        stopSelf()
    }

    private fun animateSnapX(view: View, params: WindowManager.LayoutParams, targetX: Int) {
        val fromX = params.x
        ValueAnimator.ofInt(fromX, targetX).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                if (view.isAttachedToWindow) {
                    runCatching { windowManager.updateViewLayout(view, params) }
                }
            }
            start()
        }
    }

    private fun scheduleIdleDim() {
        idleHandler.removeCallbacks(dimBubbleRunnable)
        idleHandler.postDelayed(dimBubbleRunnable, 3000L)
    }

    private fun togglePanel() {
        if (panelView != null) {
            removePanelOverlay()
        } else {
            showPanelOverlay()
        }
    }

    @SuppressLint("InflateParams")
    private fun showPanelOverlay() {
        if (panelView != null) return
        val view = runCatching { themedInflater.inflate(R.layout.view_floating_bubble_panel, null) }
            .getOrElse {
                Log.e(TAG, "Failed inflating quick-switch panel", it)
                return
            }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        val rvClones = view.findViewById<RecyclerView>(R.id.rvFloatingClones)
        val tvEmpty = view.findViewById<TextView>(R.id.tvFloatingEmpty)
        val adapter = QuickSwitchAdapter { app ->
            removePanelOverlay()
            launchClone(app)
        }
        panelAdapter = adapter
        rvClones.layoutManager = LinearLayoutManager(this)
        rvClones.adapter = adapter

        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                removePanelOverlay()
                true
            } else {
                false
            }
        }
        view.setOnClickListener { removePanelOverlay() }
        view.findViewById<View>(R.id.btnCloseFloatingPanel).setOnClickListener { removePanelOverlay() }
        view.findViewById<View>(R.id.btnFloatingGoHome).setOnClickListener {
            removePanelOverlay()
            val homeIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(homeIntent)
        }
        view.findViewById<View>(R.id.btnFloatingTurnOff).setOnClickListener {
            AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(false)
            removePanelOverlay()
            stopSelf()
        }

        runCatching {
            windowManager.addView(view, params)
            panelView = view
            view.requestFocus()
        }.onFailure {
            Log.e(TAG, "Failed adding quick-switch panel: ${it.message}")
            return
        }

        serviceScope.launch {
            val (sorted, activeKey) = withContext(Dispatchers.IO) { loadAllClones() }
            if (sorted.isEmpty()) {
                tvEmpty.visibility = View.VISIBLE
                rvClones.visibility = View.GONE
            } else {
                tvEmpty.visibility = View.GONE
                rvClones.visibility = View.VISIBLE
                adapter.submit(sorted, activeKey)
            }
        }
    }

    private fun removePanelOverlay() {
        panelView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        panelView = null
        panelAdapter = null
    }

    private fun loadAllClones(): Pair<List<AppInfo>, Pair<Int, String>?> {
        val core = BlackBoxCore.get()
        if (!core.waitForServicesAvailable(2500L)) {
            return emptyList<AppInfo>() to null
        }
        val pm = packageManager
        val users = runCatching { core.users.sortedBy { it.id } }.getOrDefault(emptyList())
        val pkgUsers = mutableMapOf<String, MutableList<Int>>()
        val raw = mutableListOf<Pair<Int, android.content.pm.ApplicationInfo>>()

        for (user in users) {
            val apps = runCatching { core.getInstalledApplications(0, user.id) }.getOrNull().orEmpty()
            for (app in apps) {
                val pkg = app.packageName ?: continue
                pkgUsers.getOrPut(pkg) { mutableListOf() }.add(user.id)
                raw.add(user.id to app)
            }
        }

        val clones = raw.map { (uid, app) ->
            val pkg = app.packageName
            val userIds = pkgUsers[pkg].orEmpty()
            val totalClones = userIds.size.coerceAtLeast(1)
            val cloneIndex = (userIds.indexOf(uid).takeIf { it >= 0 } ?: 0) + 1
            val label = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(pkg)
            val icon = runCatching { pm.getApplicationIcon(app) }.getOrNull()
            AppInfo(
                name = label,
                icon = icon,
                packageName = pkg,
                sourceDir = app.sourceDir ?: "",
                isXpModule = false,
                userId = uid,
                cloneIndex = cloneIndex,
                totalClones = totalClones
            )
        }

        val recent = RecentClonesStore.getRecentEntries(this)
        val sorted = FloatingBubbleHelper.sortClonesForQuickSwitch(clones, recent)
        return sorted to recent.firstOrNull()
    }

    private fun launchClone(app: AppInfo) {
        // Launch via ShortcutActivity so Android 10-15 / HyperOS allows bringing the target task forward
        // using the service's SYSTEM_ALERT_WINDOW BAL exemption rather than background moveTaskToFront.
        val launchIntent = Intent(this, ShortcutActivity::class.java).apply {
            action = ShortcutActivity.ACTION_LAUNCH_CLONE
            putExtra(ShortcutActivity.EXTRA_PKG, app.packageName)
            putExtra(ShortcutActivity.EXTRA_USER_ID, app.userId)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        runCatching { startActivity(launchIntent) }
            .onFailure { Log.e(TAG, "Failed launching clone from bubble: ${it.message}") }
    }

    private inner class QuickSwitchAdapter(
        private val onClick: (AppInfo) -> Unit
    ) : RecyclerView.Adapter<QuickSwitchAdapter.VH>() {

        private var items: List<AppInfo> = emptyList()
        private var activeKey: Pair<Int, String>? = null

        fun submit(list: List<AppInfo>, active: Pair<Int, String>?) {
            items = list
            activeKey = active
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = themedInflater.inflate(R.layout.item_floating_clone, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.ivIcon.setImageDrawable(
                item.icon ?: ContextCompat.getDrawable(holder.itemView.context, R.drawable.ic_brand_logo)
            )
            holder.tvName.text = item.name
            val spaceLabel = AppManager.getSpaceDisplayName(item.userId)
            holder.tvMeta.text = holder.itemView.context.getString(
                R.string.recent_clone_subtitle,
                item.cloneIndex,
                spaceLabel
            )
            holder.tvActive.visibility = if (activeKey == (item.userId to item.packageName)) {
                View.VISIBLE
            } else {
                View.GONE
            }
            holder.itemView.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val ivIcon: ImageView = view.findViewById(R.id.ivFloatingAppIcon)
            val tvName: TextView = view.findViewById(R.id.tvFloatingAppName)
            val tvMeta: TextView = view.findViewById(R.id.tvFloatingSpaceMeta)
            val tvActive: TextView = view.findViewById(R.id.tvFloatingActiveBadge)
        }
    }

    companion object {
        private const val TAG = "FloatingBubbleService"
        private const val PREF_POS = "FloatingBubblePos"
        private const val KEY_X = "pos_x"
        private const val KEY_Y = "pos_y"
        private const val CHANNEL_ID = "floating_switcher"
        private const val NOTIFICATION_ID = 7301

        fun canDrawOverlays(context: Context): Boolean {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        }

        fun syncState(context: Context) {
            val appCtx = context.applicationContext
            if (AppManager.mBlackBoxLoader.floatingBubbleEnable() && canDrawOverlays(appCtx)) {
                start(appCtx)
            } else {
                stop(appCtx)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, FloatingBubbleService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.e(TAG, "Could not start floating bubble: ${it.message}") }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingBubbleService::class.java)
            runCatching { context.stopService(intent) }
        }
    }
}
