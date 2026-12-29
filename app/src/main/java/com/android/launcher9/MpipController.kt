package com.android.launcher9

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import java.lang.reflect.Method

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
        private const val PROP_EMBEDDED_WINDOW = "persist.launcher.embedded_window"
        const val DEFAULT_PIP_PACKAGE = "ru.yandex.yandexnavi"
        const val CAMERA_PIP_PACKAGE = "com.syu.rearcamera"
        const val DEFAULT_RECT = "822 126 1966 814"
        const val ACTION_CAMERA_PIP = "FOURCAMERA_REAR_BROADCAST_RECV"
        private const val ACTION_CAMERA_KEEP_ALIVE = "com.syu.rearcamera.keepAlive"
        const val CAMERA_KEY_TYPE_PIP = 10000
        const val CAMERA_KEY_TYPE_MAX_HOME = 10002

        /** Реальный цикл nextpip на ГУ: carkit → navi → TeyesVision → rearcamera. */
        private val CANDIDATES = listOf(
            "com.teyes.carkit",
            "ru.yandex.yandexnavi",
            "com.teyes.TeyesVision",
            "com.syu.rearcamera"
        )
    }

    private var pipX = 822
    private var pipBottomY = 386
    private var pipW = 1144
    private var pipH = 688
    @Volatile
    private var cameraPipVisible = false

    fun isCameraPipPackage(pkg: String = pipPackage()): Boolean = pkg == CAMERA_PIP_PACKAGE

    fun isCameraPipVisible(): Boolean = cameraPipVisible

    fun init() {
        if (getProperty(PROP_PIP_PACKAGE, "").isEmpty()) {
            setProperty(PROP_PIP_PACKAGE, DEFAULT_PIP_PACKAGE)
        }
        // В оригинале rect выставляется под плейсхолдер iv_pip_temp [822,130][1966,766]
        // (совпадает с dimens: pip_left/pip_top/pip_width/pip_height).
        if (getProperty(PROP_PIP_RECT, "").isEmpty()) {
            setProperty(PROP_PIP_RECT, UiScale.scaledPipRectString(context, 822, 126, 1966, 814))
        }
        // Не даём залипшему флагу embedded_window=true блокировать toggle-возврат по кнопке руля NAVI
        // (`com.syu.ms` проверяет getMpipVisible() || persist.launcher.embedded_window).
        if (getProperty(PROP_EMBEDDED_WINDOW, "false") != "false") {
            setProperty(PROP_EMBEDDED_WINDOW, "false")
        }
    }

    fun pipPackage(): String = getProperty(PROP_PIP_PACKAGE, DEFAULT_PIP_PACKAGE)

    fun navigationPackage(): String =
        PipSlots.packageFor(context, PipSlots.Slot.MAP) ?: DEFAULT_PIP_PACKAGE

    fun setPipPackage(pkg: String) {
        setProperty(PROP_PIP_PACKAGE, pkg)
    }

    fun isInstalled(pkg: String = pipPackage()): Boolean =
        context.packageManager.getLaunchIntentForPackage(pkg) != null

    /** Запуск в MPIP-стек (или штатный мини-оверлей для `com.syu.rearcamera`). */
    fun startPip(): Boolean {
        if (pipPackage() == CAMERA_PIP_PACKAGE) {
            setStackVisible(false)
            return setCameraPipVisible(true)
        }
        if (cameraPipVisible) setCameraPipVisible(false)
        return start(forcePip = true)
    }

    /**
     * Выбор источника PiP из меню (`llMenuPip`): запомнить пакет в `persist.launcher.packagename`.
     * Для `com.syu.rearcamera` использует нативный контракт `Receiver_FourCamera2`
     * (`FOURCAMERA_REAR_BROADCAST_RECV`, `KEY_TYPE=10000`), который выводит чистое видео камеры
     * в рамке PiP без полноэкранного UI `CAMERA RECORDER`.
     */
    fun startPipPackage(pkg: String): Boolean {
        val prev = pipPackage()
        if (pkg == CAMERA_PIP_PACKAGE) {
            setPipPackage(pkg)
            setStackVisible(false)
            return setCameraPipVisible(true)
        }
        if (prev == CAMERA_PIP_PACKAGE || cameraPipVisible) {
            setCameraPipVisible(false)
        }
        // ActivityStarter.mReuseTask обходит force_pip=true, если у вспомогательного пакета уже есть fullscreen-task.
        if (pkg != DEFAULT_PIP_PACKAGE && pkg != prev) {
            setStackVisible(false)
            forceStopPackage(pkg)
        }
        setPipPackage(pkg)
        val ok = start(forcePip = true)
        if (ok) {
            setStackVisible(true)
        }
        return ok
    }

    /**
     * Показ/скрытие мини-окна камеры заднего вида (`com.syu.rearcamera`, `Receiver_FourCamera2`).
     * Окно рисуется с гравитацией `BOTTOM | LEFT`, поэтому `POS_Y = screenHeight - bottom`.
     */
    fun setCameraPipVisible(visible: Boolean): Boolean {
        if (visible) {
            runCatching {
                context.startService(
                    Intent(ACTION_CAMERA_KEEP_ALIVE).setPackage(CAMERA_PIP_PACKAGE)
                )
            }
        }
        val intent = Intent(ACTION_CAMERA_PIP).apply {
            setPackage(CAMERA_PIP_PACKAGE)
            putExtra("KEY_TYPE", CAMERA_KEY_TYPE_PIP)
            putExtra("SHOW", visible)
            putExtra("POS_X", if (visible) pipX else 0)
            putExtra("POS_Y", if (visible) pipBottomY else 0)
            putExtra("POS_W", if (visible) pipW else 0)
            putExtra("POS_H", if (visible) pipH else 0)
        }
        return try {
            context.sendBroadcast(intent)
            cameraPipVisible = visible
            Log.d(TAG, "cameraPip($visible) rect=($pipX,$pipBottomY,${pipW}x$pipH)")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "cameraPip($visible) broadcast failed", t)
            false
        }
    }

    fun clearCameraPipIfActive() {
        if (pipPackage() != CAMERA_PIP_PACKAGE && !cameraPipVisible) return
        setCameraPipVisible(false)
    }

    private class StackMethod(
        val method: Method,
        val onBinder: Boolean,
        val label: String,
    )

    private val forceStopMethod: Method? by lazy {
        runCatching { ActivityManager::class.java.getMethod("forceStopPackage", String::class.java) }
            .getOrNull()
    }

    private val activityManagerService: Any? by lazy {
        runCatching { ActivityManager::class.java.getMethod("getService").invoke(null) }.getOrNull()
    }

    private val iActivityManagerClass: Class<*>? by lazy {
        runCatching { Class.forName("android.app.IActivityManager") }.getOrNull()
    }

    private val stackVisibilitySetter: StackMethod? by lazy {
        for (name in listOf("setPinnedStackVisible", "setMpipVisible")) {
            val m = runCatching {
                ActivityManager::class.java.getMethod(name, Boolean::class.javaPrimitiveType)
            }.getOrNull()
            if (m != null) return@lazy StackMethod(m, onBinder = false, label = name)
        }
        val iface = iActivityManagerClass
        if (iface != null && activityManagerService != null) {
            for (name in listOf("setPinnedStackVisible", "setMpipVisible", "setPipVisibility")) {
                val m = runCatching {
                    iface.getMethod(name, Boolean::class.javaPrimitiveType)
                }.getOrNull()
                if (m != null) return@lazy StackMethod(m, onBinder = true, label = "binder $name")
            }
        }
        Log.w(TAG, "setStackVisible: no supported method")
        null
    }

    private val stackVisibilityGetter: StackMethod? by lazy {
        for (name in listOf("getPinnedStackVisible", "getMpipVisible")) {
            val m = runCatching {
                ActivityManager::class.java.getMethod(name)
            }.getOrNull()
            if (m != null) return@lazy StackMethod(m, onBinder = false, label = name)
        }
        val iface = iActivityManagerClass
        if (iface != null && activityManagerService != null) {
            for (name in listOf("getMpipVisible", "getPinnedStackVisible")) {
                val m = runCatching {
                    iface.getMethod(name)
                }.getOrNull()
                if (m != null) return@lazy StackMethod(m, onBinder = true, label = "binder $name")
            }
        }
        null
    }

    private fun forceStopPackage(pkg: String) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val method = forceStopMethod ?: return
        runCatching {
            method.invoke(am, pkg)
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "forceStopPackage($pkg) ok")
        }.onFailure {
            Log.w(TAG, "forceStopPackage($pkg) failed", it)
        }
    }

    /** Полноэкранный режим: для камеры — `KEY_TYPE=10002` (чистый fullscreen видео), иначе без `force_pip`. */
    fun startFullscreen(): Boolean {
        setProperty(PROP_EMBEDDED_WINDOW, "false")
        if (pipPackage() == CAMERA_PIP_PACKAGE) {
            val maxIntent = Intent(ACTION_CAMERA_PIP).apply {
                setPackage(CAMERA_PIP_PACKAGE)
                putExtra("KEY_TYPE", CAMERA_KEY_TYPE_MAX_HOME)
            }
            return runCatching {
                context.sendBroadcast(maxIntent)
                cameraPipVisible = false
                true
            }.getOrElse { start(forcePip = false) }
        }
        return start(forcePip = false)
    }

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
     * ActivityManager на этой прошивке — проверяем один раз через lazy-кэш.
     */
    fun setStackVisible(visible: Boolean): Boolean {
        val resolved = stackVisibilitySetter ?: return false
        val target = if (resolved.onBinder) {
            activityManagerService ?: return false
        } else {
            context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        }
        return runCatching {
            resolved.method.invoke(target, visible)
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "${resolved.label}($visible) ok")
            true
        }.getOrDefault(false)
    }

    fun isStackVisible(): Boolean {
        val resolved = stackVisibilityGetter ?: return false
        val target = if (resolved.onBinder) {
            activityManagerService ?: return false
        } else {
            context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        }
        val value = runCatching { resolved.method.invoke(target) as? Boolean }.getOrNull() ?: return false
        if (resolved.onBinder && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "${resolved.label}() = $value")
        }
        return value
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

    /**
     * Обновляет `sys.lsec.pip_rect` и координаты камеры по границам плейсхолдера.
     * Возвращает `true`, если геометрия изменилась и прежний MPIP-стек был сброшен
     * (в `services.jar` `ActivityStack.lsec_rect` кэшируется до пересоздания стека).
     */
    fun updateRectFrom(view: View): Boolean {
        if (view.width <= 0 || view.height <= 0) return false
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val left = location[0]
        val top = location[1]
        val right = left + view.width
        val bottom = top + view.height
        pipX = left
        pipW = view.width
        pipH = view.height
        val screenH = context.resources.displayMetrics.heightPixels.coerceAtLeast(bottom)
        pipBottomY = computeCameraBottomY(screenH, bottom)
        val rect = "$left $top $right $bottom"
        val prevRect = getProperty(PROP_PIP_RECT, "")
        setProperty(PROP_PIP_RECT, rect)
        if (prevRect.isNotEmpty() && prevRect != rect && !isCameraPipPackage()) {
            setStackVisible(false)
            forceStopPackage(pipPackage())
            return true
        }
        return false
    }

    private fun getProperty(key: String, def: String): String = SystemProps.get(key, def)

    private fun setProperty(key: String, value: String): Boolean = SystemProps.set(key, value)
}

internal fun computeCameraBottomY(screenHeight: Int, pipBottom: Int): Int =
    (screenHeight - pipBottom).coerceAtLeast(0)
