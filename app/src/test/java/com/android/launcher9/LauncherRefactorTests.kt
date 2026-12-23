package com.android.launcher9

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit-тесты для Milestone 1–4 рефакторинга Launcher9:
 * M3ThemeEngine, чистые UI/lifecycle-хэлперы, Radio/OnlineRadio, ArtworkLoader и WallpaperStore.
 */
class LauncherRefactorTests {

    // --- 1. M3ThemeEngine ---

    @Test
    fun extractDominantSeedFromPixels_handlesEmptyTransparentAndDarkInputs() {
        val defaultSeed = 0xFF1A73E8.toInt()

        assertEquals(defaultSeed, extractDominantSeedFromPixels(intArrayOf()))

        // Полностью прозрачные / полупрозрачные (alpha < 0x80) игнорируются.
        val transparent = IntArray(20) { 0x40FF0000 }
        assertEquals(defaultSeed, extractDominantSeedFromPixels(transparent))

        // Сверхтёмные (val < 0.14) и почти белые блики (val > 0.96, sat < 0.12) игнорируются.
        val darkAndWhite = IntArray(24) { i ->
            if (i % 2 == 0) 0xFF0A0B0C.toInt() else 0xFFFAFAFA.toInt()
        }
        assertEquals(defaultSeed, extractDominantSeedFromPixels(darkAndWhite))
    }

    @Test
    fun extractDominantSeedFromPixels_smallArrayFastPathAndPresetSelection() {
        // <= 16 пикселей идут через extractDominantSeedSmall (например, 3-цветный градиент пресета midnight_blue).
        val preset3Colors = intArrayOf(
            0xFF091428.toInt(), // val=0.157
            0xFF123059.toInt(), // val=0.349 (бонус +0.5) и высокая насыщенность
            0xFF0B1C36.toInt(), // val=0.212
        )
        val seed3 = extractDominantSeedFromPixels(preset3Colors)
        assertEquals(0xFF123059.toInt(), seed3)

        // Ровно 16 пикселей с прозрачными и тёмными выбросами + одним ярким акцентом.
        val boundary16 = IntArray(16) { i ->
            when {
                i < 10 -> 0xFF080808.toInt()
                i < 14 -> 0x2000FF00
                else -> 0xFF2979FF.toInt()
            }
        }
        val seed16 = extractDominantSeedFromPixels(boundary16)
        val b = seed16 and 0xFF
        val r16 = (seed16 ushr 16) and 0xFF
        assertTrue("Expected blue-dominant seed, got r=$r16 b=$b", b > 200 && b > r16 + 150)
    }

    @Test
    fun extractDominantSeedFromPixels_resetsThreadLocalScratchBetweenLargeCalls() {
        // Первый вызов (>16 пикселей) заполняет ThreadLocal-буфер красными бакетами.
        val redBatch = IntArray(32) { 0xFFE53935.toInt() }
        val redSeed = extractDominantSeedFromPixels(redBatch)
        val redR = (redSeed ushr 16) and 0xFF
        val redB = redSeed and 0xFF
        assertTrue("First pass should be red, got r=$redR b=$redB", redR > 200 && redR > redB + 120)

        // Второй вызов (только синие пиксели, меньше по количеству, но >16) не должен видеть красные бакеты.
        val blueBatch = IntArray(18) { 0xFF1E88E5.toInt() }
        val blueSeed = extractDominantSeedFromPixels(blueBatch)
        val blueR = (blueSeed ushr 16) and 0xFF
        val blueB = blueSeed and 0xFF
        assertTrue("Second pass should be blue without stale red buckets, got r=$blueR b=$blueB", blueB > 200 && blueB > blueR + 120)

        // Третий вызов с только тёмными пикселями (>16) тоже не должен переиспользовать старые бакеты.
        val darkBatch = IntArray(20) { 0xFF050505.toInt() }
        assertEquals(0xFF1A73E8.toInt(), extractDominantSeedFromPixels(darkBatch))
    }

