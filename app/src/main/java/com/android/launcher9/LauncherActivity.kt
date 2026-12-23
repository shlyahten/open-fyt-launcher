package com.android.launcher9

import android.content.ComponentCallbacks2
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.android.launcher9.databinding.ActivityLauncherBinding
import com.android.launcher9.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        Log.i(
            "Launcher9",
            "density=${resources.displayMetrics.density} dpi=${resources.displayMetrics.densityDpi} " +
                "px=${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels} " +
                "cfgDpi=${resources.configuration.densityDpi}"
        )

        NlsActivator.ensure(this)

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

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    dockDrawer.isDrawerVisible() -> dockDrawer.hideDrawerPanel()
                    dockDrawer.isWallpaperPickerVisible() -> dockDrawer.hideWallpaperPicker()
                    dockDrawer.isOverviewVisible() -> dockDrawer.closeOverview()
                    pipUi.isMenuOpen() -> pipUi.closeMenus()
                }
            }
        })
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
