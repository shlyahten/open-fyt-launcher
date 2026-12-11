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

        fun handle(intent: Intent) {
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

                else -> Log.d(TAG, "ignored ${intent.action}")
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        handle(intent)
    }
}