    @Test
    fun generateDarkM3Palette_enforcesSurfaceHierarchyAlphaAndWcagContrast() {
        val seeds = intArrayOf(
            0xFF1A73E8.toInt(), // blue
            0xFF2E7D32.toInt(), // green
            0xFFD81B60.toInt(), // magenta
            0xFFFFB300.toInt(), // bright amber
            0xFFE0E0E0.toInt(), // bright achromatic gray
            0xFF000000.toInt(), // pure black
        )
        for (seed in seeds) {
            val p = generateDarkM3Palette(seed, surfaceAlpha = 0xD0)

            assertEquals(0xD0, (p.surfaceContainerAlpha ushr 24) and 0xFF)
            assertEquals(0xD0, (p.surfaceContainerHighAlpha ushr 24) and 0xFF)
            assertEquals(0xFF, (p.seedRgb ushr 24) and 0xFF)

            // Монотонная иерархия яркости тёмных поверхностей.
            val lLowest = relativeLuminance(p.surfaceLowest)
            val lSurface = relativeLuminance(p.surface)
            val lContainer = relativeLuminance(p.surfaceContainer)
            val lHigh = relativeLuminance(p.surfaceContainerHigh)
            val lHighest = relativeLuminance(p.surfaceContainerHighest)
            assertTrue(lLowest < lSurface)
            assertTrue(lSurface < lContainer)
            assertTrue(lContainer < lHigh)
            assertTrue(lHigh < lHighest)

            // Инварианты контраста WCAG AA/AAA.
            assertTrue(contrastRatio(p.onSurface, p.surface) >= 7.0)
            assertTrue(contrastRatio(p.onSurface, p.surfaceLowest) >= 7.0)
            assertTrue(contrastRatio(p.onSurfaceVariant, p.surfaceContainer) >= 4.5)
            assertTrue(contrastRatio(p.primary, p.surfaceContainer) >= 4.5)
            assertTrue(contrastRatio(p.onPrimary, p.primary) >= 4.5)
            assertTrue(contrastRatio(p.onPrimaryContainer, p.primaryContainer) >= 4.5)
            assertTrue(contrastRatio(p.onSecondaryContainer, p.secondaryContainer) >= 4.5)
        }
    }

    // --- 2. Milestone 3 pure UI / lifecycle & PiP helpers ---

    @Test
    fun filterAppEntries_handlesBlankCaseInsensitiveLabelPackageAndMiss() {
        val entries = listOf(
            AppDrawerAdapter.AppEntry("ru.yandex.yandexnavi", "Яндекс Навигатор"),
            AppDrawerAdapter.AppEntry("com.spotify.music", "Spotify"),
            AppDrawerAdapter.AppEntry("com.maxmpz.audioplayer", "Poweramp"),
        )

        assertEquals(entries, filterAppEntries(entries, ""))
        assertEquals(entries, filterAppEntries(entries, "   \t\n "))
        assertEquals(listOf(entries[1]), filterAppEntries(entries, "  sPoT "))
        assertEquals(listOf(entries[2]), filterAppEntries(entries, "maxmpz"))
        assertEquals(listOf(entries[0]), filterAppEntries(entries, "навигатор"))
        assertTrue(filterAppEntries(entries, "nonexistent-app").isEmpty())
    }

    @Test
    fun computeNextMinuteDelayMs_alignsToMinuteBoundariesIncludingEdgeCases() {
        assertEquals(60_000L, computeNextMinuteDelayMs(0L))
        assertEquals(60_000L, computeNextMinuteDelayMs(60_000L))
        assertEquals(60_000L, computeNextMinuteDelayMs(1_700_000_040_000L))
        assertEquals(59_999L, computeNextMinuteDelayMs(60_001L))
        assertEquals(45_000L, computeNextMinuteDelayMs(15_000L))
        assertEquals(1L, computeNextMinuteDelayMs(59_999L))
        assertEquals(1L, computeNextMinuteDelayMs(119_999L))
        // Отрицательные метки времени корректно нормализуются в [1 .. 60_000].
        assertEquals(1L, computeNextMinuteDelayMs(-1L))
        assertEquals(60_000L, computeNextMinuteDelayMs(-60_000L))
    }

