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
import android.content.res.ColorStateList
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
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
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
import top.niunaijun.blackboxa.util.AppCategoryDetector
import top.niunaijun.blackboxa.util.CloneLayoutMode
import top.niunaijun.blackboxa.util.CloneMetadataStore
import top.niunaijun.blackboxa.util.NetworkIpChecker
import top.niunaijun.blackboxa.util.RecentClonesStore
import top.niunaijun.blackboxa.util.UiPreferencesStore
import top.niunaijun.blackboxa.util.VpnAppIntegration
import top.niunaijun.blackboxa.util.VpnKillSwitchMonitor
import top.niunaijun.blackboxa.util.WebCloneStore
import top.niunaijun.blackboxa.view.apps.CloneDisplayAdapter
import top.niunaijun.blackboxa.view.apps.CloneDisplayHelper
import top.niunaijun.blackboxa.view.main.MainActivity
import top.niunaijun.blackboxa.view.main.ShortcutActivity
import kotlin.math.abs

/**
 * Overlay bubble service allowing 1-tap switching between cloned apps without returning to home.
 * Keeps its own persistent layout/grouping/category preferences independent of MainActivity.
 */
class FloatingBubbleService : Service() {

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelView: View? = null
    private var panelAdapter: CloneDisplayAdapter? = null
    private var panelRv: RecyclerView? = null
    private var panelTvEmpty: TextView? = null
    private var panelChipGroup: ChipGroup? = null
    private var panelBtnGroup: ImageButton? = null
    private var panelBtnLayout: ImageButton? = null
    private var panelClones: List<AppInfo> = emptyList()
    private var panelRecent: List<Pair<Int, String>> = emptyList()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val idleHandler = Handler(Looper.getMainLooper())
    private val dimBubbleRunnable = Runnable {
        bubbleView?.animate()?.alpha(0.75f)?.setDuration(250)?.start()
    }

    private val themedContext: Context by lazy {
        ContextThemeWrapper(this, R.style.Theme_BlackBox)
    }

    private val themedInflater: LayoutInflater by lazy {
        LayoutInflater.from(themedContext)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ensureForeground()
        VpnKillSwitchMonitor.startAppCloneWatcher(applicationContext)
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
        VpnKillSwitchMonitor.startAppCloneWatcher(applicationContext)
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
        if (!canDrawOverlays(this)) {
            AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(false)
        }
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
        val chipGroup = view.findViewById<ChipGroup>(R.id.floatingCategoryChips)
        val btnGroup = view.findViewById<ImageButton>(R.id.btnFloatingToggleGroup)
        val btnLayout = view.findViewById<ImageButton>(R.id.btnFloatingCycleLayout)
        val tvIpStatus = view.findViewById<TextView>(R.id.tvFloatingIpStatus)
        val btnRefreshIp = view.findViewById<ImageButton>(R.id.btnFloatingRefreshIp)
        val btnOpenVpn = view.findViewById<ImageButton>(R.id.btnFloatingOpenVpn)

        fun refreshFloatingIp() {
            tvIpStatus.text = getString(R.string.floating_ip_loading)
            serviceScope.launch {
                val res = withContext(Dispatchers.IO) { NetworkIpChecker.fetchPublicIp(this@FloatingBubbleService, null) }
                if (panelView == null) return@launch
                if (res.success) {
                    val vpnTag = if (res.isVpnActive) "VPN" else "Direct"
                    val loc = res.country.ifBlank { res.transportLabel }
                    tvIpStatus.text = "$vpnTag · ${res.ip} ($loc)"
                    tvIpStatus.setTextColor(
                        ContextCompat.getColor(
                            themedContext,
                            if (res.isVpnActive) R.color.mc_success else R.color.mc_text_primary
                        )
                    )
                } else {
                    tvIpStatus.text = getString(R.string.ip_check_failed, res.errorMessage ?: "offline")
                    tvIpStatus.setTextColor(ContextCompat.getColor(themedContext, R.color.mc_danger))
                }
            }
        }

        btnRefreshIp.setOnClickListener { refreshFloatingIp() }
        tvIpStatus.setOnClickListener { refreshFloatingIp() }
        btnOpenVpn.setOnClickListener {
            removePanelOverlay()
            val preferred = UiPreferencesStore.getDefaultVpnPackage(this)
                ?: VpnAppIntegration.discoverInstalledVpnApps(this).firstOrNull()?.packageName
            if (preferred == null || !VpnAppIntegration.launchVpnApp(this, preferred)) {
                VpnAppIntegration.openSystemVpnSettings(this)
            }
        }

        val adapter = CloneDisplayAdapter(
            inflaterProvider = { themedInflater },
            compactMode = true,
            onOpenClick = { app ->
                removePanelOverlay()
                launchClone(app)
            }
        ).apply {
            showSpaceAlways = true
        }

        panelAdapter = adapter
        panelRv = rvClones
        panelTvEmpty = tvEmpty
        panelChipGroup = chipGroup
        panelBtnGroup = btnGroup
        panelBtnLayout = btnLayout

        rvClones.adapter = adapter
        syncFloatingButtons()

        btnGroup.setOnClickListener {
            val next = !UiPreferencesStore.isFloatingGroupSameApp(this)
            UiPreferencesStore.setFloatingGroupSameApp(this, next)
            syncFloatingButtons()
            renderPanelList()
            Toast.makeText(
                applicationContext,
                if (next) R.string.group_same_app_on else R.string.group_same_app_off,
                Toast.LENGTH_SHORT
            ).show()
        }

        btnLayout.setOnClickListener {
            val nextMode = UiPreferencesStore.getFloatingLayoutMode(this).next()
            UiPreferencesStore.setFloatingLayoutMode(this, nextMode)
            syncFloatingButtons()
            renderPanelList()
            Toast.makeText(
                applicationContext,
                getString(R.string.layout_changed_msg, getString(nextMode.labelRes)),
                Toast.LENGTH_SHORT
            ).show()
        }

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

        refreshFloatingIp()

        serviceScope.launch {
            val (clones, recent) = withContext(Dispatchers.IO) { loadAllClones() }
            if (panelView == null) return@launch
            panelClones = clones
            panelRecent = recent
            rebuildFloatingCategoryChips()
            renderPanelList()
        }
    }

