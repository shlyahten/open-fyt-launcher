package com.android.launcher9

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.View
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Хранилище статических обоев Launcher9: встроенные градиентные темы (без живых обоев)
 * и локальная копия пользовательского фото (`filesDir/custom_wallpaper.jpg`, до 2000×1200).
 */
object WallpaperStore {

    private const val PREFS = "launcher9_wallpaper"
    private const val KEY_MODE = "mode"
    private const val KEY_PRESET = "preset_id"
    private const val KEY_CUSTOM_SEED_RGB = "custom_seed_rgb"
    private const val KEY_CUSTOM_SEED_STAMP = "custom_seed_stamp"
    private const val KEY_SYS_SYNC_KEY = "sys_wallpaper_sync_key"
    private const val MODE_PRESET = "preset"
    const val MODE_CUSTOM = "custom"
    private const val CUSTOM_FILE = "custom_wallpaper.jpg"
    private const val MAX_W = 2000
    private const val MAX_H = 1200

    data class Preset(
        val id: String,
        val title: String,
        val colors: IntArray,
        val orientation: GradientDrawable.Orientation = GradientDrawable.Orientation.TOP_BOTTOM,
    )

    val PRESETS: List<Preset> = listOf(
        Preset(
            id = "aa_dark",
            title = "Android Auto",
            colors = intArrayOf(0xFF0F1113.toInt(), 0xFF15181B.toInt(), 0xFF1A1D21.toInt()),
        ),
        Preset(
            id = "stock_purple",
            title = "Teyes Космос",
            colors = intArrayOf(0xFF130E26.toInt(), 0xFF281A52.toInt(), 0xFF15244A.toInt()),
            orientation = GradientDrawable.Orientation.TL_BR,
        ),
        Preset(
            id = "midnight_blue",
            title = "Глубокий синий",
            colors = intArrayOf(0xFF091428.toInt(), 0xFF123059.toInt(), 0xFF0B1C36.toInt()),
            orientation = GradientDrawable.Orientation.TL_BR,
        ),
        Preset(
            id = "emerald_night",
            title = "Изумрудная ночь",
            colors = intArrayOf(0xFF091A17.toInt(), 0xFF123A33.toInt(), 0xFF0B2226.toInt()),
            orientation = GradientDrawable.Orientation.TL_BR,
        ),
        Preset(
            id = "amber_graphite",
            title = "Тёплый графит",
            colors = intArrayOf(0xFF181210.toInt(), 0xFF33231A.toInt(), 0xFF17161B.toInt()),
            orientation = GradientDrawable.Orientation.TL_BR,
        ),
        Preset(
            id = "crimson_carbon",
            title = "Спорт-карбон",
            colors = intArrayOf(0xFF190C10.toInt(), 0xFF3A141D.toInt(), 0xFF121318.toInt()),
            orientation = GradientDrawable.Orientation.TL_BR,
        ),
        Preset(
            id = "steel_slate",
            title = "Холодная сталь",
            colors = intArrayOf(0xFF141B23.toInt(), 0xFF253240.toInt(), 0xFF171E26.toInt()),
        ),
        Preset(
            id = "pure_black",
            title = "Глубокий чёрный",
            colors = intArrayOf(0xFF000000.toInt(), 0xFF0D0F12.toInt()),
        ),
    )

    @Volatile
    private var cachedCustomBitmap: Bitmap? = null

