package com.android.launcher9

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.DisplayMetrics
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Жёсткий кэш иконок приложений: LruCache до 8 МБ, битмапы даунскейлятся
 * под фактический размер View (см. PLAN.md шаг 4.4).
 *
 * Кэш читается/пишется параллельно (док + сетка App Drawer), поэтому все
 * обращения идут под [loadLock]: один и тот же пакет не декодируется дважды,
 * а промежуточный битмап освобождается сразу после даунскейла.
 */
class IconCache(private val context: Context) {

    companion object {
        private const val MAX_BYTES = 8 * 1024 * 1024
        private const val DEFAULT_ICON_PX = 96
    }

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** Сериализует «проверил кэш → декодировал → положил», чтобы не дублировать работу. */
    private val loadLock = Mutex()

    /**
     * Загрузка иконки пакета.
     * @param sizePx целевая длинная сторона в пикселях (density = 1.0 на ГУ).
     * @param stripBackdrop убрать светлую/белую подложку (для единой плашки в доке).
     * @return битмап из кэша или null, если пакет недоступен.
     */
    suspend fun load(packageName: String, sizePx: Int, stripBackdrop: Boolean = false): Bitmap? {
        val (componentKey, iconRes) = resolveIconSpec(packageName)
        val key = "$packageName@$sizePx#${if (stripBackdrop) "fg" else "full"}#$componentKey:$iconRes"
        cache.get(key)?.let { return it }
        // Фактическое декодирование — в IO; критическая секция максимально короткая.
        val decoded = withContext(Dispatchers.IO) { decode(packageName, sizePx, stripBackdrop, iconRes) }
            ?: return null
        return loadLock.withLock {
            // Пока декодировали, другая корутина могла уже положить эту иконку.
            val existing = cache.get(key)
            if (existing != null) {
                if (existing !== decoded && !decoded.isRecycled) decoded.recycle()
                existing
            } else {
                cache.put(key, decoded)
                decoded
            }
        }
    }

    fun clear() = cache.evictAll()

    private fun resolveIconSpec(packageName: String): Pair<String, Int> {
        val pm = context.packageManager
        return runCatching {
            val launchInfo = pm.getLaunchIntentForPackage(packageName)?.resolveActivityInfo(pm, 0)
            val launchRes = launchInfo?.iconResource?.takeIf { it != 0 }
            val appIcon = pm.getApplicationInfo(packageName, 0).icon
            val iconRes = launchRes ?: appIcon
            val compName = launchInfo?.name.orEmpty()
            compName to iconRes
        }.getOrDefault("" to 0)
    }

