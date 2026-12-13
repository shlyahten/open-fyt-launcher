package com.android.launcher9

import android.content.Context

/**
 * Настраиваемый док (rl_bottom_apps, Этап 11.1): список закреплённых
 * приложений в SharedPreferences. По умолчанию — прежний хардкод-набор.
 * Операции: add/remove/move/reset + экспорт строки конфигурации.
 */
object DockPrefs {

    private const val PREFS = "dock_apps"
    private const val KEY = "packages_csv"

    val DEFAULT = listOf(
        "com.syu.eq",
        "com.android.chrome",
        "com.android.vending",
        "app.revanced.android.youtube",
        "org.telegram.messenger"
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<String> {
        val p = prefs(context)
        // Отличаем «ещё не сохранено» от «сохранён пустой док»: иначе
        // удаление последней иконки откатывалось к DEFAULT.
        if (!p.contains(KEY)) return DEFAULT
        val raw = p.getString(KEY, "").orEmpty()
        return raw.split(',').map { it.trim() }.filter { it.isNotBlank() }
    }

    fun save(context: Context, packages: List<String>) {
        prefs(context).edit().putString(KEY, packages.joinToString(",")).apply()
    }

    fun add(context: Context, pkg: String) {
        val current = load(context).toMutableList()
        if (pkg !in current) {
            current.add(pkg)
            save(context, current)
        }
    }

    fun remove(context: Context, pkg: String) {
        save(context, load(context).filter { it != pkg })
    }

    /** Заменить иконку дока в позиции index (как «заменить приложение» в стоке). */
    fun replace(context: Context, index: Int, pkg: String) {
        val current = load(context).toMutableList()
        if (index !in current.indices) return
        current[index] = pkg
        save(context, current)
    }

    fun move(context: Context, fromIndex: Int, toIndex: Int) {
        val current = load(context).toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices) return
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)
        save(context, current)
    }

    fun reset(context: Context) = save(context, DEFAULT)

    /** Экспорт конфигурации одной строкой (для SettingsActivity/буфера обмена). */
    fun exportConfig(context: Context): String = load(context).joinToString(",")

    fun importConfig(context: Context, csv: String) {
        val parsed = csv.split(',').map { it.trim() }.filter { it.isNotBlank() }
        if (parsed.isNotEmpty()) save(context, parsed)
    }
}
