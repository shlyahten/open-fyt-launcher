package com.android.launcher9

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

class App : Application() {

    /**
     * PiP-команды прошивки должны приниматься ровно один раз на процесс:
     * регистрация в Activity при двух её экземплярах давала дубли
     * (nextpip срабатывал дважды и переключал PiP на два шага).
     */
    private val pipCmdReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.let { PipCommandReceiver.handle(it) }
        }
    }

    private val onlineRadioReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.let { ServiceLocator.onlineRadio.handleBroadcast(it) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(this)
        ServiceLocator.pip.init()
        NlsActivator.ensure(this)
        registerPipCommands()
        registerOnlineRadio()
    }

    private fun registerPipCommands() {
        val filter = IntentFilter().apply {
            addAction(PipCommandReceiver.ACTION_PIPDIE)
            addAction(PipCommandReceiver.ACTION_NEXTPIP)
            addAction(PipCommandReceiver.ACTION_FULLSCREEN)
        }
        // Отправители — прошивочные приложения (чужой uid): только EXPORTED.
        ContextCompat.registerReceiver(
            this, pipCmdReceiver, filter, ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun registerOnlineRadio() {
        val filter = IntentFilter().apply {
            addAction(FytOnlineRadio.ACTION_DATA)
            addAction(FytOnlineRadio.ACTION_MESSAGE)
        }
        ContextCompat.registerReceiver(
            this, onlineRadioReceiver, filter, ContextCompat.RECEIVER_EXPORTED
        )
    }
}
