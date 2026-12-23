package com.android.launcher9

import android.content.Context
import android.widget.TextView
import com.android.launcher9.databinding.ActivityLauncherBinding

/**
 * Делегат карточки Bluetooth-аудио (`cardBtAv`): отображение метаданных BT-трека,
 * прогресса с dirty-проверкой секунд и управление воспроизведением.
 */
class BtAudioCardDelegate(
    private val context: Context,
    private val binding: ActivityLauncherBinding,
    private val setTextIfChanged: (TextView, String) -> Unit,
    private val onBackToMusic: () -> Unit,
) {
    private var lastBtCurSec = -1L
    private var lastBtTotalSec = -1L
    private var lastBtPlaying: Boolean? = null

    fun bind() {
        binding.btnBtAvBack.setOnClickListener { onBackToMusic() }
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
    }

    fun render(state: BtController.State, resumed: Boolean = true) {
        val disconnected = state.title.isBlank() && state.deviceName.isBlank() && state.a2dpState <= 0
        val btTitle = when {
            state.title.isNotBlank() -> state.title
            disconnected -> context.getString(R.string.bt_connect_phone)
            else -> context.getString(R.string.dash_placeholder)
        }
        setTextIfChanged(binding.tvBtTitle, btTitle)
        setTextIfChanged(
            binding.tvBtArtist,
            listOf(state.artist, state.album).filter { it.isNotBlank() }.joinToString(" · "),
        )
        setTextIfChanged(binding.tvBtDevice, state.deviceName)
        if (lastBtPlaying != state.playing) {
            lastBtPlaying = state.playing
            binding.btnBtAvPlay.setIconResource(
                if (state.playing) R.drawable.ic_pause else R.drawable.ic_play
            )
        }
        M3ThemeEngine.setPlayButtonMorph(binding.btnBtAvPlay, state.playing)
        M3ThemeEngine.setWavePlaying(binding.btProgress, state.playing && resumed)

        val totalMs = normalizeBtTimeMs(state.durationMs, state.durationSec)
        val rawCurMs = when {
            state.positionMs > 0 -> state.positionMs.toLong()
            state.remainMs > 0 && totalMs > 0 -> (totalMs - state.remainMs).coerceAtLeast(0)
            else -> 0L
        }
        val curMs = if (totalMs > 0) rawCurMs.coerceIn(0L, totalMs) else rawCurMs

        val curSec = curMs.coerceAtLeast(0L) / 1000L
        if (curSec != lastBtCurSec) {
            lastBtCurSec = curSec
            binding.tvBtCur.text = formatMediaDurationMs(curMs)
        }
        val totalSec = totalMs.coerceAtLeast(0L) / 1000L
        if (totalSec != lastBtTotalSec) {
            lastBtTotalSec = totalSec
            binding.tvBtTotal.text = formatMediaDurationMs(totalMs)
        }
        if (binding.btProgress.max != 1000) {
            binding.btProgress.max = 1000
        }
        val targetBtProgress = if (totalMs > 0) {
            (curMs * 1000 / totalMs).toInt().coerceIn(0, 1000)
        } else 0
        if (binding.btProgress.progress != targetBtProgress) {
            binding.btProgress.setProgressCompat(targetBtProgress, state.playing && resumed)
        }
    }

    fun onResume() {
        val playing = ServiceLocator.bt.state.value.playing
        M3ThemeEngine.setWavePlaying(binding.btProgress, playing)
    }

    fun onPause() {
        M3ThemeEngine.cancelMorphAnimators(binding.btnBtAvPlay)
        M3ThemeEngine.setWavePlaying(binding.btProgress, false)
    }

    private fun ensureBtSource() {
        if (ServiceLocator.source.appId() == FytMain.AppId.RADIO) {
            if (!ServiceLocator.radio.isNativeRadio()) {
                ServiceLocator.radio.setPower(false)
            }
            ServiceLocator.source.setAppId(FytMain.AppId.BT_AUDIO)
        }
    }
}
