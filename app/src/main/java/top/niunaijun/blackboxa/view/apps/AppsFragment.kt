package top.niunaijun.blackboxa.view.apps

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.fake.frameworks.BNotificationManager
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.data.AppsRepository
import top.niunaijun.blackboxa.databinding.DialogCloneSetupBinding
import top.niunaijun.blackboxa.databinding.DialogRenameCloneBinding
import top.niunaijun.blackboxa.databinding.FragmentAppsBinding
import top.niunaijun.blackboxa.databinding.SheetAppActionsBinding
import top.niunaijun.blackboxa.util.AppCategoryDetector
import top.niunaijun.blackboxa.util.BrowserTabBarHelper
import top.niunaijun.blackboxa.util.CloneDetailsInspector
import top.niunaijun.blackboxa.util.CloneLayoutMode
import top.niunaijun.blackboxa.util.CloneMetadataStore
import top.niunaijun.blackboxa.util.InjectionUtil
import top.niunaijun.blackboxa.util.NetworkIpChecker
import top.niunaijun.blackboxa.util.NetworkUiHelper
import top.niunaijun.blackboxa.util.RecentClonesStore
import top.niunaijun.blackboxa.util.ShortcutUtil
import top.niunaijun.blackboxa.util.UiPreferencesStore
import top.niunaijun.blackboxa.util.WebCloneStore
import top.niunaijun.blackboxa.util.inflate
import top.niunaijun.blackboxa.util.toast
import top.niunaijun.blackboxa.view.base.LoadingActivity
import top.niunaijun.blackboxa.view.main.MainActivity
import top.niunaijun.blackboxa.view.web.WebCloneActivity

class AppsFragment : Fragment() {

    val userID: Int
        get() = arguments?.getInt("userID", ALL_USERS_ID) ?: ALL_USERS_ID

    private lateinit var viewModel: AppsViewModel
    private lateinit var displayAdapter: CloneDisplayAdapter
    private lateinit var recentAdapter: RecentClonesAdapter
    private val viewBinding: FragmentAppsBinding by inflate()

    private var fullAppList: List<AppInfo> = emptyList()
    private var recentList: List<AppInfo> = emptyList()
    private var currentSearchQuery: String = ""
    private var pendingInstallSource: String? = null
    private var pendingInstallLabel: String? = null
    private var appliedLayoutMode: CloneLayoutMode? = null
    private var appliedGroupSameApp: Boolean? = null
    private var lastCategoryChipSignature: String? = null

    companion object {
        private const val TAG = "AppsFragment"
        const val ALL_USERS_ID = AppsRepository.ALL_USERS_ID

        fun newInstance(userID: Int): AppsFragment {
            return AppsFragment().apply {
                arguments = bundleOf("userID" to userID)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel = ViewModelProvider(this, InjectionUtil.getAppsFactory())[AppsViewModel::class.java]
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        recentAdapter = RecentClonesAdapter(
            onOpenClick = { app -> launchApp(app) },
            onQuickCloneClick = { app -> promptQuickClone(app) },
            onLongClick = { app -> showAppActionsSheet(app) }
        )
        viewBinding.rvRecentClones.layoutManager = LinearLayoutManager(
            requireContext(),
            LinearLayoutManager.HORIZONTAL,
            false
        )
        viewBinding.rvRecentClones.adapter = recentAdapter

        displayAdapter = CloneDisplayAdapter(
            onOpenClick = { app -> launchApp(app) },
            onMoreClick = { app -> showAppActionsSheet(app) },
            onQuickCloneClick = { app -> promptQuickClone(app) },
            onGroupQuickCloneClick = { pkg ->
                val rep = fullAppList.firstOrNull { it.packageName == pkg }
                if (rep != null) promptQuickClone(rep) else installApk(pkg)
            }
        ).apply {
            showSpaceAlways = (userID == ALL_USERS_ID)
        }

        viewBinding.recyclerView.adapter = displayAdapter
        viewBinding.recyclerView.setItemViewCacheSize(24)
        ensureLayoutManager(UiPreferencesStore.getMainLayoutMode(requireContext()))

        viewBinding.btnToggleGroup.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val next = !UiPreferencesStore.isMainGroupSameApp(ctx)
            UiPreferencesStore.setMainGroupSameApp(ctx, next)
            syncFilterBarButtons()
            applyFilterAndUpdateUi()
            showStatusSnackbar(
                getString(if (next) R.string.group_same_app_on else R.string.group_same_app_off)
            )
        }

        viewBinding.btnCycleLayout.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val nextMode = UiPreferencesStore.getMainLayoutMode(ctx).next()
            UiPreferencesStore.setMainLayoutMode(ctx, nextMode)
            ensureLayoutManager(nextMode)
            syncFilterBarButtons()
            applyFilterAndUpdateUi()
            showStatusSnackbar(
                getString(R.string.layout_changed_msg, getString(nextMode.labelRes))
            )
        }

        viewBinding.scrollContainer.setOnScrollChangeListener(
            NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                val dy = scrollY - oldScrollY
                if (dy > 12) {
                    (activity as? MainActivity)?.showFloatButton(false)
                } else if (dy < -12) {
                    (activity as? MainActivity)?.showFloatButton(true)
                }
            }
        )

