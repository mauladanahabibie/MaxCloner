package top.niunaijun.blackboxa.view.main

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.PopupMenu
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.widget.ImageViewCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.data.AppsRepository
import top.niunaijun.blackboxa.databinding.ActivityMainBinding
import top.niunaijun.blackboxa.databinding.DialogRenameSpaceBinding
import top.niunaijun.blackboxa.databinding.DialogWebCloneBinding
import top.niunaijun.blackboxa.util.ApprovalUiHelper
import top.niunaijun.blackboxa.util.BrowserTabBarHelper
import top.niunaijun.blackboxa.util.CloneBackupManager
import top.niunaijun.blackboxa.util.CloneBackupUiHelper
import top.niunaijun.blackboxa.util.NetworkUiHelper
import top.niunaijun.blackboxa.util.PrivacyLockManager
import top.niunaijun.blackboxa.util.RecentClonesStore
import top.niunaijun.blackboxa.util.TunnelCoordinator
import top.niunaijun.blackboxa.util.UiPreferencesStore
import top.niunaijun.blackboxa.util.UpdateChecker
import top.niunaijun.blackboxa.util.VpnKillSwitchMonitor
import top.niunaijun.blackboxa.util.WebCloneProfile
import top.niunaijun.blackboxa.util.WebCloneStore
import top.niunaijun.blackboxa.util.XrayUiHelper
import top.niunaijun.blackboxa.util.inflate
import top.niunaijun.blackboxa.view.apps.AppsFragment
import top.niunaijun.blackboxa.view.base.LoadingActivity
import top.niunaijun.blackboxa.view.bubble.FloatingBubbleService
import top.niunaijun.blackboxa.view.fake.FakeManagerActivity
import top.niunaijun.blackboxa.view.gms.GmsManagerActivity
import top.niunaijun.blackboxa.view.list.ListActivity
import top.niunaijun.blackboxa.view.setting.SettingActivity
import top.niunaijun.blackboxa.view.setting.SettingFragment
import top.niunaijun.blackboxa.view.vpn.XrayVpnService
import top.niunaijun.blackboxa.view.web.InAppWebTabController
import top.niunaijun.blackboxa.view.web.WebCloneActivity

class MainActivity : LoadingActivity() {

    private val viewBinding: ActivityMainBinding by inflate()

    private enum class MainSection { HOME, SPACES, TOOLS, SETTINGS }

    private lateinit var mViewPagerAdapter: ViewPagerAdapter
    private lateinit var inAppTabController: InAppWebTabController
    private val fragmentList = mutableListOf<AppsFragment>()
    private var currentUser = AppsFragment.ALL_USERS_ID
    private var activeSection = MainSection.HOME
    private var settingsAttached = false
    private var pendingSingleExport: AppInfo? = null
    private var lastHostSyncMillis = 0L
    private var isLockPromptShowing = false

