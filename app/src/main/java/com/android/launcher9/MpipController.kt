package com.android.launcher9

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View

/**
 * Контроллер MPIP-стека FYT/LSEC (WINDOWING_MODE_MPIP = 6).
 * Контракт восстановлен из services.jar (см. ANALYSIS.md §3.2-3.3):
 *  - persist.launcher.packagename — пакет, которому разрешено жить в PiP;
 *  - sys.lsec.pip_rect — прямоугольник стека "left top right bottom";
 *  - force_pip=true в intent + запуск из com.android.launcher* — вход в PiP;
 *  - ActivityManager.setPinnedStackVisible(boolean) — скрыть/показать стек.
 */
class MpipController(private val context: Context) {

    companion object {
        private const val TAG = "MpipController"
        private const val PROP_PIP_PACKAGE = "persist.launcher.packagename"
        private const val PROP_PIP_RECT = "sys.lsec.pip_rect"
        const val DEFAULT_PIP_PACKAGE = "ru.yandex.yandexnavi"
        const val DEFAULT_RECT = "822 130 1966 766"

        /** Реальный цикл nextpip на ГУ: carkit → navi → TeyesVision → rearcamera. */
        private val CANDIDATES = listOf(
            "com.teyes.carkit",
            "ru.yandex.yandexnavi",
            "com.teyes.TeyesVision",
            "com.syu.rearcamera"
        )
    }

    private val systemProperties: Class<*>? = try {
        Class.forName("android.os.SystemProperties")
    } catch (t: Throwable) {
        Log.w(TAG, "SystemProperties unavailable", t)
        null
    }

    fun init() {
        if (getProperty(PROP_PIP_PACKAGE, "").isEmpty()) {
            setProperty(PROP_PIP_PACKAGE, DEFAULT_PIP_PACKAGE)
        }
        // В оригинале rect выставляется под плейсхолдер iv_pip_temp [822,130][1966,766]
        // (совпадает с dimens: pip_left/pip_top/pip_width/pip_height).
        if (getProperty(PROP_PIP_RECT, "").isEmpty()) {
            setProperty(PROP_PIP_RECT, DEFAULT_RECT)
        }
    }

    fun pipPackage(): String = getProperty(PROP_PIP_PACKAGE, DEFAULT_PIP_PACKAGE)

    fun setPipPackage(pkg: String) {
        setProperty(PROP_PIP_PACKAGE, pkg)
    }

    fun isInstalled(pkg: String = pipPackage()): Boolean =
        context.packageManager.getLaunchIntentForPackage(pkg) != null

    /** Запуск в MPIP-стек: intent + extra force_pip=true. */
    fun startPip(): Boolean = start(forcePip = true)

    /**
     * Выбор источника PiP из меню (ll_menu_pip): запомнить пакет в
     * persist.launcher.packagename и запустить с force_pip=true.
     * Система сама направит activity в стек WINDOWING_MODE_MPIP (mode=6).
     */
    fun startPipPackage(pkg: String): Boolean {
        setPipPackage(pkg)
        return start(forcePip = true)
    }

    /** Полноэкранный режим: тот же intent без force_pip (moveMpipToFullScreen). */
    fun startFullscreen(): Boolean = start(forcePip = false)

    private fun start(forcePip: Boolean): Boolean {
        val pkg = pipPackage()
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: run {
                Log.w(TAG, "no launch intent for $pkg")
                return false
            }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (forcePip) {
            intent.putExtra("force_pip", true)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "startActivity failed for $pkg", t)
            false
        }
    }

    /**
     * Скрыть/показать MPIP-стек. В services.jar ГУ есть `setPinnedStackVisible`
     * и FYT-методы `setMpipVisible`/`getMpipVisible`; какой из них доступен из
     * ActivityManager на этой прошивке — проверяем по очереди.
     */
    fun setStackVisible(visible: Boolean): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            for (name in listOf("setPinnedStackVisible", "setMpipVisible")) {
                val ok = runCatching {
                    ActivityManager::class.java
                        .getMethod(name, Boolean::class.javaPrimitiveType)
                        .invoke(am, visible)
                    true
                }.getOrDefault(false)
                if (ok) {
                    Log.d(TAG, "$name($visible) ok")
                    return true
                }
            }
        }
        val service = runCatching {
            ActivityManager::class.java.getMethod("getService").invoke(null)
        }.getOrNull()
        val iface = runCatching { Class.forName("android.app.IActivityManager") }.getOrNull()
        if (service != null && iface != null) {
            for (name in listOf("setPinnedStackVisible", "setMpipVisible", "setPipVisibility")) {
                val ok = runCatching {
                    iface.getMethod(name, Boolean::class.javaPrimitiveType)
                        .invoke(service, visible)
                    true
                }.getOrDefault(false)
                if (ok) {
                    Log.d(TAG, "binder $name($visible) ok")
                    return true
                }
            }
        }
        Log.w(TAG, "setStackVisible($visible): no supported method")
        return false
    }

    fun isStackVisible(): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am != null) {
            for (name in listOf("getPinnedStackVisible", "getMpipVisible")) {
                val value = runCatching {
                    ActivityManager::class.java.getMethod(name).invoke(am) as? Boolean
                }.getOrNull()
                if (value != null) return value
            }
        }
        // Binder fallback: FYT patch объявляет getMpipVisible в IActivityManager.
        val service = runCatching {
            ActivityManager::class.java.getMethod("getService").invoke(null)
        }.getOrNull()
        val iface = runCatching { Class.forName("android.app.IActivityManager") }.getOrNull()
        if (service != null && iface != null) {
            for (name in listOf("getMpipVisible", "getPinnedStackVisible")) {
                val value = runCatching {
                    iface.getMethod(name).invoke(service) as? Boolean
                }.getOrNull()
                if (value != null) {
                    Log.d(TAG, "binder $name() = $value")
                    return value
                }
            }
        }
        return false
    }

    /** Показать стек, если он был скрыт (слот PIP / возврат на HOME). */
    fun showStack(): Boolean = setStackVisible(true)

    /** Переключение источника PiP по цепочке кандидатов (аналог nextpip). */
    fun nextPip(): String? {
        val candidates = PipSlots.orderedPackages(context)
            .ifEmpty { CANDIDATES }
        val installed = candidates.filter { isInstalled(it) }
        if (installed.isEmpty()) return null
        val current = pipPackage()
        val index = installed.indexOf(current).takeIf { it >= 0 } ?: -1
        val next = installed[(index + 1) % installed.size]
        setPipPackage(next)
        return next
    }

    /** Обновление sys.lsec.pip_rect по фактическим координатам плейсхолдера. */
    fun updateRectFrom(view: View) {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val left = location[0]
        val top = location[1]
        val rect = "$left $top ${left + view.width} ${top + view.height}"
        setProperty(PROP_PIP_RECT, rect)
    }

    private fun getProperty(key: String, def: String): String = try {
        systemProperties?.getMethod("get", String::class.java, String::class.java)
            ?.invoke(null, key, def) as? String ?: def
    } catch (t: Throwable) {
        def
    }

    private fun setProperty(key: String, value: String): Boolean = try {
        systemProperties?.getMethod("set", String::class.java, String::class.java)
            ?.invoke(null, key, value)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "setprop $key failed", t)
        false
    }
}
