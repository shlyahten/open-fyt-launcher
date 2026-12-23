package com.android.launcher9

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Состояние медиа, приходящее из com.fyt.launcher.music (см. ANALYSIS.md §4.7.1). */
object MediaState {
    data class Info(
        val title: String = "",
        val artist: String = "",
        val playing: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        /** Локальный путь/URI/URL к обложке (шина com.fyt.launcher.music или MediaMetadata URI). */
        val albumArtPath: String? = null,
        /** Ключ в ArtworkLoader (NLS/MediaSession кладут битмап туда напрямую). */
        val albumArtKey: String? = null,
        /** Пакет активного плеера (spotify.musicPkg / NLS). */
        val sourcePackage: String? = null,
        /** SystemClock.elapsedRealtime() на момент снятия positionMs (для тикера времени). */
        val positionUpdatedElapsedMs: Long = 0L,
        /** Скорость воспроизведения из PlaybackState. */
        val playbackSpeed: Float = 1f,
    )

    private val _info = MutableStateFlow(Info())
    val info: StateFlow<Info> = _info

    fun update(value: Info) {
        _info.update { value }
    }

    fun update(transform: (Info) -> Info) {
        _info.update(transform)
    }

    fun updateSourcePackage(pkg: String) {
        _info.update { it.copy(sourcePackage = pkg) }
    }
}

/**
 * Сглаживает позицию воспроизведения при частых обновлениях от плееров (Spotify и др.),
 * чтобы шкала прогресса не прыгала назад и вперёд при квантованном positionMs.
 */
internal fun reconcilePlaybackPosition(
    cur: MediaState.Info,
    incoming: MediaState.Info,
    nowElapsedMs: Long,
): Pair<Long, Long> {
    val sameTrack = cur.title.isNotBlank() &&
        cur.title == incoming.title &&
        (cur.sourcePackage == null || incoming.sourcePackage == null || cur.sourcePackage == incoming.sourcePackage)
    if (!sameTrack || !incoming.playing) {
        return incoming.positionMs to incoming.positionUpdatedElapsedMs
    }
    val curEffective = effectivePositionMs(
        basePositionMs = cur.positionMs,
        durationMs = cur.durationMs,
        playing = cur.playing,
        speed = cur.playbackSpeed,
        updatedElapsedMs = cur.positionUpdatedElapsedMs,
        nowElapsedMs = nowElapsedMs,
    )
    val incEffective = effectivePositionMs(
        basePositionMs = incoming.positionMs,
        durationMs = incoming.durationMs,
        playing = incoming.playing,
        speed = incoming.playbackSpeed,
        updatedElapsedMs = incoming.positionUpdatedElapsedMs,
        nowElapsedMs = nowElapsedMs,
    )
    val delta = incEffective - curEffective
    if (cur.playing && delta in -3_500L..1_500L) {
        return cur.positionMs to cur.positionUpdatedElapsedMs
    }
    return incoming.positionMs to incoming.positionUpdatedElapsedMs
}

/** Останавливает воспроизведение и фиксирует текущую позицию (метаданные и обложка сохраняются). */
internal fun markPausedAtCurrentPosition(
    cur: MediaState.Info,
    nowElapsedMs: Long,
): MediaState.Info {
    if (!cur.playing) return cur
    val frozenPos = effectivePositionMs(
        basePositionMs = cur.positionMs,
        durationMs = cur.durationMs,
        playing = true,
        speed = cur.playbackSpeed,
        updatedElapsedMs = cur.positionUpdatedElapsedMs,
        nowElapsedMs = nowElapsedMs,
    )
    return cur.copy(
        playing = false,
        positionMs = frozenPos,
        positionUpdatedElapsedMs = nowElapsedMs,
    )
}
