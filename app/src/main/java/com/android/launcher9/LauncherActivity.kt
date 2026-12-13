package com.android.launcher9

import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.PixelCopy
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.text.Editable
import android.text.TextWatcher
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import com.android.launcher9.databinding.ActivityLauncherBinding
import com.android.launcher9.databinding.ActivityMainBinding
import androidx.recyclerview.widget.GridLayoutManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Главный экран аналога com.android.launcher8.
 * Геометрия — ANALYSIS.md §2.2; PiP — §3.2-3.3; медиа — §4.7.1; радио — §4.7.2.
 */
class LauncherActivity : AppCompatActivity() {

    private companion object {
        /** Не чаще одного автозапуска PiP за интервал (защита от цикла HOME → фуллскрин). */
        private const val AUTO_PIP_RETRY_MS = 30_000L
    }

    private lateinit var binding: ActivityLauncherBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var currentArtPath: String? = null
    private var pipStackVisible = false
    private var pipSnapshotBitmap: Bitmap? = null
    private var menuOpen = false
    private lateinit var mainBinding: ActivityMainBinding
    private var drawerAdapter: AppDrawerAdapter? = null
    private var packageReceiverRegistered = false
    private var currentArtKey: String? = null
    private var volumeRegistered = false
    private var powerampRegistered = false
    private var artJob: Job? = null
    private var lastAutoPipAt = 0L
    /** PiP был скрыт на время открытого дровера и должен вернуться при закрытии. */
    private var drawerHidPip = false

    /**
     * Основная колонка hotseat (аналог ll_left_menu_mid). При открытом меню
     * PiP/BT колонка скрывается целиком; mBackBtn перекрывает m_pip_btn.
     * Зона hidebutton [0,262]-[73,524] не содержит кликабельных целей:
     * часы/сигнал — только индикаторы, кнопки начинаются с x=0 как в оригинале,
     * но их иконки центрированы (как в launcher8), конфликтов с оверлеем нет.
     */
    private fun hotseatMainViews(): List<View> = listOf(
        mainBinding.tvClock, mainBinding.tvSignal, mainBinding.btnApps,
        mainBinding.btnSettings, mainBinding.btnPip, mainBinding.btnNavi
    )

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshSignal()
        override fun onLost(network: Network) = refreshSignal()
        override fun onCapabilitiesChanged(
            network: Network, caps: NetworkCapabilities
        ) = refreshSignal()

