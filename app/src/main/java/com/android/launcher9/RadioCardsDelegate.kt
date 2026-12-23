package com.android.launcher9

import android.content.Context
import android.graphics.Bitmap
import android.view.KeyEvent
import android.widget.TextView
import androidx.core.net.toUri
import androidx.core.view.isVisible
import com.android.launcher9.databinding.ActivityLauncherBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Делегат карточек FM-радио (`cardRadio`) и онлайн-радио (`cardRadioOnline`),
 * включая загрузку логотипов станций и обработку SWC-клавиш радио.
 *
 * Жизненный цикл `sqlfmserver` keep-alive (`ServiceLocator.radio.setKeepAlive`)
 * управляется процессом в `App.kt`; здесь выполняется только UI-переключение карточек.
 */
class RadioCardsDelegate(
    private val context: Context,
    private val binding: ActivityLauncherBinding,
    private val scope: CoroutineScope,
    private val setTextIfChanged: (TextView, String) -> Unit,
    private val onPauseMusic: () -> Unit,
    private val onExternalLaunch: () -> Unit,
    private val onShowFmCard: () -> Unit,
    private val onShowOnlineCard: () -> Unit,
) {
    private var globalPalette: M3ColorPalette = M3ThemeEngine.currentWallpaperPalette(context)
    private var currentRadioLogoKey: String? = null
    private var currentOnlineCover: String? = null
    private var radioLogoJob: Job? = null
    private var onlineCoverJob: Job? = null
    private var currentRadioLogoBitmap: Bitmap? = null
    private var currentOnlineCoverBitmap: Bitmap? = null
    private var hasRadioLogo = false
    private var lastRadioPower: Boolean? = null
    private var lastOnlinePlaying: Boolean? = null

    fun bind() {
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
            UiUtils.openPackageOr(context, "com.syu.radio", null, onExternalLaunch)
        }
        binding.btnRadioOnline.setOnClickListener { onShowOnlineCard() }
        binding.btnOnlineToFm.setOnClickListener { onShowFmCard() }
        binding.btnOnlinePrev.setOnClickListener {
            triggerOnlineControl { ServiceLocator.onlineRadio.prev() }
        }
        binding.btnOnlinePlay.setOnClickListener {
            triggerOnlineControl { ServiceLocator.onlineRadio.playPause() }
        }
        binding.btnOnlineNext.setOnClickListener {
            triggerOnlineControl { ServiceLocator.onlineRadio.next() }
        }
        binding.cardRadioOnline.setOnClickListener {
            UiUtils.openPackageOr(context, FytOnlineRadio.PKG, null, onExternalLaunch)
        }
    }

    fun onGlobalPaletteChanged(palette: M3ColorPalette) {
        globalPalette = palette
        M3ThemeEngine.applyRadioAccent(binding, currentRadioLogoBitmap, globalPalette)
        M3ThemeEngine.applyOnlineRadioAccent(binding, currentOnlineCoverBitmap, globalPalette)
    }

    fun onSourceAppIdChanged(appId: Int) {
        when (appId) {
            FytMain.AppId.RADIO -> onShowFmCard()
            FytMain.AppId.ONLINE_RADIO -> onShowOnlineCard()
        }
    }

    fun renderRadio(state: RadioController.State) {
        setTextIfChanged(binding.tvFreq, ServiceLocator.radio.formatFrequency(state.band, state.frequency))
        if (lastRadioPower != state.powerOn) {
            lastRadioPower = state.powerOn
            binding.btnRadioPlay.setIconResource(
                if (state.powerOn) R.drawable.ic_stop else R.drawable.ic_play
            )
            binding.btnRadioPlay.contentDescription =
                context.getString(if (state.powerOn) R.string.stop else R.string.play)
        }
        M3ThemeEngine.setPlayButtonMorph(binding.btnRadioPlay, state.powerOn)
        val station = state.psName.ifBlank { state.rdsText }.ifBlank { state.catalogName }
        setTextIfChanged(binding.tvRadioPs, station)
        binding.tvRadioPs.isVisible = !hasRadioLogo && station.isNotBlank()
        val logoKey = "${state.frequency ?: -1}:${state.logoPath.orEmpty()}"
        if (logoKey != currentRadioLogoKey) {
            currentRadioLogoKey = logoKey
            updateRadioLogo(state.frequency, state.logoPath)
        }
    }

    fun renderOnlineRadio(state: OnlineRadioController.State) {
        val title = state.title.ifBlank { context.getString(R.string.online_idle) }
        val sub = listOf(state.author, state.message)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" · ")
        setTextIfChanged(binding.tvOnlineTitle, title)
        setTextIfChanged(binding.tvOnlineMessage, sub)
        binding.tvOnlineMessage.isVisible = sub.isNotBlank()
        if (lastOnlinePlaying != state.playing) {
            lastOnlinePlaying = state.playing
            binding.btnOnlinePlay.setIconResource(
                if (state.playing) R.drawable.ic_pause else R.drawable.ic_play
            )
        }
        M3ThemeEngine.setPlayButtonMorph(binding.btnOnlinePlay, state.playing)
        if (state.cover != currentOnlineCover) {
            currentOnlineCover = state.cover
            updateOnlineCover(state.cover)
        }
    }

    fun handleSwcKey(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val isMediaKey = keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            keyCode == KeyEvent.KEYCODE_MEDIA_NEXT ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS
        if (!isMediaKey) return false
        val appId = ServiceLocator.source.appId()
        val handleFm = appId == FytMain.AppId.RADIO
        val handleOnline = !handleFm && appId == FytMain.AppId.ONLINE_RADIO
        if (!handleFm && !handleOnline) return false

        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (handleFm) {
                when (keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> toggleRadioSource()
                    KeyEvent.KEYCODE_MEDIA_NEXT -> ServiceLocator.radio.next()
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> ServiceLocator.radio.prev()
                }
            } else {
                when (keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> ServiceLocator.onlineRadio.playPause()
                    KeyEvent.KEYCODE_MEDIA_NEXT -> ServiceLocator.onlineRadio.next()
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> ServiceLocator.onlineRadio.prev()
                }
            }
        }
        return true
    }

    fun onPause() {
        M3ThemeEngine.cancelMorphAnimators(binding.btnRadioPlay, binding.btnOnlinePlay)
    }

    fun destroy() {
        radioLogoJob?.cancel()
        onlineCoverJob?.cancel()
    }

    private fun updateRadioLogo(freq: Int?, cachedPath: String?) {
        radioLogoJob?.cancel()
        if (freq == null || freq <= 0 || freq == 0x10000) {
            currentRadioLogoBitmap = null
            hasRadioLogo = false
            binding.radioArt.setImageResource(R.drawable.ic_f_radio_album)
            binding.tvRadioPs.isVisible = binding.tvRadioPs.text.isNotBlank()
            M3ThemeEngine.applyRadioAccent(binding, null, globalPalette)
            return
        }
        radioLogoJob = scope.launch {
            val result = RadioLogoRepository.loadForStation(context, freq, cachedPath, targetPx = 220)
            ServiceLocator.radio.updateStationMeta(freq, result.resolvedPath, result.stationName)
            currentRadioLogoBitmap = result.bitmap
            hasRadioLogo = result.bitmap != null
            if (result.bitmap != null) {
                binding.radioArt.setImageBitmap(result.bitmap)
                binding.tvRadioPs.isVisible = false
            } else {
                binding.radioArt.setImageResource(R.drawable.ic_f_radio_album)
                binding.tvRadioPs.isVisible = binding.tvRadioPs.text.isNotBlank()
            }
            M3ThemeEngine.applyRadioAccent(binding, result.bitmap, globalPalette)
        }
    }

    private fun updateOnlineCover(cover: String?) {
        onlineCoverJob?.cancel()
        if (cover.isNullOrBlank()) {
            currentOnlineCoverBitmap = null
            binding.ivOnlineArt.setImageResource(R.drawable.ic_f_radio_album)
            M3ThemeEngine.applyOnlineRadioAccent(binding, null, globalPalette)
            return
        }
        onlineCoverJob = scope.launch {
            val bitmap = when {
                cover.startsWith("http") -> ArtworkLoader.loadUrl(cover)
                cover.startsWith("content://") -> ArtworkLoader.loadUri(context, cover.toUri())
                else -> ArtworkLoader.loadFile(cover)
            }
            if (currentOnlineCover != cover) return@launch
            currentOnlineCoverBitmap = bitmap
            if (bitmap != null) binding.ivOnlineArt.setImageBitmap(bitmap)
            else binding.ivOnlineArt.setImageResource(R.drawable.ic_f_radio_album)
            M3ThemeEngine.applyOnlineRadioAccent(binding, bitmap, globalPalette)
        }
    }

    private fun triggerOnlineControl(action: () -> Boolean) {
        ensureOnlineRadioSource()
        if (!action()) {
            UiUtils.toast(context, "Запуск Онлайн-радио…")
            UiUtils.openPackageOr(context, FytOnlineRadio.PKG, null, onExternalLaunch)
        }
    }

    private fun ensureRadioSource() {
        ServiceLocator.radio.setKeepAlive(true)
        if (ServiceLocator.source.appId() != FytMain.AppId.RADIO) {
            onPauseMusic()
            ServiceLocator.source.setAppId(FytMain.AppId.RADIO)
            if (!ServiceLocator.radio.isNativeRadio()) {
                ServiceLocator.radio.setPower(true)
            }
        }
    }

    private fun toggleRadioSource() {
        if (ServiceLocator.source.appId() != FytMain.AppId.RADIO) {
            ensureRadioSource()
        } else {
            if (!ServiceLocator.radio.isNativeRadio()) {
                ServiceLocator.radio.setPower(false)
            }
            ServiceLocator.radio.setKeepAlive(false)
            // На sqlfmserver (`radio_type=4`) только сброс APP_ID -> 0 вызывает sqlfm powerDown.
            ServiceLocator.source.setAppId(FytMain.AppId.NONE)
            ServiceLocator.radio.markPower(false)
        }
    }

    private fun ensureOnlineRadioSource() {
        val cur = ServiceLocator.source.appId()
        if (cur == FytMain.AppId.RADIO && !ServiceLocator.radio.isNativeRadio()) {
            ServiceLocator.radio.setPower(false)
        }
        if (cur != FytMain.AppId.ONLINE_RADIO) {
            ServiceLocator.source.setAppId(FytMain.AppId.ONLINE_RADIO)
        }
    }
}
