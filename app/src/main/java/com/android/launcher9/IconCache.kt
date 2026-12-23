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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Жёсткий кэш иконок приложений: LruCache до 8 МБ, битмапы даунскейлятся
 * под фактический размер View (см. PLAN.md шаг 4.4).
 *
 * Ключ кэша стандартизован как `$packageName@$sizePx#${if (stripBackdrop) "fg" else "full"}`,
 * поэтому попадание в кэш выполняется за O(1) без IPC в PackageManager.
 * Промахи кэша дедуплицируются по ключу через [inFlight] и декодируются в изолированном
 * [decodeScope] ([Dispatchers.IO]), чтобы отмена одного вызывающего не срывала декодирование для других.
 */
class IconCache(private val context: Context) {

    companion object {
        private const val MAX_BYTES = 8 * 1024 * 1024
        private const val DEFAULT_ICON_PX = 96

        internal fun cacheKey(packageName: String, sizePx: Int, stripBackdrop: Boolean): String =
            "$packageName@$sizePx#${if (stripBackdrop) "fg" else "full"}"
    }

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightLock = Any()
    private val inFlight = HashMap<String, CompletableDeferred<Bitmap?>>()
    private val packageEpoch = HashMap<String, Long>()
    private var globalEpoch = 0L

    /** Синхронная проверка кэша (O(1), без Binder IPC и IO). */
    fun peek(packageName: String, sizePx: Int, stripBackdrop: Boolean = false): Bitmap? =
        cache.get(cacheKey(packageName, sizePx, stripBackdrop))?.takeIf { !it.isRecycled }

    /**
     * Загрузка иконки пакета.
     * @param sizePx целевая длинная сторона в пикселях (density = 1.0 на ГУ).
     * @param stripBackdrop убрать светлую/белую подложку (для единой плашки в доке).
     * @return битмап из кэша или null, если пакет недоступен.
     */
    suspend fun load(packageName: String, sizePx: Int, stripBackdrop: Boolean = false): Bitmap? {
        val key = cacheKey(packageName, sizePx, stripBackdrop)
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        var isOwner = false
        var startGlobalEpoch = 0L
        var startPkgEpoch = 0L
        val deferred = synchronized(inFlightLock) {
            cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
            inFlight[key] ?: CompletableDeferred<Bitmap?>().also { created ->
                inFlight[key] = created
                isOwner = true
                startGlobalEpoch = globalEpoch
                startPkgEpoch = packageEpoch[packageName] ?: 0L
            }
        }
        if (isOwner) {
            decodeScope.launch {
                var result: Bitmap? = null
                try {
                    val (_, iconRes) = resolveIconSpec(packageName)
                    val decoded = decode(packageName, sizePx, stripBackdrop, iconRes)
                    if (decoded != null) {
                        synchronized(inFlightLock) {
                            val sameEpoch = globalEpoch == startGlobalEpoch &&
                                (packageEpoch[packageName] ?: 0L) == startPkgEpoch
                            if (sameEpoch) {
                                cache.put(key, decoded)
                                result = decoded
                            } else {
                                if (!decoded.isRecycled) decoded.recycle()
                                result = cache.get(key)?.takeIf { !it.isRecycled }
                            }
                        }
                    }
                } finally {
                    synchronized(inFlightLock) {
                        if (inFlight[key] === deferred) {
                            inFlight.remove(key)
                        }
                    }
                    deferred.complete(result)
                }
            }
        }
        return deferred.await()
    }

    /** Удаляет все закэшированные размеры иконок пакета (вызывается при `PACKAGE_*`). */
    fun evictPackage(packageName: String) {
        if (packageName.isBlank()) return
        val prefix = "$packageName@"
        synchronized(inFlightLock) {
            packageEpoch[packageName] = (packageEpoch[packageName] ?: 0L) + 1L
            inFlight.keys.removeAll { it.startsWith(prefix) }
            for (key in cache.snapshot().keys) {
                if (key.startsWith(prefix)) {
                    cache.remove(key)
                }
            }
        }
    }

    fun clear() {
        synchronized(inFlightLock) {
            globalEpoch++
            packageEpoch.clear()
            inFlight.clear()
            cache.evictAll()
        }
    }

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