    private fun syncFloatingButtons() {
        val groupBtn = panelBtnGroup ?: return
        val layoutBtn = panelBtnLayout ?: return
        val grouped = UiPreferencesStore.isFloatingGroupSameApp(this)
        val layoutMode = UiPreferencesStore.getFloatingLayoutMode(this)

        val groupTint = ContextCompat.getColor(
            themedContext,
            if (grouped) R.color.mc_primary else R.color.mc_text_secondary
        )
        ImageViewCompat.setImageTintList(groupBtn, ColorStateList.valueOf(groupTint))

        val icon = if (layoutMode == CloneLayoutMode.LIST) {
            R.drawable.ic_view_grid
        } else {
            R.drawable.ic_view_list
        }
        layoutBtn.setImageResource(icon)
        val layoutTint = ContextCompat.getColor(
            themedContext,
            if (layoutMode != CloneLayoutMode.LIST) R.color.mc_primary else R.color.mc_text_secondary
        )
        ImageViewCompat.setImageTintList(layoutBtn, ColorStateList.valueOf(layoutTint))
    }

    private fun rebuildFloatingCategoryChips() {
        val chipGroup = panelChipGroup ?: return
        chipGroup.removeAllViews()
        if (panelClones.isEmpty()) {
            chipGroup.visibility = View.GONE
            return
        }
        chipGroup.visibility = View.VISIBLE

        val presentIds = panelClones.mapTo(mutableSetOf()) { it.categoryId }
        val savedCat = UiPreferencesStore.getFloatingCategory(this)
        val effectiveCat = if (savedCat != AppCategoryDetector.AppCategory.ALL.id && savedCat !in presentIds) {
            AppCategoryDetector.AppCategory.ALL.id
        } else {
            savedCat
        }

        val visibleCategories = buildList {
            add(AppCategoryDetector.AppCategory.ALL)
            AppCategoryDetector.selectableCategories().forEach { cat ->
                if (cat.id in presentIds) add(cat)
            }
        }

        for (category in visibleCategories) {
            val chip = Chip(themedContext, null, com.google.android.material.R.attr.chipStyle).apply {
                id = View.generateViewId()
                text = themedContext.getString(category.labelRes)
                isCheckable = true
                isChecked = (category.id == effectiveCat)
                chipBackgroundColor = ContextCompat.getColorStateList(themedContext, R.color.bg_space_chip_selector)
                chipStrokeColor = ContextCompat.getColorStateList(themedContext, R.color.stroke_space_chip_selector)
                chipStrokeWidth = resources.displayMetrics.density
                setTextColor(ContextCompat.getColorStateList(themedContext, R.color.text_space_chip_selector))
                isCheckedIconVisible = false
                setEnsureMinTouchTargetSize(false)
                chipMinHeight = 32f * resources.displayMetrics.density
                chipCornerRadius = 8f * resources.displayMetrics.density
                textSize = 12f
                setOnClickListener {
                    UiPreferencesStore.setFloatingCategory(this@FloatingBubbleService, category.id)
                    rebuildFloatingCategoryChips()
                    renderPanelList()
                }
            }
            chipGroup.addView(chip)
        }
    }

