package com.android.launcher9

import android.content.Context
import android.os.Build
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Компактное окно «Что нового» при первом запуске лаунчера после обновления.
 * Показывается через [UiUtils.showDialogSafely], поэтому автоматически скрывает PiP
 * и отображается поверх него.
 */
object ChangelogDialog {

    private const val PREFS = "launcher9_changelog"
    private const val KEY_LAST_SEEN_VERSION_CODE = "last_seen_version_code"

    internal fun shouldShow(
        savedVersionCode: Int,
        currentVersionCode: Int,
        onboardingDone: Boolean,
    ): Boolean {
        if (currentVersionCode <= 0) return false
        if (savedVersionCode < 0) return onboardingDone
        return savedVersionCode < currentVersionCode
    }

    fun currentVersionCode(context: Context): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            info.versionCode
        }
    }.getOrDefault(0)

    /**
     * Проверяет, обновилось ли приложение, и при необходимости показывает диалог changelog.
     * На чистой установке (когда онбординг ещё не пройден) только сохраняет текущую версию.
     */
    fun maybeShow(context: Context, onboardingDone: Boolean): AlertDialog? {
        val currentCode = currentVersionCode(context)
        if (currentCode <= 0) return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedCode = prefs.getInt(KEY_LAST_SEEN_VERSION_CODE, -1)
        if (!shouldShow(savedCode, currentCode, onboardingDone)) {
            if (savedCode != currentCode) {
                prefs.edit().putInt(KEY_LAST_SEEN_VERSION_CODE, currentCode).apply()
            }
            return null
        }
        prefs.edit().putInt(KEY_LAST_SEEN_VERSION_CODE, currentCode).apply()
        return show(context)
    }

    private fun loadChangelogText(context: Context): String = runCatching {
        context.assets.open("changelog.txt").bufferedReader(Charsets.UTF_8).use {
            it.readText().trim()
        }
    }.getOrDefault("").ifBlank {
        context.getString(R.string.changelog_body)
    }

    fun show(context: Context): AlertDialog {
        val versionName = AppUpdater.currentVersionName(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_changelog, null)
        view.findViewById<TextView>(R.id.tvChangelogBody).text = loadChangelogText(context)
        UiScale.scaleViewTree(context, view)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.changelog_title, versionName))
            .setView(view)
            .setPositiveButton(R.string.changelog_ok, null)
            .create()
        return UiUtils.showDialogSafely(dialog)
    }
}
