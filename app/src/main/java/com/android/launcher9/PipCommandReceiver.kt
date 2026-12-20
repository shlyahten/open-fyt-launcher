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

        /** Whitelist обрабатываемых actions (manifest-ресивер экспортирован). */
        val ALLOWED_ACTIONS = setOf(
            ACTION_PIPDIE, ACTION_NEXTPIP, ACTION_FULLSCREEN,
            Intent.ACTION_LOCALE_CHANGED,
        )

        fun handle(intent: Intent) {
            val action = intent.action
            if (action !in ALLOWED_ACTIONS) {
                Log.d(TAG, "ignored $action")
                return
            }
            when (action) {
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

                Intent.ACTION_LOCALE_CHANGED -> PipEvents.emit("locale")
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        handle(intent)
    }
}
