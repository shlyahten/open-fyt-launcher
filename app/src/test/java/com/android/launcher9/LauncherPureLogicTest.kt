package com.android.launcher9

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Локальные JVM-тесты для чистой логики радио, логотипов и длительности треков. */
class LauncherPureLogicTest {

    @Test
    fun formatFrequency_handlesFmAmAndSentinels() {
        assertEquals("—", RadioController.formatFrequency(FytRadio.Band.FM1, null))
        assertEquals("—", RadioController.formatFrequency(FytRadio.Band.FM1, 0))
        assertEquals("—", RadioController.formatFrequency(FytRadio.Band.FM1, 0x10000))
        assertEquals("101.40", RadioController.formatFrequency(FytRadio.Band.FM1, 10140))
        assertEquals("87.50", RadioController.formatFrequency(FytRadio.Band.FM3, 8750))
        assertEquals("531", RadioController.formatFrequency(FytRadio.Band.AM1, 531))
        assertEquals("1602", RadioController.formatFrequency(FytRadio.Band.AM2, 1602))
    }

    @Test
    fun formatBand_mapsKnownAndFallback() {
        assertEquals("FM1", RadioController.formatBand(FytRadio.Band.FM1))
        assertEquals("FM2", RadioController.formatBand(FytRadio.Band.FM2))
        assertEquals("FM3", RadioController.formatBand(FytRadio.Band.FM3))
        assertEquals("AM1", RadioController.formatBand(FytRadio.Band.AM1))
        assertEquals("AM2", RadioController.formatBand(FytRadio.Band.AM2))
        assertEquals("FM1", RadioController.formatBand(null))
    }

    @Test
    fun buildRadioFreqTokens_generatesFmVariants() {
        val fm = buildRadioFreqTokens(10140)
        assertTrue("10140" in fm)
        assertTrue("101.40" in fm)
        assertTrue("101.4" in fm)
        assertTrue("101400" in fm)

        val am = buildRadioFreqTokens(531)
        assertEquals(setOf("531"), am)
        assertTrue(buildRadioFreqTokens(0x10000).isEmpty())
    }

    @Test
    fun formatMediaDurationMs_formatsNonNegativeAndZero() {
        assertEquals("0:00", formatMediaDurationMs(-100L))
        assertEquals("0:00", formatMediaDurationMs(0L))
        assertEquals("0:05", formatMediaDurationMs(5_000L))
        assertEquals("3:56", formatMediaDurationMs(236_000L))
    }

    @Test
    fun parseFmbdEntries_parsesPipeCatalogAndDecimalFrequencies() {
        val sample = "99,Санкт-Петербург,https://example.com/99.jpg,Эльдорадио,101.40|" +
            "42,Москва,https://example.com/42.jpg,Русское Радио,105.7|" +
            "invalid,row|"
        val parsed = parseFmbdEntries(sample)
        assertEquals(2, parsed.size)
        assertEquals("99", parsed[10140]?.id)
        assertEquals("Эльдорадио", parsed[10140]?.name)
        assertEquals("42", parsed[10570]?.id)
        assertEquals("Русское Радио", parsed[10570]?.name)
    }

    @Test
    fun inferOnlineRadioPlaying_tracksKnownLifecycleMessages() {
        assertTrue(inferOnlineRadioPlaying("PlayStart", false))
        assertFalse(inferOnlineRadioPlaying("PlayEnd", true))
        assertFalse(inferOnlineRadioPlaying("Pause", true))
        assertTrue(inferOnlineRadioPlaying("Buffering", true))
    }

    @Test
    fun normalizeBtTimeMs_prefersMsCallbackOverSecFallback() {
        assertEquals(232_000L, normalizeBtTimeMs(232_000, 0))
        assertEquals(185_000L, normalizeBtTimeMs(0, 185))
        assertEquals(0L, normalizeBtTimeMs(0, 0))
    }

    @Test
    fun wallpaperStore_findPresetAndSampleSize() {
        assertEquals("aa_dark", WallpaperStore.findPreset(null).id)
        assertEquals("aa_dark", WallpaperStore.findPreset("unknown").id)
        assertEquals("stock_purple", WallpaperStore.findPreset("stock_purple").id)
        assertEquals(1, calcWallpaperSampleSize(2000, 1200, 2000, 1200))
        assertEquals(2, calcWallpaperSampleSize(4000, 2400, 2000, 1200))
        assertEquals(4, calcWallpaperSampleSize(8000, 4800, 2000, 1200))
    }

