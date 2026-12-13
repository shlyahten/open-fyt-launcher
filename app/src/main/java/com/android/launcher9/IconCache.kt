package com.android.launcher9

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Жёсткий кэш иконок приложений: LruCache до 8 МБ, битмапы даунскейлятся
 * под фактический размер View (см. PLAN.md шаг 4.4).
 */
class IconCache(private val context: Context) {

    companion object {
        private const val MAX_BYTES = 8 * 1024 * 1024
    }

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    suspend fun load(packageName: String, sizePx: Int): Bitmap? = withContext(Dispatchers.IO) {
        val key = "$packageName@$sizePx"
        cache.get(key)?.let { return@withContext it }
        val drawable = try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (t: Throwable) {
            return@withContext null
        }
        val bitmap = drawable.toBitmap()
        val maxSide = maxOf(bitmap.width, bitmap.height)
        val scaled = if (maxSide > sizePx && maxSide > 0) {
            // Пропорциональный даунскейл: иконка не должна «квадратиться».
            val scale = sizePx.toFloat() / maxSide
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        cache.put(key, scaled)
        scaled
    }

    fun clear() = cache.evictAll()

    private fun Drawable.toBitmap(): Bitmap {
        if (this is BitmapDrawable && bitmap != null) {
            return bitmap
        }
        val width = intrinsicWidth.takeIf { it > 0 } ?: 96
        val height = intrinsicHeight.takeIf { it > 0 } ?: 96
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        setBounds(0, 0, width, height)
        draw(canvas)
        return result
    }
}
