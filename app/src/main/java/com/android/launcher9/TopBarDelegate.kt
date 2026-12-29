package com.android.launcher9

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.android.launcher9.databinding.ActivityLauncherBinding
import com.android.launcher9.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Делегат топ-бара и системных индикаторов: часы/сеть слева (как в стоке),
 * статус-иконки (сеть, Wi-Fi, VPN, BT) + дата + пилюля громкости справа (1-в-1 со статус-баром ГУ).
 * Клик по пилюле — mute, по стрелке — штатный оверлей громкости SystemUI (`com.syu.showvoldialog`).
 *
 * Все наблюдатели (часы, GNSS, ConnectivityManager, PhoneStateListener, StateFlow-коллекторы)
 * привязаны к `onStart()`/`onStop()`, а индикаторы сети дебаунсятся и опрашиваются на `Dispatchers.IO`.
 */
class TopBarDelegate(
    private val context: Context,
    private val mainBinding: ActivityMainBinding,
    private val binding: ActivityLauncherBinding,
    private val scope: CoroutineScope,
) {
    companion object {
        private const val SYSTEMUI_PKG = "com.android.systemui"
        private const val ACTION_SHOW_VOL_DIALOG = "com.syu.showvoldialog"
        private const val NETWORK_DEBOUNCE_MS = 50L
        private const val CPU_TEMP_INTERVAL_MS = 3_000L
        private const val CPU_TEMP_WARN_C = 75
        private const val CPU_TEMP_CRIT_C = 85
        private val PREFERRED_THERMAL_TYPES = listOf("cputop-thmzone", "soc-thmzone", "cluster0-thmzone")
        private val SIGNAL_ICONS = intArrayOf(
            R.drawable.ic_signal_0,
            R.drawable.ic_signal_1,
            R.drawable.ic_signal_2,
            R.drawable.ic_signal_3,
            R.drawable.ic_signal_4,
        )
    }

    private data class NetworkSnapshot(
        val wifiVisible: Boolean,
        val wifiAlpha: Float,
        val vpnVisible: Boolean,
        val railLabel: String,
        val railIconRes: Int,
        val resolvedCellTypeLabel: String,
    )

    private var isStarted = false
    private var volumeRegistered = false
    private var wifiRegistered = false
    private var timeReceiverRegistered = false
    private var networkRegistered = false
    private var vpnRegistered = false
    private var phoneListenerRegistered = false
    private var gnssRegistered = false

    private var cellLevel = -1
    private var cellInService = false
    private var cellTypeLabel = ""
    private var gpsUsed = -1
    private var gpsTotal = -1

    private var collectorsJob: Job? = null
    private var clockJob: Job? = null
    private var networkDebounceJob: Job? = null
    private var cpuTempJob: Job? = null
    private var thermalFile: File? = null
    private var thermalSearched = false
    private var showCpuTemp = true
    private var showRamSwap = true
    private var showVoltage = true
    private var voltageOffsetTenths = SettingsActivity.DEFAULT_VOLTAGE_OFFSET_TENTHS
    private var showGps = true
    private var showWifi = true
    private var showVpn = true
    private var showBt = true
    private var showBtBattery = true
    private var lastCpuTempText: String? = null
    private var lastCpuTempColor: Int = 0
    private var lastRamSwapText: String? = null
    private var lastRamSwapColor: Int = 0
    private var lastVoltageText: String? = null
    private var lastVoltageColor: Int = 0

    private val ruLocale = Locale.forLanguageTag("ru")
    private var timeFormat = createTimeFormat()
    private var dateFormat = createDateFormat()
    private var lastClockText: String? = null
    private var lastDateText: String? = null
    private var lastVolumeIcon: Int = 0
    private var lastVolumeText: String? = null
    private var lastRailLabel: String? = null
    private var lastRailIconRes: Int = 0
    private var lastWifiVisible: Boolean? = null
    private var lastWifiAlpha: Float = -1f
    private var lastVpnVisible: Boolean? = null
    private var lastBtConnected: Boolean? = null
    private var lastBtBatteryText: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            val total = status.satelliteCount
            var used = 0
            for (i in 0 until total) {
                if (status.usedInFix(i)) used++
            }
            if (used != gpsUsed || total != gpsTotal) {
                gpsUsed = used
                gpsTotal = total
                updateGpsIndicator()
            }
        }

        override fun onStopped() {
            if (gpsUsed != 0 || gpsTotal != 0) {
                gpsUsed = 0
                gpsTotal = 0
                updateGpsIndicator()
            }
        }
    }

    private val networkRefreshRunnable = Runnable {
        if (isStarted) scheduleNetworkIndicatorsUpdate()
    }

    private fun dispatchNetworkRefreshOnMain() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (isStarted) scheduleNetworkIndicatorsUpdate()
        } else {
            mainHandler.post(networkRefreshRunnable)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = dispatchNetworkRefreshOnMain()
        override fun onLost(network: Network) = dispatchNetworkRefreshOnMain()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
            dispatchNetworkRefreshOnMain()
    }

    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = dispatchNetworkRefreshOnMain()
        override fun onLost(network: Network) = dispatchNetworkRefreshOnMain()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
            dispatchNetworkRefreshOnMain()
    }

    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            scheduleNetworkIndicatorsUpdate()
        }
    }

    private val timeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_TIMEZONE_CHANGED) {
                rebuildDateFormats()
            }
            refreshClockNow()
            restartClockLoop()
        }
    }

    @Suppress("DEPRECATION")
    private val phoneStateListener = object : PhoneStateListener() {
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
            cellLevel = signalStrength?.level?.coerceIn(0, 4) ?: -1
            scheduleNetworkIndicatorsUpdate()
        }

        override fun onServiceStateChanged(serviceState: ServiceState?) {
            cellInService = serviceState?.state == ServiceState.STATE_IN_SERVICE
            scheduleNetworkIndicatorsUpdate()
        }

        override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
            cellTypeLabel = mapNetworkType(networkType)
            scheduleNetworkIndicatorsUpdate()
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateVolumeText()
        }
    }

    fun bind() {
        binding.btnVolumeMute.setOnClickListener {
            ServiceLocator.sound.toggleMute()
            updateVolumeText()
        }
        binding.btnVolumeMute.setOnLongClickListener {
            openSystemVolumeOverlay()
            true
        }
        binding.tvVolumeArrow.setOnClickListener { openSystemVolumeOverlay() }
        updateVolumeText()
        updateGpsIndicator()
    }

    fun onStart() {
        isStarted = true
        reloadTopBarPrefs()
        registerTimeReceiver()
        restartClockLoop()
        startNetworkWatch()
        if (showGps) startGpsWatch() else stopGpsWatch()
        restartCpuTempLoop()
        startFlowObservers()
        updateGpsIndicator()
        refreshVoltageIndicator()
        refreshBtIndicators()
        updateVolumeText()
        scheduleNetworkIndicatorsUpdate(immediate = true)
    }

    fun onResume() {
        reloadTopBarPrefs()
        registerVolumeReceiver()
        if (showGps) startGpsWatch() else stopGpsWatch()
        restartCpuTempLoop()
        updateGpsIndicator()
        refreshVoltageIndicator()
        refreshBtIndicators()
        refreshClockNow()
        updateVolumeText()
        scheduleNetworkIndicatorsUpdate(immediate = true)
    }

    fun onPause() {
        unregisterVolumeReceiver()
    }

    fun onStop() {
        isStarted = false
        mainHandler.removeCallbacks(networkRefreshRunnable)
        collectorsJob?.cancel()
        collectorsJob = null
        clockJob?.cancel()
        clockJob = null
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        cpuTempJob?.cancel()
        cpuTempJob = null
        unregisterTimeReceiver()
        stopPlatformWatches()
    }

    private fun reloadTopBarPrefs() {
        showCpuTemp = SettingsActivity.isTopBarItemEnabled(context, SettingsActivity.KEY_TOPBAR_CPU_TEMP)
        showRamSwap = SettingsActivity.isTopBarItemEnabled(context, SettingsActivity.KEY_TOPBAR_RAM_SWAP)
        showVoltage = SettingsActivity.isTopBarItemEnabled(context, SettingsActivity.KEY_TOPBAR_VOLTAGE)
        voltageOffsetTenths = SettingsActivity.voltageOffsetTenths(context)
        showGps = SettingsActivity.isTopBarItemEnabled(context, SettingsActivity.KEY_TOPBAR_GPS)
        showWifi = SettingsActivity.isTopBarItemEnabled(context, SettingsActivity.KEY_TOPBAR_WIFI)
        showVpn = SettingsActivity.isTopBarItemEnabled(context, SettingsActivity.KEY_TOPBAR_VPN)
        showBt = SettingsActivity.isTopBarItemEnabled(context, SettingsActivity.KEY_TOPBAR_BT)
        showBtBattery = SettingsActivity.isTopBarItemEnabled(context, SettingsActivity.KEY_TOPBAR_BT_BATTERY)
    }

    fun registerVolumeReceiver() {
        if (!volumeRegistered) {
            val filter = IntentFilter().apply {
                addAction("android.media.VOLUME_CHANGED_ACTION")
                addAction("com.syu.voldialogshow")
            }
            ContextCompat.registerReceiver(
                context, volumeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
            )
            volumeRegistered = true
        }
        if (!wifiRegistered) {
            val wifiFilter = IntentFilter().apply {
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(
                context, wifiReceiver, wifiFilter, ContextCompat.RECEIVER_NOT_EXPORTED
            )
            wifiRegistered = true
        }
    }

    fun unregisterVolumeReceiver() {
        if (volumeRegistered) {
            runCatching { context.unregisterReceiver(volumeReceiver) }
            volumeRegistered = false
        }
        if (wifiRegistered) {
            runCatching { context.unregisterReceiver(wifiReceiver) }
            wifiRegistered = false
        }
    }

    fun stop() {
        onStop()
        unregisterVolumeReceiver()
    }

    @Suppress("DEPRECATION")
    private fun stopPlatformWatches() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            if (networkRegistered) {
                runCatching { cm.unregisterNetworkCallback(networkCallback) }
                networkRegistered = false
            }
            if (vpnRegistered) {
                runCatching { cm.unregisterNetworkCallback(vpnCallback) }
                vpnRegistered = false
            }
        }
        if (phoneListenerRegistered) {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            runCatching { tm?.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE) }
            phoneListenerRegistered = false
        }
        stopGpsWatch()
    }

    private fun stopGpsWatch() {
        if (gnssRegistered) {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            runCatching { lm?.unregisterGnssStatusCallback(gnssCallback) }
            gnssRegistered = false
        }
    }

    fun updateVolumeText() {
        val st = ServiceLocator.sound.state.value
        val icon = if (st.muted) R.drawable.ic_volume_off else R.drawable.ic_volume
        if (lastVolumeIcon != icon) {
            lastVolumeIcon = icon
            binding.ivVolumeIcon.setImageResource(icon)
        }
        val labelValue = (if (st.volume >= 0) st.volume else currentVolume())
            .coerceIn(0, FytSound.MAX_VOLUME)
        val label = String.format(Locale.US, "%d", labelValue)
        if (lastVolumeText != label) {
            lastVolumeText = label
            binding.tvVolume.text = label
        }
    }

    private fun openSystemVolumeOverlay() {
        val intent = Intent(ACTION_SHOW_VOL_DIALOG).apply {
            setPackage(SYSTEMUI_PKG)
        }
        runCatching { context.sendBroadcast(intent) }
            .onFailure { Log.w("Launcher9", "showvoldialog failed", it) }
    }

    private fun createTimeFormat(): SimpleDateFormat =
        SimpleDateFormat("HH:mm", Locale.getDefault()).apply {
            timeZone = TimeZone.getDefault()
        }

    private fun createDateFormat(): SimpleDateFormat =
        SimpleDateFormat("EEE dd.MM", ruLocale).apply {
            timeZone = TimeZone.getDefault()
        }

    private fun rebuildDateFormats() {
        timeFormat = createTimeFormat()
        dateFormat = createDateFormat()
        lastClockText = null
        lastDateText = null
    }

    private fun refreshClockNow() {
        val now = Date()
        val timeText = timeFormat.format(now)
        if (lastClockText != timeText) {
            lastClockText = timeText
            mainBinding.tvClock.text = timeText
        }
        val dateText = dateFormat.format(now).uppercase(ruLocale)
        if (lastDateText != dateText) {
            lastDateText = dateText
            binding.tvDate.text = dateText
        }
    }

    private fun restartClockLoop() {
        clockJob?.cancel()
        clockJob = scope.launch {
            while (isActive) {
                refreshClockNow()
                delay(computeNextMinuteDelayMs(System.currentTimeMillis()))
            }
        }
    }

    private fun registerTimeReceiver() {
        if (timeReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            context, timeChangeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        timeReceiverRegistered = true
    }

    private fun unregisterTimeReceiver() {
        if (!timeReceiverRegistered) return
        runCatching { context.unregisterReceiver(timeChangeReceiver) }
        timeReceiverRegistered = false
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasPhoneStatePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun startNetworkWatch() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            if (!networkRegistered) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        cm.registerDefaultNetworkCallback(networkCallback, mainHandler)
                    } else {
                        cm.registerDefaultNetworkCallback(networkCallback)
                    }
                    networkRegistered = true
                }.onFailure { Log.w("Launcher9", "network callback failed", it) }
            }
            if (!vpnRegistered) {
                val vpnRequest = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        cm.registerNetworkCallback(vpnRequest, vpnCallback, mainHandler)
                    } else {
                        cm.registerNetworkCallback(vpnRequest, vpnCallback)
                    }
                    vpnRegistered = true
                }.onFailure { Log.w("Launcher9", "vpn callback failed", it) }
            }
        }
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        if (tm != null && !phoneListenerRegistered) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    cellLevel = tm.signalStrength?.level?.coerceIn(0, 4) ?: -1
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    hasLocationPermission() &&
                    hasPhoneStatePermission()
                ) {
                    cellInService = readServiceState(tm)?.state == ServiceState.STATE_IN_SERVICE
                }
                cellTypeLabel = mapNetworkType(readDataNetworkType(tm))
                tm.listen(
                    phoneStateListener,
                    PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or
                        PhoneStateListener.LISTEN_SERVICE_STATE or
                        PhoneStateListener.LISTEN_DATA_CONNECTION_STATE,
                )
                phoneListenerRegistered = true
            }.onFailure { Log.w("Launcher9", "telephony listener failed", it) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun readServiceState(tm: TelephonyManager): ServiceState? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) tm.serviceState else null

    @SuppressLint("MissingPermission")
    private fun startGpsWatch() {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        if (gnssRegistered || !hasFineLocationPermission()) return
        runCatching {
            gnssRegistered = lm.registerGnssStatusCallback(gnssCallback, mainHandler)
        }.onFailure { Log.w("Launcher9", "gnss callback failed", it) }
    }

    private fun updateGpsIndicator() {
        val visible = showGps && (gpsTotal >= 0 || gnssRegistered)
        binding.gpsCluster.isVisible = visible
        if (!visible) return
        val used = gpsUsed.coerceAtLeast(0)
        val total = gpsTotal.coerceAtLeast(0)
        val text = if (gpsTotal < 0) "0/0" else String.format(Locale.US, "%d/%d", used, total)
        if (binding.tvGps.text?.toString() != text) {
            binding.tvGps.text = text
        }
        binding.gpsCluster.alpha = if (used > 0) 1.0f else 0.45f
    }

    private fun restartCpuTempLoop() {
        cpuTempJob?.cancel()
        cpuTempJob = null
        if (!showCpuTemp) {
            binding.cpuTempCluster.isVisible = false
            lastCpuTempText = null
        }
        if (!showRamSwap) {
            binding.ramSwapCluster.isVisible = false
            lastRamSwapText = null
        }
        if (!showCpuTemp && !showRamSwap) return
        val wantCpu = showCpuTemp
        val wantMem = showRamSwap
        cpuTempJob = scope.launch {
            while (isActive) {
                val (tempC, memInfo) = withContext(Dispatchers.IO) {
                    val t = if (wantCpu) readCpuTempCelsius() else null
                    val m = if (wantMem) readMemSwapGb() else null
                    t to m
                }
                if (!isActive) return@launch
                if (wantCpu) {
                    if (tempC != null) {
                        val text = String.format(Locale.US, "%d°C", tempC)
                        val color = when {
                            tempC >= CPU_TEMP_CRIT_C -> 0xFFFF6B6B.toInt()
                            tempC >= CPU_TEMP_WARN_C -> 0xFFFFB74D.toInt()
                            else -> 0xFFFFFFFF.toInt()
                        }
                        binding.cpuTempCluster.isVisible = true
                        if (lastCpuTempText != text) {
                            lastCpuTempText = text
                            binding.tvCpuTemp.text = text
                        }
                        if (lastCpuTempColor != color) {
                            lastCpuTempColor = color
                            binding.tvCpuTemp.setTextColor(color)
                            binding.ivCpuTemp.setColorFilter(color)
                        }
                    } else {
                        binding.cpuTempCluster.isVisible = false
                        lastCpuTempText = null
                    }
                }
                if (wantMem) {
                    if (memInfo != null) {
                        val (_, _, ramRatio) = memInfo
                        val ramPercent = (ramRatio * 100f).toInt().coerceIn(0, 100)
                        val text = String.format(Locale.US, "%d%%", ramPercent)
                        val color = when {
                            ramRatio >= 0.92f -> 0xFFFF6B6B.toInt()
                            ramRatio >= 0.85f -> 0xFFFFB74D.toInt()
                            else -> 0xFFFFFFFF.toInt()
                        }
                        binding.ramSwapCluster.isVisible = true
                        if (lastRamSwapText != text) {
                            lastRamSwapText = text
                            binding.tvRamSwap.text = text
                        }
                        if (lastRamSwapColor != color) {
                            lastRamSwapColor = color
                            binding.tvRamSwap.setTextColor(color)
                            binding.ivRamSwap.setColorFilter(color)
                        }
                    } else {
                        binding.ramSwapCluster.isVisible = false
                        lastRamSwapText = null
                    }
                }
                delay(CPU_TEMP_INTERVAL_MS)
            }
        }
    }

    private fun readMemSwapGb(): Triple<Float, Float, Float>? = runCatching {
        var memTotal = -1L
        var memAvail = -1L
        var memFree = 0L
        var buffers = 0L
        var cached = 0L
        var swapTotal = 0L
        var swapFree = 0L
        File("/proc/meminfo").forEachLine { line ->
            val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
            if (parts.size < 2) return@forEachLine
            val valueKb = parts[1].toLongOrNull() ?: return@forEachLine
            when (parts[0]) {
                "MemTotal:" -> memTotal = valueKb
                "MemAvailable:" -> memAvail = valueKb
                "MemFree:" -> memFree = valueKb
                "Buffers:" -> buffers = valueKb
                "Cached:" -> cached = valueKb
                "SwapTotal:" -> swapTotal = valueKb
                "SwapFree:" -> swapFree = valueKb
            }
        }
        if (memTotal <= 0L) return@runCatching null
        val avail = if (memAvail >= 0L) memAvail else (memFree + buffers + cached)
        val ramUsedKb = (memTotal - avail).coerceAtLeast(0L)
        val swapUsedKb = (swapTotal - swapFree).coerceAtLeast(0L)
        val kbPerGb = 1024f * 1024f
        Triple(ramUsedKb / kbPerGb, swapUsedKb / kbPerGb, ramUsedKb.toFloat() / memTotal)
    }.getOrNull()

    private fun readCpuTempCelsius(): Int? {
        if (!thermalSearched) {
            thermalSearched = true
            thermalFile = findCpuThermalFile()
        }
        val file = thermalFile ?: return null
        return runCatching {
            val raw = file.readText().trim().toIntOrNull() ?: return@runCatching null
            val c = if (raw > 200) raw / 1000 else raw
            c.takeIf { it in 5..130 }
        }.getOrNull()
    }

    private fun findCpuThermalFile(): File? {
        val dir = File("/sys/class/thermal")
        val zones = dir.listFiles { f -> f.name.startsWith("thermal_zone") } ?: return null
        val typed = zones.mapNotNull { zone ->
            val type = runCatching { File(zone, "type").readText().trim().lowercase(Locale.US) }
                .getOrNull() ?: return@mapNotNull null
            val temp = File(zone, "temp")
            if (!temp.canRead()) return@mapNotNull null
            type to temp
        }
        for (preferred in PREFERRED_THERMAL_TYPES) {
            typed.firstOrNull { it.first == preferred }?.let { return it.second }
        }
        return typed.firstOrNull { (type, _) ->
            (type.contains("cpu") || type.contains("soc") || type.contains("cluster")) &&
                !type.contains("fgu") && !type.contains("bat")
        }?.second
    }

    private fun scheduleNetworkIndicatorsUpdate(immediate: Boolean = false) {
        if (!isStarted) return
        networkDebounceJob?.cancel()
        networkDebounceJob = scope.launch {
            if (!immediate) delay(NETWORK_DEBOUNCE_MS)
            if (!isStarted) return@launch
            // Снимок изменяемых полей телефонии на Main перед уходом на Dispatchers.IO.
            val snapCellLevel = cellLevel
            val snapCellInService = cellInService
            val snapCellTypeLabel = cellTypeLabel
            val sysUi = SystemUiState.info.value

            val snapshot = withContext(Dispatchers.IO) {
                queryNetworkSnapshot(snapCellLevel, snapCellInService, snapCellTypeLabel, sysUi)
            }
            if (!isStarted) return@launch
            if (cellTypeLabel.isEmpty() && snapshot.resolvedCellTypeLabel.isNotEmpty()) {
                cellTypeLabel = snapshot.resolvedCellTypeLabel
            }
            applyNetworkSnapshot(snapshot)
        }
    }

    @Suppress("DEPRECATION")
    private fun queryNetworkSnapshot(
        snapCellLevel: Int,
        snapCellInService: Boolean,
        snapCellTypeLabel: String,
        sysUi: SystemUiState.Info,
    ): NetworkSnapshot {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager

        val allCaps = cm?.allNetworks.orEmpty().mapNotNull {
            runCatching { cm?.getNetworkCapabilities(it) }.getOrNull()
        }
        val activeCaps = cm?.activeNetwork?.let {
            runCatching { cm.getNetworkCapabilities(it) }.getOrNull()
        }

        val wifiEnabled = runCatching { wm?.isWifiEnabled == true }.getOrDefault(false)
        val wifiConnected = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            allCaps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } ||
            !sysUi.wifi.isNullOrBlank()
        val wifiVisible = wifiConnected || wifiEnabled
        val wifiAlpha = if (wifiConnected) 1.0f else 0.42f

        val vpnVisible = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
            allCaps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }

        val simPresent = runCatching {
            val s = tm?.simState ?: TelephonyManager.SIM_STATE_UNKNOWN
            s != TelephonyManager.SIM_STATE_ABSENT && s != TelephonyManager.SIM_STATE_UNKNOWN
        }.getOrDefault(false)
        val cellActive = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ||
            allCaps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
        val showCell = simPresent || snapCellInService || cellActive || !sysUi.signal.isNullOrBlank()

        val resolvedType = if (tm != null && snapCellTypeLabel.isEmpty()) {
            mapNetworkType(readDataNetworkType(tm))
        } else {
            snapCellTypeLabel
        }
        val level = snapCellLevel.coerceIn(0, 4)
        val signalIcon = SIGNAL_ICONS[level]
        val typeText = resolvedType.ifBlank { if (cellActive) "4G" else "" }

        val sysSignal = sysUi.signal?.takeIf { it.isNotBlank() }
        val railLabel = sysSignal ?: when {
            wifiConnected -> "WiFi"
            cellActive && typeText.isNotEmpty() -> typeText
            activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "LAN"
            snapCellInService && typeText.isNotEmpty() -> typeText
            else -> context.getString(R.string.dash_placeholder)
        }
        val railIconRes = if (showCell) signalIcon else R.drawable.ic_signal_0

        return NetworkSnapshot(
            wifiVisible = wifiVisible,
            wifiAlpha = wifiAlpha,
            vpnVisible = vpnVisible,
            railLabel = railLabel,
            railIconRes = railIconRes,
            resolvedCellTypeLabel = resolvedType,
        )
    }

    private fun applyNetworkSnapshot(snapshot: NetworkSnapshot) {
        val wifiVis = showWifi && snapshot.wifiVisible
        if (lastWifiVisible != wifiVis) {
            lastWifiVisible = wifiVis
            binding.ivWifi.isVisible = wifiVis
        }
        if (wifiVis && lastWifiAlpha != snapshot.wifiAlpha) {
            lastWifiAlpha = snapshot.wifiAlpha
            binding.ivWifi.alpha = snapshot.wifiAlpha
        }
        val vpnVis = showVpn && snapshot.vpnVisible
        if (lastVpnVisible != vpnVis) {
            lastVpnVisible = vpnVis
            binding.ivVpn.isVisible = vpnVis
        }
        if (lastRailLabel != snapshot.railLabel) {
            lastRailLabel = snapshot.railLabel
            mainBinding.tvSignal.text = snapshot.railLabel
        }
        if (lastRailIconRes != snapshot.railIconRes) {
            lastRailIconRes = snapshot.railIconRes
            val railDrawable = ContextCompat.getDrawable(context, snapshot.railIconRes)?.mutate()
            if (railDrawable != null) {
                val sizePx = UiScale.px(context, 40)
                railDrawable.setBounds(0, 0, sizePx, sizePx)
                mainBinding.tvSignal.setCompoundDrawablesRelative(railDrawable, null, null, null)
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun readDataNetworkType(tm: TelephonyManager): Int {
        if (!hasPhoneStatePermission()) return TelephonyManager.NETWORK_TYPE_UNKNOWN
        return runCatching {
            tm.dataNetworkType.takeIf { it != TelephonyManager.NETWORK_TYPE_UNKNOWN }
                ?: tm.networkType
        }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
    }

    @Suppress("DEPRECATION")
    private fun mapNetworkType(type: Int): String = when (type) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE -> "4G"
        TelephonyManager.NETWORK_TYPE_HSPAP -> "H+"
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA -> "H"
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_EHRPD,
        TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE -> "E"
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_IDEN -> "2G"
        else -> ""
    }

    private fun startFlowObservers() {
        if (collectorsJob?.isActive == true) return
        collectorsJob = scope.launch {
            launch {
                ServiceLocator.sound.state.collectLatest { updateVolumeText() }
            }
            launch {
                SystemUiState.info.collectLatest {
                    scheduleNetworkIndicatorsUpdate()
                    refreshBtIndicators()
                }
            }
            launch {
                ServiceLocator.bt.state.collectLatest { refreshBtIndicators() }
            }
            launch {
                ServiceLocator.source.state.collectLatest { refreshVoltageIndicator() }
            }
        }
    }

    private fun refreshVoltageIndicator() {
        val rawTenths = ServiceLocator.source.state.value.voltageTenths
        if (!showVoltage || rawTenths !in 50..200) {
            binding.voltageCluster.isVisible = false
            lastVoltageText = null
            return
        }
        val tenths = rawTenths + voltageOffsetTenths
        val text = String.format(Locale.US, "%.1fV", tenths / 10f)
        val color = when {
            tenths < 112 || tenths > 152 -> 0xFFFF6B6B.toInt()
            tenths < 118 -> 0xFFFFB74D.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
        binding.voltageCluster.isVisible = true
        if (lastVoltageText != text) {
            lastVoltageText = text
            binding.tvVoltage.text = text
        }
        if (lastVoltageColor != color) {
            lastVoltageColor = color
            binding.tvVoltage.setTextColor(color)
            binding.ivVoltage.setColorFilter(color)
        }
    }

    private fun refreshBtIndicators() {
        val info = SystemUiState.info.value
        val bt = ServiceLocator.bt.state.value
        val btConnected = showBt && (!info.bt.isNullOrBlank() || bt.deviceName.isNotBlank() || bt.a2dpState > 0)
        if (lastBtConnected != btConnected) {
            lastBtConnected = btConnected
            binding.ivBt.isVisible = btConnected
        }
        val batteryText = if (showBtBattery && info.btBattery >= 0) {
            String.format(Locale.US, "%d%%", info.btBattery)
        } else {
            null
        }
        if (lastBtBatteryText != batteryText) {
            lastBtBatteryText = batteryText
            if (batteryText != null) {
                binding.tvBtBattery.isVisible = true
                binding.tvBtBattery.text = batteryText
            } else {
                binding.tvBtBattery.isVisible = false
            }
        }
    }

    private fun audioManager() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private fun currentVolume(): Int {
        val am = audioManager()
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return (am.getStreamVolume(AudioManager.STREAM_MUSIC) * FytSound.MAX_VOLUME + max / 2) / max
    }
}

/** Вычисляет задержку до следующей минутной границы `[1 .. 60_000]` мс (JVM-тестируема). */
internal fun computeNextMinuteDelayMs(nowMs: Long): Long {
    val rem = nowMs % 60_000L
    val normalized = if (rem < 0L) rem + 60_000L else rem
    return 60_000L - normalized
}