    @Test
    fun computeScrubTargetMs_interpolatesClampsAndHandlesDegenerateBounds() {
        // Нет длительности -> 0.
        assertEquals(0L, computeScrubTargetMs(100f, 500, 0, 0, 0L))
        assertEquals(0L, computeScrubTargetMs(100f, 500, 0, 0, -5_000L))

        // Зажим по краям с учётом paddingLeft/paddingRight (usable = 400 - 20 - 80 = 300).
        assertEquals(0L, computeScrubTargetMs(0f, 400, 20, 80, 120_000L))
        assertEquals(0L, computeScrubTargetMs(20f, 400, 20, 80, 120_000L))
        assertEquals(60_000L, computeScrubTargetMs(170f, 400, 20, 80, 120_000L))
        assertEquals(120_000L, computeScrubTargetMs(320f, 400, 20, 80, 120_000L))
        assertEquals(120_000L, computeScrubTargetMs(999f, 400, 20, 80, 120_000L))

        // Вырожденная ширина (viewWidth <= paddingLeft + paddingRight) не делит на 0.
        assertEquals(120_000L, computeScrubTargetMs(50f, 40, 20, 20, 120_000L))
        assertEquals(0L, computeScrubTargetMs(10f, 40, 20, 20, 120_000L))
    }

    @Test
    fun reconcilePlaybackPosition_handlesTrackSwitchPackageChangePauseSpeedAndRewind() {
        val cur = MediaState.Info(
            title = "Track A",
            playing = true,
            positionMs = 50_000L,
            durationMs = 200_000L,
            sourcePackage = "com.spotify.music",
            positionUpdatedElapsedMs = 10_000L,
            playbackSpeed = 1.5f,
        )

        // Смена трека принимает входящую позицию без сглаживания.
        val nextTrack = cur.copy(title = "Track B", positionMs = 1_000L, positionUpdatedElapsedMs = 12_000L)
        assertEquals(1_000L to 12_000L, reconcilePlaybackPosition(cur, nextTrack, nowElapsedMs = 12_000L))

        // Смена активного пакета при совпадении названия тоже принимает входящую позицию.
        val otherPkg = cur.copy(sourcePackage = "ru.yandex.music", positionMs = 52_500L, positionUpdatedElapsedMs = 12_000L)
        assertEquals(52_500L to 12_000L, reconcilePlaybackPosition(cur, otherPkg, nowElapsedMs = 12_000L))

        // Пауза принимает входящую позицию.
        val paused = cur.copy(playing = false, positionMs = 52_900L, positionUpdatedElapsedMs = 12_000L)
        assertEquals(52_900L to 12_000L, reconcilePlaybackPosition(cur, paused, nowElapsedMs = 12_000L))

        // При speed=1.5 за 2с расчётная позиция 53_000; входящее 52_000 (delta = -1000 в окне [-3500..1500]) поглощается.
        val jitter = cur.copy(positionMs = 52_000L, positionUpdatedElapsedMs = 12_000L, playbackSpeed = 1.5f)
        assertEquals(50_000L to 10_000L, reconcilePlaybackPosition(cur, jitter, nowElapsedMs = 12_000L))

        // Явная перемотка назад (-8000мс от расчётных 53_000мс) принимается.
        val rewind = cur.copy(positionMs = 45_000L, positionUpdatedElapsedMs = 12_000L, playbackSpeed = 1.5f)
        assertEquals(45_000L to 12_000L, reconcilePlaybackPosition(cur, rewind, nowElapsedMs = 12_000L))
    }

