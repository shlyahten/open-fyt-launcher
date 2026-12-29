package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import com.android.launcher9.databinding.ActivityLauncherBinding
import com.android.launcher9.databinding.ActivityMainBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Делегат нижней панели дока (`DockPrefs`), App Drawer (7 колонок + поиск + `PACKAGE_*`)
 * и `overviewPanel` (обои / настройки).
 */
class DockDrawerDelegate(
    private val context: Context,
    private val mainBinding: ActivityMainBinding,
    private val binding: ActivityLauncherBinding,
    private val scope: CoroutineScope,
    private val onExternalLaunch: () -> Unit,
    private val onCloseMenus: () -> Unit,
    private val onHidePipForDrawer: () -> Unit,
    private val onRestorePipAfterDrawer: () -> Unit,
    private val onHidePipForModal: () -> Unit,
    private val onRestorePipAfterModal: () -> Unit,
    private val onPickWallpaperImage: () -> Unit,
    private val onWallpaperChanged: () -> Unit,
    private val onBeforeSettingsShortClick: () -> Boolean = { false },
    private val onSettingsLongPress: () -> Unit = {},
) {
    private data class DockRenderKey(
        val packages: List<String>,
        val themedIcons: Boolean,
        val seedRgb: Int,
        val installedSet: Set<String>,
    )

    private data class ResolvedDockSlot(
        val pkg: String,
        val launch: Intent?,
        val label: String,
    )

    private val wallpaperPicker = WallpaperPickerDelegate(
        context = context,
        mainBinding = mainBinding,
        scope = scope,
        onHidePipForModal = onHidePipForModal,
        onRestorePipAfterModal = onRestorePipAfterModal,
        onWallpaperChanged = onWallpaperChanged,
    )

    private var drawerAdapter: AppDrawerAdapter? = null
    private var packageReceiverRegistered = false
    private var drawerLoadJob: Job? = null
    private var dockBuildJob: Job? = null
    private var refreshDebounceJob: Job? = null
    private var localeObserveJob: Job? = null
    private var lastDockKey: DockRenderKey? = null

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_PACKAGE_REMOVED &&
                intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            ) {
                return
            }
            val pkg = intent.data?.schemeSpecificPart
            scheduleCatalogRefresh(pkg, syncNavi = true)
        }
    }

    fun isDrawerVisible(): Boolean = mainBinding.panelDrawer.isVisible
    fun isOverviewVisible(): Boolean = mainBinding.overviewPanel.isVisible
    fun isWallpaperPickerVisible(): Boolean = wallpaperPicker.isVisible()
    fun closeOverview() {
        mainBinding.overviewPanel.isVisible = false
    }

    fun bind() {
        setupDrawer()
        registerPackageReceiver()
        observeLocaleEvents()
        buildDock()

        mainBinding.btnApps.setOnClickListener {
            if (isDrawerVisible()) hideDrawerPanel() else showDrawerPanel()
        }
        binding.cardApps.setOnLongClickListener {
            UiUtils.showAppPicker(context, context.getString(R.string.menu_add_dock)) { pkg ->
                DockPrefs.add(context, pkg)
                buildDock()
            }
            true
        }
        mainBinding.btnSettings.setOnClickListener {
            if (onBeforeSettingsShortClick()) return@setOnClickListener
            UiUtils.openPackageOr(
                context,
                "com.syu.settings",
                Intent(context, SettingsActivity::class.java),
                onExternalLaunch,
            )
        }
        mainBinding.btnSettings.setOnLongClickListener {
            onSettingsLongPress()
            onExternalLaunch()
            context.startActivity(Intent(context, SettingsActivity::class.java))
            true
        }
        mainBinding.wallpaperButton.setOnClickListener { setWallpaper() }
        mainBinding.btnWallpaperDone.setOnClickListener { hideWallpaperPicker() }
        mainBinding.btnWallpaperGallery.setOnClickListener {
            mainBinding.wallpaperPanel.isVisible = false
            onPickWallpaperImage()
        }
        mainBinding.settingsButton.setOnClickListener {
            mainBinding.overviewPanel.isVisible = false
            onExternalLaunch()
            context.startActivity(Intent(context, SettingsActivity::class.java))
        }
        binding.root.setOnClickListener {
            if (mainBinding.overviewPanel.isVisible) {
                mainBinding.overviewPanel.isVisible = false
            }
        }
        binding.root.setOnLongClickListener {
            hideDrawerPanel()
            hideWallpaperPicker()
            onCloseMenus()
            mainBinding.overviewPanel.bringToFront()
            mainBinding.overviewPanel.isVisible = true
            true
        }
    }

    fun buildDock(force: Boolean = false) {
        dockBuildJob?.cancel()
        dockBuildJob = scope.launch {
            val entries = DockPrefs.load(context)
            val palette = M3ThemeEngine.currentWallpaperPalette(context)
            val themedIcons = M3ThemeEngine.isDrawerThemedIconsEnabled(context)

            val resolved = withContext(Dispatchers.IO) {
                val catalog = AppCatalogLoader.loadEntries(context)
                val catalogMap = catalog.associateBy { it.pkg }
                val pm = context.packageManager
                entries.map { pkg ->
                    val launch = pm.getLaunchIntentForPackage(pkg)
                    val label = if (launch != null) {
                        catalogMap[pkg]?.label ?: runCatching {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        }.getOrDefault(pkg)
                    } else {
                        pkg
                    }
                    ResolvedDockSlot(pkg = pkg, launch = launch, label = label)
                }
            }

            val installedSet = resolved.mapNotNull { slot ->
                if (slot.launch != null) slot.pkg else null
            }.toSet()
            val key = DockRenderKey(
                packages = entries,
                themedIcons = themedIcons,
                seedRgb = palette.seedRgb,
                installedSet = installedSet,
            )
            if (!force && lastDockKey == key && binding.appRow.childCount > 0) {
                return@launch
            }
            lastDockKey = key
            renderDockViews(resolved, palette, themedIcons)
        }
    }

    private fun renderDockViews(
        resolved: List<ResolvedDockSlot>,
        palette: M3ColorPalette,
        themedIcons: Boolean,
    ) {
        val iconPx = UiScale.dimPx(context, R.dimen.dock_icon_size)
        val inflater = LayoutInflater.from(context)
        binding.appRow.removeAllViews()
        resolved.forEachIndexed { index, slot ->
            val item = inflater.inflate(R.layout.item_dock_app, binding.appRow, false)
            UiScale.scaleViewTree(context, item)
            val icon = item.findViewById<ImageView>(R.id.ivDockIcon)
            val label = item.findViewById<TextView>(R.id.tvDockLabel)
            val launch = slot.launch
            if (launch != null) {
                M3ThemeEngine.applyAppIconStyle(icon, label, themedIcons, palette)
                label.text = slot.label
                item.setOnClickListener {
                    onExternalLaunch()
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                }
                val cached = ServiceLocator.icons.peek(slot.pkg, iconPx, stripBackdrop = themedIcons)
                if (cached != null) {
                    icon.setImageBitmap(cached)
                } else {
                    scope.launch {
                        ServiceLocator.icons.load(slot.pkg, iconPx, stripBackdrop = themedIcons)
                            ?.let { icon.setImageBitmap(it) }
                            ?: icon.setImageResource(R.drawable.ic_apps)
                    }
                }
            } else {
                bindDockAddAppearance(icon, label, palette)
                item.setOnClickListener {
                    UiUtils.showAppPicker(context, context.getString(R.string.menu_replace_dock)) { picked ->
                        DockPrefs.replace(context, index, picked)
                        buildDock()
                    }
                }
            }
            item.setOnLongClickListener {
                showDockItemMenu(slot.pkg)
                true
            }
            binding.appRow.addView(item)
        }
        // Если пользователь убрал слоты из дока (меньше 5), показываем кнопку «+» для добавления.
        if (resolved.size < DockPrefs.DEFAULT.size) {
            val addItem = inflater.inflate(R.layout.item_dock_app, binding.appRow, false)
            UiScale.scaleViewTree(context, addItem)
            val icon = addItem.findViewById<ImageView>(R.id.ivDockIcon)
            val label = addItem.findViewById<TextView>(R.id.tvDockLabel)
            bindDockAddAppearance(icon, label, palette)
            addItem.setOnClickListener {
                UiUtils.showAppPicker(context, context.getString(R.string.menu_add_dock)) { picked ->
                    DockPrefs.add(context, picked)
                    buildDock()
                }
            }
            binding.appRow.addView(addItem)
        }
    }

    private fun bindDockAddAppearance(icon: ImageView, label: TextView, palette: M3ColorPalette) {
        icon.setPadding(0, 0, 0, 0)
        icon.clearColorFilter()
        icon.background = null
        icon.scaleType = ImageView.ScaleType.FIT_XY
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiScale.pxF(context, 22f)
            setColor(palette.surfaceContainerHighest)
        }
        val plus = ContextCompat.getDrawable(context, R.drawable.ic_add)?.mutate()?.apply {
            setTint(palette.primary)
        }
        icon.setImageDrawable(
            if (plus != null) {
                LayerDrawable(arrayOf(bg, InsetDrawable(plus, UiScale.px(context, 44))))
            } else {
                bg
            }
        )
        label.text = context.getString(R.string.dock_add_slot)
        label.setTextColor(palette.onSurfaceVariant)
    }

    fun hideDrawerPanel() {
        if (!mainBinding.panelDrawer.isVisible) return
        mainBinding.panelDrawer.isVisible = false
        mainBinding.etDrawerSearch.setText("")
        M3ThemeEngine.styleAppsButton(
            mainBinding.btnApps,
            active = false,
            M3ThemeEngine.currentWallpaperPalette(context),
        )
        onRestorePipAfterDrawer()
    }

    fun destroy() {
        drawerLoadJob?.cancel()
        dockBuildJob?.cancel()
        refreshDebounceJob?.cancel()
        localeObserveJob?.cancel()
        if (packageReceiverRegistered) {
            context.unregisterReceiver(packageReceiver)
            packageReceiverRegistered = false
        }
        drawerAdapter?.shutdown()
    }

    private fun setupDrawer() {
        val adapter = AppDrawerAdapter(
            onClick = { entry ->
                hideDrawerPanel()
                onExternalLaunch()
                context.packageManager.getLaunchIntentForPackage(entry.pkg)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                }
            },
            onLongClick = { _, entry -> showDrawerItemMenu(entry) },
        )
        drawerAdapter = adapter
        refreshDrawerStyle()
        mainBinding.rvAppDrawer.layoutManager = GridLayoutManager(context, 7)
        mainBinding.rvAppDrawer.adapter = adapter
        mainBinding.btnDrawerClose.setOnClickListener { hideDrawerPanel() }
        mainBinding.etDrawerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.filter(s?.toString().orEmpty())
            }
        })
        reloadDrawerEntries()
    }

    private fun reloadDrawerEntries(forceRefresh: Boolean = false) {
        AppCatalogLoader.peekCached()?.takeIf { !forceRefresh }?.let { cached ->
            applyDrawerEntries(cached)
            return
        }
        drawerLoadJob?.cancel()
        drawerLoadJob = scope.launch {
            val entries = AppCatalogLoader.loadEntries(context, forceRefresh = forceRefresh)
            applyDrawerEntries(entries)
        }
    }

    private fun applyDrawerEntries(entries: List<AppDrawerAdapter.AppEntry>) {
        val adapter = drawerAdapter ?: return
        adapter.setEntries(entries)
        val query = mainBinding.etDrawerSearch.text?.toString().orEmpty()
        if (query.isNotBlank()) {
            adapter.filter(query)
        }
    }

    private fun scheduleCatalogRefresh(pkg: String?, syncNavi: Boolean) {
        AppCatalogLoader.invalidate(pkg, evictIcon = true)
        refreshDebounceJob?.cancel()
        refreshDebounceJob = scope.launch {
            delay(150L)
            reloadDrawerEntries(forceRefresh = true)
            buildDock(force = true)
            if (syncNavi) {
                withContext(Dispatchers.IO) {
                    ServiceLocator.source.ensureNaviPackageSynced()
                }
            }
        }
    }

    private fun observeLocaleEvents() {
        localeObserveJob?.cancel()
        localeObserveJob = scope.launch {
            PipEvents.events.collect { event ->
                if (event == "locale") {
                    scheduleCatalogRefresh(pkg = null, syncNavi = false)
                }
            }
        }
    }

    fun refreshDrawerStyle() {
        drawerAdapter?.updateThemePalette(M3ThemeEngine.currentWallpaperPalette(context))
    }

    private fun showDrawerPanel() {
        onCloseMenus()
        hideWallpaperPicker()
        mainBinding.overviewPanel.isVisible = false
        refreshDrawerStyle()
        onHidePipForDrawer()
        reloadDrawerEntries()
        mainBinding.panelDrawer.isVisible = true
        M3ThemeEngine.styleAppsButton(
            mainBinding.btnApps,
            active = true,
            M3ThemeEngine.currentWallpaperPalette(context),
        )
    }

    private fun showDockItemMenu(pkg: String) {
        val items = arrayOf(
            context.getString(R.string.menu_replace_dock),
            context.getString(R.string.menu_remove_dock),
            context.getString(R.string.menu_move_left),
            context.getString(R.string.menu_move_right),
            context.getString(R.string.menu_assign_pip),
        )
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(pkg)
            .setItems(items) { _, which ->
                val list = DockPrefs.load(context).toMutableList()
                val index = list.indexOf(pkg)
                when (which) {
                    0 -> if (index >= 0) {
                        UiUtils.showAppPicker(context, context.getString(R.string.menu_replace_dock)) { picked ->
                            DockPrefs.replace(context, index, picked)
                            buildDock()
                        }
                    }
                    1 -> {
                        DockPrefs.remove(context, pkg)
                        buildDock()
                    }
                    2 -> {
                        if (index > 0) DockPrefs.move(context, index, index - 1)
                        buildDock()
                    }
                    3 -> {
                        if (index >= 0 && index < list.lastIndex) {
                            DockPrefs.move(context, index, index + 1)
                        }
                        buildDock()
                    }
                    4 -> UiUtils.showAssignPipSlotDialog(context, pkg)
                }
            }
            .create()
        UiUtils.showDialogSafely(dialog)
    }

    private fun showDrawerItemMenu(entry: AppDrawerAdapter.AppEntry) {
        val items = arrayOf(
            context.getString(R.string.menu_pin_dock),
            context.getString(R.string.menu_assign_pip),
            context.getString(R.string.menu_about),
            context.getString(R.string.menu_delete),
        )
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(entry.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        DockPrefs.add(context, entry.pkg)
                        buildDock()
                        UiUtils.toast(context, "В доке: ${entry.label}")
                    }
                    1 -> UiUtils.showAssignPipSlotDialog(context, entry.pkg)
                    2 -> {
                        val about = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            "package:${entry.pkg}".toUri(),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(about) }
                    }
                    3 -> {
                        val delete = Intent(
                            Intent.ACTION_DELETE,
                            "package:${entry.pkg}".toUri(),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(delete) }
                    }
                }
            }
            .create()
        UiUtils.showDialogSafely(dialog)
    }

    fun hideWallpaperPicker() {
        wallpaperPicker.hide()
    }

    private fun setWallpaper() {
        mainBinding.overviewPanel.isVisible = false
        onCloseMenus()
        wallpaperPicker.show()
    }

    private fun registerPackageReceiver() {
        if (packageReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            context, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        packageReceiverRegistered = true
    }
}