    private val xrayToolsConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == RESULT_OK) {
                TunnelCoordinator.stopOthersForXray(this)
                XrayVpnService.start(this)
            }
        }

    private val deviceCredentialLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            isLockPromptShowing = false
            if (result.resultCode == RESULT_OK) {
                PrivacyLockManager.markUnlocked()
            } else {
                finish()
            }
        }

    companion object {
        private const val TAG = "MainActivity"
        private const val STORAGE_PERMISSION_REQUEST_CODE = 1001
        private const val SEARCH_DEBOUNCE_MS = 250L

        fun start(context: Context) {
            context.startActivity(Intent(context, MainActivity::class.java))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            super.onCreate(savedInstanceState)

            runCatching { BlackBoxCore.get().onBeforeMainActivityOnCreate(this) }

            setContentView(viewBinding.root)
            setupEdgeToEdge(
                topView = viewBinding.headerContainer,
                bottomView = viewBinding.bottomDockContainer,
                applyBottomAsMargin = true
            )

            initToolbar(viewBinding.toolbarLayout.toolbar, R.string.app_name)
            viewBinding.toolbarLayout.toolbar.setContentInsetsRelative(12, 16)

            initViewPager()
            initFab()
            initHeaderActions()
            initBottomNavigation()
            initToolsHub()
            initSearchBar()
            initSpaceControls()
            inAppTabController = InAppWebTabController(this, viewBinding).apply { init() }
            selectBottomSection(MainSection.HOME, animate = false)
            setupBackHandler()
            VpnKillSwitchMonitor.startAppCloneWatcher(applicationContext)

            checkStoragePermission()
            checkNotificationPermissionOnce()
            if (AppManager.mBlackBoxLoader.useVpnNetwork()) {
                checkVpnPermission()
            }

            runCatching { BlackBoxCore.get().onAfterMainActivityOnCreate(this) }
            UpdateChecker.maybeCheck(this)
        } catch (e: Exception) {
            Log.e(TAG, "Critical error in onCreate: ${e.message}")
            showErrorDialog("Failed to initialize app: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        enforcePrivacyLockIfNeeded()
        FloatingBubbleService.syncState(this)
        if (this::inAppTabController.isInitialized) {
            inAppTabController.onResume()
        }
        syncToolsFloatingSwitch()
        invalidateOptionsMenu()
        syncClonesWithHostUpdates()
    }

    override fun onPause() {
        super.onPause()
        if (this::inAppTabController.isInitialized) {
            inAppTabController.onPause()
        }
    }

    override fun onDestroy() {
        if (this::inAppTabController.isInitialized) {
            inAppTabController.onDestroy()
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION") // overridePendingTransition(0, 0): tab opens must be instant
    fun openWebCloneInAppTab(profile: WebCloneProfile) {
        if (this::inAppTabController.isInitialized) {
            inAppTabController.openProfileInTab(profile)
        } else {
            WebCloneActivity.launch(this, profile)
            overridePendingTransition(0, 0)
        }
    }

    private fun enforcePrivacyLockIfNeeded() {
        if (isLockPromptShowing || !PrivacyLockManager.needsUnlock(this)) return
        isLockPromptShowing = true
        if (!PrivacyLockManager.hasPin(this) && PrivacyLockManager.isDeviceCredentialAvailable(this)) {
            val intent = PrivacyLockManager.createDeviceCredentialIntent(this)
            if (intent != null) {
                deviceCredentialLauncher.launch(intent)
                return
            }
        }
        PrivacyLockManager.showUnlockDialog(
            activity = this,
            onRequestDeviceBiometric = {
                val intent = PrivacyLockManager.createDeviceCredentialIntent(this)
                if (intent != null) {
                    deviceCredentialLauncher.launch(intent)
                } else {
                    isLockPromptShowing = false
                }
            },
            onUnlocked = { isLockPromptShowing = false },
            onCancel = {
                isLockPromptShowing = false
                finish()
            }
        )
    }

    private fun syncClonesWithHostUpdates() {
        val now = System.currentTimeMillis()
        if (now - lastHostSyncMillis < 5000L) return
        lastHostSyncMillis = now
        Thread({
            runCatching {
                if (!BlackBoxCore.get().waitForServicesAvailable(2500L)) return@Thread
                val updatedCount = BlackBoxCore.getBPackageManager().syncAllPackagesWithHost()
                if (updatedCount > 0) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            refreshAllFragments()
                            showMainSnackbar(getString(R.string.auto_updated_clones_msg, updatedCount))
                        }
                    }
                }
            }
        }, "StartupHostUpdateSync").start()
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (this@MainActivity::inAppTabController.isInitialized &&
                        inAppTabController.handleBackPress()
                    ) {
                        return
                    }
                    if (viewBinding.mainSearchContainer.visibility == View.VISIBLE) {
                        closeSearchBar()
                    } else if (activeSection != MainSection.HOME) {
                        selectBottomSection(MainSection.HOME)
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )
    }

    private fun initSearchBar() {
        val searchHandler = Handler(Looper.getMainLooper())
        var searchDebounce: Runnable? = null
        viewBinding.etMainSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString().orEmpty()
                viewBinding.btnClearMainSearch.visibility =
                    if (query.isEmpty()) View.GONE else View.VISIBLE
                searchDebounce?.let { searchHandler.removeCallbacks(it) }
                val apply = Runnable {
                    fragmentList.firstOrNull { it.userID == currentUser }?.setSearchQuery(query)
                }
                searchDebounce = apply
                searchHandler.postDelayed(apply, SEARCH_DEBOUNCE_MS)
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        viewBinding.btnClearMainSearch.setOnClickListener {
            viewBinding.etMainSearch.setText("")
        }
    }

    private fun toggleSearchBar() {
        if (viewBinding.mainSearchContainer.visibility == View.VISIBLE) {
            closeSearchBar()
        } else {
            val bar = viewBinding.mainSearchContainer
            bar.animate().cancel()
            bar.alpha = 0f
            bar.translationY = -8f * resources.displayMetrics.density
            bar.visibility = View.VISIBLE
            bar.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(170L)
                .setInterpolator(FastOutSlowInInterpolator())
                .withLayer()
                .start()
            viewBinding.etMainSearch.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(viewBinding.etMainSearch, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeSearchBar() {
        viewBinding.etMainSearch.setText("")
        viewBinding.mainSearchContainer.visibility = View.GONE
        fragmentList.firstOrNull { it.userID == currentUser }?.setSearchQuery("")
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        window.peekDecorView()?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    private fun initSpaceControls() {
        updateSpaceHeaderState()
        rebuildSpaceChips()

        viewBinding.btnRenameSpace.setOnClickListener {
            if (currentUser >= 0) {
                showRenameSpaceDialog(currentUser)
            }
        }
    }

    private fun showRenameSpaceDialog(userId: Int) {
        if (userId < 0) return
        val dialogBinding = DialogRenameSpaceBinding.inflate(layoutInflater)
        val currentName = AppManager.getSpaceDisplayName(userId)
        dialogBinding.etSpaceName.setText(currentName)
        dialogBinding.etSpaceName.setSelection(currentName.length)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename_space)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.done) { _, _ ->
                val newName = dialogBinding.etSpaceName.text?.toString()?.trim().orEmpty()
                AppManager.mRemarkSharedPreferences.edit {
                    if (newName.isEmpty()) {
                        remove("Remark$userId")
                    } else {
                        putString("Remark$userId", newName)
                    }
                }
                updateSpaceHeaderState()
                rebuildSpaceChips()
                refreshAllFragments()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun refreshSpaceChips() {
        runOnUiThread {
            rebuildSpaceChips()
        }
    }

    fun refreshAllFragments() {
        runOnUiThread {
            supportFragmentManager.fragments
                .filterIsInstance<AppsFragment>()
                .forEach { it.refreshApps() }
            rebuildSpaceChips()
        }
    }

    fun switchToAllTabAndRefresh() {
        runOnUiThread {
            scanUser()
            if (fragmentList.isNotEmpty()) {
                viewBinding.viewPager.setCurrentItem(0, true)
            }
            refreshAllFragments()
        }
    }

    private fun rebuildSpaceChips() {
        if (isFinishing || isDestroyed) return
        if (viewBinding.spaceBarContainer.visibility != View.VISIBLE) return
        val chipGroup = viewBinding.spaceChipGroup
        chipGroup.removeAllViews()

        fragmentList.forEachIndexed { index, fragment ->
            val userId = fragment.userID
            val label = if (userId == AppsFragment.ALL_USERS_ID) {
                val allLabel = getString(R.string.all_clones_tab)
                val cachedCount = fragment.getAppCount()
                if (cachedCount > 0) {
                    getString(R.string.space_chip_with_count, allLabel, cachedCount)
                } else {
                    allLabel
                }
            } else {
                val spaceName = AppManager.getSpaceDisplayName(userId)
                val cachedCount = fragment.getAppCount()
                if (cachedCount > 0) {
                    getString(R.string.space_chip_with_count, spaceName, cachedCount)
                } else {
                    spaceName
                }
            }

            val chip = Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
                id = View.generateViewId()
                text = label
                isCheckable = true
                isChecked = (userId == currentUser)
                chipBackgroundColor = ContextCompat.getColorStateList(
                    this@MainActivity,
                    R.color.bg_space_chip_selector
                )
                chipStrokeColor = ContextCompat.getColorStateList(
                    this@MainActivity,
                    R.color.stroke_space_chip_selector
                )
                chipStrokeWidth = resources.displayMetrics.density
                setTextColor(
                    ContextCompat.getColorStateList(
                        this@MainActivity,
                        R.color.text_space_chip_selector
                    )
                )
                isCheckedIconVisible = false
                setEnsureMinTouchTargetSize(true)
                chipCornerRadius = 8f * resources.displayMetrics.density
                setOnClickListener {
                    if (viewBinding.viewPager.currentItem != index) {
                        viewBinding.viewPager.setCurrentItem(index, true)
                    } else {
                        isChecked = true
                    }
                }
            }
            chipGroup.addView(chip)
        }
    }

    private fun initViewPager() {
        val userList = runCatching { BlackBoxCore.get().users }.getOrDefault(emptyList())
        fragmentList.clear()
        fragmentList.add(AppsFragment.newInstance(AppsFragment.ALL_USERS_ID))
        userList.sortedBy { it.id }.distinctBy { it.id }.forEach {
            fragmentList.add(AppsFragment.newInstance(it.id))
        }

        val savedSpaceId = UiPreferencesStore.getLastSpaceUserId(this)
        val initialPos = fragmentList.indexOfFirst { it.userID == savedSpaceId }.coerceAtLeast(0)
        currentUser = fragmentList[initialPos].userID

        mViewPagerAdapter = ViewPagerAdapter(this)
        mViewPagerAdapter.replaceData(fragmentList)
        viewBinding.viewPager.adapter = mViewPagerAdapter
        viewBinding.viewPager.isUserInputEnabled = false
        viewBinding.viewPager.setPageTransformer { page, position ->
            val absPos = kotlin.math.abs(position).coerceIn(0f, 1f)
            page.alpha = 1f - (absPos * 0.12f)
            val scale = 1f - (absPos * 0.015f)
            page.scaleX = scale
            page.scaleY = scale
        }
        viewBinding.viewPager.setCurrentItem(initialPos, false)
        viewBinding.viewPager.registerOnPageChangeCallback(
            object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    super.onPageSelected(position)
                    if (position in fragmentList.indices) {
                        currentUser = fragmentList[position].userID
                        UiPreferencesStore.setLastSpaceUserId(this@MainActivity, currentUser)
                        updateSpaceHeaderState()
                        rebuildSpaceChips()
                        invalidateOptionsMenu()
                        showFloatButton(true)
                        val query = viewBinding.etMainSearch.text?.toString().orEmpty()
                        fragmentList[position].setSearchQuery(query)
                    }
                }
            }
        )
    }

    private fun initFab() {
        viewBinding.fab.setOnClickListener {
            showCloneTypeChooser()
        }
    }

    fun showCloneTypeChooser() {
        val options = arrayOf(
            getString(R.string.clone_android_app_option),
            getString(R.string.clone_website_option)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.choose_clone_type_title)
            .setItems(options) { _, which ->
                if (which == 0) {
                    openAppChooserForCurrentSpace()
                } else {
                    showCreateWebCloneDialog()
                }
            }
            .show()
    }

    fun showCreateWebCloneDialog(
        prefillUrl: String? = null,
        prefillName: String? = null
    ) {
        val dialogBinding = DialogWebCloneBinding.inflate(layoutInflater)
        if (!prefillUrl.isNullOrBlank()) {
            dialogBinding.etWebCloneUrl.setText(prefillUrl)
        }
        if (!prefillName.isNullOrBlank()) {
            dialogBinding.etWebCloneName.setText(prefillName)
            dialogBinding.etWebCloneName.selectAll()
        }

        val applyPreset: (String, String) -> Unit = { presetName, presetUrl ->
            dialogBinding.etWebCloneUrl.setText(presetUrl)
            val domain = WebCloneStore.extractDomain(presetUrl)
            val existingCount = WebCloneStore.getAllProfiles(this).count { it.domain == domain }
            val suggested = if (existingCount == 0) presetName else "$presetName ${existingCount + 1}"
            dialogBinding.etWebCloneName.setText(suggested)
        }

        dialogBinding.btnWebPresetInstagram.setOnClickListener {
            applyPreset("Instagram", "https://www.instagram.com")
        }
        dialogBinding.btnWebPresetShopee.setOnClickListener {
            applyPreset("Shopee", "https://shopee.co.id")
        }
        dialogBinding.btnWebPresetTiktok.setOnClickListener {
            applyPreset("TikTok", "https://www.tiktok.com")
        }
        dialogBinding.btnWebPresetFacebook.setOnClickListener {
            applyPreset("Facebook", "https://m.facebook.com")
        }
        dialogBinding.btnWebPresetGmail.setOnClickListener {
            applyPreset("Gmail", "https://mail.google.com")
        }
        dialogBinding.btnWebPresetX.setOnClickListener {
            applyPreset("X", "https://x.com")
        }
        dialogBinding.rowWebDesktopMode.setOnClickListener {
            dialogBinding.switchWebDesktopMode.toggle()
        }

        val targetSpaceId = if (currentUser >= 0) currentUser else 0
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.create_web_clone_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.clone_now) { _, _ ->
                val rawUrl = dialogBinding.etWebCloneUrl.text?.toString()?.trim().orEmpty()
                val normalized = WebCloneStore.normalizeUrl(rawUrl)
                if (normalized.isBlank() || !normalized.contains(".")) {
                    showMainSnackbar(getString(R.string.web_url_invalid))
                    return@setPositiveButton
                }
                val customName = dialogBinding.etWebCloneName.text?.toString()?.trim()
                val desktopMode = dialogBinding.switchWebDesktopMode.isChecked
                val profile = WebCloneStore.createProfile(
                    context = this,
                    name = customName,
                    rawUrl = normalized,
                    userId = targetSpaceId,
                    desktopMode = desktopMode
                )
                if (profile == null) {
                    showMainSnackbar(getString(R.string.web_slots_full))
                    return@setPositiveButton
                }
                RecentClonesStore.recordClone(this, profile.userId, profile.syntheticPackageName())
                refreshAllFragments()
                Snackbar.make(
                    findViewById(android.R.id.content),
                    getString(R.string.web_clone_created, profile.name),
                    Snackbar.LENGTH_LONG
                )
                    .setBackgroundTint(ContextCompat.getColor(this, R.color.mc_surface_card_elevated))
                    .setTextColor(ContextCompat.getColor(this, R.color.mc_text_primary))
                    .setActionTextColor(ContextCompat.getColor(this, R.color.mc_primary))
                    .setAction(R.string.open_now) {
                        openWebCloneInAppTab(profile)
                    }
                    .show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun openAppChooserForCurrentSpace() {
        try {
            val pos = viewBinding.viewPager.currentItem
            val targetUserId = fragmentList.getOrNull(pos)?.userID ?: currentUser
            val intent = Intent(this, ListActivity::class.java).apply {
                putExtra("userID", targetUserId)
            }
            apkPathResult.launch(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Error launching ListActivity: ${e.message}")
        }
    }

    fun getNextCloneTargetUserId(packageName: String): Int {
        val users = runCatching { BlackBoxCore.get().users }.getOrDefault(emptyList())
        val installedUserIds = users
            .filter { runCatching { BlackBoxCore.get().isInstalled(packageName, it.id) }.getOrDefault(false) }
            .map { it.id }
            .toSet()
        val maxId = users.maxOfOrNull { it.id } ?: -1
        return AppsRepository.resolveNextFreeUserId(
            installedUserIdsForPkg = installedUserIds,
            preferredUserId = if (currentUser >= 0) currentUser else AppsFragment.ALL_USERS_ID,
            maxExistingUserId = maxId
        )
    }

    fun clonePackageToNextSpace(packageName: String, customLabel: String? = null) {
        val pos = viewBinding.viewPager.currentItem.coerceIn(0, fragmentList.lastIndex)
        fragmentList.getOrNull(pos)?.installApk(packageName, customLabel)
    }

    fun showFloatButton(show: Boolean) {
        // Keep the circular '+' FAB permanently docked beside the floating navigation pill.
    }

    fun restoreActiveBottomSection() {
        viewBinding.homeHeaderGroup.visibility = View.VISIBLE
        viewBinding.bottomDockContainer.visibility = View.VISIBLE
        selectBottomSection(activeSection, animate = false)
    }

    private fun initHeaderActions() {
        syncThemeRailToggle()
        viewBinding.railThemeToggle.setOnClickListener {
            val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val nextMode = if (isNight) {
                AppCompatDelegate.MODE_NIGHT_NO
            } else {
                AppCompatDelegate.MODE_NIGHT_YES
            }
            AppManager.mBlackBoxLoader.setThemeMode(nextMode)
            AppCompatDelegate.setDefaultNightMode(nextMode)
        }

        viewBinding.btnHeaderSearch.setOnClickListener {
            if (activeSection != MainSection.HOME && activeSection != MainSection.SPACES) {
                selectBottomSection(MainSection.HOME)
            }
            toggleSearchBar()
        }

        viewBinding.btnHeaderMenu.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menuInflater.inflate(R.menu.menu_main, popup.menu)
            // Keep 3-dot menu strictly non-redundant (Tools & Settings live in their dedicated tabs)
            popup.menu.findItem(R.id.main_search)?.isVisible = false
            popup.menu.findItem(R.id.main_check_ip)?.isVisible = false
            popup.menu.findItem(R.id.main_floating_bubble)?.isVisible = false
            popup.menu.findItem(R.id.main_setting)?.isVisible = false
            popup.menu.findItem(R.id.export_all_clones)?.isVisible = false
            popup.menu.findItem(R.id.import_clone_backup)?.isVisible = false
            popup.menu.findItem(R.id.fake_location)?.isVisible = false
            popup.menu.findItem(R.id.main_gms)?.isVisible = false
            popup.menu.findItem(R.id.rename_space)?.isVisible = (currentUser >= 0)
            popup.menu.findItem(R.id.stop_all_space)?.setTitle(
                if (currentUser == AppsFragment.ALL_USERS_ID) {
                    R.string.stop_all_clones
                } else {
                    R.string.stop_all_in_space
                }
            )
            popup.setOnMenuItemClickListener { item -> onOptionsItemSelected(item) }
            popup.show()
        }
    }

    private fun syncThemeRailToggle() {
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val activeColor = ContextCompat.getColor(this, R.color.mc_primary)
        val mutedColor = ContextCompat.getColor(this, R.color.mc_text_secondary)
        if (isNight) {
            viewBinding.railSunSlot.background = null
            viewBinding.railMoonSlot.setBackgroundResource(R.drawable.bg_theme_knob)
            ImageViewCompat.setImageTintList(viewBinding.ivRailSun, android.content.res.ColorStateList.valueOf(mutedColor))
            ImageViewCompat.setImageTintList(viewBinding.ivRailMoon, android.content.res.ColorStateList.valueOf(activeColor))
        } else {
            viewBinding.railSunSlot.setBackgroundResource(R.drawable.bg_theme_knob)
            viewBinding.railMoonSlot.background = null
            ImageViewCompat.setImageTintList(viewBinding.ivRailSun, android.content.res.ColorStateList.valueOf(activeColor))
            ImageViewCompat.setImageTintList(viewBinding.ivRailMoon, android.content.res.ColorStateList.valueOf(mutedColor))
        }
    }

    private fun initBottomNavigation() {
        viewBinding.navItemHome.setOnClickListener { selectBottomSection(MainSection.HOME) }
        viewBinding.navItemSpaces.setOnClickListener { selectBottomSection(MainSection.SPACES) }
        viewBinding.navItemTools.setOnClickListener { selectBottomSection(MainSection.TOOLS) }
        viewBinding.navItemSettings.setOnClickListener { selectBottomSection(MainSection.SETTINGS) }
    }

    private fun selectBottomSection(section: MainSection, animate: Boolean = true) {
        val prevSection = activeSection
        val sectionChanged = (prevSection != section)
        val direction = if (section.ordinal >= prevSection.ordinal) 1f else -1f
        activeSection = section

        val activeDockText = ContextCompat.getColor(this, R.color.mc_on_primary)
        val inactiveText = ContextCompat.getColor(this, R.color.mc_text_secondary)
        val interpolator = FastOutSlowInInterpolator()

        fun styleDockNav(container: View, icon: android.widget.ImageView, label: android.widget.TextView, selected: Boolean) {
            if (selected) {
                container.setBackgroundResource(R.drawable.bg_bottom_nav_active)
                ImageViewCompat.setImageTintList(icon, android.content.res.ColorStateList.valueOf(activeDockText))
                label.setTextColor(activeDockText)
                if (animate && sectionChanged) {
                    container.animate().cancel()
                    container.scaleX = 0.94f
                    container.scaleY = 0.94f
                    container.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(170L)
                        .setInterpolator(interpolator)
                        .withLayer()
                        .start()
                }
            } else {
                container.background = null
                ImageViewCompat.setImageTintList(icon, android.content.res.ColorStateList.valueOf(inactiveText))
                label.setTextColor(inactiveText)
            }
        }

        fun revealSection(target: View, shouldSlide: Boolean) {
            target.animate().cancel()
            target.visibility = View.VISIBLE
            if (animate && shouldSlide) {
                val shiftPx = 16f * resources.displayMetrics.density * direction
                target.alpha = 0f
                target.translationX = shiftPx
                target.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(200L)
                    .setInterpolator(interpolator)
                    .withLayer()
                    .start()
            } else {
                target.alpha = 1f
                target.translationX = 0f
            }
        }

        fun hideSection(target: View) {
            target.animate().cancel()
            target.visibility = View.GONE
            target.alpha = 1f
            target.translationX = 0f
        }

        styleDockNav(viewBinding.navItemHome, viewBinding.ivNavHome, viewBinding.tvNavHome, section == MainSection.HOME)
        styleDockNav(viewBinding.navItemSpaces, viewBinding.ivNavSpaces, viewBinding.tvNavSpaces, section == MainSection.SPACES)
        styleDockNav(viewBinding.navItemTools, viewBinding.ivNavTools, viewBinding.tvNavTools, section == MainSection.TOOLS)
        styleDockNav(viewBinding.navItemSettings, viewBinding.ivNavSettings, viewBinding.tvNavSettings, section == MainSection.SETTINGS)

        val wasPagerVisible = (prevSection == MainSection.HOME || prevSection == MainSection.SPACES)

        when (section) {
            MainSection.HOME -> {
                viewBinding.spaceBarContainer.visibility = View.GONE
                hideSection(viewBinding.toolsView.root)
                hideSection(viewBinding.settingsContainer)
                revealSection(viewBinding.viewPager, shouldSlide = sectionChanged && !wasPagerVisible)
                if (fragmentList.isNotEmpty() && viewBinding.viewPager.currentItem != 0) {
                    viewBinding.viewPager.setCurrentItem(0, animate)
                }
            }
            MainSection.SPACES -> {
                if (viewBinding.mainSearchContainer.visibility == View.VISIBLE) closeSearchBar()
                if (viewBinding.spaceBarContainer.visibility != View.VISIBLE) {
                    viewBinding.spaceBarContainer.visibility = View.VISIBLE
                    if (animate) {
                        viewBinding.spaceBarContainer.alpha = 0f
                        viewBinding.spaceBarContainer.translationY = -6f * resources.displayMetrics.density
                        viewBinding.spaceBarContainer.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setDuration(180L)
                            .setInterpolator(interpolator)
                            .withLayer()
                            .start()
                    }
                }
                hideSection(viewBinding.toolsView.root)
                hideSection(viewBinding.settingsContainer)
                revealSection(viewBinding.viewPager, shouldSlide = sectionChanged && !wasPagerVisible)
                rebuildSpaceChips()
                if (fragmentList.size > 1 && viewBinding.viewPager.currentItem == 0) {
                    viewBinding.viewPager.setCurrentItem(1, animate)
                }
            }
            MainSection.TOOLS -> {
                if (viewBinding.mainSearchContainer.visibility == View.VISIBLE) closeSearchBar()
                viewBinding.spaceBarContainer.visibility = View.GONE
                hideSection(viewBinding.viewPager)
                hideSection(viewBinding.settingsContainer)
                revealSection(viewBinding.toolsView.root, shouldSlide = sectionChanged)
                syncToolsFloatingSwitch()
            }
            MainSection.SETTINGS -> {
                if (viewBinding.mainSearchContainer.visibility == View.VISIBLE) closeSearchBar()
                viewBinding.spaceBarContainer.visibility = View.GONE
                hideSection(viewBinding.viewPager)
                hideSection(viewBinding.toolsView.root)
                if (!settingsAttached) {
                    settingsAttached = true
                    supportFragmentManager.beginTransaction()
                        .replace(R.id.settingsContainer, SettingFragment())
                        .commitNowAllowingStateLoss()
                }
                revealSection(viewBinding.settingsContainer, shouldSlide = sectionChanged)
            }
        }
    }

    private fun initToolsHub() {
        val tools = viewBinding.toolsView
        tools.toolCardWebClone.setOnClickListener { showCreateWebCloneDialog() }
        tools.toolCardIpVpn.setOnClickListener { NetworkUiHelper.showGlobalIpAndVpnDialog(this) }
        tools.toolCardXrayVpn.setOnClickListener {
            XrayUiHelper.showXrayDialog(this) { intent -> xrayToolsConsentLauncher.launch(intent) }
        }
        tools.toolCardFloatingSwitch.setOnClickListener {
            tools.switchToolsFloating.toggle()
        }
        tools.toolCardFakeLocation.setOnClickListener {
            val targetSpace = if (currentUser >= 0) {
                currentUser
            } else {
                runCatching { BlackBoxCore.get().users.firstOrNull()?.id }.getOrNull() ?: 0
            }
            startActivity(Intent(this, FakeManagerActivity::class.java).putExtra("userID", targetSpace))
        }
        tools.toolCardGms.setOnClickListener { GmsManagerActivity.start(this) }
        tools.toolCardNotifCheck.setOnClickListener { ApprovalUiHelper.showNotificationChecklist(this) }
        tools.toolCardExport.setOnClickListener { startFullCloneExport() }
        tools.toolCardImport.setOnClickListener { startCloneImport() }
        syncToolsFloatingSwitch()
    }

    private fun syncToolsFloatingSwitch() {
        val sw = viewBinding.toolsView.switchToolsFloating
        val active = AppManager.mBlackBoxLoader.floatingBubbleEnable() &&
            FloatingBubbleService.canDrawOverlays(this)
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = active
        sw.setOnCheckedChangeListener { _, checked ->
            handleFloatingBubbleToggle(checked)
            syncToolsFloatingSwitch()
        }
    }

    fun scanUser() {
        try {
            val userList = BlackBoxCore.get().users.sortedBy { it.id }
            val expectedIds = listOf(AppsFragment.ALL_USERS_ID) + userList.map { it.id }.distinct()

            val existingIds = fragmentList.map { it.userID }.toSet()
            fragmentList.removeAll { it.userID !in expectedIds }
            expectedIds.filter { it !in existingIds }.forEach { missingId ->
                fragmentList.add(AppsFragment.newInstance(missingId))
            }

            val uniqueFragments = fragmentList.distinctBy { it.userID }
            if (uniqueFragments.size != fragmentList.size) {
                fragmentList.clear()
                fragmentList.addAll(uniqueFragments)
            }
            fragmentList.sortBy { it.userID }

            if (fragmentList.isEmpty()) {
                fragmentList.add(AppsFragment.newInstance(AppsFragment.ALL_USERS_ID))
            }

            mViewPagerAdapter.notifyDataSetChanged()
            val pos = viewBinding.viewPager.currentItem.coerceIn(0, fragmentList.lastIndex)
            currentUser = fragmentList[pos].userID
            updateSpaceHeaderState()
            rebuildSpaceChips()
            invalidateOptionsMenu()
        } catch (e: Exception) {
            Log.e(TAG, "Error in scanUser: ${e.message}")
        }
    }

    private fun updateSpaceHeaderState() {
        viewBinding.toolbarLayout.toolbar.subtitle = null
        viewBinding.btnRenameSpace.visibility = if (currentUser >= 0) View.VISIBLE else View.GONE
    }

    private val apkPathResult =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            try {
                if (result.resultCode == RESULT_OK) {
                    result.data?.let { data ->
                        val userId = data.getIntExtra("userID", currentUser)
                        val source = data.getStringExtra("source")
                        val customLabel = data.getStringExtra("customLabel")
                        if (!source.isNullOrBlank()) {
                            val targetFragment = fragmentList.firstOrNull { it.userID == userId }
                                ?: fragmentList.firstOrNull()
                            targetFragment?.installApk(source, customLabel)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling APK path result: ${e.message}")
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private fun checkNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (!UiPreferencesStore.hasPromptedNotificationPermission(this)) {
            UiPreferencesStore.markNotificationPermissionPrompted(this)
            runCatching {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun checkStoragePermission() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (!Environment.isExternalStorageManager()) {
                    showStoragePermissionDialog()
                }
            } else {
                if (ContextCompat.checkSelfPermission(
                        this,
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ) != PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        this,
                        android.Manifest.permission.READ_EXTERNAL_STORAGE
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    requestLegacyStoragePermission()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking storage permission: ${e.message}")
        }
    }

    private fun requestLegacyStoragePermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            ),
            STORAGE_PERMISSION_REQUEST_CODE
        )
    }

    private fun showStoragePermissionDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.storage_permission_title)
            .setMessage(R.string.storage_permission_message)
            .setPositiveButton(R.string.grant_permission) { _, _ -> openAllFilesAccessSettings() }
            .setNegativeButton(R.string.later, null)
            .setCancelable(false)
            .show()
    }

    private fun openAllFilesAccessSettings() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                storagePermissionResult.launch(intent)
            }
        } catch (e: Exception) {
            runCatching {
                storagePermissionResult.launch(
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                )
            }
        }
    }

    private val storagePermissionResult =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    private fun checkVpnPermission() {
        try {
            val vpnIntent = VpnService.prepare(this)
            if (vpnIntent != null) {
                vpnPermissionResult.launch(vpnIntent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking VPN permission: ${e.message}")
        }
    }

    private val vpnPermissionResult =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    private val overlayPermissionResult =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (FloatingBubbleService.canDrawOverlays(this)) {
                AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(true)
                FloatingBubbleService.syncState(this)
                invalidateOptionsMenu()
                showMainSnackbar(getString(R.string.floating_bubble_enabled))
            } else {
                AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(false)
                invalidateOptionsMenu()
            }
        }

    private val exportBackupResult =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val target = pendingSingleExport
            pendingSingleExport = null
            if (uri == null) return@registerForActivityResult
            CloneBackupUiHelper.exportToUri(
                context = this,
                singleClone = target,
                uri = uri,
                loadingHost = this
            ) { _, msg ->
                showMainSnackbar(msg)
            }
        }

    private val importBackupResult =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            CloneBackupUiHelper.inspectAndImportUri(
                context = this,
                uri = uri,
                loadingHost = this
            ) { restoredCount, msg ->
                if (restoredCount > 0) {
                    scanUser()
                    refreshAllFragments()
                }
                showMainSnackbar(msg)
            }
        }

    fun startSingleCloneExport(info: AppInfo) {
        pendingSingleExport = info
        exportBackupResult.launch(CloneBackupManager.buildSuggestedFilename(info.name, info.userId))
    }

    private fun startFullCloneExport() {
        if (!CloneBackupUiHelper.hasAnyClones()) {
            showMainSnackbar(getString(R.string.export_no_clones))
            return
        }
        pendingSingleExport = null
        exportBackupResult.launch(CloneBackupManager.buildSuggestedFilename())
    }

    private fun startCloneImport() {
        importBackupResult.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
    }

    private fun handleFloatingBubbleToggle(enable: Boolean) {
        if (enable && !FloatingBubbleService.canDrawOverlays(this)) {
            invalidateOptionsMenu()
            CloneBackupUiHelper.showOverlayPermissionDialog(this) { intent ->
                overlayPermissionResult.launch(intent)
            }
            return
        }
        AppManager.mBlackBoxLoader.invalidFloatingBubbleEnable(enable)
        FloatingBubbleService.syncState(this)
        invalidateOptionsMenu()
        showMainSnackbar(
            getString(if (enable) R.string.floating_bubble_enabled else R.string.floating_bubble_disabled)
        )
    }

    private fun showMainSnackbar(message: String) {
        Snackbar.make(
            findViewById(android.R.id.content),
            message,
            Snackbar.LENGTH_SHORT
        )
            .setBackgroundTint(ContextCompat.getColor(this, R.color.mc_surface_card_elevated))
            .setTextColor(ContextCompat.getColor(this, R.color.mc_text_primary))
            .show()
    }

    private fun showErrorDialog(message: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Error")
            .setMessage(message)
            .setPositiveButton(R.string.done) { _, _ -> finish() }
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        val iconTint = ContextCompat.getColor(this, R.color.mc_text_primary)
        menu?.let {
            for (i in 0 until it.size()) {
                it.getItem(i).icon?.let { drawable ->
                    val wrapped = DrawableCompat.wrap(drawable.mutate())
                    DrawableCompat.setTint(wrapped, iconTint)
                    it.getItem(i).icon = wrapped
                }
            }
        }
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu?): Boolean {
        val floatingActive = AppManager.mBlackBoxLoader.floatingBubbleEnable() &&
            FloatingBubbleService.canDrawOverlays(this)
        menu?.findItem(R.id.main_floating_bubble)?.icon?.let { drawable ->
            val wrapped = DrawableCompat.wrap(drawable.mutate())
            DrawableCompat.setTint(
                wrapped,
                ContextCompat.getColor(
                    this,
                    if (floatingActive) R.color.mc_primary else R.color.mc_text_primary
                )
            )
            menu.findItem(R.id.main_floating_bubble)?.icon = wrapped
        }
        menu?.findItem(R.id.rename_space)?.isVisible = (currentUser >= 0)
        menu?.findItem(R.id.stop_all_space)?.setTitle(
            if (currentUser == AppsFragment.ALL_USERS_ID) {
                R.string.stop_all_clones
            } else {
                R.string.stop_all_in_space
            }
        )
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.main_search -> {
                toggleSearchBar()
                true
            }
            R.id.main_check_ip -> {
                NetworkUiHelper.showGlobalIpAndVpnDialog(this)
                true
            }
            R.id.main_floating_bubble -> {
                val active = AppManager.mBlackBoxLoader.floatingBubbleEnable() &&
                    FloatingBubbleService.canDrawOverlays(this)
                handleFloatingBubbleToggle(!active)
                true
            }
            R.id.main_setting -> {
                SettingActivity.start(this)
                true
            }
            R.id.export_all_clones -> {
                startFullCloneExport()
                true
            }
            R.id.import_clone_backup -> {
                startCloneImport()
                true
            }
            R.id.fake_location -> {
                val targetSpace = if (currentUser >= 0) {
                    currentUser
                } else {
                    runCatching { BlackBoxCore.get().users.firstOrNull()?.id }.getOrNull() ?: 0
                }
                val intent = Intent(this, FakeManagerActivity::class.java).apply {
                    putExtra("userID", targetSpace)
                }
                startActivity(intent)
                true
            }
            R.id.main_gms -> {
                GmsManagerActivity.start(this)
                true
            }
            R.id.rename_space -> {
                if (currentUser >= 0) {
                    showRenameSpaceDialog(currentUser)
                }
                true
            }
            R.id.stop_all_space -> {
                stopAllAppsInCurrentSpace()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun stopAllAppsInCurrentSpace() {
        try {
            val targetUsers = if (currentUser == AppsFragment.ALL_USERS_ID) {
                BlackBoxCore.get().users.map { it.id }
            } else {
                listOf(currentUser)
            }
            for (uid in targetUsers) {
                val apps = BlackBoxCore.get().getInstalledApplications(0, uid)
                apps.forEach { app ->
                    runCatching { BlackBoxCore.get().stopPackage(app.packageName, uid) }
                }
            }
            val message = if (currentUser == AppsFragment.ALL_USERS_ID) {
                getString(R.string.stop_all_clones_done)
            } else {
                getString(R.string.stop_all_done, AppManager.getSpaceDisplayName(currentUser))
            }
            Snackbar.make(
                findViewById(android.R.id.content),
                message,
                Snackbar.LENGTH_SHORT
            )
                .setBackgroundTint(ContextCompat.getColor(this, R.color.mc_surface_card_elevated))
                .setTextColor(ContextCompat.getColor(this, R.color.mc_text_primary))
                .show()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping all apps: ${e.message}")
        }
    }
}