        viewBinding.btnCloneFirst.setOnClickListener {
            (activity as? MainActivity)?.showCloneTypeChooser()
        }

        viewBinding.btnHeroQuickLaunch.setOnClickListener {
            val target = recentList.firstOrNull() ?: fullAppList.firstOrNull()
            if (target != null) {
                launchApp(target)
            } else {
                (activity as? MainActivity)?.showCloneTypeChooser()
            }
        }

        viewBinding.btnQuickLaunchSeeAll.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            UiPreferencesStore.setMainCategory(ctx, AppCategoryDetector.AppCategory.ALL.id)
            rebuildCategoryChips()
            applyFilterAndUpdateUi()
            viewBinding.scrollContainer.post {
                viewBinding.scrollContainer.smoothScrollTo(0, viewBinding.tvAppsSectionHeader.top)
            }
        }

        syncFilterBarButtons()
        return viewBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initData()
        pendingInstallSource?.let { source ->
            val label = pendingInstallLabel
            pendingInstallSource = null
            pendingInstallLabel = null
            installApk(source, label)
        }
    }

    override fun onStart() {
        super.onStart()
        try {
            BlackBoxCore.get().addServiceAvailableCallback {
                if (isAdded) {
                    viewModel.getInstalledAppsWithRetry(userID)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error registering service available callback: ${e.message}")
        }
        viewModel.getInstalledAppsWithRetry(userID)
    }

    override fun onResume() {
        super.onResume()
        val ctx = context ?: return
        val currentMode = UiPreferencesStore.getMainLayoutMode(ctx)
        val currentGroup = UiPreferencesStore.isMainGroupSameApp(ctx)
        val layoutChanged = (appliedLayoutMode != currentMode || appliedGroupSameApp != currentGroup)
        ensureLayoutManager(currentMode)
        syncFilterBarButtons()
        if (layoutChanged && this::displayAdapter.isInitialized) {
            applyFilterAndUpdateUi()
        }
    }

    fun getAppCount(): Int = fullAppList.size

    fun refreshApps() {
        if (this::viewModel.isInitialized && isAdded) {
            viewModel.getInstalledApps(userID)
        }
    }

    fun setSearchQuery(query: String) {
        currentSearchQuery = query.trim()
        if (this::displayAdapter.isInitialized && view != null) {
            applyFilterAndUpdateUi()
        }
    }

    private fun ensureLayoutManager(mode: CloneLayoutMode) {
        val ctx = context ?: return
        if (appliedLayoutMode == mode && viewBinding.recyclerView.layoutManager != null) return
        appliedLayoutMode = mode
        viewBinding.recyclerView.layoutManager =
            CloneDisplayAdapter.createLayoutManager(ctx, mode, displayAdapter)
    }

    private fun syncFilterBarButtons() {
        val ctx = context ?: return
        val grouped = UiPreferencesStore.isMainGroupSameApp(ctx)
        val layoutMode = UiPreferencesStore.getMainLayoutMode(ctx)

        val groupTint = ContextCompat.getColor(
            ctx,
            if (grouped) R.color.mc_primary else R.color.mc_text_secondary
        )
        ImageViewCompat.setImageTintList(
            viewBinding.btnToggleGroup,
            android.content.res.ColorStateList.valueOf(groupTint)
        )

        val layoutIcon = if (layoutMode == CloneLayoutMode.LIST) {
            R.drawable.ic_view_grid
        } else {
            R.drawable.ic_view_list
        }
        viewBinding.btnCycleLayout.setImageResource(layoutIcon)
        val layoutTint = ContextCompat.getColor(
            ctx,
            if (layoutMode != CloneLayoutMode.LIST) R.color.mc_primary else R.color.mc_text_secondary
        )
        ImageViewCompat.setImageTintList(
            viewBinding.btnCycleLayout,
            android.content.res.ColorStateList.valueOf(layoutTint)
        )
    }

    private fun rebuildCategoryChips() {
        val ctx = context ?: return
        val chipGroup = viewBinding.categoryChipGroup

        val presentIds = fullAppList.mapTo(mutableSetOf()) { it.categoryId }
        val savedCategory = UiPreferencesStore.getMainCategory(ctx)
        val effectiveCategory = if (savedCategory != AppCategoryDetector.AppCategory.ALL.id &&
            savedCategory !in presentIds
        ) {
            AppCategoryDetector.AppCategory.ALL.id
        } else {
            savedCategory
        }

        val visibleCategories = buildList {
            add(AppCategoryDetector.AppCategory.ALL)
            AppCategoryDetector.selectableCategories().forEach { cat ->
                if (cat.id in presentIds) add(cat)
            }
        }

        val signature = "${visibleCategories.joinToString(",") { it.id }}|$effectiveCategory"
        if (signature == lastCategoryChipSignature && chipGroup.childCount == visibleCategories.size) {
            return
        }
        lastCategoryChipSignature = signature
        chipGroup.removeAllViews()

        for (category in visibleCategories) {
            val chip = Chip(ctx, null, com.google.android.material.R.attr.chipStyle).apply {
                id = View.generateViewId()
                text = getString(category.labelRes)
                isCheckable = true
                isChecked = (category.id == effectiveCategory)
                chipBackgroundColor = ContextCompat.getColorStateList(ctx, R.color.bg_space_chip_selector)
                chipStrokeColor = ContextCompat.getColorStateList(ctx, R.color.stroke_space_chip_selector)
                chipStrokeWidth = resources.displayMetrics.density
                setTextColor(ContextCompat.getColorStateList(ctx, R.color.text_space_chip_selector))
                isCheckedIconVisible = false
                setEnsureMinTouchTargetSize(true)
                chipMinHeight = 36f * resources.displayMetrics.density
                chipCornerRadius = 8f * resources.displayMetrics.density
                setOnClickListener {
                    UiPreferencesStore.setMainCategory(ctx, category.id)
                    rebuildCategoryChips()
                    applyFilterAndUpdateUi()
                }
            }
            chipGroup.addView(chip)
        }
    }

    private fun initData() {
        viewBinding.loadingIndicator.visibility = View.VISIBLE

        viewModel.appsLiveData.observe(viewLifecycleOwner) { apps ->
            viewBinding.loadingIndicator.visibility = View.GONE
            if (apps != null) {
                fullAppList = apps
                rebuildCategoryChips()
                applyFilterAndUpdateUi()
                (activity as? MainActivity)?.refreshSpaceChips()
            }
        }

        viewModel.recentAppsLiveData.observe(viewLifecycleOwner) { recents ->
            recentList = recents ?: emptyList()
            if (this::recentAdapter.isInitialized) {
                recentAdapter.submitList(recentList)
            }
            if (this::displayAdapter.isInitialized && view != null) {
                updateRecentVisibility()
            }
        }

        viewModel.outcomeLiveData.observe(viewLifecycleOwner) { outcome ->
            if (outcome == null) return@observe
            viewModel.outcomeLiveData.value = null
            hideLoading()

            if (outcome.success && outcome.isInstallAction && outcome.packageName != null) {
                handleSuccessfulClone(outcome.packageName, outcome.userId)
                if (this.userID >= 0 && outcome.userId != this.userID) {
                    (activity as? MainActivity)?.switchToAllTabAndRefresh()
                } else {
                    (activity as? MainActivity)?.scanUser()
                    (activity as? MainActivity)?.refreshAllFragments()
                }
            } else {
                (activity as? MainActivity)?.scanUser()
                (activity as? MainActivity)?.refreshAllFragments()
                showStatusSnackbar(outcome.message)
            }
        }

        viewModel.launchLiveData.observe(viewLifecycleOwner) { success ->
            if (success == null) return@observe
            viewModel.launchLiveData.value = null
            hideLoading()
            if (!success) {
                toast(R.string.start_fail)
            }
        }
    }

    private fun handleSuccessfulClone(packageName: String, actualUserId: Int) {
        val ctx = context ?: return
        val appInfo = ShortcutUtil.loadClonedAppInfo(ctx, packageName, actualUserId)
        if (appInfo == null) {
            showStatusSnackbar(getString(R.string.install_success))
            return
        }
        val clonedApp = appInfo.copy(userId = actualUserId)

        if (AppManager.mBlackBoxLoader.autoPinShortcut()) {
            val result = ShortcutUtil.requestAutoPinShortcut(ctx, actualUserId, clonedApp)
            applyFilterAndUpdateUi()
            when (result) {
                ShortcutUtil.PinResult.PERMISSION_REQUIRED,
                ShortcutUtil.PinResult.UNSUPPORTED -> {
                    ShortcutUtil.showShortcutPermissionDialog(ctx)
                }
                ShortcutUtil.PinResult.REQUESTED,
                ShortcutUtil.PinResult.UPDATED -> {
                    showStatusSnackbar(
                        message = getString(R.string.cloned_ready_msg, clonedApp.name),
                        actionLabel = getString(R.string.open_now)
                    ) {
                        launchApp(clonedApp)
                    }
                }
            }
        } else {
            showStatusSnackbar(
                message = getString(R.string.cloned_ready_msg, clonedApp.name),
                actionLabel = getString(R.string.add_to_home_screen)
            ) {
                when (ShortcutUtil.requestAutoPinShortcut(ctx, actualUserId, clonedApp)) {
                    ShortcutUtil.PinResult.PERMISSION_REQUIRED,
                    ShortcutUtil.PinResult.UNSUPPORTED -> ShortcutUtil.showShortcutPermissionDialog(ctx)
                    ShortcutUtil.PinResult.REQUESTED -> toast(getString(R.string.shortcut_sent_toast, clonedApp.name))
                    ShortcutUtil.PinResult.UPDATED -> toast(getString(R.string.shortcut_updated_toast, clonedApp.name))
                }
            }
        }
    }

    private fun updateRecentVisibility() {
        val isAllSpace = userID == ALL_USERS_ID
        val notSearching = currentSearchQuery.isBlank()
        viewBinding.heroBannerCard.visibility =
            if (isAllSpace && notSearching && fullAppList.isNotEmpty()) View.VISIBLE else View.GONE
        val showRecents = isAllSpace && recentList.isNotEmpty() && notSearching
        viewBinding.recentSectionContainer.visibility = if (showRecents) View.VISIBLE else View.GONE
        viewBinding.tvAppsSectionHeader.visibility =
            if (fullAppList.isNotEmpty()) View.VISIBLE else View.GONE
        viewBinding.tvClonedAppsCount.text =
            if (fullAppList.isNotEmpty()) "  ·  ${fullAppList.size}" else ""
    }

    private fun applyFilterAndUpdateUi() {
        val ctx = context ?: return
        val layoutMode = UiPreferencesStore.getMainLayoutMode(ctx)
        val groupSameApp = UiPreferencesStore.isMainGroupSameApp(ctx)
        val savedCat = UiPreferencesStore.getMainCategory(ctx)
        val presentCats = fullAppList.mapTo(mutableSetOf()) { it.categoryId }
        val activeCat = if (savedCat != AppCategoryDetector.AppCategory.ALL.id && savedCat !in presentCats) {
            AppCategoryDetector.AppCategory.ALL.id
        } else {
            savedCat
        }

        appliedGroupSameApp = groupSameApp
        ensureLayoutManager(layoutMode)

        val activeCloneKey = recentList.firstOrNull()?.let { it.userId to it.packageName }
        val rows = CloneDisplayHelper.buildDisplayRows(
            clones = fullAppList,
            searchQuery = currentSearchQuery,
            categoryId = activeCat,
            groupSameApp = groupSameApp,
            activeKey = activeCloneKey,
            singletonsHeaderTitle = getString(R.string.group_single_apps),
            spaceNameResolver = { uid -> AppManager.getSpaceDisplayName(uid) }
        )

        displayAdapter.submitRows(rows, layoutMode)
        updateRecentVisibility()
        val hasMultipleCategories = presentCats.size > 1

        when {
            fullAppList.isEmpty() -> {
                viewBinding.filterViewBar.visibility = View.GONE
                viewBinding.scrollContainer.visibility = View.GONE
                viewBinding.emptySearchContainer.visibility = View.GONE
                viewBinding.emptyStateContainer.visibility = View.VISIBLE
                if (userID == ALL_USERS_ID) {
                    viewBinding.tvEmptyTitle.setText(R.string.empty_all_title)
                } else {
                    viewBinding.tvEmptyTitle.text = getString(
                        R.string.empty_space_title,
                        AppManager.getSpaceDisplayName(userID)
                    )
                }
            }
            rows.isEmpty() -> {
                viewBinding.filterViewBar.visibility = if (hasMultipleCategories) View.VISIBLE else View.GONE
                viewBinding.scrollContainer.visibility = View.VISIBLE
                viewBinding.emptyStateContainer.visibility = View.GONE
                viewBinding.emptySearchContainer.visibility = View.VISIBLE
            }
            else -> {
                viewBinding.filterViewBar.visibility = if (hasMultipleCategories) View.VISIBLE else View.GONE
                viewBinding.emptyStateContainer.visibility = View.GONE
                viewBinding.emptySearchContainer.visibility = View.GONE
                viewBinding.scrollContainer.visibility = View.VISIBLE
            }
        }
    }

    private fun promptQuickClone(info: AppInfo) {
        val ctx = context ?: return
        if (WebCloneStore.isWebClonePackage(info.packageName)) {
            val baseDomain = info.originalName.ifBlank { info.name }
            val suggested = "$baseDomain ${info.totalClones + 1}"
            (activity as? MainActivity)?.showCreateWebCloneDialog(
                prefillUrl = info.sourceDir,
                prefillName = suggested
            )
            return
        }
        val nextUserId = (activity as? MainActivity)?.getNextCloneTargetUserId(info.packageName)
            ?: (info.userId + 1)
        val targetSpaceName = AppManager.getSpaceDisplayName(nextUserId)
        val baseOriginal = info.originalName.ifBlank { info.name }

        val setupBinding = DialogCloneSetupBinding.inflate(layoutInflater)
        setupBinding.ivCloneSetupIcon.setImageDrawable(
            info.icon ?: ContextCompat.getDrawable(ctx, R.drawable.ic_brand_logo)
        )
        setupBinding.tvCloneSetupOriginalName.text = baseOriginal
        setupBinding.tvCloneSetupTargetSpace.text = targetSpaceName

        val suggested = "$baseOriginal ${info.totalClones + 1}"
        setupBinding.etCloneCustomName.setText(suggested)
        setupBinding.etCloneCustomName.selectAll()

        MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.clone_setup_title, targetSpaceName))
            .setView(setupBinding.root)
            .setPositiveButton(R.string.clone_now) { _, _ ->
                val chosenLabel = setupBinding.etCloneCustomName.text?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() && it != baseOriginal }
                installApk(info.packageName, chosenLabel)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showRenameCloneDialog(info: AppInfo) {
        val ctx = context ?: return
        val renameBinding = DialogRenameCloneBinding.inflate(layoutInflater)
        renameBinding.etRenameClone.setText(info.name)
        renameBinding.etRenameClone.selectAll()

        val applyNewName: (String?) -> Unit = { chosen ->
            CloneMetadataStore.setCustomLabel(ctx, info.userId, info.packageName, chosen)
            val resolved = chosen?.trim()?.takeIf { it.isNotEmpty() } ?: info.originalName
            if (WebCloneStore.isWebClonePackage(info.packageName)) {
                WebCloneStore.getProfileByPackage(ctx, info.packageName)?.let { profile ->
                    WebCloneStore.updateProfile(ctx, profile.copy(name = resolved))
                }
            }
            ShortcutUtil.updatePinnedShortcutLabelIfPresent(ctx, info.userId, info, resolved)
            (activity as? MainActivity)?.refreshAllFragments()
            showStatusSnackbar(getString(R.string.rename_clone_saved, resolved))
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.rename_clone)
            .setView(renameBinding.root)
            .setPositiveButton(R.string.done) { _, _ ->
                val typed = renameBinding.etRenameClone.text?.toString()?.trim()
                val normalized = typed?.takeIf { it.isNotEmpty() && it != info.originalName }
                applyNewName(normalized)
            }
            .setNeutralButton(R.string.reset_original_name) { _, _ ->
                applyNewName(null)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showCategoryPickerDialog(info: AppInfo) {
        val ctx = context ?: return
        val categories = AppCategoryDetector.selectableCategories()
        val labels = categories.map { getString(it.labelRes) }.toTypedArray()
        val currentIdx = categories.indexOfFirst { it.id == info.categoryId }.coerceAtLeast(0)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.change_category)
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                CloneMetadataStore.setCategoryOverride(
                    ctx,
                    info.userId,
                    info.packageName,
                    categories[which].id
                )
                dialog.dismiss()
                (activity as? MainActivity)?.refreshAllFragments()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAppActionsSheet(info: AppInfo) {
        val ctx = context ?: return
        val appUserId = info.userId
        val dialog = BottomSheetDialog(ctx)
        val sheetBinding = SheetAppActionsBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)

        sheetBinding.ivSheetIcon.setImageDrawable(
            info.icon ?: ContextCompat.getDrawable(ctx, R.drawable.ic_brand_logo)
        )
        val isWebClone = WebCloneStore.isWebClonePackage(info.packageName)
        sheetBinding.tvSheetAppName.text = info.name
        sheetBinding.tvSheetPackage.text = when {
            isWebClone -> info.sourceDir
            info.name != info.originalName && info.originalName.isNotBlank() ->
                "${info.originalName} · ${info.packageName}"
            else -> info.packageName
        }
        sheetBinding.tvSheetSpace.text = AppManager.getSpaceDisplayName(appUserId)

        val isPinned = ShortcutUtil.isShortcutPinned(ctx, appUserId, info.packageName)
        if (isPinned) {
            sheetBinding.tvSheetPinStatus.text = getString(R.string.shortcut_already_on_home)
            sheetBinding.tvSheetPinStatus.setBackgroundResource(R.drawable.bg_pill_success)
            sheetBinding.tvSheetPinStatus.setTextColor(
                ContextCompat.getColor(ctx, R.color.mc_on_success_container)
            )
            sheetBinding.tvAddHomeTitle.text = getString(R.string.add_another_home_icon)
        } else {
            sheetBinding.tvSheetPinStatus.text = getString(R.string.shortcut_not_on_home)
            sheetBinding.tvSheetPinStatus.setBackgroundResource(R.drawable.bg_pill_muted)
            sheetBinding.tvSheetPinStatus.setTextColor(
                ContextCompat.getColor(ctx, R.color.mc_text_secondary)
            )
            sheetBinding.tvAddHomeTitle.text = getString(R.string.add_to_home_screen)
        }

        val currentCategory = AppCategoryDetector.AppCategory.fromId(info.categoryId)
            ?: AppCategoryDetector.AppCategory.OTHER
        sheetBinding.tvSheetCategoryValue.text = getString(currentCategory.labelRes)
        sheetBinding.tvPinFavoriteTitle.setText(
            if (info.isFavorite) R.string.unpin_from_top else R.string.pin_to_top
        )

        sheetBinding.switchCloneNotifications.setOnCheckedChangeListener(null)
        sheetBinding.switchCloneNotifications.isChecked = info.notificationsEnabled
        sheetBinding.switchCloneNotifications.setOnCheckedChangeListener { _, isChecked ->
            CloneMetadataStore.setNotificationEnabled(ctx, appUserId, info.packageName, isChecked)
            if (!isChecked) {
                runCatching { BNotificationManager.get().cancelAllNotifications(info.packageName, appUserId) }
            }
            (activity as? MainActivity)?.refreshAllFragments()
        }
        sheetBinding.rowCloneNotifications.setOnClickListener {
            sheetBinding.switchCloneNotifications.toggle()
        }

        val savedProxy = CloneMetadataStore.getProxyConfig(ctx, appUserId, info.packageName)
        sheetBinding.tvSheetNetworkSubtitle.text = when {
            savedProxy.isActive() -> getString(R.string.clone_network_proxy_subtitle, savedProxy.summary())
            info.requireVpn -> getString(R.string.clone_network_vpn_guard_subtitle)
            else -> getString(R.string.clone_network_default_subtitle)
        }
        sheetBinding.actionCloneNetwork.setOnClickListener {
            dialog.dismiss()
            NetworkUiHelper.showCloneNetworkDialog(ctx, info) {
                (activity as? MainActivity)?.refreshAllFragments()
            }
        }

        sheetBinding.rowCloneNotifications.visibility = if (isWebClone) View.GONE else View.VISIBLE
        sheetBinding.actionExportClone.visibility = View.VISIBLE
        sheetBinding.actionStop.visibility = if (isWebClone) View.GONE else View.VISIBLE
        if (isWebClone) {
            sheetBinding.tvCloneNextSubtitle.text = info.originalName
        } else {
            val nextUserId = (activity as? MainActivity)?.getNextCloneTargetUserId(info.packageName)
                ?: (appUserId + 1)
            sheetBinding.tvCloneNextSubtitle.text = getString(
                R.string.clone_to_next_space_subtitle,
                AppManager.getSpaceDisplayName(nextUserId)
            )
        }

        sheetBinding.actionAddHome.setOnClickListener {
            dialog.dismiss()
            ShortcutUtil.showCustomizeShortcutDialog(ctx, appUserId, info) { result ->
                when (result) {
                    ShortcutUtil.PinResult.PERMISSION_REQUIRED,
                    ShortcutUtil.PinResult.UNSUPPORTED -> ShortcutUtil.showShortcutPermissionDialog(ctx)
                    ShortcutUtil.PinResult.REQUESTED -> {
                        showStatusSnackbar(getString(R.string.shortcut_sent_toast, info.name))
                    }
                    ShortcutUtil.PinResult.UPDATED -> {
                        showStatusSnackbar(getString(R.string.shortcut_updated_toast, info.name))
                    }
                }
                (activity as? MainActivity)?.refreshAllFragments()
            }
        }

        sheetBinding.actionOpen.setOnClickListener {
            dialog.dismiss()
            if (isWebClone) {
                launchWebCloneStandalone(info)
            } else {
                launchApp(info)
            }
        }

        sheetBinding.actionOpenInTab.visibility = if (isWebClone) View.VISIBLE else View.GONE
        sheetBinding.actionOpenInTab.setOnClickListener {
            dialog.dismiss()
            launchAppInTab(info)
        }

        sheetBinding.actionCloneDetails.setOnClickListener {
            dialog.dismiss()
            CloneDetailsInspector.showDialog(
                ctx,
                info,
                onOpenInTab = if (isWebClone) ({ launchAppInTab(info) }) else null
            )
        }

        sheetBinding.actionRenameClone.setOnClickListener {
            dialog.dismiss()
            showRenameCloneDialog(info)
        }

        sheetBinding.actionPinFavorite.setOnClickListener {
            dialog.dismiss()
            CloneMetadataStore.setPinnedFavorite(ctx, appUserId, info.packageName, !info.isFavorite)
            (activity as? MainActivity)?.refreshAllFragments()
        }

        sheetBinding.actionChangeCategory.setOnClickListener {
            dialog.dismiss()
            showCategoryPickerDialog(info)
        }

        sheetBinding.actionCloneNextSpace.setOnClickListener {
            dialog.dismiss()
            promptQuickClone(info)
        }

        sheetBinding.actionExportClone.setOnClickListener {
            dialog.dismiss()
            (activity as? MainActivity)?.startSingleCloneExport(info)
        }

        sheetBinding.actionStop.setOnClickListener {
            dialog.dismiss()
            stopApk(info)
        }

        sheetBinding.actionClear.setOnClickListener {
            dialog.dismiss()
            clearApk(info)
        }

        sheetBinding.actionRemove.setOnClickListener {
            dialog.dismiss()
            if (info.isXpModule) {
                toast(R.string.uninstall_module_toast)
            } else {
                unInstallApk(info)
            }
        }

        dialog.show()
    }

    private fun launchWebCloneStandalone(info: AppInfo, bypassVpnGuard: Boolean = false) {
        val ctx = context ?: return
        if (!bypassVpnGuard && info.requireVpn && !NetworkIpChecker.isVpnActive(ctx)) {
            NetworkUiHelper.showVpnGuardPrompt(ctx, info) {
                launchWebCloneStandalone(info, bypassVpnGuard = true)
            }
            return
        }
        val profile = WebCloneStore.getProfileByPackage(ctx, info.packageName)
        if (profile != null) {
            RecentClonesStore.recordClone(ctx, info.userId, info.packageName)
            WebCloneActivity.launch(ctx, profile)
            suppressLaunchAnimation(ctx)
        } else {
            toast(R.string.start_fail)
        }
    }

    @Suppress("DEPRECATION") // overridePendingTransition(0, 0): tab opens must be instant
    private fun suppressLaunchAnimation(context: Context?) {
        (context as? Activity)?.overridePendingTransition(0, 0)
    }

    private fun launchAppInTab(info: AppInfo, bypassVpnGuard: Boolean = false) {
        val ctx = context ?: return
        val hostActivity = activity ?: return
        if (!bypassVpnGuard && info.requireVpn && !NetworkIpChecker.isVpnActive(ctx)) {
            NetworkUiHelper.showVpnGuardPrompt(ctx, info) {
                launchAppInTab(info, bypassVpnGuard = true)
            }
            return
        }
        if (WebCloneStore.isWebClonePackage(info.packageName)) {
            val profile = WebCloneStore.getProfileByPackage(ctx, info.packageName)
            if (profile != null) {
                (hostActivity as? MainActivity)?.openWebCloneInAppTab(profile)
                    ?: run {
                        WebCloneActivity.launch(ctx, profile)
                        suppressLaunchAnimation(ctx)
                    }
            } else {
                toast(R.string.start_fail)
            }
            return
        }
        BrowserTabBarHelper.openCloneInTab(hostActivity, info)
    }

    private fun launchApp(info: AppInfo, bypassVpnGuard: Boolean = false) {
        val ctx = context
        if (!bypassVpnGuard && ctx != null && info.requireVpn && !NetworkIpChecker.isVpnActive(ctx)) {
            NetworkUiHelper.showVpnGuardPrompt(ctx, info) {
                launchApp(info, bypassVpnGuard = true)
            }
            return
        }
        if (WebCloneStore.isWebClonePackage(info.packageName) && ctx != null) {
            val profile = WebCloneStore.getProfileByPackage(ctx, info.packageName)
            if (profile != null) {
                // Open Website Clones directly inside MaxCloner's In-App Tab Bar!
                (activity as? MainActivity)?.openWebCloneInAppTab(profile)
                    ?: run {
                        WebCloneActivity.launch(ctx, profile)
                        suppressLaunchAnimation(ctx)
                    }
            } else {
                toast(R.string.start_fail)
            }
            return
        }
        try {
            showLoading(getString(R.string.opening_app_progress, info.name))
            viewModel.launchApk(info.packageName, info.userId)
        } catch (e: Exception) {
            Log.e(TAG, "Error launching app: ${e.message}")
            hideLoading()
        }
    }

    private fun unInstallApk(info: AppInfo) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.uninstall_app)
            .setMessage(getString(R.string.uninstall_app_hint, info.name))
            .setPositiveButton(R.string.app_remove) { _, _ ->
                showLoading(getString(R.string.removing_clone_progress))
                viewModel.unInstall(info.packageName, info.userId)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun stopApk(info: AppInfo) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.app_stop)
            .setMessage(getString(R.string.app_stop_hint, info.name))
            .setPositiveButton(R.string.app_stop) { _, _ ->
                try {
                    BlackBoxCore.get().stopPackage(info.packageName, info.userId)
                    showStatusSnackbar(getString(R.string.is_stop, info.name))
                } catch (e: Exception) {
                    Log.e(TAG, "Error stopping app: ${e.message}")
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun clearApk(info: AppInfo) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.app_clear)
            .setMessage(getString(R.string.app_clear_hint, info.name))
            .setPositiveButton(R.string.app_clear) { _, _ ->
                showLoading(getString(R.string.clearing_data_progress))
                viewModel.clearApkData(info.packageName, info.userId)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun installApk(source: String, customLabel: String? = null) {
        if (!this::viewModel.isInitialized) {
            pendingInstallSource = source
            pendingInstallLabel = customLabel
            return
        }
        try {
            showLoading(getString(R.string.cloning_app_progress))
            viewModel.install(source, userID, customLabel)
        } catch (e: Exception) {
            Log.e(TAG, "Error installing APK: ${e.message}")
            hideLoading()
        }
    }

    private fun showStatusSnackbar(
        message: String,
        actionLabel: String? = null,
        action: (() -> Unit)? = null
    ) {
        val anchorHost = activity?.findViewById<View>(android.R.id.content) ?: return
        val ctx = context ?: return
        val snackbar = Snackbar.make(anchorHost, message, Snackbar.LENGTH_LONG)
            .setBackgroundTint(ContextCompat.getColor(ctx, R.color.mc_surface_card_elevated))
            .setTextColor(ContextCompat.getColor(ctx, R.color.mc_text_primary))
        if (actionLabel != null && action != null) {
            snackbar.setActionTextColor(ContextCompat.getColor(ctx, R.color.mc_primary))
            snackbar.setAction(actionLabel) { action() }
        }
        snackbar.show()
    }

    private fun showLoading(message: String? = null) {
        (activity as? LoadingActivity)?.showLoading(message)
    }

    private fun hideLoading() {
        (activity as? LoadingActivity)?.hideLoading()
    }
}
