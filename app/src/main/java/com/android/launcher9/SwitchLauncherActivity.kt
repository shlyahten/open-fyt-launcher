package com.android.launcher9

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * Ярлык в списке приложений (для сторонних лаунчеров вроде launcher8):
 * при запуске назначает `com.android.launcher9` текущим HOME (`RoleManager` + `persist.lsec.launcher`),
 * открывает [LauncherActivity] и сразу завершается.
 */
class SwitchLauncherActivity : Activity() {

    companion object {
        private const val TAG = "SwitchLauncher"
        private const val ROLE_HOME = "android.app.role.HOME"
    }

    private val launched = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SystemProps.set("persist.lsec.launcher", packageName)
        // Помечаем прежний `sys.lsec.pip_rect` устаревшим, чтобы при переключении со стороннего
        // лаунчера `MpipController.updateRectFrom()` гарантированно пересоздал стек с нашими границами.
        SystemProps.set("sys.lsec.pip_rect", "recreate")
        switchToLauncher9()
    }

    private fun switchToLauncher9() {
        val homeComp = ComponentName(packageName, LauncherActivity::class.java.name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && trySetHomeRole(homeComp)) {
            return
        }
        trySetPreferredHome(homeComp)
        launchHomeOnce()
    }

    private fun trySetHomeRole(homeComp: ComponentName): Boolean = try {
        val rmClass = Class.forName("android.app.role.RoleManager")
        val rm = getSystemService(Context.ROLE_SERVICE) ?: return false
        val method = rmClass.getMethod(
            "addRoleHolderAsUser",
            String::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
            UserHandle::class.java,
            Executor::class.java,
            Consumer::class.java,
        )
        val executor = Executor { r -> runOnUiThread(r) }
        val callback = Consumer<Boolean> { ok ->
            Log.i(TAG, "addRoleHolderAsUser(ROLE_HOME) -> $ok")
            if (!ok) trySetPreferredHome(homeComp)
            launchHomeOnce()
        }
        method.invoke(rm, ROLE_HOME, packageName, 0, Process.myUserHandle(), executor, callback)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "RoleManager unavailable, fallback to IPackageManager", t)
        false
    }

    private fun trySetPreferredHome(homeComp: ComponentName) {
        try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val ipm = activityThread.getMethod("getPackageManager").invoke(null) ?: return
            ipm.javaClass.getMethod(
                "setHomeActivity",
                ComponentName::class.java,
                Int::class.javaPrimitiveType,
            ).invoke(ipm, homeComp, 0)
            Log.i(TAG, "IPackageManager.setHomeActivity -> $homeComp")
        } catch (t: Throwable) {
            Log.w(TAG, "setHomeActivity reflection failed", t)
        }
    }

    private fun launchHomeOnce() {
        if (!launched.compareAndSet(false, true)) return
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        try {
            startActivity(homeIntent)
        } catch (_: Throwable) {
            startActivity(
                Intent(this, LauncherActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
