package com.android.launcher9

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Обложки без Glide/Picasso/Coil: отдельный LruCache, декодирование только
 * BitmapFactory.Options: inJustDecodeBounds -> расчёт inSampleSize под целевой
 * 504×632, inPreferredConfig = ARGB_8888 (качество важнее, память не лимитирует).
 * Потоки закрываются, задачи в корутинах IO.
 */
object ArtworkLoader {

    private const val MAX_BYTES = 8 * 1024 * 1024
    /** Лимит на тело ответа: MAX_BYTES ограничивает кэш, а не загрузку. */
    private const val MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024
    const val TARGET_W = 504
    const val TARGET_H = 632

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun peek(key: String?): Bitmap? = key?.let { cache.get(it) }

    /** Положить готовый битмап (NLS/MediaSession): даунскейл + ARGB_8888.
     * ВНИМАНИЕ: внешний Bitmap (из MediaSession/Notification) НЕ ресайклится —
     * он может быть разделён с системным кэшем. И если downscale вернул тот же
     * объект (уже ARGB_8888 и не требует масштабирования), кэшируем собственную
     * копию, чтобы не зависеть от жизненного цикла чужого Bitmap.
     */
    fun put(key: String, source: Bitmap) {
        val scaled = downscale(source)
        val owned = if (scaled === source) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: scaled
        } else {
            scaled
        }
        cache.put(key, owned)
    }

    fun clear() = cache.evictAll()

    suspend fun loadFile(path: String?): Bitmap? {
        if (path.isNullOrBlank()) return null
        cache.get(path)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) { fit(decodeFile(path)) } ?: return null
        cache.put(path, bitmap)
        return bitmap
    }

    suspend fun loadUri(context: Context, uri: Uri?): Bitmap? {
        if (uri == null) return null
        val key = uri.toString()
        cache.get(key)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { fit(decodeStream(it)) }
            }.getOrNull()
        } ?: return null
        cache.put(key, bitmap)
        return bitmap
    }

    suspend fun loadUrl(url: String?): Bitmap? {
        if (url.isNullOrBlank() || !url.startsWith("http")) return null
        cache.get(url)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) { fit(decodeUrl(url)) } ?: return null
        cache.put(url, bitmap)
        return bitmap
    }

    /** Приводит декодированный битмап к целевому размеру; исходник освобождает. */
    private fun fit(raw: Bitmap?): Bitmap? {
        if (raw == null) return null
        val fitted = downscale(raw)
        if (fitted !== raw) raw.recycle()
        return fitted
    }

    /** Даунскейл под 504×632 (вписывание, без обрезки) в ARGB_8888. */
    fun downscale(source: Bitmap): Bitmap {
        val scale = minOf(
            TARGET_W.toFloat() / source.width.coerceAtLeast(1),
            TARGET_H.toFloat() / source.height.coerceAtLeast(1)
        )
        val w = if (scale < 1f) (source.width * scale).toInt().coerceAtLeast(1) else source.width
        val h = if (scale < 1f) (source.height * scale).toInt().coerceAtLeast(1) else source.height
        val scaled = if (w == source.width && h == source.height) source
            else Bitmap.createScaledBitmap(source, w, h, true)
        if (scaled.config == Bitmap.Config.ARGB_8888) return scaled
        val converted = scaled.copy(Bitmap.Config.ARGB_8888, false)
        if (converted != null && scaled !== source) scaled.recycle()
        return converted ?: scaled
    }

    private fun decodeFile(path: String): Bitmap? {
        val file = File(path)
        if (!file.exists() || !file.canRead()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val options = sampleOptions(bounds.outWidth, bounds.outHeight)
            BitmapFactory.decodeFile(path, options)
        }.getOrNull()
    }

    private fun decodeStream(input: java.io.InputStream): Bitmap? {
        val bytes = readBounded(input) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = sampleOptions(bounds.outWidth, bounds.outHeight)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /** Чтение ответа с жёстким лимитом (защита от OOM на большом/чужом URL). */
    private fun readBounded(input: java.io.InputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > MAX_DOWNLOAD_BYTES) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun decodeUrl(url: String): Bitmap? {
        var connection: HttpURLConnection? = null
        return runCatching {
            connection = URL(url).openConnection() as HttpURLConnection
            connection?.connectTimeout = 8000
            connection?.readTimeout = 8000
            connection?.inputStream?.use { decodeStream(it) }
        }.getOrNull().also { connection?.disconnect() }
    }

    private fun sampleOptions(srcW: Int, srcH: Int): BitmapFactory.Options {
        var sample = 1
        while ((srcW / sample > TARGET_W * 2) || (srcH / sample > TARGET_H * 2)) {
            sample *= 2
        }
        return BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    }
}