    private fun renderPanelList() {
        val adapter = panelAdapter ?: return
        val rvClones = panelRv ?: return
        val tvEmpty = panelTvEmpty ?: return

        val layoutMode = UiPreferencesStore.getFloatingLayoutMode(this)
        val groupSameApp = UiPreferencesStore.isFloatingGroupSameApp(this)
        val savedCat = UiPreferencesStore.getFloatingCategory(this)
        val presentIds = panelClones.mapTo(mutableSetOf()) { it.categoryId }
        val activeCat = if (savedCat != AppCategoryDetector.AppCategory.ALL.id && savedCat !in presentIds) {
            AppCategoryDetector.AppCategory.ALL.id
        } else {
            savedCat
        }

        val rows = CloneDisplayHelper.buildDisplayRows(
            clones = panelClones,
            searchQuery = "",
            categoryId = activeCat,
            groupSameApp = groupSameApp,
            activeKey = panelRecent.firstOrNull(),
            prioritizeRecent = panelRecent,
            singletonsHeaderTitle = getString(R.string.group_single_apps),
            spaceNameResolver = { uid -> AppManager.getSpaceDisplayName(uid) }
        )

        rvClones.layoutManager = CloneDisplayAdapter.createLayoutManager(themedContext, layoutMode, adapter)
        adapter.submitRows(rows, layoutMode)

        if (rows.isEmpty()) {
            tvEmpty.visibility = View.VISIBLE
            rvClones.visibility = View.GONE
        } else {
            tvEmpty.visibility = View.GONE
            rvClones.visibility = View.VISIBLE
        }
    }

    private fun removePanelOverlay() {
        panelView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        panelView = null
        panelAdapter = null
        panelRv = null
        panelTvEmpty = null
        panelChipGroup = null
        panelBtnGroup = null
        panelBtnLayout = null
    }

    private fun loadAllClones(): Pair<List<AppInfo>, List<Pair<Int, String>>> {
        val webClones = WebCloneStore.toAppInfoList(this)
        val recent = RecentClonesStore.getRecentEntries(this)
        val core = BlackBoxCore.get()
        if (!core.waitForServicesAvailable(2500L)) {
            return webClones to recent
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
            val originalLabel = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(pkg)
            val displayName = CloneMetadataStore.resolveDisplayName(this, uid, pkg, originalLabel)
            val icon = runCatching { pm.getApplicationIcon(app) }.getOrNull()
            val cat = AppCategoryDetector.detect(
                app,
                pkg,
                CloneMetadataStore.getCategoryOverride(this, uid, pkg)
            )
            AppInfo(
                name = displayName,
                icon = icon,
                packageName = pkg,
                sourceDir = app.sourceDir ?: "",
                isXpModule = false,
                userId = uid,
                cloneIndex = cloneIndex,
                totalClones = totalClones,
                originalName = originalLabel,
                categoryId = cat.id,
                isFavorite = CloneMetadataStore.isPinnedFavorite(this, uid, pkg),
                notificationsEnabled = CloneMetadataStore.isNotificationEnabled(this, uid, pkg),
                requireVpn = CloneMetadataStore.isRequireVpn(this, uid, pkg),
                hasCustomProxy = CloneMetadataStore.getProxyConfig(this, uid, pkg).isActive()
            )
        } + webClones

        return clones to recent
    }

    private fun launchClone(app: AppInfo) {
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
