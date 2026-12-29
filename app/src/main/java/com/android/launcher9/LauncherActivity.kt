package com.android.launcher9

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.android.launcher9.databinding.ActivityLauncherBinding
import com.android.launcher9.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Главный экран аналога com.android.launcher8 (координатор делегатов UI).
 * Геометрия — ANALYSIS.md §2.2; PiP — §3.2–3.3; медиа/радио — §4.7.
 */
class LauncherActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var mainBinding: ActivityMainBinding
    private lateinit var binding: ActivityLauncherBinding

    private lateinit var pipUi: PipUiDelegate
    private lateinit var dockDrawer: DockDrawerDelegate
    private lateinit var mediaCards: MediaCardsDelegate
    private lateinit var topBar: TopBarDelegate

    private var lastAppliedThemeKey: Pair<String, Boolean>? = null
    private var autoUpdateJob: Job? = null
    private var onboardingActive = false
    private var onboardingHidingPip = false

    private val pickWallpaperLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        scope.launch {
            val saved = WallpaperStore.importCustomImage(this@LauncherActivity, uri)
            if (saved) {
                WallpaperStore.applyAsync(this@LauncherActivity, mainBinding.mainRoot)
                applyDynamicTheme(force = true)
                UiUtils.toast(this@LauncherActivity, getString(R.string.wallpaper_applied))
            } else {
                UiUtils.toast(this@LauncherActivity, "Не удалось загрузить изображение")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainBinding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(mainBinding.root)
        scope.launch {
            WallpaperStore.applyAsync(this@LauncherActivity, mainBinding.mainRoot)
        }
        binding = ActivityLauncherBinding.inflate(layoutInflater)
        mainBinding.screenContainer.addView(binding.root)
        UiScale.scaleViewTree(this, mainBinding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        Log.i(
            "Launcher9",
            "density=${resources.displayMetrics.density} dpi=${resources.displayMetrics.densityDpi} " +
                "px=${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels} " +
                "cfgDpi=${resources.configuration.densityDpi}"
        )

        NlsActivator.ensure(this)
        AppUpdater.cleanupOldApks(this)

        pipUi = PipUiDelegate(
            activity = this,
            mainBinding = mainBinding,
            binding = binding,
            onBeforeOpenPipMenu = {
                dockDrawer.hideDrawerPanel()
                dockDrawer.hideWallpaperPicker()
                dockDrawer.closeOverview()
            },
            onOpenPackage = { pkg ->
                UiUtils.openPackageOr(this, pkg, null) { pipUi.onExternalLaunch() }
            },
        )
        UiUtils.setPipModalHooks(
            host = this,
            onHide = { pipUi.hidePipForModal() },
            onRestore = { pipUi.restorePipAfterModal() },
        )
        dockDrawer = DockDrawerDelegate(
            context = this,
            mainBinding = mainBinding,
            binding = binding,
            scope = scope,
            onExternalLaunch = { pipUi.onExternalLaunch() },
            onCloseMenus = { pipUi.closeMenus() },
            onHidePipForDrawer = { pipUi.hidePipForDrawer() },
            onRestorePipAfterDrawer = { pipUi.restorePipAfterDrawer() },
            onHidePipForModal = { pipUi.hidePipForModal() },
            onRestorePipAfterModal = { pipUi.restorePipAfterModal() },
            onPickWallpaperImage = {
                pipUi.onExternalLaunch()
                pickWallpaperLauncher.launch(arrayOf("image/*"))
            },
            onWallpaperChanged = { applyDynamicTheme(force = true) },
            onBeforeSettingsShortClick = {
                if (onboardingActive) {
                    UiUtils.toast(this, getString(R.string.onboarding_settings_hold_hint))
                    true
                } else {
                    false
                }
            },
            onSettingsLongPress = {
                if (onboardingActive) dismissSettingsOnboarding()
            },
        )
        mediaCards = MediaCardsDelegate(
            context = this,
            binding = binding,
            scope = scope,
            onExternalLaunch = { pipUi.onExternalLaunch() },
        )
        topBar = TopBarDelegate(
            context = this,
            mainBinding = mainBinding,
            binding = binding,
            scope = scope,
        )

        pipUi.bind(scope)
        dockDrawer.bind()
        mediaCards.bind()
        topBar.bind()
        applyDynamicTheme(force = true)
        maybeShowSettingsOnboarding()
        ChangelogDialog.maybeShow(this, onboardingDone = !onboardingActive)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    onboardingActive -> dismissSettingsOnboarding()
                    dockDrawer.isDrawerVisible() -> dockDrawer.hideDrawerPanel()
                    dockDrawer.isWallpaperPickerVisible() -> dockDrawer.hideWallpaperPicker()
                    dockDrawer.isOverviewVisible() -> dockDrawer.closeOverview()
                    pipUi.isMenuOpen() -> pipUi.closeMenus()
                }
            }
        })
    }

    private fun maybeShowSettingsOnboarding() {
        val prefs = getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SETTINGS_ONBOARDING_DONE, false)) return

        mainBinding.btnOnboardingSkip.setOnClickListener {
            dismissSettingsOnboarding()
        }
        mainBinding.onboardingOverlay.setOnTouchListener { _, event ->
            !mainBinding.onboardingScrim.isInsideTarget(event.x, event.y)
        }
        onboardingActive = true
        if (!onboardingHidingPip) {
            onboardingHidingPip = true
            pipUi.hidePipForModal()
        }
        mainBinding.onboardingOverlay.visibility = View.INVISIBLE
        mainBinding.onboardingOverlay.bringToFront()
        mainBinding.onboardingOverlay.post {
            if (isFinishing || isDestroyed || !onboardingActive) return@post
            val overlayLoc = IntArray(2)
            val btnLoc = IntArray(2)
            mainBinding.onboardingOverlay.getLocationInWindow(overlayLoc)
            mainBinding.btnSettings.getLocationInWindow(btnLoc)
            val cx = (btnLoc[0] - overlayLoc[0]) + mainBinding.btnSettings.width / 2f
            val cy = (btnLoc[1] - overlayLoc[1]) + mainBinding.btnSettings.height / 2f
            val pad = UiScale.pxF(this, 12f)
            val radius = maxOf(mainBinding.btnSettings.width, mainBinding.btnSettings.height) / 2f + pad
            val palette = M3ThemeEngine.currentWallpaperPalette(this)
            mainBinding.onboardingScrim.setTarget(cx, cy, radius, palette.primary)

            val card = mainBinding.cardOnboarding
            val lp = card.layoutParams as FrameLayout.LayoutParams
            val gap = UiScale.px(this, 24)
            val edgePad = UiScale.px(this, 24)
            val leftMargin = (cx + radius + gap).toInt()
            val cardHeight = card.height.takeIf { it > 0 } ?: UiScale.px(this, 240)
            val maxTop = (mainBinding.onboardingOverlay.height - cardHeight - edgePad).coerceAtLeast(edgePad)
            lp.marginStart = leftMargin
            lp.topMargin = (cy - cardHeight / 2f).toInt().coerceIn(edgePad, maxTop)
            card.layoutParams = lp
            mainBinding.onboardingOverlay.visibility = View.VISIBLE
        }
    }

    private fun dismissSettingsOnboarding() {
        getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SETTINGS_ONBOARDING_DONE, true)
            .apply()
        onboardingActive = false
        mainBinding.onboardingOverlay.visibility = View.GONE
        mainBinding.onboardingOverlay.setOnTouchListener(null)
        if (onboardingHidingPip) {
            onboardingHidingPip = false
            pipUi.restorePipAfterModal()
        }
    }

    companion object {
        private const val ONBOARDING_PREFS = "launcher9_onboarding"
        private const val KEY_SETTINGS_ONBOARDING_DONE = "settings_longpress_done"
    }

    private fun currentWallpaperThemeKey(): String {
        val selection = WallpaperStore.currentSelection(this)
        return if (selection == WallpaperStore.MODE_CUSTOM) {
            val file = File(filesDir, "custom_wallpaper.jpg")
            "custom:${file.lastModified()}:${file.length()}"
        } else {
            "preset:$selection"
        }
    }

    private fun applyDynamicTheme(force: Boolean = false) {
        val themeKey = currentWallpaperThemeKey() to M3ThemeEngine.isDrawerThemedIconsEnabled(this)
        if (force || lastAppliedThemeKey != themeKey) {
            lastAppliedThemeKey = themeKey
            val palette = M3ThemeEngine.currentWallpaperPalette(this)
            M3ThemeEngine.applyGlobalTheme(mainBinding, binding, palette)
            mediaCards.onGlobalPaletteChanged(palette)
            dockDrawer.refreshDrawerStyle()
        }
        // Док имеет собственную dirty-проверку (DockPrefs, themedIcons, seedRgb, installedSet).
        dockDrawer.buildDock()
    }

    override fun onStart() {
        super.onStart()
        topBar.onStart()
        mediaCards.onStart()
        if (autoUpdateJob?.isActive != true && AppUpdater.shouldAutoCheck(this)) {
            autoUpdateJob = scope.launch {
                delay(4_000L)
                val result = AppUpdater.checkForUpdate(this@LauncherActivity, force = false)
                if (result is AppUpdater.CheckResult.UpdateAvailable) {
                    AppUpdater.showUpdateDialog(this@LauncherActivity, scope, result.release)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ServiceLocator.radio.start()
        ServiceLocator.bt.start()
        ServiceLocator.sound.start()
        ServiceLocator.source.start()
        ServiceLocator.source.ensureNaviPackageSynced()
        topBar.onResume()
        mediaCards.registerPowerampReceiver()
        mediaCards.onResume()
        startAnimations()
        applyDynamicTheme()
        pipUi.onResume()
    }

    override fun onPause() {
        super.onPause()
        stopAnimations()
        dockDrawer.hideDrawerPanel()
        dockDrawer.hideWallpaperPicker()
        dockDrawer.closeOverview()
        pipUi.onPause()
        topBar.onPause()
        mediaCards.onPause()
        mediaCards.unregisterPowerampReceiver()
    }

    override fun onStop() {
        super.onStop()
        autoUpdateJob?.cancel()
        autoUpdateJob = null
        topBar.onStop()
        mediaCards.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        val shouldClearCaches = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || shouldClearCaches) {
            WallpaperStore.trimMemory()
        }
        if (shouldClearCaches) {
            ArtworkLoader.clear()
            RadioLogoRepository.clear()
            ServiceLocator.icons.clear()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        UiUtils.clearPipModalHooks(this)
        dockDrawer.destroy()
        topBar.stop()
        if (!isChangingConfigurations) {
            ServiceLocator.radio.shutdown()
            ServiceLocator.bt.shutdown()
            ServiceLocator.sound.shutdown()
            ServiceLocator.source.shutdown()
        }
        mediaCards.destroy()
        scope.cancel()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (mediaCards.handleSwcKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun startAnimations() {
        mediaCards.refreshMarqueeSelection()
    }

    private fun stopAnimations() {
        mediaCards.marqueeViews().forEach {
            it.isSelected = false
            it.clearAnimation()
        }
    }
}
