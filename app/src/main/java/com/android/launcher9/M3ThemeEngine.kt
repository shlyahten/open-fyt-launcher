package com.android.launcher9

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import com.android.launcher9.databinding.ActivityLauncherBinding
import com.android.launcher9.databinding.ActivityMainBinding
import com.android.launcher9.databinding.ActivitySettingsBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Локальный движок Material 3 Expressive Dynamic Color для Android 10 (API 29).
 *
 * Строит тональную тёмную палитру M3 из seed-цвета (обои или обложка трека),
 * проверяет контраст WCAG AA и применяет цвета к виджетам без твёрдых 1px рамок
 * и без модификации системного статус-бара `topBar`.
 */
data class M3ColorPalette(
    val seedRgb: Int,
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiary: Int,
    val surfaceLowest: Int,
    val surface: Int,
    val surfaceContainer: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int,
    val surfaceContainerAlpha: Int,
    val surfaceContainerHighAlpha: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outlineVariant: Int,
    val rippleOnSurface: Int,
    val rippleOnPrimary: Int
)

/** Конвертирует HSV (hue `[0,360)`, sat `[0,1]`, value `[0,1]`) в opaque ARGB int. */
internal fun hsvToRgbInt(hDeg: Float, s: Float, v: Float): Int {
    val h = ((hDeg % 360f) + 360f) % 360f
    val c = v.coerceIn(0f, 1f) * s.coerceIn(0f, 1f)
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = v.coerceIn(0f, 1f) - c
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
    val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
    val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

/** Возвращает `(hue [0,360), saturation [0,1], value [0,1])` для RGB. */
internal fun rgbIntToHsv(rgb: Int): Triple<Float, Float, Float> {
    val r = ((rgb ushr 16) and 0xFF) / 255f
    val g = ((rgb ushr 8) and 0xFF) / 255f
    val b = (rgb and 0xFF) / 255f
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val delta = maxC - minC
    val h = when {
        delta < 1e-4f -> 0f
        maxC == r -> 60f * (((g - b) / delta) % 6f)
        maxC == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    val hue = if (h < 0f) h + 360f else h
    val sat = if (maxC < 1e-4f) 0f else delta / maxC
    return Triple(hue, sat, maxC)
}

internal fun withColorAlpha(rgb: Int, alpha: Int): Int =
    ((alpha and 0xFF) shl 24) or (rgb and 0x00FFFFFF)

/** Относительная яркость WCAG 2.1 `[0.0 .. 1.0]`. */
internal fun relativeLuminance(rgb: Int): Double {
    fun linearize(channel: Int): Double {
        val c = (channel and 0xFF) / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    val r = linearize(rgb ushr 16)
    val g = linearize(rgb ushr 8)
    val b = linearize(rgb)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

/** Контраст WCAG `[1.0 .. 21.0]`. */
internal fun contrastRatio(fgRgb: Int, bgRgb: Int): Double {
    val l1 = relativeLuminance(fgRgb)
    val l2 = relativeLuminance(bgRgb)
    val hi = max(l1, l2)
    val lo = min(l1, l2)
    return (hi + 0.05) / (lo + 0.05)
}

/** Выбирает высококонтрастный цвет текста/иконки (M3 dark tone 10 или 98) для заданного фона. */
internal fun bestOnColor(bgRgb: Int, hue: Float, sat: Float): Int {
    val darkOn = hsvToRgbInt(hue, (sat * 0.55f).coerceAtMost(0.45f), 0.14f)
    val lightOn = hsvToRgbInt(hue, (sat * 0.18f).coerceAtMost(0.14f), 0.96f)
    return if (contrastRatio(lightOn, bgRgb) >= contrastRatio(darkOn, bgRgb)) lightOn else darkOn
}

/**
 * Генерирует полную тёмную тональную схему M3 Expressive из seed-цвета.
 * Чистая функция (без `android.*` зависимостей) для JVM unit-тестов.
 */
internal fun generateDarkM3Palette(seedRgb: Int, surfaceAlpha: Int = 0xE6): M3ColorPalette {
    val (rawHue, rawSat, _) = rgbIntToHsv(seedRgb)
    // Если источник почти ахроматический (серый/чёрный), берём фирменный сине-стальной оттенок.
    val effectiveHue = if (rawSat < 0.08f) 216f else rawHue
    val accentSat = if (rawSat < 0.08f) 0.42f else rawSat.coerceIn(0.32f, 0.72f)
    val neutralSat = (accentSat * 0.26f).coerceIn(0.06f, 0.22f)

    var primary = hsvToRgbInt(effectiveHue, (accentSat * 0.65f).coerceIn(0.28f, 0.55f), 0.94f)
    val surfaceLowest = hsvToRgbInt(effectiveHue, neutralSat, 0.07f)
    val surface = hsvToRgbInt(effectiveHue, neutralSat, 0.10f)
    val surfaceContainer = hsvToRgbInt(effectiveHue, (neutralSat * 1.15f).coerceAtMost(0.26f), 0.15f)
    val surfaceContainerHigh = hsvToRgbInt(effectiveHue, (neutralSat * 1.25f).coerceAtMost(0.28f), 0.20f)
    val surfaceContainerHighest = hsvToRgbInt(effectiveHue, (neutralSat * 1.30f).coerceAtMost(0.30f), 0.25f)

    // Гарантируем контраст primary на surfaceContainer >= 4.5 (AA) подбором яркости/насыщенности.
    if (contrastRatio(primary, surfaceContainer) < 4.5) {
        primary = hsvToRgbInt(effectiveHue, 0.34f, 0.97f)
    }
    val onPrimary = bestOnColor(primary, effectiveHue, accentSat)

    val primaryContainer = hsvToRgbInt(effectiveHue, (accentSat * 0.85f).coerceIn(0.38f, 0.76f), 0.44f)
    var onPrimaryContainer = hsvToRgbInt(effectiveHue, 0.18f, 0.98f)
    if (contrastRatio(onPrimaryContainer, primaryContainer) < 4.5) {
        onPrimaryContainer = bestOnColor(primaryContainer, effectiveHue, accentSat)
    }

    val secondaryHue = (effectiveHue + 18f) % 360f
    val secondaryContainer = hsvToRgbInt(secondaryHue, (neutralSat * 1.6f).coerceIn(0.14f, 0.36f), 0.28f)
    val onSecondaryContainer = hsvToRgbInt(secondaryHue, 0.18f, 0.93f)

    val tertiaryHue = (effectiveHue + 52f) % 360f
    val tertiary = hsvToRgbInt(tertiaryHue, (accentSat * 0.58f).coerceIn(0.28f, 0.58f), 0.88f)

    val onSurface = hsvToRgbInt(effectiveHue, 0.06f, 0.93f)
    val onSurfaceVariant = hsvToRgbInt(effectiveHue, 0.10f, 0.76f)
    val outlineVariant = hsvToRgbInt(effectiveHue, 0.14f, 0.32f)

    return M3ColorPalette(
        seedRgb = seedRgb or (0xFF shl 24),
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        surfaceLowest = surfaceLowest,
        surface = surface,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
        surfaceContainerAlpha = withColorAlpha(surfaceContainer, surfaceAlpha),
        surfaceContainerHighAlpha = withColorAlpha(surfaceContainerHigh, surfaceAlpha),
        onSurface = onSurface,
        onSurfaceVariant = onSurfaceVariant,
        outlineVariant = outlineVariant,
        rippleOnSurface = withColorAlpha(onSurface, 0x24),
        rippleOnPrimary = withColorAlpha(onPrimaryContainer, 0x33)
    )
}

private const val DEFAULT_SEED_RGB = 0xFF1A73E8.toInt()
private const val HISTOGRAM_BUCKETS = 4096

private class SeedHistogramScratch {
    val weights = FloatArray(HISTOGRAM_BUCKETS)
    val rSum = LongArray(HISTOGRAM_BUCKETS)
    val gSum = LongArray(HISTOGRAM_BUCKETS)
    val bSum = LongArray(HISTOGRAM_BUCKETS)
    val counts = IntArray(HISTOGRAM_BUCKETS)
    val touched = IntArray(HISTOGRAM_BUCKETS)
    var touchedCount = 0

    fun resetTouched() {
        for (i in 0 until touchedCount) {
            val b = touched[i]
            weights[b] = 0f
            rSum[b] = 0L
            gSum[b] = 0L
            bSum[b] = 0L
            counts[b] = 0
        }
        touchedCount = 0
    }
}

private val seedHistogramScratch = ThreadLocal<SeedHistogramScratch>()

private fun extractDominantSeedSmall(pixels: IntArray): Int {
    var bestWeight = Float.NEGATIVE_INFINITY
    var bestR = 0L
    var bestG = 0L
    var bestB = 0L
    var bestCount = 0

    for (i in pixels.indices) {
        val px = pixels[i]
        val alpha = (px ushr 24) and 0xFF
        if (alpha < 0x80) continue
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val valB = max(rf, max(gf, bf))
        val minC = min(rf, min(gf, bf))
        val sat = if (valB < 1e-4f) 0f else (valB - minC) / valB
        if (valB < 0.14f || (valB > 0.96f && sat < 0.12f)) continue
        val bucket = ((r ushr 4) shl 8) or ((g ushr 4) shl 4) or (b ushr 4)

        var seenEarlier = false
        for (k in 0 until i) {
            val prev = pixels[k]
            if (((prev ushr 24) and 0xFF) < 0x80) continue
            val pr = (prev ushr 16) and 0xFF
            val pg = (prev ushr 8) and 0xFF
            val pb = prev and 0xFF
            val prf = pr / 255f
            val pgf = pg / 255f
            val pbf = pb / 255f
            val pVal = max(prf, max(pgf, pbf))
            val pMin = min(prf, min(pgf, pbf))
            val pSat = if (pVal < 1e-4f) 0f else (pVal - pMin) / pVal
            if (pVal < 0.14f || (pVal > 0.96f && pSat < 0.12f)) continue
            val prevBucket = ((pr ushr 4) shl 8) or ((pg ushr 4) shl 4) or (pb ushr 4)
            if (prevBucket == bucket) {
                seenEarlier = true
                break
            }
        }
        if (seenEarlier) continue

        var sumW = 0.2f + (sat * sat * 3.0f) + if (valB in 0.25f..0.85f) 0.5f else 0f
        var sumR = r.toLong()
        var sumG = g.toLong()
        var sumB = b.toLong()
        var cnt = 1

        for (j in (i + 1) until pixels.size) {
            val qx = pixels[j]
            if (((qx ushr 24) and 0xFF) < 0x80) continue
            val qr = (qx ushr 16) and 0xFF
            val qg = (qx ushr 8) and 0xFF
            val qb = qx and 0xFF
            val qrf = qr / 255f
            val qgf = qg / 255f
            val qbf = qb / 255f
            val qVal = max(qrf, max(qgf, qbf))
            val qMin = min(qrf, min(qgf, qbf))
            val qSat = if (qVal < 1e-4f) 0f else (qVal - qMin) / qVal
            if (qVal < 0.14f || (qVal > 0.96f && qSat < 0.12f)) continue
            val qBucket = ((qr ushr 4) shl 8) or ((qg ushr 4) shl 4) or (qb ushr 4)
            if (qBucket == bucket) {
                sumW += 0.2f + (qSat * qSat * 3.0f) + if (qVal in 0.25f..0.85f) 0.5f else 0f
                sumR += qr
                sumG += qg
                sumB += qb
                cnt++
            }
        }

        if (sumW > bestWeight) {
            bestWeight = sumW
            bestR = sumR
            bestG = sumG
            bestB = sumB
            bestCount = cnt
        }
    }

    if (bestCount == 0) return DEFAULT_SEED_RGB
    val avgR = (bestR / bestCount).toInt().coerceIn(0, 255)
    val avgG = (bestG / bestCount).toInt().coerceIn(0, 255)
    val avgB = (bestB / bestCount).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
}

/**
 * Выбирает наиболее выразительный seed-цвет из массива ARGB пикселей (усреднение
 * квантованного гистограммного бина с приоритетом насыщенных, но не пересвеченных цветов).
 */
internal fun extractDominantSeedFromPixels(pixels: IntArray): Int {
    if (pixels.isEmpty()) return DEFAULT_SEED_RGB
    if (pixels.size <= 16) return extractDominantSeedSmall(pixels)

    val scratch = seedHistogramScratch.get() ?: SeedHistogramScratch().also {
        seedHistogramScratch.set(it)
    }
    try {
        for (px in pixels) {
            val alpha = (px ushr 24) and 0xFF
            if (alpha < 0x80) continue
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val rf = r / 255f
            val gf = g / 255f
            val bf = b / 255f
            val valB = max(rf, max(gf, bf))
            val minC = min(rf, min(gf, bf))
            val sat = if (valB < 1e-4f) 0f else (valB - minC) / valB
            // Игнорируем совсем тёмный фон и выбеленные блики, если есть цветные пиксели.
            if (valB < 0.14f || (valB > 0.96f && sat < 0.12f)) continue
            val bucket = ((r ushr 4) shl 8) or ((g ushr 4) shl 4) or (b ushr 4)
            val w = 0.2f + (sat * sat * 3.0f) + if (valB in 0.25f..0.85f) 0.5f else 0f
            if (scratch.counts[bucket] == 0) {
                scratch.touched[scratch.touchedCount++] = bucket
            }
            scratch.weights[bucket] += w
            scratch.rSum[bucket] += r.toLong()
            scratch.gSum[bucket] += g.toLong()
            scratch.bSum[bucket] += b.toLong()
            scratch.counts[bucket] += 1
        }

        if (scratch.touchedCount == 0) return DEFAULT_SEED_RGB
        var bestBucket = scratch.touched[0]
        var bestWeight = scratch.weights[bestBucket]
        for (i in 1 until scratch.touchedCount) {
            val bucket = scratch.touched[i]
            val w = scratch.weights[bucket]
            if (w > bestWeight) {
                bestWeight = w
                bestBucket = bucket
            }
        }
        val count = scratch.counts[bestBucket].coerceAtLeast(1)
        val avgR = (scratch.rSum[bestBucket] / count).toInt().coerceIn(0, 255)
        val avgG = (scratch.gSum[bestBucket] / count).toInt().coerceIn(0, 255)
        val avgB = (scratch.bSum[bestBucket] / count).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
    } finally {
        scratch.resetTouched()
    }
}

object M3ThemeEngine {

    private const val SAMPLE_SIZE = 24
    private const val SCRIM_TOP_ALPHA = 0xB8
    private const val SCRIM_MID_ALPHA = 0x2E
    private const val SCRIM_BOT_ALPHA = 0xEC
    private const val RAIL_ALPHA = 0xEA
    private const val FLOATING_SCRIM_ALPHA = 0xB8
    private const val THEME_PREFS = "launcher9_theme"
    private const val KEY_DRAWER_THEMED_ICONS = "drawer_themed_icons"
    private const val WAVY_LENGTH_PX = 40
    private const val WAVY_AMPLITUDE_PX = 5
    private const val WAVY_SPEED_PX = 30

    private val paletteCache = LruCache<String, M3ColorPalette>(24)

    fun isDrawerThemedIconsEnabled(context: Context): Boolean =
        context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DRAWER_THEMED_ICONS, false)

    fun setDrawerThemedIconsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DRAWER_THEMED_ICONS, enabled)
            .apply()
    }

    /**
     * Применяет тональную подложку (как у кнопок левой панели `surfaceContainerHighest`)
     * для избранных иконок на главном экране, сохраняя их оригинальные цвета.
     * Padding всегда 0, чтобы `ShapeableImageView` не сжимал контур.
     */
    fun applyAppIconStyle(
        icon: ImageView,
        label: TextView,
        themed: Boolean,
        palette: M3ColorPalette
    ) {
        label.setTextColor(palette.onSurface)
        icon.setPadding(0, 0, 0, 0)
        icon.scaleType = ImageView.ScaleType.CENTER_CROP
        icon.clearColorFilter()
        icon.background = if (themed) {
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiScale.pxF(icon.context, 22f)
                setColor(palette.surfaceContainerHighest)
            }
        } else {
            null
        }
    }

    /** Извлекает доминантный цвет из `Bitmap` без аллокаций в большом размере. */
    fun extractSeedFromBitmap(bitmap: Bitmap): Int {
        val w = min(bitmap.width.coerceAtLeast(1), SAMPLE_SIZE)
        val h = min(bitmap.height.coerceAtLeast(1), SAMPLE_SIZE)
        val scaled = if (bitmap.width == w && bitmap.height == h) bitmap
        else Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== bitmap) scaled.recycle()
        return extractDominantSeedFromPixels(pixels)
    }

    /** Возвращает M3-палитру для текущих выбранных обоев (`WallpaperStore`). */
    fun currentWallpaperPalette(context: Context): M3ColorPalette {
        val selection = WallpaperStore.currentSelection(context)
        val cacheKey = if (selection == WallpaperStore.MODE_CUSTOM) {
            val file = java.io.File(context.filesDir, "custom_wallpaper.jpg")
            "custom:${file.lastModified()}:${file.length()}"
        } else {
            "preset:$selection"
        }
        paletteCache.get(cacheKey)?.let { return it }

        val seed = if (selection == WallpaperStore.MODE_CUSTOM) {
            val persisted = WallpaperStore.readCustomSeedRgb(context)
            if (persisted != null) {
                persisted
            } else {
                val bmp = WallpaperStore.peekOrLoadSeedBitmap(context)
                if (bmp != null) {
                    extractSeedFromBitmap(bmp).also { WallpaperStore.writeCustomSeedRgb(context, it) }
                } else {
                    DEFAULT_SEED_RGB
                }
            }
        } else {
            val preset = WallpaperStore.findPreset(selection)
            // Берём самый яркий/насыщенный из 3 цветов градиента пресета как seed.
            extractDominantSeedFromPixels(preset.colors)
        }
        val palette = generateDarkM3Palette(seed)
        paletteCache.put(cacheKey, palette)
        return palette
    }

    /** Локальная адаптивная палитра под обложку музыкального виджета (`cardMusic`). */
    fun paletteForAlbumArt(bitmap: Bitmap?, fallback: M3ColorPalette): M3ColorPalette {
        if (bitmap == null || bitmap.isRecycled) return fallback
        val key = "art:${bitmap.width}x${bitmap.height}:${bitmap.generationId}"
        paletteCache.get(key)?.let { return it }
        val seed = extractSeedFromBitmap(bitmap)
        val palette = generateDarkM3Palette(seed)
        paletteCache.put(key, palette)
        return palette
    }

    /**
     * Применяет палитру обоев ко всему интерфейсу лаунчера, не затрагивая `topBar`.
     */
    fun applyGlobalTheme(
        mainBinding: ActivityMainBinding,
        launcherBinding: ActivityLauncherBinding,
        palette: M3ColorPalette
    ) {
        // Navigation Rail (левый док без рамок, мягкая тональная поверхность).
        mainBinding.hotseatBg.setBackgroundColor(withColorAlpha(palette.surface, RAIL_ALPHA))
        mainBinding.tvClock.setTextColor(palette.onSurface)
        mainBinding.tvSignal.setTextColor(palette.onSurfaceVariant)

        styleAppsButton(mainBinding.btnApps, active = mainBinding.panelDrawer.isVisible, palette)
        styleNeutralTonalIcon(mainBinding.btnSettings, palette)
        styleNeutralTonalIcon(mainBinding.btnPip, palette)
        stylePrimaryTonalIcon(mainBinding.btnNavi, palette)
        styleAccentFilledIcon(mainBinding.mBackBtn, palette)

        // Всплывающее меню PiP-слотов и панели Drawer / Overview / Wallpaper.
        listOf(
            mainBinding.ivMenuPipMap,
            mainBinding.ivMenuPipDrive,
            mainBinding.ivMenuPipLmt,
            mainBinding.ivMenuPipDvr,
            mainBinding.ivMenuPipPip
        ).forEach { styleNeutralTonalIcon(it, palette) }

        tintSurfaceContainer(mainBinding.panelDrawer, palette.surfaceContainerAlpha)
        tintSurfaceContainer(mainBinding.overviewPanel, palette.surfaceContainerHighAlpha)
        tintSurfaceContainer(mainBinding.wallpaperPanel, palette.surfaceContainerHighAlpha)
        mainBinding.cardOnboarding.setCardBackgroundColor(palette.surfaceContainerHigh)
        mainBinding.cardOnboarding.strokeWidth = 0
        mainBinding.tvOnboardingTitle.setTextColor(palette.onSurface)
        mainBinding.tvOnboardingMessage.setTextColor(palette.onSurfaceVariant)
        styleTonalTextButton(mainBinding.btnOnboardingSkip, palette)
        styleNeutralTonalIcon(mainBinding.btnDrawerClose, palette)
        mainBinding.tilDrawerSearch.boxBackgroundColor = palette.surfaceContainerHigh
        mainBinding.tilDrawerSearch.setStartIconTintList(ColorStateList.valueOf(palette.onSurfaceVariant))
        mainBinding.etDrawerSearch.setTextColor(palette.onSurface)
        mainBinding.etDrawerSearch.setHintTextColor(palette.onSurfaceVariant)
        styleTonalTextButton(mainBinding.wallpaperButton, palette)
        styleTonalTextButton(mainBinding.settingsButton, palette)
        styleTonalTextButton(mainBinding.btnWallpaperGallery, palette)
        stylePrimaryFilledTextButton(mainBinding.btnWallpaperDone, palette)

        // Полупрозрачные тональные карточки без контурной обводки (strokeWidth = 0).
        listOf(
            launcherBinding.cardMusic,
            launcherBinding.cardBtAv,
            launcherBinding.pipContainer,
            launcherBinding.cardApps,
            launcherBinding.cardRadio,
            launcherBinding.cardRadioOnline
        ).forEach { card ->
            card.setCardBackgroundColor(palette.surfaceContainerAlpha)
            card.strokeWidth = 0
            card.rippleColor = ColorStateList.valueOf(palette.rippleOnSurface)
        }

        // Фон внутри PiP-заглушки (градиент без жёсткой рамки) и осмысленный статус ожидания.
        launcherBinding.pipMapBg.background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(palette.surfaceLowest, palette.surfaceContainer, palette.surface)
        )
        launcherBinding.ivPipPlaceholderIcon.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiScale.pxF(launcherBinding.ivPipPlaceholderIcon.context, 26f)
            setColor(palette.secondaryContainer)
        }
        launcherBinding.ivPipPlaceholderIcon.imageTintList =
            ColorStateList.valueOf(palette.onSecondaryContainer)
        launcherBinding.tvPipStatusTitle.setTextColor(palette.onSurface)
        launcherBinding.tvPipHint.setTextColor(palette.onSurfaceVariant)
        launcherBinding.tvPipApp.setTextColor(palette.primary)

        // Карточка BT-аудио.
        launcherBinding.tvBtAvHeader.setTextColor(palette.primary)
        launcherBinding.tvBtTitle.setTextColor(palette.onSurface)
        launcherBinding.tvBtArtist.setTextColor(palette.onSurfaceVariant)
        launcherBinding.tvBtDevice.setTextColor(palette.onSurfaceVariant)
        launcherBinding.tvBtCur.setTextColor(palette.onSurfaceVariant)
        launcherBinding.tvBtTotal.setTextColor(palette.onSurfaceVariant)
        styleNeutralTonalIcon(launcherBinding.btnBtAvBack, palette)
        styleNeutralTonalIcon(launcherBinding.btnBtAvPrev, palette)
        styleAccentFilledIcon(launcherBinding.btnBtAvPlay, palette)
        styleNeutralTonalIcon(launcherBinding.btnBtAvNext, palette)
        styleProgress(launcherBinding.btProgress, palette)

        // Карточки нижней панели («Приложения», FM и Online радио).
        launcherBinding.tvAppsTitle.setTextColor(palette.onSurfaceVariant)
        applyRadioAccent(launcherBinding, logoBitmap = null, globalPalette = palette)
        applyOnlineRadioAccent(launcherBinding, coverBitmap = null, globalPalette = palette)
    }

    /** Локально перекрашивает виджет FM-радио под логотип станции (или палитру обоев). */
    fun applyRadioAccent(
        launcherBinding: ActivityLauncherBinding,
        logoBitmap: Bitmap?,
        globalPalette: M3ColorPalette
    ) {
        val p = paletteForAlbumArt(logoBitmap, globalPalette)
        launcherBinding.cardRadio.setCardBackgroundColor(p.surfaceContainerAlpha)
        launcherBinding.tvRadioTitle.setTextColor(p.onSurfaceVariant)
        launcherBinding.tvFreq.setTextColor(p.onSurface)
        launcherBinding.tvRadioPs.setTextColor(p.onSurfaceVariant)
        styleNeutralTonalIcon(launcherBinding.btnRadioPrev, p)
        styleAccentFilledIcon(launcherBinding.btnRadioPlay, p)
        styleNeutralTonalIcon(launcherBinding.btnRadioNext, p)
        styleRadioModeToggle(
            isFmActive = true,
            fmBtn = launcherBinding.btnRadioFm,
            onlineBtn = launcherBinding.btnRadioOnline,
            palette = p
        )
    }

    /** Локально перекрашивает виджет онлайн-радио под обложку трансляции (или палитру обоев). */
    fun applyOnlineRadioAccent(
        launcherBinding: ActivityLauncherBinding,
        coverBitmap: Bitmap?,
        globalPalette: M3ColorPalette
    ) {
        val p = paletteForAlbumArt(coverBitmap, globalPalette)
        launcherBinding.cardRadioOnline.setCardBackgroundColor(p.surfaceContainerAlpha)
        launcherBinding.tvOnlineRadioTitle.setTextColor(p.onSurfaceVariant)
        launcherBinding.tvOnlineTitle.setTextColor(p.onSurface)
        launcherBinding.tvOnlineMessage.setTextColor(p.onSurfaceVariant)
        styleNeutralTonalIcon(launcherBinding.btnOnlinePrev, p)
        styleAccentFilledIcon(launcherBinding.btnOnlinePlay, p)
        styleNeutralTonalIcon(launcherBinding.btnOnlineNext, p)
        styleRadioModeToggle(
            isFmActive = false,
            fmBtn = launcherBinding.btnOnlineToFm,
            onlineBtn = launcherBinding.btnOnlineModeActive,
            palette = p
        )
    }

    /** Локально перекрашивает виджет музыки (`cardMusic`) под текущую обложку трека. */
    fun applyMusicAccent(
        launcherBinding: ActivityLauncherBinding,
        artBitmap: Bitmap?,
        globalPalette: M3ColorPalette
    ) {
        val p = paletteForAlbumArt(artBitmap, globalPalette)
        launcherBinding.cardMusic.setCardBackgroundColor(p.surfaceContainerAlpha)
        launcherBinding.musicScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                withColorAlpha(p.surfaceLowest, SCRIM_TOP_ALPHA),
                withColorAlpha(p.surfaceLowest, SCRIM_MID_ALPHA),
                withColorAlpha(p.surfaceLowest, SCRIM_BOT_ALPHA)
            )
        ).apply {
            cornerRadius = UiScale.dim(launcherBinding.musicScrim.context, R.dimen.corner_card)
        }
        launcherBinding.tvTrack.setTextColor(p.onSurface)
        launcherBinding.tvArtist.setTextColor(p.onSurfaceVariant)
        launcherBinding.tvPlayCur.setTextColor(p.onSurface)
        launcherBinding.tvPlayTotal.setTextColor(p.onSurfaceVariant)

        styleFloatingMediaButton(launcherBinding.btnBt, p)
        styleFloatingMediaButton(launcherBinding.btnCloud, p)
        styleFloatingMediaButton(launcherBinding.btnPrev, p)
        styleAccentFilledIcon(launcherBinding.btnPlay, p)
        styleFloatingMediaButton(launcherBinding.btnNext, p)
        styleProgress(launcherBinding.musicProgress, p)
    }

    /** Применяет тональную палитру обоев в `SettingsActivity`. */
    fun applySettingsTheme(binding: ActivitySettingsBinding, palette: M3ColorPalette) {
        binding.settingsRoot.setBackgroundColor(palette.surfaceLowest)
        binding.settingsToolbar.setBackgroundColor(palette.surface)
        binding.tvSettingsTitle.setTextColor(palette.onSurface)
        listOf(
            binding.cardSettingsPipMain,
            binding.cardSettingsTopBar,
            binding.cardSettingsPipSlots,
            binding.cardSettingsDock,
            binding.cardSettingsUpdates,
            binding.cardSettingsLauncher
        ).forEach { card: MaterialCardView ->
            card.setCardBackgroundColor(palette.surfaceContainer)
            card.strokeWidth = 0
        }
        styleTonalTextButton(binding.btnPickPipMain, palette)
        styleTonalTextButton(binding.btnVoltOffsetMinus, palette)
        styleTonalTextButton(binding.btnVoltOffsetPlus, palette)
        stylePrimaryFilledTextButton(binding.btnApplyPip, palette)
        styleTonalTextButton(binding.btnDockExport, palette)
        styleTonalTextButton(binding.btnDockReset, palette)
        styleTonalTextButton(binding.btnCheckUpdates, palette)
        styleTonalTextButton(binding.btnSwitchLauncher, palette)
    }

    /**
     * Морфинг главной кнопки воспроизведения (M3 Expressive):
     * скруглённый квадрат (squircle) в паузе ↔ круг (pill/circle) во время воспроизведения.
     */
    fun setPlayButtonMorph(button: MaterialButton, playing: Boolean) {
        val prev = button.getTag(R.id.tag_morph_playing) as? Boolean
        button.setTag(R.id.tag_morph_playing, playing)
        val sizePx = button.height.takeIf { it > 0 }
            ?: button.layoutParams?.height?.takeIf { it > 0 }
            ?: 104
        val squircleRadius = UiScale.dimPx(button.context, R.dimen.corner_squircle)
        val targetRadius = if (playing) sizePx / 2 else squircleRadius

        if (prev == null || !button.isAttachedToWindow || button.height <= 0) {
            if (button.cornerRadius != targetRadius) {
                button.cornerRadius = targetRadius
            }
            return
        }
        if (prev == playing) return

        (button.getTag(R.id.tag_morph_animator) as? android.animation.ValueAnimator)?.cancel()
        val anim = android.animation.ValueAnimator.ofInt(button.cornerRadius, targetRadius).apply {
            duration = 220L
            interpolator = androidx.interpolator.view.animation.FastOutSlowInInterpolator()
            addUpdateListener { va ->
                button.cornerRadius = va.animatedValue as Int
            }
            start()
        }
        button.setTag(R.id.tag_morph_animator, anim)
    }

    /** Отменяет активные аниматоры морфинга кнопок (например, в `onPause()`). */
    fun cancelMorphAnimators(vararg buttons: MaterialButton) {
        for (button in buttons) {
            (button.getTag(R.id.tag_morph_animator) as? android.animation.ValueAnimator)?.let { anim ->
                anim.cancel()
                button.setTag(R.id.tag_morph_animator, null)
            }
        }
    }

    /**
     * Включает волну на прогресс-баре при воспроизведении и выпрямляет линию на паузе.
     * В `material:1.14.0` `LinearDrawingDelegate` перестраивает кэш волнового пути только при
     * смене `wavelengthDeterminate` или ширины, поэтому меняем также `wavelengthDeterminate`.
     */
    fun setWavePlaying(indicator: LinearProgressIndicator, playing: Boolean) {
        val targetWavelength = if (playing) UiScale.px(indicator.context, WAVY_LENGTH_PX).coerceAtLeast(8) else 0
        val targetAmplitude = if (playing) UiScale.px(indicator.context, WAVY_AMPLITUDE_PX).coerceAtLeast(1) else 0
        val targetSpeed = if (playing) UiScale.px(indicator.context, WAVY_SPEED_PX).coerceAtLeast(1) else 0
        var changed = false
        if (indicator.wavelengthDeterminate != targetWavelength ||
            indicator.wavelengthIndeterminate != targetWavelength
        ) {
            indicator.setWavelength(targetWavelength)
            changed = true
        }
        if (indicator.waveAmplitude != targetAmplitude) {
            indicator.waveAmplitude = targetAmplitude
            changed = true
        }
        if (indicator.waveSpeed != targetSpeed) {
            indicator.waveSpeed = targetSpeed
            changed = true
        }
        if (changed) {
            if (playing) {
                indicator.setWaveAmplitudeRampProgressMin(0.02f)
                indicator.setWaveAmplitudeRampProgressMax(0.98f)
                val p = indicator.progress
                if (p in 21..979) {
                    indicator.setProgressCompat(p - 1, false)
                    indicator.setProgressCompat(p, true)
                } else {
                    indicator.setProgressCompat(p, true)
                }
            } else {
                indicator.setProgressCompat(indicator.progress, false)
            }
            indicator.invalidate()
        }
    }

    private fun tintSurfaceContainer(view: View, color: Int) {
        val bg = view.background
        if (bg is GradientDrawable) {
            bg.mutate()
            bg.setColor(color)
        } else {
            view.setBackgroundColor(color)
        }
    }

    private fun styleProgress(indicator: LinearProgressIndicator, p: M3ColorPalette) {
        indicator.setIndicatorColor(p.primary)
        indicator.trackColor = withColorAlpha(p.onSurface, 0x38)
    }

    /** Подсветка и форма кнопки App Drawer: активная `primary` squircle ↔ нейтральный круг. */
    fun styleAppsButton(btn: MaterialButton, active: Boolean, p: M3ColorPalette) {
        if (active) {
            btn.backgroundTintList = ColorStateList.valueOf(p.primary)
            btn.iconTint = ColorStateList.valueOf(p.onPrimary)
            btn.rippleColor = ColorStateList.valueOf(p.rippleOnPrimary)
            btn.cornerRadius = UiScale.px(btn.context, 36)
        } else {
            styleNeutralTonalIcon(btn, p)
            btn.cornerRadius = UiScale.px(btn.context, 80)
        }
    }

    private fun stylePrimaryTonalIcon(btn: MaterialButton, p: M3ColorPalette) {
        btn.backgroundTintList = ColorStateList.valueOf(p.secondaryContainer)
        btn.iconTint = ColorStateList.valueOf(p.onSecondaryContainer)
        btn.rippleColor = ColorStateList.valueOf(p.rippleOnSurface)
    }

    private fun styleNeutralTonalIcon(btn: MaterialButton, p: M3ColorPalette) {
        btn.backgroundTintList = ColorStateList.valueOf(p.surfaceContainerHighest)
        btn.iconTint = ColorStateList.valueOf(p.onSurface)
        btn.rippleColor = ColorStateList.valueOf(p.rippleOnSurface)
    }

    private fun styleFloatingMediaButton(btn: MaterialButton, p: M3ColorPalette) {
        btn.backgroundTintList = ColorStateList.valueOf(withColorAlpha(p.surfaceContainerHigh, FLOATING_SCRIM_ALPHA))
        btn.iconTint = ColorStateList.valueOf(p.onSurface)
        btn.rippleColor = ColorStateList.valueOf(p.rippleOnSurface)
    }

    private fun styleAccentFilledIcon(btn: MaterialButton, p: M3ColorPalette) {
        btn.backgroundTintList = ColorStateList.valueOf(p.primaryContainer)
        btn.iconTint = ColorStateList.valueOf(p.onPrimaryContainer)
        btn.rippleColor = ColorStateList.valueOf(p.rippleOnPrimary)
    }

    private fun stylePrimaryFilledTextButton(btn: MaterialButton, p: M3ColorPalette) {
        btn.backgroundTintList = ColorStateList.valueOf(p.primary)
        btn.setTextColor(p.onPrimary)
        btn.iconTint = ColorStateList.valueOf(p.onPrimary)
        btn.rippleColor = ColorStateList.valueOf(p.rippleOnPrimary)
    }

    private fun styleTonalTextButton(btn: MaterialButton, p: M3ColorPalette) {
        btn.backgroundTintList = ColorStateList.valueOf(p.secondaryContainer)
        btn.setTextColor(p.onSecondaryContainer)
        btn.iconTint = ColorStateList.valueOf(p.onSecondaryContainer)
        btn.rippleColor = ColorStateList.valueOf(p.rippleOnSurface)
    }

    private fun styleRadioModeToggle(
        isFmActive: Boolean,
        fmBtn: MaterialButton,
        onlineBtn: MaterialButton,
        palette: M3ColorPalette
    ) {
        val activeBg = ColorStateList.valueOf(palette.primaryContainer)
        val activeFg = palette.onPrimaryContainer
        val idleBg = ColorStateList.valueOf(palette.surfaceContainerHighest)
        val idleFg = palette.onSurfaceVariant

        fmBtn.backgroundTintList = if (isFmActive) activeBg else idleBg
        fmBtn.setTextColor(if (isFmActive) activeFg else idleFg)
        fmBtn.rippleColor = ColorStateList.valueOf(palette.rippleOnSurface)

        onlineBtn.backgroundTintList = if (!isFmActive) activeBg else idleBg
        onlineBtn.setTextColor(if (!isFmActive) activeFg else idleFg)
        onlineBtn.rippleColor = ColorStateList.valueOf(palette.rippleOnSurface)
    }
}
