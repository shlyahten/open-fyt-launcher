package com.android.launcher9

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Обложки без Glide/Picasso/Coil: отдельный LruCache, декодирование только
 * BitmapFactory.Options: inJustDecodeBounds -> расчёт inSampleSize под целевой
 * 504×688, inPreferredConfig = ARGB_8888 (качество важнее, память не лимитирует).
 * Потоки закрываются, задачи в корутинах IO.
 */
object ArtworkLoader {

    private const val MAX_BYTES = 8 * 1024 * 1024
    /** Лимит на тело ответа: MAX_BYTES ограничивает кэш, а не загрузку. */
    private const val MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024
    const val TARGET_W = 504
    const val TARGET_H = 688

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val lookupUrlCache = LruCache<String, String>(64)

    fun peek(key: String?): Bitmap? = key?.let { cache.get(it) }

    fun hasLowResArt(bitmap: Bitmap?, minDimension: Int = 360): Boolean =
        bitmap == null || maxOf(bitmap.width, bitmap.height) < minDimension

    fun isBetterOrEqual(candidate: Bitmap?, current: Bitmap?): Boolean {
        if (candidate == null) return false
        if (current == null) return true
        return candidate.width.toLong() * candidate.height >= current.width.toLong() * current.height
    }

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
        val cleanPath = path.removePrefix("file://")
        cache.get(cleanPath)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) { fit(decodeFile(cleanPath)) } ?: return null
        cache.put(cleanPath, bitmap)
        return bitmap
    }

    private sealed interface LookupOutcome {
        data class Found(val url: String) : LookupOutcome
        data object EmptyVerified : LookupOutcome
        data object TransientFailure : LookupOutcome
    }

    suspend fun lookupHighResUrl(artist: String, title: String): String? {
        val cleanArtist = artist.trim()
        val cleanTitle = title.trim()
        if (cleanArtist.isEmpty() || cleanTitle.isEmpty()) return null
        val cacheKey = "${cleanArtist.lowercase()}|${cleanTitle.lowercase()}"
        lookupUrlCache.get(cacheKey)?.let { return it.ifEmpty { null } }
        return when (val outcome = withContext(Dispatchers.IO) { fetchItunesArtworkUrl(cleanArtist, cleanTitle) }) {
            is LookupOutcome.Found -> {
                lookupUrlCache.put(cacheKey, outcome.url)
                outcome.url
            }
            LookupOutcome.EmptyVerified -> {
                lookupUrlCache.put(cacheKey, "")
                null
            }
            LookupOutcome.TransientFailure -> null
        }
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

    /** Даунскейл под 504×688 (вписывание, без обрезки) в ARGB_8888. */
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
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val options = sampleOptions(bounds.outWidth, bounds.outHeight)
                BitmapFactory.decodeFile(path, options)
            } else if (file.length() in 16..MAX_DOWNLOAD_BYTES) {
                // ru.fytmods.widgetupdater сохраняет обложки в ID3-обёртке с APIC-фреймом.
                val bytes = file.readBytes()
                val range = findEmbeddedImageRange(bytes) ?: return@runCatching null
                val len = range.last - range.first + 1
                val imgBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, range.first, len, imgBounds)
                if (imgBounds.outWidth <= 0 || imgBounds.outHeight <= 0) return@runCatching null
                val options = sampleOptions(imgBounds.outWidth, imgBounds.outHeight)
                BitmapFactory.decodeByteArray(bytes, range.first, len, options)
            } else null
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
        val out = java.io.ByteArrayOutputStream(32 * 1024)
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

    private fun fetchItunesArtworkUrl(artist: String, title: String): LookupOutcome {
        var connection: HttpURLConnection? = null
        return try {
            val term = URLEncoder.encode("$artist $title", "UTF-8")
            val req = "https://itunes.apple.com/search?term=$term&entity=song&limit=3"
            connection = (URL(req).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
            }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) return LookupOutcome.TransientFailure
            val bytes = connection.inputStream?.use { readBounded(it) }
                ?: return LookupOutcome.TransientFailure
            val results = JSONObject(String(bytes, Charsets.UTF_8)).optJSONArray("results")
                ?: return LookupOutcome.TransientFailure
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val resArtist = item.optString("artistName")
                val rawUrl = item.optString("artworkUrl100")
                if (rawUrl.isBlank()) continue
                if (matchesArtistForArt(artist, resArtist)) {
                    return LookupOutcome.Found(rawUrl.replace("100x100bb", "600x600bb"))
                }
            }
            LookupOutcome.EmptyVerified
        } catch (_: Throwable) {
            LookupOutcome.TransientFailure
        } finally {
            connection?.disconnect()
        }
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

/** Извлекает смещение JPEG (`FF D8 FF`) или PNG (`89 50 4E 47`) из ID3v2 `APIC`-файла. */
internal fun findEmbeddedImageRange(bytes: ByteArray): IntRange? {
    if (bytes.size < 16) return null
    val isId3 = bytes[0] == 'I'.code.toByte() &&
        bytes[1] == 'D'.code.toByte() &&
        bytes[2] == '3'.code.toByte()
    if (!isId3) return null
    val limit = minOf(bytes.size - 3, 4096)
    for (i in 10 until limit) {
        val b0 = bytes[i].toInt() and 0xFF
        val b1 = bytes[i + 1].toInt() and 0xFF
        val b2 = bytes[i + 2].toInt() and 0xFF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
            return i until bytes.size
        }
        val b3 = bytes[i + 3].toInt() and 0xFF
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) {
            return i until bytes.size
        }
    }
    return null
}

internal fun resolveArtworkUri(rawUri: String?): String? {
    val trimmed = rawUri?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("spotify:image:")) {
        val id = trimmed.removePrefix("spotify:image:").trim()
        return if (id.isNotEmpty()) "https://i.scdn.co/image/$id" else null
    }
    if (trimmed.contains("avatars.yandex.net") && trimmed.endsWith("/%%")) {
        return trimmed.removeSuffix("/%%") + "/600x600"
    }
    return when {
        trimmed.startsWith("https://") ||
            trimmed.startsWith("http://") ||
            trimmed.startsWith("content://") ||
            trimmed.startsWith("file://") -> trimmed
        else -> null
    }
}

internal fun matchesArtistForArt(queryArtist: String, resultArtist: String): Boolean {
    val qTokens = queryArtist.lowercase()
        .split(Regex("[\\s,;&/·]+"))
        .filter { it.length >= 2 }
    if (qTokens.isEmpty()) return false
    val target = resultArtist.lowercase()
    return qTokens.any { token -> target.contains(token) }
}
