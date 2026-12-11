package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Восстанавливает свойства PiP после загрузки. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ServiceLocator.pip.init()
    }
}
