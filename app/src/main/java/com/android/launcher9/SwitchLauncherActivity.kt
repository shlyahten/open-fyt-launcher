package com.android.launcher9

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle

/**
 * Ярлык в списке приложений (для сторонних лаунчеров вроде launcher8):
 * при запуске назначает `com.android.launcher9` текущим HOME (`RoleManager` + `persist.lsec.launcher`),
 * открывает [LauncherActivity] и сразу завершается.
 */
class SwitchLauncherActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val homeComp = ComponentName(packageName, LauncherActivity::class.java.name)
        HomeSwitcher.switchToHome(
            activity = this,
            target = homeComp,
            fallbackLaunch = {
                startActivity(
                    Intent(this, LauncherActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
            },
            onComplete = {
                finish()
                overridePendingTransition(0, 0)
            },
        )
    }
}