    private fun decode(packageName: String, sizePx: Int, stripBackdrop: Boolean, iconRes: Int): Bitmap? {
        val drawable = loadHighResIconDrawable(packageName, iconRes) ?: return null
        if (stripBackdrop && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && drawable is AdaptiveIconDrawable) {
            val fg = drawable.foreground
            if (fg != null) {
                val target = sizePx.coerceAtLeast(DEFAULT_ICON_PX)
                val out = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val expand = target / 5
                fg.setBounds(-expand, -expand, target + expand, target + expand)
                fg.draw(canvas)
                val transparentCorners =
                    ((out.getPixel(2, 2) ushr 24) and 0xFF) < 24 &&
                        ((out.getPixel(target - 3, 2) ushr 24) and 0xFF) < 24 &&
                        ((out.getPixel(2, target - 3) ushr 24) and 0xFF) < 24 &&
                        ((out.getPixel(target - 3, target - 3) ushr 24) and 0xFF) < 24
                if (transparentCorners) return out
                val knockout = knockOutWhiteBackdropIfNeeded(out)
                if (!out.isRecycled) out.recycle()
                if (knockout != null) return knockout
            }
        }
        val targetPx = sizePx.coerceAtLeast(DEFAULT_ICON_PX)
        val source = drawable.toOwnedBitmap(targetPx) ?: return null
        val maxSide = maxOf(source.width, source.height)
        val scaled = if (maxSide <= sizePx || maxSide <= 0) {
            source
        } else {
            // Пропорциональный даунскейл: иконка не должна «квадратиться».
            val scale = sizePx.toFloat() / maxSide
            val s = Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true,
            )
            if (s !== source && !source.isRecycled) source.recycle()
            s
        }
        if (stripBackdrop) {
            val knockout = knockOutWhiteBackdropIfNeeded(scaled)
            if (knockout != null) {
                if (knockout !== scaled && !scaled.isRecycled) scaled.recycle()
                return knockout
            }
        }
        return scaled
    }

    /**
     * Если иконка (например Google Play) представляет собой цветной символ на белом квадрате,
     * удаляет белый фон, чтобы значок лёг поверх единой тональной плашки `surfaceContainerHighest`.
     */
    private fun knockOutWhiteBackdropIfNeeded(bitmap: Bitmap): Bitmap? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 24 || h < 24) return null
        val samplePts = intArrayOf(
            w / 2, h / 8,
            w / 2, h - 1 - h / 8,
            w / 8, h / 2,
            w - 1 - w / 8, h / 2,
        )
        for (i in samplePts.indices step 2) {
            val c = bitmap.getPixel(samplePts[i], samplePts[i + 1])
            val a = (c ushr 24) and 0xFF
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            if (a < 200 || minOf(r, g, b) < 225 || maxOf(r, g, b) - minOf(r, g, b) > 22) return null
        }
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var nonEmpty = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            val a = (c ushr 24) and 0xFF
            if (a == 0) continue
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val minRgb = minOf(r, g, b)
            if (minRgb >= 245) {
                pixels[i] = 0
            } else if (minRgb > 225) {
                val keepRatio = (245f - minRgb) / 20f
                val newA = (a * keepRatio).toInt().coerceIn(0, 255)
                pixels[i] = (newA shl 24) or (c and 0x00FFFFFF)
                if (newA > 16) nonEmpty++
            } else {
                nonEmpty++
            }
        }
        if (nonEmpty < (w * h) / 40) return null
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Растеризует Drawable в битмап, которым владеет кэш.
     *
     * `getApplicationIcon()` для ресурсных иконок возвращает BitmapDrawable,
     * чей Bitmap разделяется кэшем Resources/ConstantState между всеми
     * вызовами. Такой битмап нельзя класть в кэш (его освободит clear()/evict)
     * и нельзя рециклить: параллельный `load()` того же пакета получит тот же
     * самый Bitmap. Поэтому для BitmapDrawable всегда делаем собственную копию.
     */
    private fun loadHighResIconDrawable(packageName: String, iconRes: Int): Drawable? {
        val pm = context.packageManager
        val hiRes = runCatching {
            if (iconRes != 0) {
                val appInfo = pm.getApplicationInfo(packageName, 0)
                val res = pm.getResourcesForApplication(appInfo)
                res.getDrawableForDensity(iconRes, DisplayMetrics.DENSITY_XXXHIGH, null)
            } else {
                null
            }
        }.getOrNull()
        if (hiRes != null) return hiRes
        return runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
    }

    private fun Drawable.toOwnedBitmap(targetSizePx: Int): Bitmap? {
        if (this is BitmapDrawable) {
            val shared = bitmap
            if (shared != null) {
                val cfg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    shared.config == Bitmap.Config.HARDWARE
                ) {
                    Bitmap.Config.ARGB_8888
                } else {
                    shared.config ?: Bitmap.Config.ARGB_8888
                }
                // copy() = отдельный битмап; null при OOM — иконку просто пропускаем.
                return shared.copy(cfg, false)
            }
        }
        val iw = intrinsicWidth
        val ih = intrinsicHeight
        val (width, height) = if (iw > 0 && ih > 0) {
            val maxSide = maxOf(iw, ih)
            val scale = targetSizePx.toFloat() / maxSide
            (iw * scale).toInt().coerceAtLeast(1) to (ih * scale).toInt().coerceAtLeast(1)
        } else {
            targetSizePx to targetSizePx
        }
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        setBounds(0, 0, width, height)
        draw(canvas)
        return result
    }
}