        private fun refreshSignal() {
            scope.launch { updateSignalText() }
        }
    }

    /** Громкость топ-бара: mute-тап, слайдер и внешние изменения (VOL FYT). */
    private val volumeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateVolumeText()
            if (binding.sbVolume.visibility == View.VISIBLE) {
                binding.sbVolume.value = streamVolume().toFloat()
            }
        }
    }

    /** Poweramp TRACK_CHANGED (Этап 9.1). */
    private val powerampReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val title = intent?.getStringExtra("track").orEmpty()
            val artist = intent?.getStringExtra("artist").orEmpty()
            if (title.isBlank()) return
            val cur = MediaState.info.value
            MediaState.update(
                cur.copy(title = title, artist = artist,
                    sourcePackage = "com.maxmpz.audioplayer")
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainBinding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(mainBinding.root)
        // Один экран: содержимое activity_launcher.xml кладётся прямо в контейнер.
        binding = ActivityLauncherBinding.inflate(layoutInflater)
        mainBinding.screenContainer.addView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding.cardMusic.clipToOutline = true
        android.util.Log.i(
            "Launcher9",
            "density=${resources.displayMetrics.density} dpi=${resources.displayMetrics.densityDpi} " +
                "px=${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels} " +
                "cfgDpi=${resources.configuration.densityDpi}"
        )

        ServiceLocator.pip.init()
        NlsActivator.ensure(this)
        bindViews()
        // HOME не должен закрываться по Back; сначала закрываем слои UI (1:1 с прежним onBackPressed).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    mainBinding.panelDrawer.visibility == View.VISIBLE -> hideDrawerPanel()
                    mainBinding.overviewPanel.visibility == View.VISIBLE ->
                        mainBinding.overviewPanel.visibility = View.GONE
                    menuOpen -> closeMenus()
                }
            }
        })
        setupDrawer()
        registerPackageReceiver()
        buildDock()
        startClock()
        startNetworkWatch()
        updateSignalText()
        observeMedia()
        observeRadio()
        observeBt()
        observeSound()
        observeSource()
        observeSystemUi()
        observeWeather()
        observePipEvents()
        updateVolumeText()

        binding.pipContainer.post {
            ServiceLocator.pip.updateRectFrom(binding.pipContainer)
        }
        updatePipLabel(null)
    }

    override fun onResume() {
        super.onResume()
        ServiceLocator.pip.init()
        ServiceLocator.radio.start()
        ServiceLocator.bt.start()
        ServiceLocator.sound.start()
        ServiceLocator.source.start()
        registerSystemReceivers()
        startAnimations()
        // Если системный MPIP-стек реально виден — синхронизируем флаг.
        // (После запуска обычного приложения с HOME система его скрывает.)
        if (ServiceLocator.pip.isStackVisible()) {
            pipStackVisible = true
            lastAutoPipAt = 0L
        }
        // HOME → автопоказ активного MPIP-стека (если он не был закрыт pipdie/fullscreen).
        if (pipStackVisible) ServiceLocator.pip.showStack()
        // Настройка: автозапуск PiP при старте/возврате на HOME (Этап 12.2).
        // Rate-limit: без него на устройствах, где force_pip не отработан,
        // получается цикл «HOME → фуллскрин → HOME».
        if (SettingsActivity.isAutoPipEnabled(this) && !pipStackVisible &&
            ServiceLocator.pip.isInstalled() &&
            (lastAutoPipAt == 0L ||
                SystemClock.elapsedRealtime() - lastAutoPipAt > AUTO_PIP_RETRY_MS)
        ) {
            startPip()
        }
        updatePipLabel(ServiceLocator.pip.pipPackage())
        updateVolumeText()
        WeatherController.start(this)
        // Док мог измениться из SettingsActivity — перечитываем без рестарта.
        buildDock()
    }

    override fun onPause() {
        super.onPause()
        WeatherController.stop(this)
        stopAnimations()
        hideDrawerPanel()
        closeMenus()
        clearPipSnapshot()
        unregisterSystemReceivers()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Этап 9.4: кэш обложек (4 МБ) и иконок (8 МБ) чистим только под реальным
        // давлением памяти. TRIM_MEMORY_UI_HIDDEN (20) приходит при каждом уходе в фон —
        // чистка на нём заставила бы заново декодировать иконки/обложки при возврате.
        when (level) {
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                ArtworkLoader.clear()
                ServiceLocator.icons.clear()
            }
        }
    }

    private fun registerSystemReceivers() {
        if (!volumeRegistered) {
            val filter = IntentFilter().apply {
                addAction("android.media.VOLUME_CHANGED_ACTION")
                addAction("com.syu.voldialogshow")
            }
            // Система — тот же uid (android.uid.system), NOT_EXPORTED безопасен.
            ContextCompat.registerReceiver(
                this, volumeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
            )
            volumeRegistered = true
        }
        if (!powerampRegistered) {
            // Poweramp — сторонний пакет (чужой uid): EXPORTED, иначе на API 33+ не дойдёт.
            ContextCompat.registerReceiver(
                this,
                powerampReceiver,
                IntentFilter("com.maxmpz.audioplayer.TRACK_CHANGED"),
                ContextCompat.RECEIVER_EXPORTED
            )
            powerampRegistered = true
        }
    }

    private fun unregisterSystemReceivers() {
        if (volumeRegistered) {
            unregisterReceiver(volumeReceiver)
            volumeRegistered = false
        }
        if (powerampRegistered) {
            unregisterReceiver(powerampReceiver)
            powerampRegistered = false
        }
    }

    /**
     * Анимации строго по жизненному циклу (Этап 9.4): Marquee живёт только
     * в onResume; в onPause всё останавливаем, чтобы не держать GPU Mali.
     */
    private fun startAnimations() {
        marqueeViews().forEach { it.isSelected = true }
    }

    private fun stopAnimations() {
        marqueeViews().forEach {
            it.isSelected = false
            it.clearAnimation()
        }
    }

    private fun marqueeViews(): List<TextView> = listOf(
        binding.tvTrack, binding.tvArtist,
        binding.tvBtTitle, binding.tvBtArtist
    )

    override fun onDestroy() {
        super.onDestroy()
        unregisterPackageReceiver()
        stopNetworkWatch()
        ServiceLocator.radio.shutdown()
        ServiceLocator.bt.shutdown()
        ServiceLocator.sound.shutdown()
        ServiceLocator.source.shutdown()
        drawerAdapter?.shutdown()
        artJob?.cancel()
        scope.cancel()
    }

    private fun startNetworkWatch() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        try {
            cm.registerDefaultNetworkCallback(networkCallback)
        } catch (t: Throwable) {
            android.util.Log.w("Launcher9", "network callback failed", t)
        }
    }

    private fun stopNetworkWatch() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        try {
            cm.unregisterNetworkCallback(networkCallback)
        } catch (t: Throwable) {
            // callback мог не зарегистрироваться — молча пропускаем
        }
    }

    /** Живой индикатор сети: тип активного транспорта (WiFi/4G/LAN/—). */
    private fun updateSignalText() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        val label = when {
            caps == null -> "—"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "4G"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "LAN"
            else -> "—"
        }
        // tvWifi/tvSignal принадлежат шине FYT: сетевой ярлык — только fallback,
        // пока FYT не прислал своё значение (иначе два писателя мигают).
        if (SystemUiState.info.value.signal.isNullOrBlank()) {
            mainBinding.tvSignal.text = label
        }
    }

    private fun bindViews() {
        // m_pip_btn открывает меню выбора источника PiP (не toggle напрямую).
        mainBinding.btnPip.setOnClickListener { openPipMenu() }
        mainBinding.mBackBtn.setOnClickListener { closeMenus() }
        mainBinding.btnNavi.setOnClickListener { openNaviFullscreen() }
        binding.pipContainer.setOnClickListener { pipAreaClick() }

        mainBinding.btnApps.setOnClickListener { showDrawerPanel() }
        // Долгое нажатие по блоку «Приложения» — добавить приложение в док.
        binding.cardApps.setOnLongClickListener {
            showAppPicker(getString(R.string.menu_add_dock)) { pkg ->
                DockPrefs.add(this, pkg)
                buildDock()
            }
            true
        }
        // Тап — штатные настройки ГУ (как в стоковом лаунчере),
        // долгое нажатие — настройки Launcher9.
        mainBinding.btnSettings.setOnClickListener {
            openPackageOr("com.syu.settings", Intent(this, SettingsActivity::class.java))
        }
        mainBinding.btnSettings.setOnLongClickListener {
            onExternalLaunch()
            startActivity(Intent(this, SettingsActivity::class.java))
            true
        }
        // Панель обзора (overview_panel) и App Drawer.
        mainBinding.wallpaperButton.setOnClickListener { setWallpaper() }
        mainBinding.settingsButton.setOnClickListener {
            mainBinding.overviewPanel.visibility = View.GONE
            onExternalLaunch()
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.root.setOnLongClickListener { showOverviewPanel(); true }

        binding.btnPrev.setOnClickListener {
            ensureMediaSource()
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        binding.btnPlay.setOnClickListener {
            ensureMediaSource()
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        binding.btnNext.setOnClickListener {
            ensureMediaSource()
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        // Тап по виджету музыки (фон/обложка) — открыть активное музыкальное приложение.
        binding.cardMusic.setOnClickListener { openActiveMusicApp() }

        // BT-кнопка: карточка rl_btav, если есть A2DP-метаданные.
        binding.btnBt.setOnClickListener {
            val bt = ServiceLocator.bt.state.value
            if (bt.title.isNotBlank() || bt.a2dpState >= 0) showBtAvCard()
        }
        binding.btnCloud.setOnClickListener {
            openFirstOf("com.syu.music", "com.spotify.music")
        }
        binding.btnSpotify.setOnClickListener { openPackageOr("com.spotify.music", null) }
        binding.btnYandexMusic.setOnClickListener { openPackageOr("ru.yandex.music", null) }
        binding.btnBtAvBack.setOnClickListener { showMusicCard() }
        binding.btnBtAvPrev.setOnClickListener {
            ensureBtSource()
            ServiceLocator.bt.prev()
        }
        binding.btnBtAvPlay.setOnClickListener {
            ensureBtSource()
            ServiceLocator.bt.playPause()
        }
        binding.btnBtAvNext.setOnClickListener {
            ensureBtSource()
            ServiceLocator.bt.next()
        }

        // Громкость: тап по значению — слайдер (как диалог громкости в стоке),
        // долгое нажатие — mute через аудио-модуль MCU.
        binding.tvVolume.setOnClickListener { toggleVolumeSlider() }
        binding.tvVolume.setOnLongClickListener {
            toggleMute()
            true
        }
        binding.tvVolumeArrow.setOnClickListener { toggleVolumeSlider() }
        binding.sbVolume.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            ServiceLocator.sound.setVolume(value.toInt())
            updateVolumeText()
        }

        binding.btnRadioPlay.setOnClickListener { toggleRadioSource() }
        binding.btnRadioPrev.setOnClickListener {
            ensureRadioSource()
            ServiceLocator.radio.prev()
        }
        binding.btnRadioNext.setOnClickListener {
            ensureRadioSource()
            ServiceLocator.radio.next()
        }
        binding.cardRadio.setOnClickListener {
            onExternalLaunch()
            openPackageOr("com.syu.radio", null)
        }

        bindPipSlot(mainBinding.ivMenuPipMap, PipSlots.Slot.MAP)
        bindPipSlot(mainBinding.ivMenuPipDrive, PipSlots.Slot.DRIVE)
        bindPipSlot(mainBinding.ivMenuPipLmt, PipSlots.Slot.LMT)
        bindPipSlot(mainBinding.ivMenuPipDvr, PipSlots.Slot.DVR)
        bindViewClick(mainBinding.ivMenuPipPip) { selectPipSlot(PipSlots.Slot.PIP) }
    }

    // ---------- Меню hotseat (ll_menu_pip / m_back_btn) ----------

    private fun openPipMenu() {
        menuOpen = true
        hideDrawerPanel()
        mainBinding.overviewPanel.visibility = View.GONE
        hotseatMainViews().forEach { it.visibility = View.GONE }
        mainBinding.llMenuPip.visibility = View.VISIBLE
        mainBinding.mBackBtn.visibility = View.VISIBLE
    }

    private fun closeMenus() {
        if (!menuOpen &&
            mainBinding.llMenuPip.visibility == View.GONE
        ) return
        menuOpen = false
        mainBinding.llMenuPip.visibility = View.GONE
        mainBinding.mBackBtn.visibility = View.GONE
        hotseatMainViews().forEach { it.visibility = View.VISIBLE }
    }

    private fun bindPipSlot(view: View, slot: PipSlots.Slot) {
        view.setOnClickListener { selectPipSlot(slot) }
        // Long-press: пользовательский выбор пакета для слота.
        view.setOnLongClickListener { showSlotPackagePicker(slot); true }
    }

    private fun bindViewClick(view: View, action: () -> Unit) {
        view.setOnClickListener { action() }
    }

    private fun selectPipSlot(slot: PipSlots.Slot) {
        if (slot == PipSlots.Slot.PIP) {
            // Слот PIP: показать/скрыть текущий MPIP-стек.
            closeMenus()
            togglePip()
            return
        }
        val pkg = PipSlots.packageFor(this, slot)
        if (pkg.isNullOrBlank()) {
            toast("Слот ${slot.label} не настроен")
            return
        }
        // Снимок подложки на время переключения источника, освобождаем сразу после.
        capturePipSnapshot()
        closeMenus()
        if (ServiceLocator.pip.startPipPackage(pkg)) {
            pipStackVisible = true
            updatePipLabel(pkg)
        } else {
            toast("Не установлено: $pkg")
        }
        binding.ivPipTemp.post { clearPipSnapshot() }
    }

    private fun showSlotPackagePicker(slot: PipSlots.Slot) {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(intent, 0)
            .sortedBy { it.loadLabel(pm).toString().lowercase(Locale.getDefault()) }
        if (activities.isEmpty()) return
        val labels = activities.map { it.loadLabel(pm).toString() }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pip_choose_app) + ": " + slot.label)
            .setItems(labels) { _, which ->
                val pkg = activities[which].activityInfo.packageName
                PipSlots.setPackage(this, slot, pkg)
                toast("${slot.label} → $pkg")
                if (pkg == ServiceLocator.pip.pipPackage()) updatePipLabel(pkg)
            }
            .show()
    }

    // ---------- Подложка iv_pip_temp (PixelCopy) ----------

    /**
     * Снимок области PiP в ivPipTemp на время переключения источника /
     * открытия Drawer. PixelCopy (API 26+); bitmap освобождается в
     * clearPipSnapshot() сразу после использования — текстуры Mali не держим.
     */
    private fun capturePipSnapshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val container = binding.pipContainer
        val w = container.width
        val h = container.height
        if (w <= 0 || h <= 0) return
        val location = IntArray(2)
        container.getLocationOnScreen(location)
        val rect = Rect(location[0], location[1], location[0] + w, location[1] + h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, rect, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    pipSnapshotBitmap?.let { if (!it.isRecycled) it.recycle() }
                    pipSnapshotBitmap = bitmap
                    binding.ivPipTemp.setImageBitmap(bitmap)
                    binding.ivPipTemp.visibility = View.VISIBLE
                } else {
                    bitmap.recycle()
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (t: Throwable) {
            bitmap.recycle()
        }
    }

    private fun clearPipSnapshot() {
        binding.ivPipTemp.setImageBitmap(null)
        binding.ivPipTemp.visibility = View.GONE
        pipSnapshotBitmap?.let { if (!it.isRecycled) it.recycle() }
        pipSnapshotBitmap = null
    }

    // ---------- Карточки источников (rl_music / rl_btav / rl_radio) ----------

    /** Верх-лево: true=музыка, false=BT-аудио. Радио показывается всегда. */
    private var topLeftMusic = true

    private fun showMusicCard() {
        topLeftMusic = true
        refreshCardVisibility()
    }

    private fun showBtAvCard() {
        topLeftMusic = false
        refreshCardVisibility()
    }

    /** Единая точка видимости карточек: верх-лево music↔btav, радио — всегда. */
    private fun refreshCardVisibility() {
        binding.cardMusic.visibility = if (topLeftMusic) View.VISIBLE else View.GONE
        binding.cardBtAv.visibility = if (!topLeftMusic) View.VISIBLE else View.GONE
        binding.cardRadio.visibility = View.VISIBLE
    }

    private fun openFirstOf(vararg pkgs: String) {
        for (pkg in pkgs) {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                onExternalLaunch()
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
                return
            }
        }
        toast("Не найдено приложение плеера")
    }

    /** Открыть активное музыкальное приложение (пакет из MediaState.sourcePackage). */
    private fun openActiveMusicApp() {
        val pkg = MediaState.info.value.sourcePackage
        if (!pkg.isNullOrBlank() && packageManager.getLaunchIntentForPackage(pkg) != null) {
            openPackageOr(pkg, null)
        } else {
            openFirstOf("com.syu.music", "com.spotify.music")
        }
    }

    // ---------- Громкость (топ-бар + слайдер) ----------

    private fun audioManager() = getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private fun streamVolume(): Int = audioManager().getStreamVolume(AudioManager.STREAM_MUSIC)

    private fun updateVolumeText() {
        val st = ServiceLocator.sound.state.value
        val icon = if (st.muted) R.drawable.ic_volume_off else R.drawable.ic_volume
        binding.tvVolume.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
        val label = if (st.volume >= 0) {
            val max = FytSound.MAX_VOLUME.coerceAtLeast(1)
            (st.volume * 7 + max / 2) / max
        } else {
            // До первого колбэка модуля показываем значение AudioManager.
            currentVolume()
        }
        binding.tvVolume.text = label.toString()
        if (binding.sbVolume.visibility == View.VISIBLE && st.volume >= 0) {
            binding.sbVolume.value = st.volume.toFloat()
        }
    }

    /** Долгое нажатие по громкости — mute через MCU (AudioManager на этом ROM не работает). */
    private fun toggleMute() {
        ServiceLocator.sound.toggleMute()
        updateVolumeText()
    }

    /** Тап по громкости/стрелке — показать слайдер (аналог диалога громкости стока). */
    private fun toggleVolumeSlider() {
        if (binding.sbVolume.visibility == View.VISIBLE) {
            binding.sbVolume.visibility = View.GONE
            return
        }
        val st = ServiceLocator.sound.state.value
        binding.sbVolume.valueFrom = 0f
        binding.sbVolume.valueTo = FytSound.MAX_VOLUME.toFloat()
        binding.sbVolume.value = (if (st.volume >= 0) st.volume else 0).toFloat()
        binding.sbVolume.visibility = View.VISIBLE
    }

    private fun formatMs(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalSec = (ms / 1000L).toInt()
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }

    private fun startClock() {
        scope.launch {
            val time = SimpleDateFormat("HH:mm", Locale.getDefault())
            val date = SimpleDateFormat("EEE dd.MM", Locale("ru"))
            while (isActive) {
                val now = Date()
                mainBinding.tvClock.text = time.format(now)
                binding.tvDate.text = date.format(now).uppercase(Locale("ru"))
                delay(1000L)
            }
        }
    }

    private fun observeMedia() {
        scope.launch {
            MediaState.info.collectLatest { info ->
                // При отсутствии активной медиасессии показываем заготовку эталона.
                if (info.title.isBlank() && info.artist.isBlank()) {
                    binding.tvTrack.text = "Lean On"
                    binding.tvArtist.text = "Major Lazer, MØ"
                } else {
                    binding.tvTrack.text = info.title.ifBlank { "—" }
                    binding.tvArtist.text = info.artist
                }
                binding.btnPlay.setImageResource(
                    if (info.playing) R.drawable.ic_pause else R.drawable.ic_play
                )
                binding.tvPlayCur.text = formatMs(info.positionMs)
                binding.tvPlayTotal.text = formatMs(info.durationMs)
                binding.musicProgress.max = 1000
                binding.musicProgress.progress = if (info.durationMs > 0) {
                    (info.positionMs * 1000 / info.durationMs).toInt().coerceIn(0, 1000)
                } else 0
                val artKey = info.albumArtKey ?: info.albumArtPath
                if (artKey != currentArtKey) {
                    currentArtKey = artKey
                    updateAlbumArt(info)
                }
            }
        }
    }

    /**
     * Обложки — только ArtworkLoader: ARGB_8888, inSampleSize под 504×632.
     * Источники: ключ кэша (NLS/session), локальный путь, content:// URI, http URL.
     */
    private fun updateAlbumArt(info: MediaState.Info) {
        // Отменяем предыдущую загрузку: collectLatest не отменяет дочерний launch.
        artJob?.cancel()
        artJob = scope.launch {
            val bitmap = when {
                info.albumArtKey != null -> ArtworkLoader.peek(info.albumArtKey)
                info.albumArtPath.isNullOrBlank() -> null
                info.albumArtPath.startsWith("http") -> ArtworkLoader.loadUrl(info.albumArtPath)
                info.albumArtPath.startsWith("content://") ->
                    ArtworkLoader.loadUri(this@LauncherActivity, Uri.parse(info.albumArtPath))
                else -> ArtworkLoader.loadFile(info.albumArtPath)
            }
            // Трек мог смениться, пока грузили: не показываем чужую обложку.
            if (currentArtKey != (info.albumArtKey ?: info.albumArtPath)) return@launch
            if (bitmap != null) {
                binding.ivAlbum.setImageBitmap(bitmap)
                binding.ivAlbum.visibility = View.VISIBLE
            } else {
                binding.ivAlbum.setImageResource(R.drawable.ic_album_cover)
                binding.ivAlbum.visibility = View.VISIBLE
            }
        }
    }

    /**
     * Радио-минимум: частота и состояние power. Остальное — в приложении com.syu.radio.
     */
    private fun observeRadio() {
        scope.launch {
            ServiceLocator.radio.state.collectLatest { state ->
                binding.tvFreq.text = ServiceLocator.radio.formatFrequency(state.band, state.frequency)
                binding.btnRadioPlay.setImageResource(
                    if (state.powerOn) R.drawable.ic_pause else R.drawable.ic_play
                )
                // Название станции (RDS PS/RT) как «обложка» радио.
                val station = state.psName.ifBlank { state.rdsText }
                binding.tvRadioPs.text = station
                binding.tvRadioPs.visibility =
                    if (station.isNotBlank()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun observeSound() {
        scope.launch {
            ServiceLocator.sound.state.collectLatest { updateVolumeText() }
        }
    }

    private fun observeSource() {
        scope.launch {
            ServiceLocator.source.state.collectLatest { st ->
                if (st.appId == FytMain.AppId.RADIO) {
                    ServiceLocator.radio.markPower(true)
                } else if (st.appId >= 0) {
                    ServiceLocator.radio.markPower(false)
                }
            }
        }
    }

    private fun observeBt() {
        scope.launch {
            ServiceLocator.bt.state.collectLatest { state ->
                binding.tvBtTitle.text = state.title.ifBlank { "—" }
                binding.tvBtArtist.text = listOf(state.artist, state.album)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                binding.tvBtDevice.text = state.deviceName
                binding.btnBtAvPlay.setImageResource(
                    if (state.playing) R.drawable.ic_pause else R.drawable.ic_play
                )
                val totalMs = state.durationSec * 1000L
                val curMs = when {
                    state.remainMs > 0 && totalMs > 0 -> (totalMs - state.remainMs).coerceAtLeast(0)
                    state.positionSec > 0 -> state.positionSec * 1000L
                    else -> 0L
                }
                binding.tvBtCur.text = formatMs(curMs)
                binding.tvBtTotal.text = formatMs(totalMs)
                binding.btProgress.max = 1000
                binding.btProgress.progress = if (totalMs > 0) {
                    (curMs * 1000 / totalMs).toInt().coerceIn(0, 1000)
                } else 0
            }
        }
    }

    private fun observeSystemUi() {
        scope.launch {
            SystemUiState.info.collectLatest { info ->
                // Сигнал с шины FYT (com.fyt.launcher.systemui.signal) — в tvSignal.
                info.signal?.let { if (it.isNotBlank()) mainBinding.tvSignal.text = it }
                info.wifi?.let { if (it.isNotBlank()) binding.tvWifi.text = it }
                info.bt?.let { if (it.isNotBlank()) binding.tvBt.text = it }
                binding.tvBtBattery.text =
                    if (info.btBattery >= 0) "${info.btBattery}%" else ""
            }
        }
    }

    private fun observeWeather() {
        scope.launch {
            // Приоритет: FYT-шина (SystemUiState), иначе — свой источник WeatherController.
            combine(SystemUiState.info, WeatherController.state) { info, weatherState ->
                val fyt = info.weather.orEmpty()
                val own = listOfNotNull(
                    weatherState.temp?.takeIf { it.isNotBlank() },
                    weatherState.text?.takeIf { it.isNotBlank() }
                ).joinToString(" ")
                if (fyt.isNotBlank()) fyt else own
            }.collectLatest { weather ->
                val enabled = SettingsActivity.isWeatherEnabled(this@LauncherActivity)
                binding.tvWeather.visibility = if (enabled) View.VISIBLE else View.GONE
                binding.tvWeather.text = if (enabled) weather else ""
                // Температура в левом верхнем углу — из реальной погоды, без заглушки.
                val temp = WeatherController.state.value.temp
                mainBinding.tvTemp.text = temp.orEmpty()
                mainBinding.tvTemp.visibility =
                    if (enabled && !temp.isNullOrBlank()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun observePipEvents() {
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
                        clearPipSnapshot()
                        updatePipLabel(null)
                    }
                    event == "fullscreen" -> {
                        pipStackVisible = false
                        lastAutoPipAt = 0L
                    }
                    event == "show_time" || event == "locale" -> {
                        // Часы в startClock() берут локаль ежесекундно — просто
                        // фиксируем событие; явного обновления текста не требуется.
                        android.util.Log.i("Launcher9", "system event: $event")
                    }
                }
            }
        }
    }

    private fun togglePip() {
        if (pipStackVisible) {
            val hidden = ServiceLocator.pip.setStackVisible(false)
            if (hidden) {
                pipStackVisible = false
                updatePipLabel(null)
            }
            toast(if (hidden) "PiP скрыт" else "Не удалось скрыть PiP")
        } else {
            startPip()
        }
    }

    private fun pipAreaClick() {
        if (pipStackVisible) {
            val ok = ServiceLocator.pip.startFullscreen()
            if (ok) {
                pipStackVisible = false
                updatePipLabel(null)
            } else {
                toast("PiP-приложение не установлено")
            }
        } else {
            startPip()
        }
    }

    /**
     * Запуск обычного приложения с HOME: ActivityStarter (FYT-патч) скрывает MPIP,
     * поэтому сбрасываем флаг — onResume снова поднимет PiP (автозапуск включён).
     */
    private fun onExternalLaunch() {
        pipStackVisible = false
        lastAutoPipAt = 0L
    }

    /** Радио: переключить источник на APP_ID=1 и включить питание. */
    private fun ensureRadioSource() {
        if (ServiceLocator.source.appId() != FytMain.AppId.RADIO) {
            // Чтобы музыка не играла одновременно с радио.
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            ServiceLocator.source.setAppId(FytMain.AppId.RADIO)
            ServiceLocator.radio.setPower(true)
        }
    }

    private fun toggleRadioSource() {
        if (ServiceLocator.source.appId() != FytMain.AppId.RADIO) {
            ensureRadioSource()
        } else {
            ServiceLocator.radio.togglePower()
        }
    }

    /** Android-медиа: уводим источник с радио и только потом шлём media key. */
    private fun ensureMediaSource() {
        if (ServiceLocator.source.appId() == FytMain.AppId.RADIO) {
            ServiceLocator.radio.setPower(false)
            ServiceLocator.source.setAppId(FytMain.AppId.MEDIA_USB1)
        }
    }

    private fun ensureBtSource() {
        if (ServiceLocator.source.appId() == FytMain.AppId.RADIO) {
            ServiceLocator.radio.setPower(false)
            ServiceLocator.source.setAppId(FytMain.AppId.BT_AUDIO)
        }
    }

    /** Нижняя левая кнопка: навигатор на весь экран (как в стоковом лаунчере). */
    private fun openNaviFullscreen() {
        val pkg = "ru.yandex.yandexnavi"
        if (packageManager.getLaunchIntentForPackage(pkg) == null) {
            toast("Навигатор не установлен")
            return
        }
        onExternalLaunch()
        ServiceLocator.pip.setPipPackage(pkg)
        if (!ServiceLocator.pip.startFullscreen()) {
            openPackageOr(pkg, null)
        }
        updatePipLabel(null)
    }

    private fun startPip() {
        if (!ServiceLocator.pip.isInstalled()) {
            toast("Нет приложения для PiP: ${ServiceLocator.pip.pipPackage()}")
            return
        }
        lastAutoPipAt = SystemClock.elapsedRealtime()
        ServiceLocator.pip.setStackVisible(true)
        if (!ServiceLocator.pip.startPip()) {
            toast("Не удалось открыть PiP")
        } else {
            pipStackVisible = true
            updatePipLabel(ServiceLocator.pip.pipPackage())
        }
    }

    private fun updatePipLabel(pkg: String?) {
        if (pkg == null) {
            binding.tvPipApp.text = getString(R.string.pip_idle)
            return
        }
        binding.tvPipApp.text = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (t: Throwable) {
            pkg
        }
    }

    /** Настраиваемый док: список из DockPrefs, иконки через IconCache. */
    private fun buildDock() {
        val pm = packageManager
        val iconPx = resources.getDimensionPixelSize(R.dimen.icon_size)
        val inflater = LayoutInflater.from(this)
        binding.appRow.removeAllViews()
        DockPrefs.load(this).forEach { pkg ->
            val launch = pm.getLaunchIntentForPackage(pkg)
            val item = inflater.inflate(R.layout.item_dock_app, binding.appRow, false)
            val icon = item.findViewById<ImageView>(R.id.ivDockIcon)
            val label = item.findViewById<TextView>(R.id.tvDockLabel)
            label.text = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))
            } catch (t: Throwable) {
                fallbackLabel(pkg)
            }
            // Fallback иконка для пакетов, которых нет на эмуляторе/устройстве.
            val fallbackRes = fallbackIconRes(pkg)
            if (launch != null) {
                item.setOnClickListener {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launch)
                }
                scope.launch {
                    ServiceLocator.icons.load(pkg, iconPx)?.let { icon.setImageBitmap(it) }
                        ?: icon.setImageResource(fallbackRes)
                }
            } else {
                icon.setImageResource(fallbackRes)
                item.setOnClickListener {
                    toast("Приложение не установлено: $pkg")
                }
            }
            item.setOnLongClickListener {
                showDockItemMenu(pkg)
                true
            }
            binding.appRow.addView(item)
        }
    }

    private fun fallbackIconRes(pkg: String): Int = when (pkg) {
        "com.syu.eq" -> R.drawable.ic_eq
        "com.android.chrome" -> R.drawable.ic_chrome
        "com.android.vending" -> R.drawable.ic_playstore
        "app.revanced.android.youtube", "com.google.android.youtube" -> R.drawable.ic_youtube
        "org.telegram.messenger" -> R.drawable.ic_telegram
        else -> R.drawable.ic_eq
    }

    private fun fallbackLabel(pkg: String): String = when (pkg) {
        "com.syu.eq" -> "Эквалайзер"
        "com.android.chrome" -> "Chrome"
        "com.android.vending" -> "Google Play"
        "app.revanced.android.youtube", "com.google.android.youtube" -> "YouTube"
        "org.telegram.messenger" -> "Telegram"
        else -> pkg
    }

    /** Long-press по иконке дока: заменить / убрать / сдвинуть / назначить в PiP. */
    private fun showDockItemMenu(pkg: String) {
        val items = arrayOf(
            getString(R.string.menu_replace_dock),
            getString(R.string.menu_remove_dock),
            getString(R.string.menu_move_left),
            getString(R.string.menu_move_right),
            getString(R.string.menu_assign_pip)
        )
        AlertDialog.Builder(this)
            .setTitle(pkg)
            .setItems(items) { _, which ->
                val list = DockPrefs.load(this).toMutableList()
                val index = list.indexOf(pkg)
                when (which) {
                    0 -> if (index >= 0) {
                        showAppPicker(getString(R.string.menu_replace_dock)) { picked ->
                            DockPrefs.replace(this, index, picked)
                            buildDock()
                        }
                    }
                    1 -> {
                        DockPrefs.remove(this, pkg)
                        buildDock()
                    }
                    2 -> {
                        if (index > 0) DockPrefs.move(this, index, index - 1)
                        buildDock()
                    }
                    3 -> {
                        if (index >= 0 && index < list.lastIndex) {
                            DockPrefs.move(this, index, index + 1)
                        }
                        buildDock()
                    }
                    4 -> showAssignPipSlotDialog(pkg)
                }
            }
            .show()
    }

    /** Выбор любого установленного приложения (для дока и слотов PiP). */
    private fun showAppPicker(title: String, onPick: (String) -> Unit) {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(intent, 0)
            .sortedBy { it.loadLabel(pm).toString().lowercase(Locale.getDefault()) }
            .distinctBy { it.activityInfo.packageName }
        if (activities.isEmpty()) return
        val labels = activities.map { it.loadLabel(pm).toString() }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, which ->
                onPick(activities[which].activityInfo.packageName)
            }
            .show()
    }

    private fun showAssignPipSlotDialog(pkg: String) {
        val slots = listOf(
            PipSlots.Slot.MAP, PipSlots.Slot.DRIVE,
            PipSlots.Slot.LMT, PipSlots.Slot.DVR
        )
        val labels = slots.map { "${it.label}: ${PipSlots.packageFor(this, it) ?: "—"}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.menu_assign_pip))
            .setItems(labels) { _, which ->
                val slot = slots[which]
                PipSlots.setPackage(this, slot, pkg)
                if (slot == PipSlots.Slot.MAP) ServiceLocator.pip.setPipPackage(pkg)
                toast("${slot.label} → $pkg")
            }
            .show()
    }

    // ---------- App Drawer (полноценная панель, Этап 11.2) ----------

    private fun setupDrawer() {
        // Адаптер владеет собственным scope: его shutdown() не затронет корутины Activity.
        val adapter = AppDrawerAdapter(
            onClick = { entry ->
                hideDrawerPanel()
                onExternalLaunch()
                val launch = packageManager.getLaunchIntentForPackage(entry.pkg)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launch)
                }
            },
            onLongClick = { _, entry -> showDrawerItemMenu(entry) }
        )
        drawerAdapter = adapter
        mainBinding.rvAppDrawer.layoutManager = GridLayoutManager(this, 7)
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

    private fun reloadDrawerEntries() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val entries = pm.queryIntentActivities(intent, 0)
            .map {
                AppDrawerAdapter.AppEntry(
                    pkg = it.activityInfo.packageName,
                    label = it.loadLabel(pm).toString()
                )
            }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
        drawerAdapter?.setEntries(entries)
    }

    private fun showDrawerPanel() {
        closeMenus()
        mainBinding.overviewPanel.visibility = View.GONE
        capturePipSnapshot()
        // MPIP — отдельное системное окно и рисуется поверх дровера.
        // Скрываем стек, чтобы сетка приложений не накладывалась на PiP;
        // вернём его в hideDrawerPanel().
        if (pipStackVisible) {
            drawerHidPip = ServiceLocator.pip.setStackVisible(false)
        }
        reloadDrawerEntries()
        // Drawer должен быть поверх hotseat и статус-панели: в XML hotseat
        // объявлен позже, поэтому поднимаем панель наверх вручную.
        mainBinding.panelDrawer.bringToFront()
        mainBinding.panelDrawer.visibility = View.VISIBLE
    }

    private fun hideDrawerPanel() {
        if (mainBinding.panelDrawer.visibility != View.VISIBLE) return
        mainBinding.panelDrawer.visibility = View.GONE
        mainBinding.etDrawerSearch.setText("")
        clearPipSnapshot()
        // Возвращаем PiP, скрытый на время дровера.
        if (drawerHidPip) {
            drawerHidPip = false
            if (ServiceLocator.pip.setStackVisible(true)) {
                pipStackVisible = true
                updatePipLabel(ServiceLocator.pip.pipPackage())
            }
        }
    }

    private fun showDrawerItemMenu(entry: AppDrawerAdapter.AppEntry) {
        val items = arrayOf(
            getString(R.string.menu_pin_dock),
            getString(R.string.menu_assign_pip),
            getString(R.string.menu_about),
            getString(R.string.menu_delete)
        )
        AlertDialog.Builder(this)
            .setTitle(entry.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        DockPrefs.add(this, entry.pkg)
                        buildDock()
                        toast("В доке: ${entry.label}")
                    }
                    1 -> showAssignPipSlotDialog(entry.pkg)
                    2 -> {
                        val about = Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + entry.pkg)
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { startActivity(about) }
                    }
                    3 -> {
                        val delete = Intent(
                            Intent.ACTION_DELETE,
                            Uri.parse("package:" + entry.pkg)
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { startActivity(delete) }
                    }
                }
            }
            .show()
    }

    private val packageReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // PACKAGE_ADDED/REMOVED/CHANGED: список Drawer устарел.
            reloadDrawerEntries()
        }
    }

    private fun registerPackageReceiver() {
        if (packageReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        packageReceiverRegistered = true
    }

    private fun unregisterPackageReceiver() {
        if (!packageReceiverRegistered) return
        unregisterReceiver(packageReceiver)
        packageReceiverRegistered = false
    }

    private fun showOverviewPanel() {
        hideDrawerPanel()
        closeMenus()
        mainBinding.overviewPanel.visibility = View.VISIBLE
    }

    private fun setWallpaper() {
        mainBinding.overviewPanel.visibility = View.GONE
        val intent = Intent(Intent.ACTION_SET_WALLPAPER)
            .addCategory(Intent.CATEGORY_DEFAULT)
        try {
            onExternalLaunch()
            startActivity(intent)
        } catch (t: Throwable) {
            runCatching {
                WallpaperManager.getInstance(this).suggestDesiredDimensions(
                    resources.displayMetrics.widthPixels,
                    resources.displayMetrics.heightPixels
                )
                toast("Обои: выберите в системном диалоге")
            }
        }
    }

    private fun openPackageOr(pkg: String, fallback: Intent?) {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: fallback
        if (launch == null) {
            toast("Не найдено: $pkg")
            return
        }
        onExternalLaunch()
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
    }

    private fun sendMediaKey(keyCode: Int) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    /** Уровень громкости в шкале 0..7 для подписи в топ-баре. */
    private fun currentVolume(): Int {
        val max = audioManager().getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val value = streamVolume()
        return (value * 7 + max / 2) / max.coerceAtLeast(1)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
