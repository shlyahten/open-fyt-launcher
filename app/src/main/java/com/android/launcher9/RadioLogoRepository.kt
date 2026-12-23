package com.android.launcher9

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.util.LruCache
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Загрузка и кэш логотипов и названий FM-станций из каталога `fmbd` (`fmbd.txt` + `<id>.bmp`),
 * а также `content://com.syu.radio/station` и папок `RadioPC(/radio_logo)` на внешнем хранилище.
 * При недоступности провайдера/файла возвращает null (карточка показывает вектор радио).
 */
object RadioLogoRepository {
    private const val TAG = "RadioLogoRepository"
    private const val STATION_URI = "content://com.syu.radio/station"
    private const val CACHE_BYTES = 2 * 1024 * 1024 // 2 МБ (PLAN_2026-12-15_HU_RADIO)

    @Volatile
    private var fmbdIndex: Map<Int, FmbdEntry>? = null
    private val fmbdLock = Any()

    @Suppress("DEPRECATION")
    private fun fmbdDirs(): List<File> {
        val ext = Environment.getExternalStorageDirectory()
        return listOf(
            File(ext, "fmbd"),
            File("/storage/emulated/0/fmbd"),
            File("/mnt/sdcard/fmbd"),
        ).distinctBy { it.path }
    }

    @Suppress("DEPRECATION")
    private fun searchDirs(): List<File> {
        val ext = Environment.getExternalStorageDirectory()
        return buildList {
            add(File(ext, "fmbd"))
            add(File(ext, "RadioPC/radio_logo"))
            add(File(ext, "RadioPC"))
            add(File(ext, "radiologo"))
            add(File("/storage/emulated/0/fmbd"))
            add(File("/mnt/sdcard/RadioPC/radio_logo"))
            add(File("/mnt/sdcard/RadioPC"))
        }.distinctBy { it.path }
    }

    data class Result(
        val bitmap: Bitmap?,
        val resolvedPath: String?,
        val stationName: String? = null,
    )

    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    fun clear() {
        cache.evictAll()
        synchronized(fmbdLock) {
            fmbdIndex = null
        }
    }

    suspend fun loadForStation(
        context: Context,
        rawFreq: Int?,
        cachedPath: String?,
        targetPx: Int
    ): Result = withContext(Dispatchers.IO) {
        val validFreq = rawFreq?.takeIf { it > 0 && it != 0x10000 }
        val fmbdEntry = validFreq?.let { findFmbdEntry(it) }
        val fmbdFile = fmbdEntry?.let { findFmbdLogoFile(it.id) }
        val candidates = buildList {
            cachedPath?.takeIf { it.isNotBlank() }?.let { add(it) }
            fmbdFile?.absolutePath?.let { add(it) }
            if (validFreq != null) {
                queryStationLogoPath(context, validFreq)?.let { add(it) }
            }
        }.distinct()
        for (path in candidates) {
            val file = resolveLogoFile(path) ?: continue
            val key = "${file.absolutePath}@$targetPx"
            cache.get(key)?.takeIf { !it.isRecycled }?.let {
                return@withContext Result(it, file.absolutePath, fmbdEntry?.name)
            }
            val decoded = decodeSampled(file, targetPx)
            if (decoded != null) {
                cache.put(key, decoded)
                return@withContext Result(decoded, file.absolutePath, fmbdEntry?.name)
            }
        }
        Result(null, candidates.firstOrNull(), fmbdEntry?.name)
    }

    private fun findFmbdEntry(rawFreq: Int): FmbdEntry? {
        val existing = fmbdIndex
        if (existing != null) return existing[rawFreq]
        val resolved = synchronized(fmbdLock) {
            fmbdIndex ?: loadFmbdIndex().also { fmbdIndex = it }
        }
        return resolved[rawFreq]
    }

