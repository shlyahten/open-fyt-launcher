package com.android.launcher9

import android.content.Context

/**
 * Лёгкий Service Locator: без Dagger/Hilt, чтобы не раздувать PSS на ГУ.
 * Все контроллеры создаются лениво в процессе лаунчера.
 */
object ServiceLocator {
    lateinit var appContext: Context
        private set

    val pip: MpipController by lazy { MpipController(appContext) }
    val radio: RadioController by lazy { RadioController(appContext) }
    val onlineRadio: OnlineRadioController by lazy { OnlineRadioController(appContext) }
    val bt: BtController by lazy { BtController(appContext) }
    val icons: IconCache by lazy { IconCache(appContext) }
    val sound: SoundController by lazy { SoundController(appContext) }
    val source: SourceController by lazy { SourceController(appContext) }

    fun init(context: Context) {
        appContext = context.applicationContext
    }
}
