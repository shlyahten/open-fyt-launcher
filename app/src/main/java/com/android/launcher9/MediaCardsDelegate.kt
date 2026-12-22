package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import com.android.launcher9.databinding.ActivityLauncherBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Делегат карточек источников: музыка (`cardMusic`), BT-аудио (`cardBtAv`),
 * FM/AM-радио (`cardRadio`), онлайн-радио (`cardRadioOnline`) и SWC-клавиши радио.
 */
class MediaCardsDelegate(
    private val context: Context,
    private val binding: ActivityLauncherBinding,
    private val scope: CoroutineScope,
    private val onExternalLaunch: () -> Unit,
) {
    companion object {
        private const val PREFS_MEDIA = "launcher9_media"
        private const val KEY_PREFERRED_PLAYER = "preferred_player"
        private const val ACTION_POWERAMP_TRACK = "com.maxmpz.audioplayer.TRACK_CHANGED"
        private const val ACTION_POWERAMP_STATUS = "com.maxmpz.audioplayer.STATUS_CHANGED"
        private val MUSIC_PLAYERS = listOf(
            "ru.yandex.music",
            "com.spotify.music",
            "com.maxmpz.audioplayer",
            "com.maxmpz.audioplayerpro",
            "com.syu.music",
        )
    }

    private data class PlayerChoice(
        val pkg: String?,
        val title: String,
        val subtitle: String,
        val icon: Drawable?,
    )

    private var topLeftMusic = true
    private var radioOnlineMode = false
    private var lastObservedAppId = -1

    private var currentArtKey: String? = null
    private var currentRadioLogoKey: String? = null
    private var currentOnlineCover: String? = null
    private var artJob: Job? = null
    private var progressTickerJob: Job? = null
    private var radioLogoJob: Job? = null
    private var onlineCoverJob: Job? = null
    private var wakeBrowser: MediaBrowser? = null
    private var wakeJob: Job? = null
    private var powerampRegistered = false
    private var globalPalette: M3ColorPalette = M3ThemeEngine.currentWallpaperPalette(context)
    private var currentAlbumArtBitmap: Bitmap? = null
    private var currentRadioLogoBitmap: Bitmap? = null
    private var currentOnlineCoverBitmap: Bitmap? = null
    private var hasRadioLogo = false
    private var lastCurSec = -1L
    private var lastTotalSec = -1L
    private var isScrubbing = false
    private var scrubTargetMs = 0L

    fun onGlobalPaletteChanged(palette: M3ColorPalette) {
        globalPalette = palette
        M3ThemeEngine.applyMusicAccent(binding, currentAlbumArtBitmap, globalPalette)
        M3ThemeEngine.applyRadioAccent(binding, currentRadioLogoBitmap, globalPalette)
        M3ThemeEngine.applyOnlineRadioAccent(binding, currentOnlineCoverBitmap, globalPalette)
    }

    private fun setTextIfChanged(view: TextView, text: String) {
        val changed = view.text?.toString() != text
        if (changed) {
            view.text = text
        }
        if (changed || !view.isSelected) {
            updateMarqueeSelection(view)
        }
    }

    private fun updateMarqueeSelection(view: TextView) {
        if (view.ellipsize != android.text.TextUtils.TruncateAt.MARQUEE) return
        val avail = view.width - view.paddingStart - view.paddingEnd
        if (avail <= 0) {
            view.post { updateMarqueeSelection(view) }
            return
        }
        val shouldScroll = view.paint.measureText(view.text?.toString().orEmpty()) > avail
        if (view.isSelected != shouldScroll) {
            view.isSelected = shouldScroll
        }
    }

    fun refreshMarqueeSelection() {
        marqueeViews().forEach { updateMarqueeSelection(it) }
    }

    private val powerampReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val cur = MediaState.info.value
            when (action) {
                ACTION_POWERAMP_TRACK -> {
                    val title = intent.getStringExtra("track").orEmpty()
                    if (title.isBlank()) return
                    val artist = intent.getStringExtra("artist").orEmpty()
                    val durSec = intent.getIntExtra("dur", 0)
                    val paused = if (intent.hasExtra("paused")) {
                        intent.getBooleanExtra("paused", !cur.playing)
                    } else !cur.playing
                    MediaState.update(
                        cur.copy(
                            title = title,
                            artist = artist,
                            durationMs = if (durSec > 0) durSec * 1000L else cur.durationMs,
                            playing = !paused,
                            sourcePackage = "com.maxmpz.audioplayer",
                            positionUpdatedElapsedMs = SystemClock.elapsedRealtime(),
                            playbackSpeed = 1f,
                        )
                    )
                }
                ACTION_POWERAMP_STATUS -> {
                    if (!intent.hasExtra("paused")) return
                    val paused = intent.getBooleanExtra("paused", !cur.playing)
                    MediaState.update(
                        cur.copy(playing = !paused, sourcePackage = "com.maxmpz.audioplayer")
                    )
                }
            }
        }
    }

    fun marqueeViews(): List<TextView> = listOf(
        binding.tvTrack, binding.tvArtist,
        binding.tvBtTitle, binding.tvBtArtist,
        binding.tvOnlineTitle, binding.tvOnlineMessage,
    )

    fun bind() {
        binding.cardMusic.clipToOutline = false
        val cardRadius = context.resources.getDimension(R.dimen.corner_card)
        binding.ivAlbum.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cardRadius)
            }
        }
        binding.ivAlbum.clipToOutline = true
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
        binding.musicProgress.setOnTouchListener { v, event ->
            handleProgressTouch(v, event)
        }
        binding.cardMusic.setOnClickListener { openActiveMusicApp() }

        binding.btnBt.setOnClickListener { showBtAvCard() }
        binding.btnCloud.setOnClickListener { showMusicPlayerPicker() }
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
        binding.btnRadioOnline.setOnClickListener { showRadioOnlineCard() }
        binding.btnOnlineToFm.setOnClickListener { showRadioFmCard() }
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

        observeMedia()
        observeRadio()
        observeOnlineRadio()
        observeBt()
        observeSource()
    }

    fun registerPowerampReceiver() {
        if (powerampRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_POWERAMP_TRACK)
            addAction(ACTION_POWERAMP_STATUS)
        }
        ContextCompat.registerReceiver(
            context,
            powerampReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        powerampRegistered = true
    }

    fun unregisterPowerampReceiver() {
        if (!powerampRegistered) return
        context.unregisterReceiver(powerampReceiver)
        powerampRegistered = false
    }

    fun destroy() {
        artJob?.cancel()
        progressTickerJob?.cancel()
        radioLogoJob?.cancel()
        onlineCoverJob?.cancel()
        cancelWakeBrowser()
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

    private fun showMusicCard() {
        topLeftMusic = true
        refreshCardVisibility()
    }

    private fun showBtAvCard() {
        topLeftMusic = false
        refreshCardVisibility()
    }

    private fun showRadioFmCard() {
        radioOnlineMode = false
        refreshCardVisibility()
    }

    private fun showRadioOnlineCard() {
        radioOnlineMode = true
        refreshCardVisibility()
    }

    private fun refreshCardVisibility() {
        binding.cardMusic.isVisible = topLeftMusic
        binding.cardBtAv.isVisible = !topLeftMusic
        binding.cardRadio.isVisible = !radioOnlineMode
        binding.cardRadioOnline.isVisible = radioOnlineMode
    }

    private fun observeMedia() {
        scope.launch {
            MediaState.info.collectLatest { info ->
                if (info.title.isBlank() && info.artist.isBlank()) {
                    setTextIfChanged(binding.tvTrack, context.getString(R.string.placeholder_track))
                    setTextIfChanged(binding.tvArtist, context.getString(R.string.placeholder_artist))
                } else {
                    setTextIfChanged(binding.tvTrack, info.title.ifBlank { context.getString(R.string.dash_placeholder) })
                    setTextIfChanged(binding.tvArtist, info.artist)
                }
                binding.btnPlay.setIconResource(
                    if (info.playing) R.drawable.ic_pause else R.drawable.ic_play
                )
                if (info.playing && info.sourcePackage != null && info.sourcePackage in MUSIC_PLAYERS) {
                    if (preferredPlayer() != info.sourcePackage) {
                        savePreferredPlayer(info.sourcePackage)
                        SystemProps.set("persist.launcher.music.pkg", info.sourcePackage)
                    }
                }
                M3ThemeEngine.setPlayButtonMorph(binding.btnPlay, info.playing)
                M3ThemeEngine.setWavePlaying(binding.musicProgress, info.playing)
                renderMediaProgress(info)
                progressTickerJob?.cancel()
                if (info.playing) {
                    progressTickerJob = scope.launch {
                        while (isActive) {
                            delay(500)
                            renderMediaProgress(MediaState.info.value)
                        }
                    }
                }
                val artKey = "${info.albumArtPath.orEmpty()}|${info.albumArtKey.orEmpty()}|${info.title}|${info.artist}"
                if (artKey != currentArtKey) {
                    currentArtKey = artKey
                    updateAlbumArt(info, artKey)
                }
            }
        }
    }

    private fun renderMediaProgress(info: MediaState.Info) {
        if (isScrubbing) return
        val pos = effectivePositionMs(
            basePositionMs = info.positionMs,
            durationMs = info.durationMs,
            playing = info.playing,
            speed = info.playbackSpeed,
            updatedElapsedMs = info.positionUpdatedElapsedMs,
            nowElapsedMs = SystemClock.elapsedRealtime(),
        )
        val curSec = pos.coerceAtLeast(0L) / 1000L
        if (curSec != lastCurSec) {
            lastCurSec = curSec
            binding.tvPlayCur.text = formatMediaDurationMs(pos)
        }
        val totalSec = info.durationMs.coerceAtLeast(0L) / 1000L
        if (totalSec != lastTotalSec) {
            lastTotalSec = totalSec
            binding.tvPlayTotal.text = formatMediaDurationMs(info.durationMs)
        }
        if (binding.musicProgress.max != 1000) {
            binding.musicProgress.max = 1000
        }
        val targetProgress = if (info.durationMs > 0L) {
            (pos * 1000L / info.durationMs).toInt().coerceIn(0, 1000)
        } else 0
        if (binding.musicProgress.progress != targetProgress) {
            binding.musicProgress.setProgressCompat(targetProgress, false)
        }
    }

    private fun handleProgressTouch(v: View, event: android.view.MotionEvent): Boolean {
        val info = MediaState.info.value
        if (info.durationMs <= 0L) return false
        val usableWidth = (v.width - v.paddingLeft - v.paddingRight).coerceAtLeast(1)
        val fraction = ((event.x - v.paddingLeft) / usableWidth).coerceIn(0f, 1f)
        val targetMs = (fraction * info.durationMs).toLong().coerceIn(0L, info.durationMs)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                isScrubbing = true
                v.parent?.requestDisallowInterceptTouchEvent(true)
                applyScrubPreview(targetMs, fraction)
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!isScrubbing) return false
                applyScrubPreview(targetMs, fraction)
                return true
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (!isScrubbing) return false
                isScrubbing = false
                v.parent?.requestDisallowInterceptTouchEvent(false)
                applyScrubPreview(targetMs, fraction)
                seekToMediaPosition(targetMs)
                MediaState.update(
                    info.copy(
                        positionMs = targetMs,
                        positionUpdatedElapsedMs = SystemClock.elapsedRealtime(),
                    )
                )
                return true
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                if (!isScrubbing) return false
                isScrubbing = false
                v.parent?.requestDisallowInterceptTouchEvent(false)
                renderMediaProgress(MediaState.info.value)
                return true
            }
        }
        return false
    }

    private fun applyScrubPreview(targetMs: Long, fraction: Float) {
        scrubTargetMs = targetMs
        val targetProgress = (fraction * 1000f).toInt().coerceIn(0, 1000)
        if (binding.musicProgress.progress != targetProgress) {
            binding.musicProgress.setProgressCompat(targetProgress, false)
        }
        val sec = targetMs / 1000L
        if (sec != lastCurSec) {
            lastCurSec = sec
            binding.tvPlayCur.text = formatMediaDurationMs(targetMs)
        }
    }

    private fun seekToMediaPosition(posMs: Long) {
        val controllers = LauncherNotificationListener.activeControllers(context)
        val currentPkg = MediaState.info.value.sourcePackage
        val target = currentPkg?.let { pkg -> controllers.firstOrNull { it.packageName == pkg } }
            ?: controllers.firstOrNull { it.packageName in LauncherNotificationListener.MUSIC_PACKAGES }
            ?: controllers.firstOrNull()
        if (target != null) {
            runCatching { target.transportControls.seekTo(posMs) }
        }
    }

    private fun updateAlbumArt(info: MediaState.Info, expectedKey: String) {
        artJob?.cancel()
        val fallback = info.albumArtKey?.let { ArtworkLoader.peek(it) }
        if (fallback != null) {
            applyAlbumBitmap(fallback)
        }
        artJob = scope.launch {
            val fromPath = when {
                info.albumArtPath.isNullOrBlank() -> null
                info.albumArtPath.startsWith("http") -> ArtworkLoader.loadUrl(info.albumArtPath)
                info.albumArtPath.startsWith("content://") ->
                    ArtworkLoader.loadUri(context, info.albumArtPath.toUri())
                else -> ArtworkLoader.loadFile(info.albumArtPath)
            }
            if (currentArtKey != expectedKey) return@launch
            if (fromPath != null && ArtworkLoader.isBetterOrEqual(fromPath, fallback)) {
                applyAlbumBitmap(fromPath)
                return@launch
            }
            if (ArtworkLoader.hasLowResArt(fallback) && info.title.isNotBlank() && info.artist.isNotBlank()) {
                val hqUrl = ArtworkLoader.lookupHighResUrl(info.artist, info.title)
                val hqBitmap = ArtworkLoader.loadUrl(hqUrl)
                if (currentArtKey != expectedKey) return@launch
                if (hqBitmap != null && ArtworkLoader.isBetterOrEqual(hqBitmap, fallback)) {
                    applyAlbumBitmap(hqBitmap)
                    return@launch
                }
            }
            if (fallback == null) {
                applyAlbumBitmap(null)
            }
        }
    }

    private fun applyAlbumBitmap(bitmap: Bitmap?) {
        currentAlbumArtBitmap = bitmap
        if (bitmap != null) {
            binding.ivAlbum.setImageBitmap(bitmap)
        } else {
            binding.ivAlbum.setImageResource(R.drawable.ic_album_cover)
        }
        binding.ivAlbum.isVisible = true
        M3ThemeEngine.applyMusicAccent(binding, bitmap, globalPalette)
    }

    private fun observeRadio() {
        scope.launch {
            ServiceLocator.radio.state.collectLatest { state ->
                setTextIfChanged(binding.tvFreq, ServiceLocator.radio.formatFrequency(state.band, state.frequency))
                binding.btnRadioPlay.setIconResource(
                    if (state.powerOn) R.drawable.ic_stop else R.drawable.ic_play
                )
                M3ThemeEngine.setPlayButtonMorph(binding.btnRadioPlay, state.powerOn)
                binding.btnRadioPlay.contentDescription =
                    context.getString(if (state.powerOn) R.string.stop else R.string.play)
                val station = state.psName.ifBlank { state.rdsText }.ifBlank { state.catalogName }
                setTextIfChanged(binding.tvRadioPs, station)
                binding.tvRadioPs.isVisible = !hasRadioLogo && station.isNotBlank()
                val logoKey = "${state.frequency ?: -1}:${state.logoPath.orEmpty()}"
                if (logoKey != currentRadioLogoKey) {
                    currentRadioLogoKey = logoKey
                    updateRadioLogo(state.frequency, state.logoPath)
                }
            }
        }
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

    private fun observeOnlineRadio() {
        scope.launch {
            ServiceLocator.onlineRadio.state.collectLatest { state ->
                val title = state.title.ifBlank { context.getString(R.string.online_idle) }
                val sub = listOf(state.author, state.message)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" · ")
                setTextIfChanged(binding.tvOnlineTitle, title)
                setTextIfChanged(binding.tvOnlineMessage, sub)
                binding.tvOnlineMessage.isVisible = sub.isNotBlank()
                binding.btnOnlinePlay.setIconResource(
                    if (state.playing) R.drawable.ic_pause else R.drawable.ic_play
                )
                M3ThemeEngine.setPlayButtonMorph(binding.btnOnlinePlay, state.playing)
                if (state.cover != currentOnlineCover) {
                    currentOnlineCover = state.cover
                    updateOnlineCover(state.cover)
                }
            }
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

    private fun observeSource() {
        scope.launch {
            ServiceLocator.source.state.collectLatest { st ->
                val prev = lastObservedAppId
                lastObservedAppId = st.appId
                when {
                    st.appId == FytMain.AppId.RADIO -> {
                        ServiceLocator.radio.setKeepAlive(true)
                        if (prev != FytMain.AppId.RADIO) ServiceLocator.radio.markPower(true)
                        showRadioFmCard()
                    }
                    st.appId == FytMain.AppId.ONLINE_RADIO -> {
                        ServiceLocator.radio.setKeepAlive(false)
                        ServiceLocator.radio.markPower(false)
                        showRadioOnlineCard()
                    }
                    st.appId >= 0 -> {
                        ServiceLocator.radio.setKeepAlive(false)
                        ServiceLocator.radio.markPower(false)
                    }
                }
            }
        }
    }

    private fun observeBt() {
        scope.launch {
            ServiceLocator.bt.state.collectLatest { state ->
                val disconnected = state.title.isBlank() && state.deviceName.isBlank() && state.a2dpState <= 0
                val btTitle = when {
                    state.title.isNotBlank() -> state.title
                    disconnected -> context.getString(R.string.bt_connect_phone)
                    else -> context.getString(R.string.dash_placeholder)
                }
                setTextIfChanged(binding.tvBtTitle, btTitle)
                setTextIfChanged(
                    binding.tvBtArtist,
                    listOf(state.artist, state.album).filter { it.isNotBlank() }.joinToString(" · ")
                )
                setTextIfChanged(binding.tvBtDevice, state.deviceName)
                binding.btnBtAvPlay.setIconResource(
                    if (state.playing) R.drawable.ic_pause else R.drawable.ic_play
                )
                M3ThemeEngine.setPlayButtonMorph(binding.btnBtAvPlay, state.playing)
                M3ThemeEngine.setWavePlaying(binding.btProgress, state.playing)
                val totalMs = normalizeBtTimeMs(state.durationMs, state.durationSec)
                val rawCurMs = when {
                    state.positionMs > 0 -> state.positionMs.toLong()
                    state.remainMs > 0 && totalMs > 0 -> (totalMs - state.remainMs).coerceAtLeast(0)
                    else -> 0L
                }
                val curMs = if (totalMs > 0) rawCurMs.coerceIn(0L, totalMs) else rawCurMs
                binding.tvBtCur.text = formatMediaDurationMs(curMs)
                binding.tvBtTotal.text = formatMediaDurationMs(totalMs)
                if (binding.btProgress.max != 1000) {
                    binding.btProgress.max = 1000
                }
                val targetBtProgress = if (totalMs > 0) {
                    (curMs * 1000 / totalMs).toInt().coerceIn(0, 1000)
                } else 0
                binding.btProgress.setProgressCompat(targetBtProgress, state.playing)
            }
        }
    }

    private fun triggerOnlineControl(action: () -> Boolean) {
        ensureOnlineRadioSource()
        if (!action()) {
            UiUtils.toast(context, "Запуск Онлайн-радио…")
            UiUtils.openPackageOr(context, FytOnlineRadio.PKG, null, onExternalLaunch)
        }
    }

    private fun preferredPlayer(): String? =
        context.getSharedPreferences(PREFS_MEDIA, Context.MODE_PRIVATE)
            .getString(KEY_PREFERRED_PLAYER, null)
            ?.takeIf { it.isNotBlank() }
            ?: SystemProps.get("persist.launcher.music.pkg").takeIf { it.isNotBlank() }

    private fun savePreferredPlayer(pkg: String) {
        context.getSharedPreferences(PREFS_MEDIA, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_PLAYER, pkg)
            .apply()
    }

    private fun showMusicPlayerPicker() {
        val pm = context.packageManager
        val activePkg = MediaState.info.value.sourcePackage
        val savedPkg = preferredPlayer()
        val known = listOf(
            "ru.yandex.music" to Pair(context.getString(R.string.player_yandex_music), R.drawable.ic_music),
            "com.spotify.music" to Pair(context.getString(R.string.player_spotify), R.drawable.ic_spotify),
            "com.maxmpz.audioplayer" to Pair(context.getString(R.string.player_poweramp), R.drawable.ic_music),
            "com.maxmpz.audioplayerpro" to Pair(context.getString(R.string.player_poweramp), R.drawable.ic_music),
            "com.syu.music" to Pair(context.getString(R.string.player_stock), R.drawable.ic_album_cover),
        )
        val options = mutableListOf<PlayerChoice>()
        for ((pkg, meta) in known) {
            pm.getLaunchIntentForPackage(pkg) ?: continue
            val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                ?: ContextCompat.getDrawable(context, meta.second)
            val sub = when (pkg) {
                activePkg -> "Сейчас играет"
                savedPkg -> "Выбран по умолчанию"
                else -> pkg
            }
            options += PlayerChoice(pkg, meta.first, sub, icon)
        }
        options += PlayerChoice(
            pkg = null,
            title = context.getString(R.string.music_other_player),
            subtitle = "Выбрать из установленных приложений",
            icon = ContextCompat.getDrawable(context, R.drawable.ic_apps),
        )
        val adapter = object : ArrayAdapter<PlayerChoice>(context, android.R.layout.select_dialog_item, options) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: LayoutInflater.from(context)
                    .inflate(R.layout.item_player_choice, parent, false)
                val item = options[position]
                row.findViewById<ImageView>(R.id.ivPlayerIcon).setImageDrawable(item.icon)
                row.findViewById<TextView>(R.id.tvPlayerName).text = item.title
                row.findViewById<TextView>(R.id.tvPlayerSub).text = item.subtitle
                return row
            }
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.music_choose_player)
            .setAdapter(adapter) { _, which ->
                val choice = options[which]
                if (choice.pkg != null) {
                    switchPlayerInWidget(choice.pkg)
                } else {
                    UiUtils.showAppPicker(context, context.getString(R.string.music_choose_player)) { pkg ->
                        switchPlayerInWidget(pkg)
                    }
                }
            }
            .create()
        UiUtils.showDialogSafely(dialog)
    }

    private fun switchPlayerInWidget(pkg: String) {
        savePreferredPlayer(pkg)
        SystemProps.set("persist.launcher.music.pkg", pkg)
        ensureMediaSource()

        val controllers = LauncherNotificationListener.activeControllers(context)
        for (c in controllers) {
            if (c.packageName != pkg &&
                c.packageName in LauncherNotificationListener.MUSIC_PACKAGES &&
                LauncherNotificationListener.isPlayingState(c.playbackState?.state)
            ) {
                runCatching { c.transportControls.pause() }
            }
        }

        val target = controllers.firstOrNull { it.packageName == pkg }
        if (target != null) {
            runCatching { target.transportControls.play() }
            LauncherNotificationListener.applyControllerMetadata(context, target)
            if (target.metadata == null) {
                MediaState.updateSourcePackage(pkg)
            }
            UiUtils.toast(context, "Источник: ${appLabel(pkg)}")
            return
        }

        MediaState.updateSourcePackage(pkg)
        wakePlayer(pkg, openIfUnavailable = true)
    }

    private fun cancelWakeBrowser() {
        wakeJob?.cancel()
        wakeJob = null
        wakeBrowser?.let { runCatching { it.disconnect() } }
        wakeBrowser = null
    }

    /**
     * Пробуждает холодный плеер после перезагрузки: сначала через штатный `MediaBrowserService`
     * (`transportControls.play()`, без открытия UI поверх экрана), затем fallback на `MEDIA_BUTTON`
     * / Poweramp API и при отсутствии обоих — запуск Activity.
     */
    private fun wakePlayer(pkg: String, openIfUnavailable: Boolean) {
        cancelWakeBrowser()
        savePreferredPlayer(pkg)
        SystemProps.set("persist.launcher.music.pkg", pkg)

        val browserService = resolveMediaBrowserService(pkg)
        if (browserService != null) {
            UiUtils.toast(context, "Запуск ${appLabel(pkg)}…")
            var handled = false
            val browser = MediaBrowser(
                context,
                browserService,
                object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        if (handled) return
                        handled = true
                        wakeJob?.cancel()
                        val current = wakeBrowser ?: return
                        runCatching {
                            val controller = MediaController(context, current.sessionToken)
                            controller.transportControls.play()
                        }.onFailure {
                            sendLegacyWakeFallback(pkg, openIfUnavailable)
                        }
                        wakeJob = scope.launch {
                            delay(2_500L)
                            cancelWakeBrowser()
                        }
                    }

                    override fun onConnectionFailed() {
                        if (handled) return
                        handled = true
                        cancelWakeBrowser()
                        sendLegacyWakeFallback(pkg, openIfUnavailable)
                    }

                    override fun onConnectionSuspended() {
                        if (handled) return
                        handled = true
                        cancelWakeBrowser()
                    }
                },
                null,
            )
            wakeBrowser = browser
            val started = runCatching {
                browser.connect()
                true
            }.getOrDefault(false)
            if (started) {
                wakeJob = scope.launch {
                    delay(4_000L)
                    if (!handled) {
                        handled = true
                        cancelWakeBrowser()
                        sendLegacyWakeFallback(pkg, openIfUnavailable)
                    }
                }
                return
            }
            cancelWakeBrowser()
        }

        val woke = sendLegacyWakeFallback(pkg, openIfUnavailable)
        if (woke) {
            UiUtils.toast(context, "Запуск ${appLabel(pkg)}…")
        }
    }

    private fun resolveMediaBrowserService(pkg: String): ComponentName? {
        val probe = Intent("android.media.browse.MediaBrowserService").setPackage(pkg)
        val services = runCatching { context.packageManager.queryIntentServices(probe, 0) }
            .getOrDefault(emptyList())
        val info = services.firstOrNull()?.serviceInfo ?: return null
        return ComponentName(info.packageName, info.name)
    }

    private fun sendLegacyWakeFallback(pkg: String, openIfUnavailable: Boolean): Boolean {
        val woke = dispatchMediaButtonToPackage(pkg, KeyEvent.KEYCODE_MEDIA_PLAY)
        val isPoweramp = pkg.startsWith("com.maxmpz.audioplayer")
        if (isPoweramp) {
            runCatching {
                context.sendBroadcast(
                    Intent("com.maxmpz.audioplayer.API_COMMAND")
                        .setPackage(pkg)
                        .putExtra("cmd", 1)
                )
            }
        }
        if (!woke && !isPoweramp && openIfUnavailable) {
            UiUtils.openPackageOr(context, pkg, null, onExternalLaunch)
            return true
        }
        return woke || isPoweramp
    }

    private fun appLabel(pkg: String): String = runCatching {
        val ai = context.packageManager.getApplicationInfo(pkg, 0)
        context.packageManager.getApplicationLabel(ai).toString()
    }.getOrDefault(pkg)

    private fun dispatchMediaButtonToPackage(pkg: String, keyCode: Int): Boolean {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg)
        val receivers = pm.queryBroadcastReceivers(probe, 0)
        if (receivers.isEmpty()) return false
        for (ri in receivers) {
            val component = ComponentName(pkg, ri.activityInfo.name)
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val mediaIntent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                    setComponent(component)
                    putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, keyCode))
                }
                runCatching { context.sendBroadcast(mediaIntent) }
            }
        }
        return true
    }

    private fun openMusicPlayer() {
        val candidates = listOfNotNull(preferredPlayer()) + MUSIC_PLAYERS
        for (pkg in candidates.distinct()) {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: continue
            ensureMediaSource()
            onExternalLaunch()
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            return
        }
        UiUtils.toast(context, "Не найдено приложение плеера")
    }

    private fun openActiveMusicApp() {
        val pkg = MediaState.info.value.sourcePackage ?: preferredPlayer()
        if (!pkg.isNullOrBlank() && context.packageManager.getLaunchIntentForPackage(pkg) != null) {
            ensureMediaSource()
            UiUtils.openPackageOr(context, pkg, null, onExternalLaunch)
        } else {
            openMusicPlayer()
        }
    }

    private fun ensureRadioSource() {
        ServiceLocator.radio.setKeepAlive(true)
        if (ServiceLocator.source.appId() != FytMain.AppId.RADIO) {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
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

    private fun ensureMediaSource() {
        if (ServiceLocator.source.appId() == FytMain.AppId.RADIO) {
            if (!ServiceLocator.radio.isNativeRadio()) {
                ServiceLocator.radio.setPower(false)
            }
            ServiceLocator.source.setAppId(FytMain.AppId.MEDIA_USB1)
        }
    }

    private fun ensureBtSource() {
        if (ServiceLocator.source.appId() == FytMain.AppId.RADIO) {
            if (!ServiceLocator.radio.isNativeRadio()) {
                ServiceLocator.radio.setPower(false)
            }
            ServiceLocator.source.setAppId(FytMain.AppId.BT_AUDIO)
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

    private fun sendMediaKey(keyCode: Int) {
        val controllers = LauncherNotificationListener.activeControllers(context)
        val musicControllers = controllers.filter { it.packageName in LauncherNotificationListener.MUSIC_PACKAGES }

        if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            pauseOtherMusicControllers(musicControllers, exceptPkg = null)
            return
        }

        val statePkg = MediaState.info.value.sourcePackage
        val prefPkg = preferredPlayer()
        val selectedPkg = selectTargetMusicControllerPkg(
            sessions = musicControllers.map {
                it.packageName to LauncherNotificationListener.isPlayingState(it.playbackState?.state)
            },
            sourcePkg = statePkg,
            preferredPkg = prefPkg,
        )
        val target = selectedPkg?.let { pkg -> musicControllers.firstOrNull { it.packageName == pkg } }

        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (target != null) {
                val targetPlaying = LauncherNotificationListener.isPlayingState(target.playbackState?.state)
                if (!targetPlaying) {
                    pauseOtherMusicControllers(musicControllers, exceptPkg = target.packageName)
                    savePreferredPlayer(target.packageName)
                    SystemProps.set("persist.launcher.music.pkg", target.packageName)
                    runCatching { target.transportControls.play() }.onFailure {
                        dispatchKeyToController(target, KeyEvent.KEYCODE_MEDIA_PLAY)
                    }
                } else {
                    runCatching { target.transportControls.pause() }.onFailure {
                        dispatchKeyToController(target, KeyEvent.KEYCODE_MEDIA_PAUSE)
                    }
                }
                return
            }

            // Нет активной MediaSession (например, после перезагрузки): пробуждаем строго
            // последний выбранный/игравший плеер через MediaBrowserService -> MEDIA_BUTTON.
            val fallbackPkg = statePkg ?: prefPkg ?: MUSIC_PLAYERS.firstOrNull {
                context.packageManager.getLaunchIntentForPackage(it) != null
            } ?: return
            wakePlayer(fallbackPkg, openIfUnavailable = true)
            return
        }

        if (target != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> runCatching { target.transportControls.skipToNext() }
                    .onFailure { dispatchKeyToController(target, keyCode) }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> runCatching { target.transportControls.skipToPrevious() }
                    .onFailure { dispatchKeyToController(target, keyCode) }
                else -> dispatchKeyToController(target, keyCode)
            }
            return
        }

        val fallbackPkg = statePkg ?: prefPkg ?: return
        dispatchMediaButtonToPackage(fallbackPkg, keyCode)
    }

    private fun pauseOtherMusicControllers(controllers: List<MediaController>, exceptPkg: String?) {
        for (c in controllers) {
            if (exceptPkg != null && c.packageName == exceptPkg) continue
            if (LauncherNotificationListener.isPlayingState(c.playbackState?.state)) {
                runCatching { c.transportControls.pause() }.onFailure {
                    dispatchKeyToController(c, KeyEvent.KEYCODE_MEDIA_PAUSE)
                }
            }
        }
    }

    private fun dispatchKeyToController(controller: MediaController, keyCode: Int) {
        runCatching {
            controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }
}

internal fun selectTargetMusicControllerPkg(
    sessions: List<Pair<String, Boolean>>,
    sourcePkg: String?,
    preferredPkg: String?,
): String? {
    if (sessions.isEmpty()) return null
    val playing = sessions.filter { it.second }.map { it.first }
    if (!sourcePkg.isNullOrBlank() && sourcePkg in playing) return sourcePkg
    if (playing.isNotEmpty()) return playing.first()
    if (!sourcePkg.isNullOrBlank() && sessions.any { it.first == sourcePkg }) return sourcePkg
    if (!preferredPkg.isNullOrBlank() && sessions.any { it.first == preferredPkg }) return preferredPkg
    return sessions.first().first
}

internal fun effectivePositionMs(
    basePositionMs: Long,
    durationMs: Long,
    playing: Boolean,
    speed: Float,
    updatedElapsedMs: Long,
    nowElapsedMs: Long,
): Long {
    val computed = if (!playing || updatedElapsedMs <= 0L || nowElapsedMs <= updatedElapsedMs) {
        basePositionMs
    } else {
        basePositionMs + ((nowElapsedMs - updatedElapsedMs) * speed.coerceAtLeast(0.5f)).toLong()
    }.coerceAtLeast(0L)
    return if (durationMs > 0L) computed.coerceIn(0L, durationMs) else computed
}

internal fun normalizeBtTimeMs(primaryMs: Int, fallbackSec: Int): Long = when {
    primaryMs > 0 -> primaryMs.toLong()
    fallbackSec > 0 -> fallbackSec * 1000L
    else -> 0L
}

internal fun formatMediaDurationMs(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSec = (ms / 1000L).toInt()
    return String.format(Locale.US, "%d:%02d", totalSec / 60, totalSec % 60)
}
