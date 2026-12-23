package com.android.launcher9

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Процессный кэш списка приложений (удерживает только `applicationContext`).
 * Выполняет `PackageManager.queryIntentActivities` и `loadLabel` строго на [Dispatchers.IO],
 * разделяется между [DockDrawerDelegate] и [UiUtils.showAppPicker].
 */
object AppCatalogLoader {

    private val mutex = Mutex()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedEntries: List<AppDrawerAdapter.AppEntry>? = null

    fun peekCached(): List<AppDrawerAdapter.AppEntry>? = cachedEntries

    fun cachedLabel(pkg: String): String? =
        cachedEntries?.firstOrNull { it.pkg == pkg }?.label

    fun invalidate(pkg: String? = null, evictIcon: Boolean = true) {
        cachedEntries = null
        if (evictIcon && !pkg.isNullOrBlank()) {
            ServiceLocator.icons.evictPackage(pkg)
        }
    }

    suspend fun loadEntries(
        context: Context,
        forceRefresh: Boolean = false,
    ): List<AppDrawerAdapter.AppEntry> {
        val ctx = appContext ?: context.applicationContext.also { appContext = it }
        if (!forceRefresh) {
            cachedEntries?.let { return it }
        }
        return mutex.withLock {
            if (!forceRefresh) {
                cachedEntries?.let { return@withLock it }
            }
            val loaded = withContext(Dispatchers.IO) {
                queryLauncherEntries(ctx)
            }
            cachedEntries = loaded
            loaded
        }
    }

    private fun queryLauncherEntries(context: Context): List<AppDrawerAdapter.AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val locale = Locale.getDefault()
        return runCatching {
            pm.queryIntentActivities(intent, 0)
                .asSequence()
                .filter { it.activityInfo.packageName != context.packageName }
                .distinctBy { it.activityInfo.packageName }
                .map { ri ->
                    AppDrawerAdapter.AppEntry(
                        pkg = ri.activityInfo.packageName,
                        label = ri.loadLabel(pm).toString(),
                    )
                }
                .sortedBy { it.label.lowercase(locale) }
                .toList()
        }.getOrDefault(emptyList())
    }
}

/** Чистая фильтрация каталога приложений для App Drawer и диалога выбора (JVM-тестируема). */
internal fun filterAppEntries(
    entries: List<AppDrawerAdapter.AppEntry>,
    query: String,
): List<AppDrawerAdapter.AppEntry> {
    val locale = Locale.getDefault()
    val q = query.trim().lowercase(locale)
    if (q.isEmpty()) return entries
    return entries.filter { entry ->
        entry.label.lowercase(locale).contains(q) ||
            entry.pkg.lowercase(locale).contains(q)
    }
}
