package com.android.launcher9

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.View
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Хранилище статических обоев Launcher9: встроенные градиентные темы (без живых обоев)
 * и локальная копия пользовательского фото (`filesDir/custom_wallpaper.jpg`, до 2000×1200).
 */
object WallpaperStore {

    private const val PREFS = "launcher9_wallpaper"
    private const val KEY_MODE = "mode"
    private const val KEY_PRESET = "preset_id"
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

    suspend fun importCustomImage(context: Context, uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext false
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = calcWallpaperSampleSize(bounds.outWidth, bounds.outHeight, MAX_W, MAX_H)
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
                    ?: return@withContext false
                val fitted = scaleToMax(decoded, MAX_W, MAX_H)
                if (fitted !== decoded) decoded.recycle()

                val dst = File(context.filesDir, CUSTOM_FILE)
                FileOutputStream(dst).use { out ->
                    fitted.compress(Bitmap.CompressFormat.JPEG, 90, out)
                }
                clearCustomCache()
                cachedCustomBitmap = fitted
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_MODE, MODE_CUSTOM)
                    .apply()
                true
            }.getOrDefault(false)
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

    internal fun findPreset(id: String?): Preset =
        PRESETS.firstOrNull { it.id == id } ?: PRESETS.first()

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