    @Test
    fun findEmbeddedImageRange_extractsJpegAndPngInsideId3() {
        val header = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000APIC".toByteArray() +
            byteArrayOf(0, 1, 0, 0, 0, 0) + "image/jpeg\u0000\u0003\u0000".toByteArray()
        val jpegBody = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        val combined = header + jpegBody
        val range = findEmbeddedImageRange(combined)
        assertEquals(header.size, range?.first)
        assertEquals(combined.lastIndex, range?.last)

        assertEquals(null, findEmbeddedImageRange(jpegBody))
    }

    @Test
    fun effectivePositionMs_interpolatesWhenPlayingAndClampsToDuration() {
        assertEquals(
            15_000L,
            effectivePositionMs(
                basePositionMs = 10_000L,
                durationMs = 200_000L,
                playing = true,
                speed = 1f,
                updatedElapsedMs = 1_000L,
                nowElapsedMs = 6_000L,
            )
        )
        assertEquals(
            10_000L,
            effectivePositionMs(
                basePositionMs = 10_000L,
                durationMs = 200_000L,
                playing = false,
                speed = 1f,
                updatedElapsedMs = 1_000L,
                nowElapsedMs = 6_000L,
            )
        )
        assertEquals(
            200_000L,
            effectivePositionMs(
                basePositionMs = 198_000L,
                durationMs = 200_000L,
                playing = true,
                speed = 1f,
                updatedElapsedMs = 1_000L,
                nowElapsedMs = 10_000L,
            )
        )
    }

