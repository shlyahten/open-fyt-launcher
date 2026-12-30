package com.android.launcher9

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.View
import androidx.core.graphics.createBitmap
import androidx.core.view.isGone
import androidx.core.view.isVisible
import com.android.launcher9.databinding.ActivityLauncherBinding
import com.android.launcher9.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Делегат MPIP-области, левой панели слотов `llMenuPip` и снимка `ivPipTemp` (`PixelCopy`).
 */
class PipUiDelegate(
    private val activity: Activity,
    private val mainBinding: ActivityMainBinding,
    private val binding: ActivityLauncherBinding,
    private val onBeforeOpenPipMenu: () -> Unit,
    private val onOpenPackage: (String) -> Unit,
) {
    companion object {
        private const val TAG = "Launcher9"
        /** Не чаще одного автозапуска PiP за интервал (защита от цикла HOME → фуллскрин). */
        private const val AUTO_PIP_RETRY_MS = 30_000L
        private const val AUTO_PIP_COLD_DELAY_MS = 400L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var scope: CoroutineScope? = null
    private var autoPipJob: Job? = null
    private var showStackJob: Job? = null
    private var pipLabelJob: Job? = null

    private var pipStackVisible = false
    private var pipSnapshotBitmap: Bitmap? = null
    private var pendingPipSnapshot: Bitmap? = null
    private var menuOpen = false
    private var lastAutoPipAt = 0L
    private var autoPipPending = false
    private var drawerHidPip = false
    private var modalHideDepth = 0
    private var modalHidPip = false
    private var isActivityResumed = false
    private var launchingFullscreenPip = false

    fun isMenuOpen(): Boolean = menuOpen

    private fun hotseatMainViews(): List<View> = listOf(
        mainBinding.tvClock, mainBinding.tvSignal, mainBinding.btnApps,
        mainBinding.btnSettings, mainBinding.btnPip, mainBinding.btnNavi,
    )

    fun bind(scope: CoroutineScope) {
        this.scope = scope
        mainBinding.btnPip.setOnClickListener { openPipMenu() }
        mainBinding.mBackBtn.setOnClickListener { closeMenus() }
        mainBinding.btnNavi.setOnClickListener { openNaviFullscreen() }
        binding.pipContainer.setOnClickListener { pipAreaClick() }

        bindPipSlot(mainBinding.ivMenuPipMap, PipSlots.Slot.MAP)
        bindPipSlot(mainBinding.ivMenuPipDrive, PipSlots.Slot.DRIVE)
        bindPipSlot(mainBinding.ivMenuPipLmt, PipSlots.Slot.LMT)
        bindPipSlot(mainBinding.ivMenuPipDvr, PipSlots.Slot.DVR)
        mainBinding.ivMenuPipPip.setOnClickListener { selectPipSlot(PipSlots.Slot.PIP) }

        binding.pipContainer.post {
            if (ServiceLocator.pip.updateRectFrom(binding.pipContainer)) {
                pipStackVisible = false
                lastAutoPipAt = 0L
            }
        }
        updatePipLabel(null)

        scope.launch {
            PipEvents.events.collectLatest { event ->
                when {
                    event.startsWith("pip:") -> {
                        pipStackVisible = true
                        updatePipLabel(event.removePrefix("pip:"))
                    }
                    event == "pipdie" || event == "pipnone" -> {
                        pipStackVisible = false
                        lastAutoPipAt = 0L
                        clearSnapshot()
                        updatePipLabel(null)
                    }
                    event == "fullscreen" -> {
                        pipStackVisible = false
                        lastAutoPipAt = 0L
                    }
                }
            }
        }
    }

    fun onResume() {
        isActivityResumed = true
        launchingFullscreenPip = false
        if (binding.pipContainer.width > 0 && binding.pipContainer.height > 0 &&
            ServiceLocator.pip.updateRectFrom(binding.pipContainer)
        ) {
            pipStackVisible = false
            lastAutoPipAt = 0L
        }
        // Не синхронизируем pipStackVisible по isStackVisible(): после рестарта процесса
        // стек может считаться «видимым», но быть пустым.
        if (pipStackVisible && modalHideDepth == 0) {
            restoreActivePipLayer()
        }
        scheduleAutoPipIfAllowed()
        updatePipLabel(ServiceLocator.pip.pipPackage())
    }

    private fun scheduleAutoPipIfAllowed() {
        val retryWindowExpired = lastAutoPipAt == 0L ||
            SystemClock.elapsedRealtime() - lastAutoPipAt > AUTO_PIP_RETRY_MS
        val autoPipAllowed = SettingsActivity.isAutoPipEnabled(activity) &&
            !pipStackVisible &&
            modalHideDepth == 0 &&
            ServiceLocator.pip.isInstalled() &&
            retryWindowExpired
        if (autoPipAllowed && !autoPipPending) {
            autoPipPending = true
            autoPipJob?.cancel()
            // На холодном старте ждём 400 мс после layout, без чтения isStackVisible().
            autoPipJob = scope?.launch {
                delay(AUTO_PIP_COLD_DELAY_MS)
                autoPipPending = false
                if (isActivityResumed && !activity.isFinishing && !activity.isDestroyed &&
                    !pipStackVisible &&
                    modalHideDepth == 0 &&
                    SettingsActivity.isAutoPipEnabled(activity) &&
                    ServiceLocator.pip.isInstalled()
                ) {
                    startPip()
                }
            }
        }
    }

    fun onPause() {
        isActivityResumed = false
        cancelPendingPipJobs()
        closeMenus()
        clearSnapshot()
        // Скрываем оверлей камеры и MPIP-стек при уходе с HOME, чтобы окно навигатора
        // не перехватывало фокус и ввод (клавиатуру) у настроек и других приложений.
        if (ServiceLocator.pip.isCameraPipVisible()) {
            ServiceLocator.pip.setCameraPipVisible(false)
        }
        if (!launchingFullscreenPip && !ServiceLocator.pip.isCameraPipPackage()) {
            ServiceLocator.pip.setStackVisible(false)
        }
    }

    fun onExternalLaunch() {
        cancelPendingPipJobs()
        if (ServiceLocator.pip.isCameraPipVisible()) {
            ServiceLocator.pip.setCameraPipVisible(false)
        } else if (!launchingFullscreenPip && !ServiceLocator.pip.isCameraPipPackage()) {
            ServiceLocator.pip.setStackVisible(false)
        }
        pipStackVisible = false
        lastAutoPipAt = 0L
        drawerHidPip = false
        modalHidPip = false
        modalHideDepth = 0
    }

    fun hidePipForDrawer() {
        captureSnapshot()
        if (pipStackVisible) {
            drawerHidPip = hideActivePipLayer()
        }
    }

    fun restorePipAfterDrawer() {
        clearSnapshot()
        if (drawerHidPip) {
            drawerHidPip = false
            restoreActivePipLayer()
        }
    }

    /** Временно скрывает PiP-стек или оверлей камеры перед показом диалогов/пикеров. */
    fun hidePipForModal() {
        cancelPendingPipJobs()
        if (modalHideDepth == 0) {
            val wasVisible = pipStackVisible
            if (wasVisible) {
                captureSnapshot()
            }
            // Даже если pipStackVisible == false (холодный старт после обновления/перезапуска процесса),
            // в системе уже может жить окно PiP от прошлой сессии — скрываем его явно.
            val hid = hideActivePipLayer()
            modalHidPip = wasVisible && hid
        }
        modalHideDepth++
    }

    fun restorePipAfterModal() {
        modalHideDepth = (modalHideDepth - 1).coerceAtLeast(0)
        if (modalHideDepth == 0) {
            clearSnapshot()
            if (modalHidPip) {
                modalHidPip = false
                restoreActivePipLayer()
            } else if (isActivityResumed && !pipStackVisible) {
                scheduleAutoPipIfAllowed()
            }
        }
    }

    private fun cancelPendingPipJobs() {
        autoPipJob?.cancel()
        autoPipJob = null
        autoPipPending = false
        showStackJob?.cancel()
        showStackJob = null
    }

    private fun hideActivePipLayer(): Boolean =
        if (ServiceLocator.pip.isCameraPipPackage() || ServiceLocator.pip.isCameraPipVisible()) {
            ServiceLocator.pip.setCameraPipVisible(false)
        } else {
            ServiceLocator.pip.setStackVisible(false)
        }

    private fun restoreActivePipLayer() {
        if (ServiceLocator.pip.isCameraPipPackage()) {
            if (ServiceLocator.pip.setCameraPipVisible(true)) {
                pipStackVisible = true
                updatePipLabel(ServiceLocator.pip.pipPackage())
            }
            return
        }
        // ActivityTaskManagerService.setMpipVisible(false) переводит верхнюю Activity в PAUSED,
        // а setMpipVisible(true) только снимает mForceHidden без resume. Повторный startPip()
        // попадает в ActivityStarter.resumeFocusedStacksTopActivities и мгновенно возвращает окно.
        ServiceLocator.pip.showStack()
        if (ServiceLocator.pip.startPip()) {
            pipStackVisible = true
            updatePipLabel(ServiceLocator.pip.pipPackage())
        }
    }

    fun closeMenus() {
        if (!menuOpen && mainBinding.llMenuPip.isGone) return
        menuOpen = false
        mainBinding.llMenuPip.isVisible = false
        mainBinding.mBackBtn.isVisible = false
        hotseatMainViews().forEach { it.isVisible = true }
    }

    private fun openPipMenu() {
        menuOpen = true
        onBeforeOpenPipMenu()
        hotseatMainViews().forEach { it.isVisible = false }
        mainBinding.llMenuPip.isVisible = true
        mainBinding.mBackBtn.isVisible = true
    }

    private fun bindPipSlot(view: View, slot: PipSlots.Slot) {
        view.setOnClickListener { selectPipSlot(slot) }
        view.setOnLongClickListener {
            UiUtils.showAppPicker(
                activity,
                "${activity.getString(R.string.pip_choose_app)}: ${slot.label}"
            ) { pkg ->
                PipSlots.setPackage(activity, slot, pkg)
                UiUtils.toast(activity, "${slot.label} → $pkg")
                if (pkg == ServiceLocator.pip.pipPackage()) updatePipLabel(pkg)
            }
            true
        }
    }

    private fun selectPipSlot(slot: PipSlots.Slot) {
        if (slot == PipSlots.Slot.PIP) {
            closeMenus()
            togglePip()
            return
        }
        val pkg = PipSlots.packageFor(activity, slot)
        if (pkg.isNullOrBlank()) {
            UiUtils.toast(activity, "Слот ${slot.label} не настроен")
            return
        }
        cancelPendingPipJobs()
        closeMenus()
        clearSnapshot()
        ServiceLocator.pip.updateRectFrom(binding.pipContainer)
        lastAutoPipAt = SystemClock.elapsedRealtime()
        if (ServiceLocator.pip.startPipPackage(pkg)) {
            pipStackVisible = true
            updatePipLabel(pkg)
            if (pkg != MpipController.CAMERA_PIP_PACKAGE) {
                showPipStackWhenReady(allowRetry = false)
            }
        } else {
            UiUtils.toast(activity, "Не установлено: $pkg")
        }
    }

    private fun captureSnapshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val container = binding.pipContainer
        val w = container.width
        val h = container.height
        if (w <= 0 || h <= 0) return
        val location = IntArray(2)
        container.getLocationOnScreen(location)
        val rect = Rect(location[0], location[1], location[0] + w, location[1] + h)
        val bitmap = createBitmap(w, h)
        pendingPipSnapshot = bitmap
        try {
            PixelCopy.request(activity.window, rect, bitmap, { result ->
                if (pendingPipSnapshot !== bitmap) {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    return@request
                }
                pendingPipSnapshot = null
                if (result == PixelCopy.SUCCESS) {
                    pipSnapshotBitmap = bitmap
                    binding.ivPipTemp.setImageBitmap(bitmap)
                    binding.ivPipTemp.isVisible = true
                } else {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }, mainHandler)
        } catch (t: Throwable) {
            Log.w(TAG, "PixelCopy failed", t)
            if (pendingPipSnapshot === bitmap) pendingPipSnapshot = null
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun clearSnapshot() {
        binding.ivPipTemp.setImageBitmap(null)
        binding.ivPipTemp.isVisible = false
        // Не вызываем .recycle() на битмапе, который был передан ImageView (RenderThread race).
        pipSnapshotBitmap = null
        pendingPipSnapshot = null
    }

    private fun togglePip() {
        if (pipStackVisible) {
            val hidden = hideActivePipLayer()
            if (hidden) {
                pipStackVisible = false
                updatePipLabel(null)
            }
            UiUtils.toast(activity, if (hidden) "PiP скрыт" else "Не удалось скрыть PiP")
        } else {
            startPip()
        }
    }

    private fun pipAreaClick() {
        if (pipStackVisible) {
            launchingFullscreenPip = true
            if (ServiceLocator.pip.startFullscreen()) {
                pipStackVisible = false
                updatePipLabel(null)
            } else {
                launchingFullscreenPip = false
                UiUtils.toast(activity, "PiP-приложение не установлено")
            }
        } else {
            startPip()
        }
    }

    private fun openNaviFullscreen() {
        val pkg = ServiceLocator.pip.navigationPackage()
        if (activity.packageManager.getLaunchIntentForPackage(pkg) == null) {
            UiUtils.toast(activity, "Навигатор не установлен")
            return
        }
        launchingFullscreenPip = true
        onExternalLaunch()
        ServiceLocator.pip.clearCameraPipIfActive()
        ServiceLocator.pip.setPipPackage(pkg)
        if (!ServiceLocator.pip.startFullscreen()) {
            onOpenPackage(pkg)
        }
        updatePipLabel(null)
    }

    private fun startPip(allowRetry: Boolean = true) {
        cancelPendingPipJobs()
        if (!ServiceLocator.pip.isInstalled()) {
            UiUtils.toast(activity, "Нет приложения для PiP: ${ServiceLocator.pip.pipPackage()}")
            return
        }
        ServiceLocator.pip.updateRectFrom(binding.pipContainer)
        lastAutoPipAt = SystemClock.elapsedRealtime()
        if (!ServiceLocator.pip.startPip()) {
            UiUtils.toast(activity, "Не удалось открыть PiP")
            return
        }
        pipStackVisible = true
        updatePipLabel(ServiceLocator.pip.pipPackage())
        Log.d(TAG, "pip: start ${ServiceLocator.pip.pipPackage()}")
        if (!ServiceLocator.pip.isCameraPipPackage()) {
            showPipStackWhenReady(allowRetry)
        }
    }

    private fun showPipStackWhenReady(allowRetry: Boolean) {
        showStackJob?.cancel()
        showStackJob = scope?.launch {
            delay(350L)
            if (!isActivityResumed || activity.isFinishing || activity.isDestroyed) return@launch
            ServiceLocator.pip.showStack()
            delay(700L)
            if (!isActivityResumed || activity.isFinishing || activity.isDestroyed) return@launch
            if (!ServiceLocator.pip.isStackVisible()) {
                if (allowRetry) {
                    Log.w(TAG, "pip: stack invisible, retry start")
                    pipStackVisible = false
                    startPip(allowRetry = false)
                } else {
                    Log.w(TAG, "pip: stack still invisible")
                }
            }
        }
    }

    private fun updatePipLabel(pkg: String?) {
        pipLabelJob?.cancel()
        if (pkg == null) {
            binding.tvPipApp.text = activity.getString(R.string.pip_idle)
            binding.tvPipStatusTitle.text = activity.getString(R.string.pip_idle_title)
            binding.tvPipHint.text = activity.getString(R.string.pip_idle_hint)
            return
        }
        binding.tvPipStatusTitle.text = activity.getString(R.string.pip_waiting_title)
        binding.tvPipHint.text = activity.getString(R.string.pip_waiting_hint)
        val cached = AppCatalogLoader.cachedLabel(pkg)
        if (cached != null) {
            binding.tvPipApp.text = cached
            return
        }
        binding.tvPipApp.text = pkg
        pipLabelJob = scope?.launch {
            val resolved = withContext(Dispatchers.IO) {
                runCatching {
                    val info = activity.packageManager.getApplicationInfo(pkg, 0)
                    activity.packageManager.getApplicationLabel(info).toString()
                }.getOrDefault(pkg)
            }
            binding.tvPipApp.text = resolved
        }
    }
}