    fun currentSelection(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.getString(KEY_MODE, MODE_PRESET) == MODE_CUSTOM &&
            File(context.filesDir, CUSTOM_FILE).exists()
        ) {
            MODE_CUSTOM
        } else {
            prefs.getString(KEY_PRESET, PRESETS.first().id) ?: PRESETS.first().id
        }
    }

    fun selectPreset(context: Context, presetId: String) {
        val resolved = findPreset(presetId).id
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODE, MODE_PRESET)
            .putString(KEY_PRESET, resolved)
            .apply()
        clearCustomCache()
    }

    fun makePresetDrawable(preset: Preset): GradientDrawable =
        GradientDrawable(preset.orientation, preset.colors)

    fun apply(context: Context, target: View) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_MODE, MODE_PRESET) == MODE_CUSTOM) {
            val file = File(context.filesDir, CUSTOM_FILE)
            if (file.exists()) {
                val bmp = cachedCustomBitmap?.takeIf { !it.isRecycled }
                    ?: decodeCustomFile(file)?.also { cachedCustomBitmap = it }
                if (bmp != null) {
                    target.background = BitmapDrawable(context.resources, bmp)
                    return
                }
            }
        }
        clearCustomCache()
        val preset = findPreset(prefs.getString(KEY_PRESET, PRESETS.first().id))
        target.background = makePresetDrawable(preset)
    }

    /**
     * Асинхронно применяет обои без синхронного декодирования `2000×1200` JPEG на Main thread.
     * Встроенные градиенты применяются мгновенно; пользовательское фото декодируется на [Dispatchers.IO].
     */
    suspend fun applyAsync(context: Context, target: View) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_MODE, MODE_PRESET) == MODE_CUSTOM) {
            val file = File(context.filesDir, CUSTOM_FILE)
            if (file.exists()) {
                val bmp = cachedCustomBitmap?.takeIf { !it.isRecycled }
                    ?: withContext(Dispatchers.IO) { decodeCustomFile(file) }
                        ?.also { decoded ->
                            if (currentSelection(context) == MODE_CUSTOM) {
                                cachedCustomBitmap = decoded
                            }
                        }
                if (bmp != null && currentSelection(context) == MODE_CUSTOM) {
                    target.background = BitmapDrawable(context.resources, bmp)
                    syncSystemWallpaperIfNeeded(context, "custom:${customFileStamp(file)}", file, null)
                    return
                }
            }
        }
        clearCustomCache()
        val preset = findPreset(prefs.getString(KEY_PRESET, PRESETS.first().id))
        target.background = makePresetDrawable(preset)
        syncSystemWallpaperIfNeeded(context, "preset:${preset.id}", null, preset)
    }

    private suspend fun syncSystemWallpaperIfNeeded(
        context: Context,
        syncKey: String,
        customFile: File?,
        preset: Preset?,
    ) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_SYS_SYNC_KEY, null) == syncKey) return
        val appCtx = context.applicationContext
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val wm = WallpaperManager.getInstance(appCtx)
                if (customFile != null) {
                    FileInputStream(customFile).use { stream ->
                        wm.setStream(stream, null, false, WallpaperManager.FLAG_SYSTEM)
                    }
                } else if (preset != null) {
                    val dm = appCtx.resources.displayMetrics
                    val wpW = maxOf(dm.widthPixels, dm.heightPixels).coerceIn(640, MAX_W)
                    val wpH = minOf(dm.widthPixels, dm.heightPixels).coerceIn(480, MAX_H)
                    val bmp = Bitmap.createBitmap(wpW, wpH, Bitmap.Config.ARGB_8888)
                    try {
                        val canvas = Canvas(bmp)
                        val drawable = makePresetDrawable(preset)
                        drawable.setBounds(0, 0, wpW, wpH)
                        drawable.draw(canvas)
                        wm.setBitmap(bmp, null, false, WallpaperManager.FLAG_SYSTEM)
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                } else {
                    return@runCatching false
                }
                true
            }.onFailure {
                Log.w("WallpaperStore", "Failed to sync system wallpaper ($syncKey)", it)
            }.getOrDefault(false)
        }
        if (ok) {
            prefs.edit().putString(KEY_SYS_SYNC_KEY, syncKey).apply()
        }
    }

    suspend fun importCustomImage(context: Context, uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val decoded = decodeUriSampled(context, uri) ?: return@withContext false
                val fitted = scaleToMax(decoded, MAX_W, MAX_H)
                if (fitted !== decoded && !decoded.isRecycled) decoded.recycle()

                val seedRgb = M3ThemeEngine.extractSeedFromBitmap(fitted)
                val dst = File(context.filesDir, CUSTOM_FILE)
                FileOutputStream(dst).use { out ->
                    fitted.compress(Bitmap.CompressFormat.JPEG, 90, out)
                }
                val cacheBitmap = if (fitted.config != Bitmap.Config.RGB_565) {
                    val rgb565 = fitted.copy(Bitmap.Config.RGB_565, false)
                    if (rgb565 != null) {
                        if (!fitted.isRecycled) fitted.recycle()
                        rgb565
                    } else {
                        fitted
                    }
                } else {
                    fitted
                }
                cachedCustomBitmap = cacheBitmap
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_MODE, MODE_CUSTOM)
                    .putInt(KEY_CUSTOM_SEED_RGB, seedRgb)
                    .putString(KEY_CUSTOM_SEED_STAMP, customFileStamp(dst))
                    .apply()
                true
            }.getOrDefault(false)
        }

    /** Возвращает сохранённый `seedRgb` для актуального `custom_wallpaper.jpg`, если он уже вычислен. */
    fun readCustomSeedRgb(context: Context): Int? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_CUSTOM_SEED_RGB)) return null
        val file = File(context.filesDir, CUSTOM_FILE)
        if (!file.exists()) return null
        val savedStamp = prefs.getString(KEY_CUSTOM_SEED_STAMP, null)
        if (savedStamp != customFileStamp(file)) return null
        return prefs.getInt(KEY_CUSTOM_SEED_RGB, 0)
    }

    /** Сохраняет `seedRgb` для текущего `custom_wallpaper.jpg` (резервный путь при миграции). */
    fun writeCustomSeedRgb(context: Context, seedRgb: Int) {
        val file = File(context.filesDir, CUSTOM_FILE)
        if (!file.exists()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_CUSTOM_SEED_RGB, seedRgb)
            .putString(KEY_CUSTOM_SEED_STAMP, customFileStamp(file))
            .apply()
    }

    fun peekOrLoadSeedBitmap(context: Context): Bitmap? {
        cachedCustomBitmap?.takeIf { !it.isRecycled }?.let { return it }
        val file = File(context.filesDir, CUSTOM_FILE)
        if (!file.exists()) return null
        return decodeCustomFile(file)?.also { cachedCustomBitmap = it }
    }

    fun clearCustomCache() {
        cachedCustomBitmap = null
    }

    /** Освобождает кэшированную ссылку без ручного `.recycle()` (битмап может отображаться во View). */
    fun trimMemory() {
        clearCustomCache()
    }

    internal fun findPreset(id: String?): Preset =
        PRESETS.firstOrNull { it.id == id } ?: PRESETS.first()

    private fun customFileStamp(file: File): String = "${file.lastModified()}:${file.length()}"

    private fun decodeUriSampled(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
                val sample = calcWallpaperSampleSize(info.size.width, info.size.height, MAX_W, MAX_H)
                if (sample > 1) {
                    decoder.setTargetSampleSize(sample)
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calcWallpaperSampleSize(bounds.outWidth, bounds.outHeight, MAX_W, MAX_H)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }

    private fun decodeCustomFile(file: File): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    private fun scaleToMax(src: Bitmap, maxW: Int, maxH: Int): Bitmap {
        val scale = minOf(
            maxW.toFloat() / src.width.coerceAtLeast(1),
            maxH.toFloat() / src.height.coerceAtLeast(1),
        )
        if (scale >= 1f) return src
        val w = (src.width * scale).toInt().coerceAtLeast(1)
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }
}

internal fun calcWallpaperSampleSize(w: Int, h: Int, reqW: Int, reqH: Int): Int {
    var sample = 1
    while (w / (sample * 2) >= reqW && h / (sample * 2) >= reqH) {
        sample *= 2
    }
    return sample
}