    @Test
    fun pipSlotsAndCameraBottomY_preservePlatformContracts() {
        val slots = PipSlots.Slot.entries
        assertEquals(5, slots.size)
        assertEquals(slots.size, slots.map { it.prefKey }.distinct().size)
        assertEquals("ru.yandex.yandexnavi", PipSlots.Slot.MAP.defaultPackage)
        assertEquals("com.teyes.carkit", PipSlots.Slot.DRIVE.defaultPackage)
        assertEquals("com.syu.rearcamera", PipSlots.Slot.DVR.defaultPackage)
        assertEquals("com.teyes.TeyesVision", PipSlots.Slot.LMT.defaultPackage)
        assertNull(PipSlots.Slot.PIP.defaultPackage)

        assertEquals(512, computeCameraBottomY(1200, 688))
        assertEquals(0, computeCameraBottomY(1200, 1200))
        assertEquals(0, computeCameraBottomY(1200, 1400))
    }

    // --- 3. RadioController & OnlineRadioController ---

    @Test
    fun radioFormattersAndApplyFrequency_coverFmAmSentinelsAndMetadataReset() {
        assertEquals("—", RadioController.formatFrequency(FytRadio.Band.FM2, null))
        assertEquals("—", RadioController.formatFrequency(null, 0))
        assertEquals("—", RadioController.formatFrequency(FytRadio.Band.AM1, -5))
        assertEquals("—", RadioController.formatFrequency(FytRadio.Band.FM1, 0x10000))
        assertEquals("107.40", RadioController.formatFrequency(null, 10740))
        assertEquals("900", RadioController.formatFrequency(FytRadio.Band.AM1, 900))

        assertEquals("FM1", RadioController.formatBand(FytRadio.Band.FM1))
        assertEquals("FM2", RadioController.formatBand(FytRadio.Band.FM2))
        assertEquals("FM3", RadioController.formatBand(FytRadio.Band.FM3))
        assertEquals("AM1", RadioController.formatBand(FytRadio.Band.AM1))
        assertEquals("AM2", RadioController.formatBand(FytRadio.Band.AM2))
        assertEquals("FM1", RadioController.formatBand(999))

        val presets = mapOf(1 to 10140, 2 to 10440)
        val initial = RadioController.State(
            band = FytRadio.Band.FM1,
            frequency = 10140,
            psName = "ELDO",
            rdsText = "Now Playing",
            catalogName = "Эльдорадио",
            logoPath = "/storage/emulated/0/fmbd/99.bmp",
            presetFrequencies = presets,
        )
        assertEquals(initial, applyRadioFrequency(initial, 10140))
        assertEquals(initial, applyRadioFrequency(initial, 0x10000))

        val switched = applyRadioFrequency(initial, 10440)
        assertEquals(10440, switched.frequency)
        assertEquals(FytRadio.Band.FM1, switched.band)
        assertEquals(presets, switched.presetFrequencies)
        assertEquals("", switched.psName)
        assertEquals("", switched.rdsText)
        assertEquals("", switched.catalogName)
        assertNull(switched.logoPath)
    }

    @Test
    fun inferOnlineRadioPlaying_handlesCaseInsensitiveTransitionsAndUnknowns() {
        val startTokens = listOf("PlayStart", "playstart", "Playing", "START")
        for (token in startTokens) {
            assertTrue("Expected true for '$token'", inferOnlineRadioPlaying(token, current = false))
        }

        val stopTokens = listOf("PlayEnd", "PlayPause", "pause", "STOP", "error")
        for (token in stopTokens) {
            assertFalse("Expected false for '$token'", inferOnlineRadioPlaying(token, current = true))
        }

        val neutralTokens = listOf("", "   ", "Buffering", "TrackInfo")
        for (token in neutralTokens) {
            assertTrue(inferOnlineRadioPlaying(token, current = true))
            assertFalse(inferOnlineRadioPlaying(token, current = false))
        }
    }

