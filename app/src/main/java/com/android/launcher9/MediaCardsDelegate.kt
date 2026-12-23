package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import com.android.launcher9.databinding.ActivityLauncherBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Координатор карточек медиа (`cardMusic`) и делегатов `BtAudioCardDelegate` / `RadioCardsDelegate`.
 * Жизненный цикл UI-коллекторов и тикера прогресса синхронизирован с `onStart()`/`onStop()`
 * и `onResume()`/`onPause()` родительской `LauncherActivity`.
 */
class MediaCardsDelegate(
    private val context: Context,
    private val binding: ActivityLauncherBinding,
    private val scope: CoroutineScope,
    private val onExternalLaunch: () -> Unit,
) {
    companion object {
        private const val ACTION_POWERAMP_TRACK = "com.maxmpz.audioplayer.TRACK_CHANGED"
        private const val ACTION_POWERAMP_STATUS = "com.maxmpz.audioplayer.STATUS_CHANGED"
    }

    private val wakeHelper = MediaWakeHelper(context, scope, onExternalLaunch)

    private val btAudioCard = BtAudioCardDelegate(
        context = context,
        binding = binding,
        setTextIfChanged = ::setTextIfChanged,
        onBackToMusic = ::showMusicCard,
    )

    private val radioCards = RadioCardsDelegate(
        context = context,
        binding = binding,
        scope = scope,
        setTextIfChanged = ::setTextIfChanged,
        onPauseMusic = { wakeHelper.sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE) },
        onExternalLaunch = onExternalLaunch,
        onShowFmCard = ::showRadioFmCard,
        onShowOnlineCard = ::showRadioOnlineCard,
    )

    private var topLeftMusic = true
    private var radioOnlineMode = false
    private var isResumed = false

    private var currentArtKey: String? = null
    private var artJob: Job? = null
    private var progressTickerJob: Job? = null
    private var collectorsJob: Job? = null
    private var powerampRegistered = false
    private var globalPalette: M3ColorPalette = M3ThemeEngine.currentWallpaperPalette(context)
    private var currentAlbumArtBitmap: Bitmap? = null
    private var lastMusicPlaying: Boolean? = null
    private var lastCurSec = -1L
    private var lastTotalSec = -1L
    private var isScrubbing = false

    fun onGlobalPaletteChanged(palette: M3ColorPalette) {
        globalPalette = palette
        M3ThemeEngine.applyMusicAccent(binding, currentAlbumArtBitmap, globalPalette)
        radioCards.onGlobalPaletteChanged(palette)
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
            wakeHelper.ensureMediaSource()
            wakeHelper.sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        binding.btnPlay.setOnClickListener {
            wakeHelper.ensureMediaSource()
            wakeHelper.sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        binding.btnNext.setOnClickListener {
            wakeHelper.ensureMediaSource()
            wakeHelper.sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        binding.musicProgress.setOnTouchListener { v, event ->
            handleProgressTouch(v, event)
        }
        binding.cardMusic.setOnClickListener { wakeHelper.openActiveMusicApp() }

        binding.btnBt.setOnClickListener { showBtAvCard() }
        binding.btnCloud.setOnClickListener { wakeHelper.showMusicPlayerPicker() }

        btAudioCard.bind()
        radioCards.bind()
    }

    fun onStart() {
        if (collectorsJob?.isActive == true) return
        collectorsJob = scope.launch {
            launch { observeMedia() }
            launch { observeRadio() }
            launch { observeOnlineRadio() }
            launch { observeBt() }
            launch { observeSource() }
        }
    }

    fun onStop() {
        collectorsJob?.cancel()
        collectorsJob = null
        progressTickerJob?.cancel()
        progressTickerJob = null
        M3ThemeEngine.setWavePlaying(binding.musicProgress, false)
        btAudioCard.onPause()
    }

    fun onResume() {
        isResumed = true
        val info = MediaState.info.value
        M3ThemeEngine.setWavePlaying(binding.musicProgress, info.playing)
        renderMediaProgress(info)
        restartTickerIfPlaying(info.playing)
        btAudioCard.onResume()
        refreshMarqueeSelection()
    }

    fun onPause() {
        isResumed = false
        progressTickerJob?.cancel()
        progressTickerJob = null
        M3ThemeEngine.cancelMorphAnimators(binding.btnPlay)
        M3ThemeEngine.setWavePlaying(binding.musicProgress, false)
        btAudioCard.onPause()
        radioCards.onPause()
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
        onStop()
        artJob?.cancel()
        radioCards.destroy()
        wakeHelper.cancelWakeBrowser()
    }

    fun handleSwcKey(event: KeyEvent): Boolean = radioCards.handleSwcKey(event)

    private fun showMusicCard() {
        if (topLeftMusic) return
        topLeftMusic = true
        refreshCardVisibility()
    }

    private fun showBtAvCard() {
        if (!topLeftMusic) return
        topLeftMusic = false
        refreshCardVisibility()
    }

    private fun showRadioFmCard() {
        if (!radioOnlineMode) return
        radioOnlineMode = false
        refreshCardVisibility()
    }

    private fun showRadioOnlineCard() {
        if (radioOnlineMode) return
        radioOnlineMode = true
        refreshCardVisibility()
    }

    private fun refreshCardVisibility() {
        binding.cardMusic.isVisible = topLeftMusic
        binding.cardBtAv.isVisible = !topLeftMusic
        binding.cardRadio.isVisible = !radioOnlineMode
        binding.cardRadioOnline.isVisible = radioOnlineMode
    }

    private suspend fun observeMedia() {
        MediaState.info.collectLatest { info ->
            if (info.title.isBlank() && info.artist.isBlank()) {
                setTextIfChanged(binding.tvTrack, context.getString(R.string.placeholder_track))
                setTextIfChanged(binding.tvArtist, context.getString(R.string.placeholder_artist))
            } else {
                setTextIfChanged(binding.tvTrack, info.title.ifBlank { context.getString(R.string.dash_placeholder) })
                setTextIfChanged(binding.tvArtist, info.artist)
            }
            if (lastMusicPlaying != info.playing) {
                lastMusicPlaying = info.playing
                binding.btnPlay.setIconResource(
                    if (info.playing) R.drawable.ic_pause else R.drawable.ic_play
                )
            }
            if (info.playing && info.sourcePackage != null && info.sourcePackage in MediaWakeHelper.MUSIC_PLAYERS) {
                if (wakeHelper.preferredPlayer() != info.sourcePackage) {
                    wakeHelper.savePreferredPlayer(info.sourcePackage)
                }
            }
            M3ThemeEngine.setPlayButtonMorph(binding.btnPlay, info.playing)
            M3ThemeEngine.setWavePlaying(binding.musicProgress, info.playing && isResumed)
            renderMediaProgress(info)
            restartTickerIfPlaying(info.playing && isResumed)

            val artKey = "${info.albumArtPath.orEmpty()}|${info.albumArtKey.orEmpty()}|${info.title}|${info.artist}"
            if (artKey != currentArtKey) {
                currentArtKey = artKey
                updateAlbumArt(info, artKey)
            }
        }
    }

    private fun restartTickerIfPlaying(shouldTick: Boolean) {
        progressTickerJob?.cancel()
        progressTickerJob = null
        if (shouldTick) {
            progressTickerJob = scope.launch {
                while (isActive) {
                    delay(500)
                    renderMediaProgress(MediaState.info.value)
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

    private fun handleProgressTouch(v: View, event: MotionEvent): Boolean {
        val info = MediaState.info.value
        if (info.durationMs <= 0L) return false
        val targetMs = computeScrubTargetMs(
            touchX = event.x,
            viewWidth = v.width,
            paddingLeft = v.paddingLeft,
            paddingRight = v.paddingRight,
            durationMs = info.durationMs,
        )
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isScrubbing = true
                v.parent?.requestDisallowInterceptTouchEvent(true)
                applyScrubPreview(targetMs, info.durationMs)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isScrubbing) return false
                applyScrubPreview(targetMs, info.durationMs)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!isScrubbing) return false
                isScrubbing = false
                v.parent?.requestDisallowInterceptTouchEvent(false)
                applyScrubPreview(targetMs, info.durationMs)
                wakeHelper.seekToMediaPosition(targetMs)
                MediaState.update(
                    info.copy(
                        positionMs = targetMs,
                        positionUpdatedElapsedMs = SystemClock.elapsedRealtime(),
                    )
                )
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!isScrubbing) return false
                isScrubbing = false
                v.parent?.requestDisallowInterceptTouchEvent(false)
                renderMediaProgress(MediaState.info.value)
                return true
            }
        }
        return false
    }

    private fun applyScrubPreview(targetMs: Long, durationMs: Long) {
        val targetProgress = if (durationMs > 0L) {
            (targetMs * 1000L / durationMs).toInt().coerceIn(0, 1000)
        } else 0
        if (binding.musicProgress.progress != targetProgress) {
            binding.musicProgress.setProgressCompat(targetProgress, false)
        }
        val sec = targetMs / 1000L
        if (sec != lastCurSec) {
            lastCurSec = sec
            binding.tvPlayCur.text = formatMediaDurationMs(targetMs)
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

    private suspend fun observeRadio() {
        ServiceLocator.radio.state.collectLatest { state ->
            radioCards.renderRadio(state)
        }
    }

    private suspend fun observeOnlineRadio() {
        ServiceLocator.onlineRadio.state.collectLatest { state ->
            radioCards.renderOnlineRadio(state)
        }
    }

    private suspend fun observeSource() {
        ServiceLocator.source.state
            .map { it.appId }
            .distinctUntilChanged()
            .collectLatest { appId ->
                radioCards.onSourceAppIdChanged(appId)
            }
    }

    private suspend fun observeBt() {
        ServiceLocator.bt.state.collectLatest { state ->
            btAudioCard.render(state, resumed = isResumed)
        }
    }
}

internal fun computeScrubTargetMs(
    touchX: Float,
    viewWidth: Int,
    paddingLeft: Int,
    paddingRight: Int,
    durationMs: Long,
): Long {
    if (durationMs <= 0L) return 0L
    val usableWidth = (viewWidth - paddingLeft - paddingRight).coerceAtLeast(1)
    val fraction = ((touchX - paddingLeft) / usableWidth).coerceIn(0f, 1f)
    return (fraction * durationMs).toLong().coerceIn(0L, durationMs)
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
