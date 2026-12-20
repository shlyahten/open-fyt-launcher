package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Восстанавливает свойства PiP после загрузки. */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"

        private val ALLOWED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_USER_INITIALIZE,
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        // Проверяем action явно: система защищает BOOT_COMPLETED, но ресивер
        // экспортирован и не должен реагировать на подделанный Intent без action.
        if (intent.action !in ALLOWED_ACTIONS) {
            Log.w(TAG, "ignored action ${intent.action}")
            return
        }
        ServiceLocator.pip.init()
    }
}