    // --- 4. ArtworkLoader & WallpaperStore ---

    @Test
    fun findEmbeddedImageRange_detectsJpegPngAndRejectsInvalidOrOutOfRangeInputs() {
        val id3Prefix = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000APIC".toByteArray()

        // JPEG marker FF D8 FF
        val jpegPayload = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 1, 2)
        val jpegCombined = id3Prefix + jpegPayload
        assertEquals(id3Prefix.size..jpegCombined.lastIndex, findEmbeddedImageRange(jpegCombined))

        // PNG marker 89 50 4E 47
        val pngPayload = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
        val pngCombined = id3Prefix + pngPayload
        assertEquals(id3Prefix.size..pngCombined.lastIndex, findEmbeddedImageRange(pngCombined))

        // Отсутствие заголовка ID3, короткий буфер, отсутствие маркера или маркер после лимита 4096.
        assertNull(findEmbeddedImageRange(ByteArray(15)))
        assertNull(findEmbeddedImageRange("RIFF0000WEBP".toByteArray() + jpegPayload))
        assertNull(findEmbeddedImageRange(id3Prefix + byteArrayOf(1, 2, 3, 4, 5, 6)))
        val tooFar = id3Prefix + ByteArray(4100) + jpegPayload
        assertNull(findEmbeddedImageRange(tooFar))
    }

    @Test
    fun resolveArtworkUri_matchesArtistAndNullBitmapHelpers() {
        assertEquals(
            "https://i.scdn.co/image/abc123",
            resolveArtworkUri("  spotify:image:abc123  "),
        )
        assertNull(resolveArtworkUri("spotify:image:   "))
        assertEquals(
            "https://avatars.yandex.net/get-music-content/1/2/600x600",
            resolveArtworkUri("https://avatars.yandex.net/get-music-content/1/2/%%"),
        )
        assertEquals("http://example.com/a.jpg", resolveArtworkUri("http://example.com/a.jpg"))
        assertEquals("content://media/1", resolveArtworkUri("content://media/1"))
        assertEquals("file:///sdcard/a.jpg", resolveArtworkUri("file:///sdcard/a.jpg"))
        assertNull(resolveArtworkUri(null))
        assertNull(resolveArtworkUri("   "))
        assertNull(resolveArtworkUri("ftp://example.com/a.jpg"))

        assertTrue(matchesArtistForArt("Bicep / Four Tet", "Four Tet"))
        assertTrue(matchesArtistForArt("DJ Alpha; Beta·Gamma", "Artist Gamma"))
        assertFalse(matchesArtistForArt("A; B·C", "Artist C")) // все токены длиной < 2 игнорируются
        assertFalse(matchesArtistForArt("   ", "Artist"))

        assertTrue(ArtworkLoader.hasLowResArt(null))
        assertFalse(ArtworkLoader.isBetterOrEqual(null, null))
    }

    @Test
    fun wallpaperStore_findPresetAndSampleSize_coverPresetsAndBoundaries() {
        assertTrue(WallpaperStore.PRESETS.size >= 8)
        assertNotNull(WallpaperStore.PRESETS.firstOrNull { it.id == "aa_dark" })
        assertEquals("aa_dark", WallpaperStore.findPreset(null).id)
        assertEquals("aa_dark", WallpaperStore.findPreset("missing_id").id)
        assertEquals("midnight_blue", WallpaperStore.findPreset("midnight_blue").id)
        assertEquals("pure_black", WallpaperStore.findPreset("pure_black").id)

        assertEquals(1, calcWallpaperSampleSize(2000, 1200, 2000, 1200))
        assertEquals(1, calcWallpaperSampleSize(3999, 2399, 2000, 1200))
        assertEquals(2, calcWallpaperSampleSize(4000, 2400, 2000, 1200))
        assertEquals(4, calcWallpaperSampleSize(8000, 4800, 2000, 1200))
    }
}
