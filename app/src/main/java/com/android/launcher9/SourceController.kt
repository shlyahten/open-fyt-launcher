package com.android.launcher9

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * MAIN-модуль FYT `com.syu.ms.main` (index 0): активный источник (`APP_ID`).
 */
class SourceController(private val appContext: Context) {

    companion object {
        private const val TAG = "SourceController"
        private const val PROP_PERSIST_NAVI = "persist.sys.navi.packagename"
        private const val PROP_NAVI = "sys.navi.packagename"
        private const val PROP_EMBEDDED_PKG = "persist.launcher.embedded_pkg"
        private const val PROP_EMBEDDED_WINDOW = "persist.launcher.embedded_window"
        private val REGISTER_CODES = listOf(FytMain.CB_APP_ID, FytMain.CB_NAVI_PKG, FytMain.CB_VOLTAGE)
    }

    data class State(
        val appId: Int = -1,
        val naviPackage: String = "",
        /** Напряжение АКБ в десятых долях вольта (например 126 = 12.6V); -1 — неизвестно. */
        val voltageTenths: Int = -1,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val client = FytModuleClient(
        context = appContext,
        action = FytMain.ACTION,
        tag = TAG,
        callbackCodes = REGISTER_CODES,
    ) { code, ints, _, strs ->
        when (code) {
            FytMain.CB_APP_ID -> {
                val appId = ints?.firstOrNull() ?: return@FytModuleClient
                if (Log.isLoggable(TAG, Log.VERBOSE)) {
                    Log.v(TAG, "cb appId=$appId")
                }
                _state.update { it.copy(appId = appId) }
            }
            FytMain.CB_NAVI_PKG -> {
                val reported = strs?.firstOrNull().orEmpty()
                _state.update { it.copy(naviPackage = reported) }
                ensureNaviPackageSynced()
            }
            FytMain.CB_VOLTAGE -> {
                val raw = ints?.firstOrNull() ?: return@FytModuleClient
                _state.update { it.copy(voltageTenths = raw) }
            }
        }
    }

    fun start() = client.start()
    fun stop() = client.stop()
    fun shutdown() = stop()

    fun appId(): Int = _state.value.appId

    fun setAppId(appId: Int) = client.command(FytMain.CMD_APP_ID, intArrayOf(appId))

    /** Назначает пакет навигации в `com.syu.ms` и системных свойствах кнопки руля. */
    fun setNaviPackage(pkg: String) {
        if (pkg.isBlank()) return
        SystemProps.set(PROP_PERSIST_NAVI, pkg)
        SystemProps.set(PROP_NAVI, pkg)
        SystemProps.set(PROP_EMBEDDED_PKG, pkg)
        SystemProps.set(PROP_EMBEDDED_WINDOW, "false")
        client.command(FytMain.CMD_NAVI_PKG, strs = arrayOf(pkg))
        _state.update { it.copy(naviPackage = pkg) }
    }

    /** Восстанавливает навигационное приложение, если `com.syu.ms` сбросил его при обновлении APK. */
    fun ensureNaviPackageSynced() {
        val target = PipSlots.packageFor(appContext, PipSlots.Slot.MAP)
            ?: MpipController.DEFAULT_PIP_PACKAGE
        if (appContext.packageManager.getLaunchIntentForPackage(target) == null) return
        val propPersist = SystemProps.get(PROP_PERSIST_NAVI, "")
        val propSys = SystemProps.get(PROP_NAVI, "")
        val propEmbedded = SystemProps.get(PROP_EMBEDDED_PKG, "")
        val propEmbeddedWindow = SystemProps.get(PROP_EMBEDDED_WINDOW, "false")
        val reported = _state.value.naviPackage
        if (propPersist != target ||
            propSys != target ||
            propEmbedded != target ||
            propEmbeddedWindow != "false" ||
            reported != target
        ) {
            setNaviPackage(target)
        }
    }
}
