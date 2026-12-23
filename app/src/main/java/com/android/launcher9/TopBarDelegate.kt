package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.GnssStatus
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Делегат топ-бара и системных индикаторов: часы/сеть слева (как в стоке),
 * статус-иконки (сеть, Wi-Fi, VPN, BT) + дата + пилюля громкости справа (1-в-1 со статус-баром ГУ).
 * Клик по пилюле — mute, по стрелке — штатный оверлей громкости SystemUI (`com.syu.showvoldialog`).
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
        private val SIGNAL_ICONS = intArrayOf(
            R.drawable.ic_signal_0,
            R.drawable.ic_signal_1,
            R.drawable.ic_signal_2,
            R.drawable.ic_signal_3,
            R.drawable.ic_signal_4,
        )
    }

    private var volumeRegistered = false
    private var wifiRegistered = false
    private var phoneListenerRegistered = false
    private var gnssRegistered = false
    private var cellLevel = -1
    private var cellInService = false
    private var cellTypeLabel = ""
    private var gpsUsed = -1
    private var gpsTotal = -1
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

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshNetwork()
        override fun onLost(network: Network) = refreshNetwork()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refreshNetwork()
        private fun refreshNetwork() {
            scope.launch { updateNetworkIndicators() }
        }
    }

    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshVpn()
        override fun onLost(network: Network) = refreshVpn()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refreshVpn()
        private fun refreshVpn() {
            scope.launch { updateNetworkIndicators() }
        }
    }

    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateNetworkIndicators()
        }
    }

    @Suppress("DEPRECATION")
    private val phoneStateListener = object : PhoneStateListener() {
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
            cellLevel = signalStrength?.level?.coerceIn(0, 4) ?: -1
            scope.launch { updateNetworkIndicators() }
        }

        override fun onServiceStateChanged(serviceState: ServiceState?) {
            cellInService = serviceState?.state == ServiceState.STATE_IN_SERVICE
            scope.launch { updateNetworkIndicators() }
        }

        override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
            cellTypeLabel = mapNetworkType(networkType)
            scope.launch { updateNetworkIndicators() }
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

        startClock()
        startNetworkWatch()
        startGpsWatch()
        updateNetworkIndicators()
        updateGpsIndicator()
        observeSound()
        observeSystemUi()
        observeBt()
        updateVolumeText()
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
            context.unregisterReceiver(volumeReceiver)
            volumeRegistered = false
        }
        if (wifiRegistered) {
            context.unregisterReceiver(wifiReceiver)
            wifiRegistered = false
        }
    }

    @Suppress("DEPRECATION")
    fun stop() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            runCatching { cm.unregisterNetworkCallback(networkCallback) }
            runCatching { cm.unregisterNetworkCallback(vpnCallback) }
        }
        if (phoneListenerRegistered) {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            runCatching { tm?.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE) }
            phoneListenerRegistered = false
        }
        if (gnssRegistered) {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            runCatching { lm?.unregisterGnssStatusCallback(gnssCallback) }
            gnssRegistered = false
        }
    }

    fun updateVolumeText() {
        val st = ServiceLocator.sound.state.value
        val icon = if (st.muted) R.drawable.ic_volume_off else R.drawable.ic_volume
        binding.ivVolumeIcon.setImageResource(icon)
        val label = (if (st.volume >= 0) st.volume else currentVolume())
            .coerceIn(0, FytSound.MAX_VOLUME)
        binding.tvVolume.text = String.format(Locale.US, "%d", label)
    }

    private fun openSystemVolumeOverlay() {
        val intent = Intent(ACTION_SHOW_VOL_DIALOG).apply {
            setPackage(SYSTEMUI_PKG)
        }
        runCatching { context.sendBroadcast(intent) }
            .onFailure { Log.w("Launcher9", "showvoldialog failed", it) }
    }

    private fun startClock() {
        scope.launch {
            val ru = Locale.forLanguageTag("ru")
            val time = SimpleDateFormat("HH:mm", Locale.getDefault())
            val date = SimpleDateFormat("EEE dd.MM", ru)
            while (isActive) {
                val now = Date()
                mainBinding.tvClock.text = time.format(now)
                binding.tvDate.text = date.format(now).uppercase(ru)
                delay(1000L - (System.currentTimeMillis() % 1000L))
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startNetworkWatch() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            runCatching { cm.registerDefaultNetworkCallback(networkCallback) }
                .onFailure { Log.w("Launcher9", "network callback failed", it) }
            val vpnRequest = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            runCatching { cm.registerNetworkCallback(vpnRequest, vpnCallback) }
                .onFailure { Log.w("Launcher9", "vpn callback failed", it) }
        }
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        if (tm != null && !phoneListenerRegistered) {
            runCatching {
                cellLevel = tm.signalStrength?.level?.coerceIn(0, 4) ?: -1
                cellInService = tm.serviceState?.state == ServiceState.STATE_IN_SERVICE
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

    private fun startGpsWatch() {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        if (gnssRegistered) return
        runCatching {
            gnssRegistered = lm.registerGnssStatusCallback(gnssCallback, mainHandler)
        }.onFailure { Log.w("Launcher9", "gnss callback failed", it) }
    }

    private fun updateGpsIndicator() {
        val visible = gpsTotal >= 0 || gnssRegistered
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

    @Suppress("DEPRECATION")
    private fun updateNetworkIndicators() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager

        val allCaps = cm?.allNetworks.orEmpty().mapNotNull { runCatching { cm?.getNetworkCapabilities(it) }.getOrNull() }
        val activeCaps = cm?.activeNetwork?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }

        // Wi-Fi: яркая при подключении, приглушённая когда просто включён, скрыта когда выключен.
        val wifiEnabled = runCatching { wm?.isWifiEnabled == true }.getOrDefault(false)
        val wifiConnected = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            allCaps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } ||
            !SystemUiState.info.value.wifi.isNullOrBlank()
        when {
            wifiConnected -> {
                binding.ivWifi.isVisible = true
                binding.ivWifi.alpha = 1.0f
            }
            wifiEnabled -> {
                binding.ivWifi.isVisible = true
                binding.ivWifi.alpha = 0.42f
            }
            else -> {
                binding.ivWifi.isVisible = false
            }
        }

        // VPN: показываем иконку щита, если активна любая сеть с TRANSPORT_VPN.
        val vpnActive = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
            allCaps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
        binding.ivVpn.isVisible = vpnActive

        // Мобильная сеть: уровень сигнала (0..4) + тип (5G / 4G / H+ / H / 3G / E / 2G).
        val simPresent = runCatching {
            val s = tm?.simState ?: TelephonyManager.SIM_STATE_UNKNOWN
            s != TelephonyManager.SIM_STATE_ABSENT && s != TelephonyManager.SIM_STATE_UNKNOWN
        }.getOrDefault(false)
        val cellActive = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ||
            allCaps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
        val showCell = simPresent || cellInService || cellActive || !SystemUiState.info.value.signal.isNullOrBlank()
        if (tm != null && cellTypeLabel.isEmpty()) {
            cellTypeLabel = mapNetworkType(readDataNetworkType(tm))
        }
        val level = cellLevel.coerceIn(0, 4)
        val signalIcon = SIGNAL_ICONS[level]
        val typeText = cellTypeLabel.ifBlank {
            if (cellActive) "4G" else ""
        }

        // Левый rail (tvSignal): синхронизируем иконку уровня и подпись активной сети.
        val sysSignal = SystemUiState.info.value.signal?.takeIf { it.isNotBlank() }
        val railLabel = sysSignal ?: when {
            wifiConnected -> "WiFi"
            cellActive && typeText.isNotEmpty() -> typeText
            activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "LAN"
            cellInService && typeText.isNotEmpty() -> typeText
            else -> context.getString(R.string.dash_placeholder)
        }
        mainBinding.tvSignal.text = railLabel
        val railIcon = if (showCell) signalIcon else R.drawable.ic_signal_0
        val railDrawable = ContextCompat.getDrawable(context, railIcon)?.mutate()
        if (railDrawable != null) {
            val sizePx = 40
            railDrawable.setBounds(0, 0, sizePx, sizePx)
            mainBinding.tvSignal.setCompoundDrawablesRelative(railDrawable, null, null, null)
        }
    }

    @Suppress("DEPRECATION")
    private fun readDataNetworkType(tm: TelephonyManager): Int {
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

    private fun observeSound() {
        scope.launch {
            ServiceLocator.sound.state.collectLatest { updateVolumeText() }
        }
    }

    private fun observeSystemUi() {
        scope.launch {
            SystemUiState.info.collectLatest {
                updateNetworkIndicators()
                refreshBtIndicators()
            }
        }
    }

    private fun observeBt() {
        scope.launch {
            ServiceLocator.bt.state.collectLatest { refreshBtIndicators() }
        }
    }

    private fun refreshBtIndicators() {
        val info = SystemUiState.info.value
        val bt = ServiceLocator.bt.state.value
        val btConnected = !info.bt.isNullOrBlank() || bt.deviceName.isNotBlank() || bt.a2dpState > 0
        binding.ivBt.isVisible = btConnected
        if (info.btBattery >= 0) {
            binding.tvBtBattery.isVisible = true
            binding.tvBtBattery.text = String.format(Locale.US, "%d%%", info.btBattery)
        } else {
            binding.tvBtBattery.isVisible = false
        }
    }

    private fun audioManager() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private fun currentVolume(): Int {
        val am = audioManager()
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return (am.getStreamVolume(AudioManager.STREAM_MUSIC) * FytSound.MAX_VOLUME + max / 2) / max
    }
}
