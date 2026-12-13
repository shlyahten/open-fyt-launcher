package com.android.launcher9

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Состояние медиа, приходящее из com.fyt.launcher.music (см. ANALYSIS.md §4.7.1). */
object MediaState {
    data class Info(
        val title: String = "",
        val artist: String = "",
        val playing: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        /** Локальный путь к файлу обложки (шина com.fyt.launcher.music). */
        val albumArtPath: String? = null,
        /** Ключ в ArtworkLoader (NLS/MediaSession кладут битмап туда напрямую). */
        val albumArtKey: String? = null,
        /** Пакет активного плеера (spotify.musicPkg / NLS). */
        val sourcePackage: String? = null
    )

    private val _info = MutableStateFlow(Info())
    val info: StateFlow<Info> = _info

    fun update(value: Info) {
        _info.value = value
    }

    fun updateSourcePackage(pkg: String) {
        _info.value = _info.value.copy(sourcePackage = pkg)
    }
}
