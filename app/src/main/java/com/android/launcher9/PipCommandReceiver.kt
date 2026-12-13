package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Реакция на PiP-события прошивки (ANALYSIS.md §3.2). */
class PipCommandReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "PipCommandReceiver"

        const val ACTION_PIPDIE = "com.lsec.pipdie"
        const val ACTION_NEXTPIP = "com.lsec.tyz.action.voice.launcher.nextpip"
        const val ACTION_FULLSCREEN = "com.lsec.tyz.action.voice.launcher.fullscreen"
        const val ACTION_AUTONAVI = "AUTONAVI_STANDARD_BROADCAST_SEND"
        const val ACTION_CARLOGO = "com.android.launcher.carlogo"
        const val ACTION_DISPLAYICO = "com.syu.launcherdisplayico"
        const val ACTION_SHOW_TIME = "com.syu.show_time"

        fun handle(intent: Intent) {
            @Suppress("DEPRECATION")
            when (intent.action) {
                ACTION_PIPDIE -> {
                    Log.i(TAG, "com.lsec.pipdie")
                    PipEvents.emit("pipdie")
                }

                ACTION_NEXTPIP -> {
                    val pkg = ServiceLocator.pip.nextPip()
                    Log.i(TAG, "nextpip -> $pkg")
                    PipEvents.emit(if (pkg != null) "pip:$pkg" else "pipnone")
                    ServiceLocator.pip.startPip()
                }

                ACTION_FULLSCREEN -> {
                    Log.i(TAG, "fullscreen")
                    ServiceLocator.pip.startFullscreen()
                    PipEvents.emit("fullscreen")
                }

                ACTION_AUTONAVI -> {
                    // Навигационный статус/подсказки: логируем, UI не трогаем.
                    Log.i(TAG, "autonavi extras=${intent.extras?.keySet()}")
                }

                ACTION_CARLOGO -> {
                    Log.i(TAG, "carlogo extras=${intent.extras}")
                    PipEvents.emit("carlogo")
                }

                ACTION_DISPLAYICO -> {
                    Log.i(TAG, "displayico extras=${intent.extras}")
                    PipEvents.emit("displayico")
                }

                ACTION_SHOW_TIME -> PipEvents.emit("show_time")

                Intent.ACTION_LOCALE_CHANGED -> PipEvents.emit("locale")

                else -> Log.d(TAG, "ignored ${intent.action}")
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        handle(intent)
    }
}