    @Test
    fun resolveArtworkUri_handlesSpotifyAndYandexAndHttp() {
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b2731234",
            resolveArtworkUri("spotify:image:ab67616d0000b2731234")
        )
        assertEquals(
            "https://avatars.yandex.net/get-music-content/123/456/600x600",
            resolveArtworkUri("https://avatars.yandex.net/get-music-content/123/456/%%")
        )
        assertEquals("https://example.com/art.jpg", resolveArtworkUri("https://example.com/art.jpg"))
        assertEquals(null, resolveArtworkUri("unknown:scheme"))
    }

    @Test
    fun matchesArtistForArt_matchesTokensCaseInsensitively() {
        assertTrue(matchesArtistForArt("Metrik", "Metrik & Grafix"))
        assertTrue(matchesArtistForArt("Major Lazer, MØ", "Major Lazer"))
        assertFalse(matchesArtistForArt("Daft Punk", "Hans Zimmer"))
    }

    @Test
    fun computeCameraBottomY_convertsTopBasedBoundsToBottomGravityOffset() {
        assertEquals(386, computeCameraBottomY(1200, 814))
        assertEquals(434, computeCameraBottomY(1200, 766))
        assertEquals(0, computeCameraBottomY(1200, 1200))
        assertEquals(0, computeCameraBottomY(1200, 1300))
    }

    @Test
    fun generateDarkM3Palette_guaranteesAccessibleContrastFromVividAndGraySeeds() {
        val seeds = intArrayOf(
            0xFF6750A4.toInt(), // violet
            0xFF00B8D4.toInt(), // teal
            0xFFFF6E40.toInt(), // orange
            0xFF212121.toInt()  // near-achromatic dark gray
        )
        for (seed in seeds) {
            val p = generateDarkM3Palette(seed)
            assertTrue(
                "primary on surfaceContainer contrast too low for 0x${seed.toUInt().toString(16)}",
                contrastRatio(p.primary, p.surfaceContainer) >= 4.5
            )
            assertTrue(
                "onPrimaryContainer on primaryContainer contrast too low",
                contrastRatio(p.onPrimaryContainer, p.primaryContainer) >= 4.5
            )
            assertTrue(
                "onPrimary on primary contrast too low",
                contrastRatio(p.onPrimary, p.primary) >= 4.5
            )
            assertTrue(
                "onSurface on surfaceContainer contrast too low",
                contrastRatio(p.onSurface, p.surfaceContainer) >= 7.0
            )
        }
    }

    @Test
    fun extractDominantSeedFromPixels_prefersVividAccentOverDarkBackground() {
        val pixels = IntArray(40) { i ->
            if (i < 30) 0xFF101214.toInt() else 0xFFE63946.toInt()
        }
        val seed = extractDominantSeedFromPixels(pixels)
        val r = (seed ushr 16) and 0xFF
        val g = (seed ushr 8) and 0xFF
        val b = seed and 0xFF
        assertTrue("Expected red-dominant seed, got r=$r g=$g b=$b", r > 180 && r > g + 60 && r > b + 60)
    }

    @Test
    fun selectTargetMusicControllerPkg_prioritizesPlayingThenDisplayedThenPreferred() {
        val pausedSessions = listOf(
            "ru.yandex.music" to false,
            "com.spotify.music" to false,
        )
        assertEquals(
            "com.spotify.music",
            selectTargetMusicControllerPkg(pausedSessions, sourcePkg = "com.spotify.music", preferredPkg = "ru.yandex.music")
        )
        assertEquals(
            "com.spotify.music",
            selectTargetMusicControllerPkg(pausedSessions, sourcePkg = null, preferredPkg = "com.spotify.music")
        )
        val mixed = listOf(
            "ru.yandex.music" to false,
            "com.spotify.music" to true,
        )
        assertEquals(
            "com.spotify.music",
            selectTargetMusicControllerPkg(mixed, sourcePkg = "ru.yandex.music", preferredPkg = "ru.yandex.music")
        )
    }

    @Test
    fun reconcilePlaybackPosition_absorbsJitterButAcceptsRealSeek() {
        val cur = MediaState.Info(
            title = "No Problem",
            playing = true,
            positionMs = 140_000L,
            durationMs = 250_000L,
            sourcePackage = "com.spotify.music",
            positionUpdatedElapsedMs = 10_000L,
        )
        // Тик на +2с (сейчас 142_000мс), а Spotify прислал квантованный position 140_500мс (отставание 1.5с)
        val jitter = cur.copy(positionMs = 140_500L, positionUpdatedElapsedMs = 12_000L)
        val (keptPos, keptAt) = reconcilePlaybackPosition(cur, jitter, nowElapsedMs = 12_000L)
        assertEquals(140_000L, keptPos)
        assertEquals(10_000L, keptAt)

        // Реальная перемотка пользователем вперёд на +20с
        val seeked = cur.copy(positionMs = 162_000L, positionUpdatedElapsedMs = 12_000L)
        val (seekPos, seekAt) = reconcilePlaybackPosition(cur, seeked, nowElapsedMs = 12_000L)
        assertEquals(162_000L, seekPos)
        assertEquals(12_000L, seekAt)
    }

    @Test
    fun applyRadioFrequency_ignoresSentinelValuesAndClearsMetaOnRealChange() {
        val restored = RadioController.State(
            band = FytRadio.Band.FM1,
            frequency = 10140,
            catalogName = "Эльдорадио",
            logoPath = "/storage/emulated/0/fmbd/99.bmp",
            psName = "ELDO",
        )
        assertEquals(restored, applyRadioFrequency(restored, null))
        assertEquals(restored, applyRadioFrequency(restored, 0))
        assertEquals(restored, applyRadioFrequency(restored, -1))
        assertEquals(restored, applyRadioFrequency(restored, 0x10000))
        assertEquals(restored, applyRadioFrequency(restored, 10140))

        val changed = applyRadioFrequency(restored, 10440)
        assertEquals(10440, changed.frequency)
        assertEquals("", changed.catalogName)
        assertEquals(null, changed.logoPath)
        assertEquals("", changed.psName)
    }

    @Test
    fun markPausedAtCurrentPosition_freezesTimeAndKeepsMetadata() {
        val playing = MediaState.Info(
            title = "Freedom",
            artist = "Pharrell Williams",
            playing = true,
            positionMs = 46_000L,
            durationMs = 163_000L,
            albumArtPath = "https://example.com/art.jpg",
            sourcePackage = "com.spotify.music",
            positionUpdatedElapsedMs = 10_000L,
            playbackSpeed = 1f,
        )
        val paused = markPausedAtCurrentPosition(playing, nowElapsedMs = 15_000L)
        assertFalse(paused.playing)
        assertEquals(51_000L, paused.positionMs)
        assertEquals(15_000L, paused.positionUpdatedElapsedMs)
        assertEquals("Freedom", paused.title)
        assertEquals("Pharrell Williams", paused.artist)
        assertEquals("https://example.com/art.jpg", paused.albumArtPath)
        assertEquals("com.spotify.music", paused.sourcePackage)

        // Повторный вызов на уже остановленном состоянии не меняет объект.
        assertEquals(paused, markPausedAtCurrentPosition(paused, nowElapsedMs = 20_000L))
    }
}
