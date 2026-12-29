package com.android.launcher9

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * Переключение системного HOME-лаунчера (и `persist.lsec.launcher` на FYT/Teyes)
 * без root/Magisk — использует AOSP platform-права `MANAGE_ROLE_HOLDERS` / `SET_PREFERRED_APPLICATIONS`.
 */
object HomeSwitcher {

    private const val TAG = "HomeSwitcher"
    private const val ROLE_HOME = "android.app.role.HOME"

    data class HomeApp(
        val label: String,
        val component: ComponentName,
    )

    fun listOtherHomeApps(context: Context): List<HomeApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION")
        val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        val seenPackages = LinkedHashSet<String>()
        val result = ArrayList<HomeApp>()
        for (ri in resolved) {
            val ai = ri.activityInfo ?: continue
            val pkg = ai.packageName ?: continue
            if (pkg == context.packageName || !seenPackages.add(pkg)) continue
            val label = runCatching { ri.loadLabel(pm)?.toString().orEmpty() }
                .getOrDefault("")
                .ifBlank { pkg }
            result += HomeApp(
                label = label,
                component = ComponentName(pkg, ai.name),
            )
        }
        return result.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    fun switchToHome(
        activity: Activity,
        target: ComponentName,
        fallbackLaunch: (() -> Unit)? = null,
        onComplete: () -> Unit,
    ) {
        val pkg = target.packageName
        SystemProps.set("persist.lsec.launcher", pkg)
        // Помечаем прежний `sys.lsec.pip_rect` устаревшим, чтобы новый лаунчер пересоздал стек PiP.
        SystemProps.set("sys.lsec.pip_rect", "recreate")

        val launched = AtomicBoolean(false)
        fun launchOnce() {
            if (!launched.compareAndSet(false, true)) return
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                setComponent(target)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            try {
                activity.startActivity(homeIntent)
            } catch (_: Throwable) {
                try {
                    activity.startActivity(
                        Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            setPackage(pkg)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                        }
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to start HOME intent for $target", t)
                    fallbackLaunch?.invoke()
                }
            }
            onComplete()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            trySetHomeRole(activity, pkg) { ok ->
                if (!ok) trySetPreferredHome(target)
                launchOnce()
            }
        ) {
            return
        }
        trySetPreferredHome(target)
        launchOnce()
    }

    private fun trySetHomeRole(
        activity: Activity,
        targetPackage: String,
        onResult: (Boolean) -> Unit,
    ): Boolean = try {
        val rmClass = Class.forName("android.app.role.RoleManager")
        val rm = activity.getSystemService(Context.ROLE_SERVICE) ?: return false
        val method = rmClass.getMethod(
            "addRoleHolderAsUser",
            String::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
            UserHandle::class.java,
            Executor::class.java,
            Consumer::class.java,
        )
        val executor = Executor { r -> activity.runOnUiThread(r) }
        val callback = Consumer<Boolean> { ok ->
            Log.i(TAG, "addRoleHolderAsUser(ROLE_HOME -> $targetPackage) -> $ok")
            onResult(ok)
        }
        method.invoke(rm, ROLE_HOME, targetPackage, 0, Process.myUserHandle(), executor, callback)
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
}