    private fun loadFmbdIndex(): Map<Int, FmbdEntry> {
        for (dir in fmbdDirs()) {
            val catalog = File(dir, "fmbd.txt")
            if (!catalog.isFile || !catalog.canRead()) continue
            val text = runCatching { catalog.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            val parsed = parseFmbdEntries(text)
            if (parsed.isNotEmpty()) {
                Log.d(TAG, "loaded ${parsed.size} stations from ${catalog.absolutePath}")
                return parsed
            }
        }
        return emptyMap()
    }

    private fun findFmbdLogoFile(id: String): File? {
        val extensions = listOf("bmp", "jpg", "jpeg", "png", "webp")
        for (dir in fmbdDirs()) {
            for (ext in extensions) {
                val f = File(dir, "$id.$ext")
                if (f.isFile && f.canRead()) return f
            }
        }
        return null
    }

    internal fun queryStationLogoPath(context: Context, rawFreq: Int): String? {
        val freqTokens = buildRadioFreqTokens(rawFreq)
        return runCatching {
            context.contentResolver.query(
                STATION_URI.toUri(),
                null,
                null,
                null,
                null
            )?.use { cursor ->
                val freqCol = findCol(cursor.columnNames, "freq", "frequency")
                val pathCol = findCol(cursor.columnNames, "path", "logo_path", "logoPath", "bk_path")
                val logoCol = findCol(cursor.columnNames, "logo", "icon")
                if (freqCol < 0 || (pathCol < 0 && logoCol < 0)) {
                    Log.d(TAG, "station columns=${cursor.columnNames.joinToString()}")
                    return@use null
                }
                while (cursor.moveToNext()) {
                    val rowFreq = cursor.getString(freqCol)?.trim().orEmpty()
                    if (rowFreq !in freqTokens) continue
                    val p = if (pathCol >= 0) cursor.getString(pathCol)?.trim().orEmpty() else ""
                    val l = if (logoCol >= 0) cursor.getString(logoCol)?.trim().orEmpty() else ""
                    val picked = p.ifBlank { l }
                    if (picked.isNotBlank()) return@use picked
                }
                null
            }
        }.onFailure {
            Log.d(TAG, "station provider unavailable: ${it.message}")
        }.getOrNull()
    }

    private fun findCol(names: Array<String>, vararg candidates: String): Int {
        for (c in candidates) {
            val idx = names.indexOfFirst { it.equals(c, ignoreCase = true) }
            if (idx >= 0) return idx
        }
        return -1
    }

    private fun resolveLogoFile(pathOrName: String): File? {
        val trimmed = pathOrName.trim()
        if (trimmed.isBlank()) return null
        val direct = File(trimmed)
        if (direct.isFile && direct.canRead()) return direct
        val names = if (trimmed.contains('.')) {
            listOf(trimmed)
        } else {
            listOf("$trimmed.png", "$trimmed.jpg", "$trimmed.webp", trimmed)
        }
        for (dir in searchDirs()) {
            for (name in names) {
                val f = File(dir, name)
                if (f.isFile && f.canRead()) return f
            }
        }
        return null
    }

    private fun decodeSampled(file: File, targetPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxSide / (sample * 2) >= targetPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()
}

internal data class FmbdEntry(
    val id: String,
    val name: String,
    val freqRaw: Int,
)

/** Парсит `/storage/emulated/0/fmbd/fmbd.txt` вида `id,city,url,name,freq|...`. */
internal fun parseFmbdEntries(raw: String): Map<Int, FmbdEntry> {
    if (raw.isBlank()) return emptyMap()
    val result = LinkedHashMap<Int, FmbdEntry>()
    for (record in raw.split('|', '\n', '\r')) {
        val trimmed = record.trim()
        if (trimmed.isEmpty()) continue
        val parts = trimmed.split(',')
        if (parts.size < 5) continue
        val id = parts[0].trim()
        val freqValue = parts.last().trim().toDoubleOrNull() ?: continue
        val name = parts[parts.size - 2].trim()
        if (id.isEmpty() || name.isEmpty()) continue
        val freqRaw = when {
            freqValue in 50.0..200.0 -> kotlin.math.round(freqValue * 100.0).toInt()
            else -> kotlin.math.round(freqValue).toInt()
        }
        if (freqRaw > 0) {
            result.putIfAbsent(freqRaw, FmbdEntry(id, name, freqRaw))
        }
    }
    return result
}

internal fun buildRadioFreqTokens(rawFreq: Int): Set<String> {
    if (rawFreq <= 0 || rawFreq == 0x10000) return emptySet()
    val tokens = mutableSetOf(rawFreq.toString())
    if (rawFreq >= 5000) {
        // FM часто хранится как 10140 (×10 кГц) или строка "101.4" / "101.40".
        tokens.add(String.format(Locale.US, "%.2f", rawFreq / 100.0))
        tokens.add(String.format(Locale.US, "%.1f", rawFreq / 100.0))
        tokens.add((rawFreq * 10).toString())
    }
    return tokens
}
