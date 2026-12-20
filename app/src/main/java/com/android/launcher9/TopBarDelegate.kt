package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
 * статус-иконки + дата + пилюля громкости справа (1-в-1 со статус-баром ГУ).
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
    }

    private var volumeRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshSignal()
        override fun onLost(network: Network) = refreshSignal()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refreshSignal()
        private fun refreshSignal() {
            scope.launch { updateSignalText() }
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
        updateSignalText()
        observeSound()
        observeSystemUi()
        observeBt()
        updateVolumeText()
    }

    fun registerVolumeReceiver() {
        if (volumeRegistered) return
        val filter = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction("com.syu.voldialogshow")
        }
        ContextCompat.registerReceiver(
            context, volumeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        volumeRegistered = true
    }

    fun unregisterVolumeReceiver() {
        if (!volumeRegistered) return
        context.unregisterReceiver(volumeReceiver)
        volumeRegistered = false
    }

    fun stop() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(networkCallback) }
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

    private fun startNetworkWatch() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.registerDefaultNetworkCallback(networkCallback) }
            .onFailure { Log.w("Launcher9", "network callback failed", it) }
    }

    private fun updateSignalText() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        val label = when {
            caps == null -> context.getString(R.string.dash_placeholder)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "4G"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "LAN"
            else -> context.getString(R.string.dash_placeholder)
        }
        if (SystemUiState.info.value.signal.isNullOrBlank()) {
            mainBinding.tvSignal.text = label
        }
        val wifiConnected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        binding.ivWifi.isVisible = wifiConnected || !SystemUiState.info.value.wifi.isNullOrBlank()
    }

    private fun observeSound() {
        scope.launch {
            ServiceLocator.sound.state.collectLatest { updateVolumeText() }
        }
    }

    private fun observeSystemUi() {
        scope.launch {
            SystemUiState.info.collectLatest { info ->
                info.signal?.let { if (it.isNotBlank()) mainBinding.tvSignal.text = it }
                updateSignalText()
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
